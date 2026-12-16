//! Neural voice conversion with kNN-VC (Baas, van Niekerk & Kamper, Interspeech 2023, MIT):
//! the speaker's voice is turned into WavLM-Large layer-6 features (one 1024-number frame
//! every 20 ms, which describe *what* is said far more than *who* says it), each frame is
//! replaced by the average of its 4 nearest frames (cosine) in a few minutes of a real
//! woman's recording, and a HiFi-GAN vocoder trained on such features turns them back into
//! sound. The result is the content and timing of the speaker with the voice of the woman.
//!
//! Models (MIT, ONNX export of bshall/knn-vc) live in `models/knnvc`; the default reference
//! voice is the SIWIS French database (CC BY 4.0) in `models/voices/siwis`.

use std::path::{Path, PathBuf};
use std::sync::OnceLock;
use std::time::Instant;

use ort::session::builder::GraphOptimizationLevel;
use ort::session::Session;
use ort::value::Tensor;

pub const SR: f32 = 16_000.0;
pub const DIM: usize = 1024;
/// Audio samples (16 kHz) per WavLM feature frame.
pub const HOP: usize = 320;
pub const K: usize = 4;

static ENV: OnceLock<Result<ort::environment::Environment, String>> = OnceLock::new();

pub(crate) fn env() -> Result<&'static ort::environment::Environment, String> {
    ENV.get_or_init(|| ort::init().with_name("voixelle").build().map_err(|e| e.to_string()))
        .as_ref()
        .map_err(|e| e.clone())
}

/// Folder holding the models: next to the program (or above it, for a build folder), or in
/// the app's data folder.
pub fn models_dir() -> Option<PathBuf> {
    let mut candidates = Vec::new();
    if let Ok(exe) = std::env::current_exe() {
        let mut dir = exe.parent().map(|p| p.to_path_buf());
        for _ in 0..4 {
            if let Some(d) = dir {
                candidates.push(d.join("models"));
                dir = d.parent().map(|p| p.to_path_buf());
            }
        }
    }
    if let Some(cfg) = dirs::config_dir() {
        candidates.push(cfg.join("VoixElle").join("models"));
    }
    candidates.into_iter().find(|d| d.join("knnvc").join("wavlm_layer6_q8.onnx").exists())
}

fn err<E: std::fmt::Display>(e: E) -> String {
    e.to_string()
}

/// A small network run on the processor (the sound-quality measurement uses one).
pub struct CpuNet {
    sess: Session,
}

impl CpuNet {
    pub fn load(path: &Path) -> Result<CpuNet, String> {
        let env = env()?;
        let sess = Session::builder(env).map_err(err)?.with_intra_threads(4).map_err(err)?.commit_from_file(path).map_err(err)?;
        Ok(CpuNet { sess })
    }

    /// Run on one row of samples; returns the first output, flattened.
    pub fn run_row(&mut self, x: &[f32]) -> Result<Vec<f32>, String> {
        let t = Tensor::from_array(([1usize, x.len()], x.to_vec())).map_err(err)?;
        let out = self.sess.run(ort::inputs![t]).map_err(err)?;
        let (_, data) = out[0].try_extract_tensor::<f32>().map_err(err)?;
        Ok(data.to_vec())
    }
}

/// Where the networks run.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Device {
    /// The graphics card, through DirectML (any DirectX 12 card on Windows).
    Gpu,
    Cpu,
}

impl Device {
    pub fn label(self) -> &'static str {
        match self {
            Device::Gpu => "carte graphique",
            Device::Cpu => "processeur",
        }
    }
}

pub struct Models {
    wavlm: Session,
    vocoder: Session,
    /// Samples the vocoder produces per feature frame (measured at load).
    pub voc_hop: usize,
    pub device: Device,
    /// Why the graphics card isn't used, when it was asked for.
    pub gpu_error: Option<String>,
}

/// Model file for a device: the full-precision export on the graphics card when it is
/// there (graphics cards gain nothing from 8-bit weights), the 8-bit one otherwise.
fn model_path(dir: &Path, base: &str, device: Device) -> PathBuf {
    let knn = dir.join("knnvc");
    let full = knn.join(format!("{base}.onnx"));
    if device == Device::Gpu && full.exists() {
        return full;
    }
    knn.join(format!("{base}_q8.onnx"))
}

impl Models {
    /// Load both networks, on the graphics card when `prefer_gpu` and it works, otherwise on
    /// the processor. They accept any length.
    pub fn load(dir: &Path, prefer_gpu: bool) -> Result<Models, String> {
        Self::load_sized(dir, prefer_gpu, None)
    }

    /// Like `load`, but the networks only take `wav_len` samples and `voc_frames` frames:
    /// the graphics card can then prepare the whole computation once, which is much faster
    /// for the short pieces of the live voice.
    pub fn load_fixed(dir: &Path, prefer_gpu: bool, wav_len: usize, voc_frames: usize) -> Result<Models, String> {
        Self::load_sized(dir, prefer_gpu, Some((wav_len, voc_frames)))
    }

    /// Like `load_fixed`, on the graphics card only (no slow fallback).
    pub fn load_fixed_gpu(dir: &Path, wav_len: usize, voc_frames: usize) -> Result<Models, String> {
        Self::load_on(dir, Device::Gpu, Some((wav_len, voc_frames)))
    }

    fn load_sized(dir: &Path, prefer_gpu: bool, fixed: Option<(usize, usize)>) -> Result<Models, String> {
        let mut gpu_error = None;
        if prefer_gpu {
            match Self::load_on(dir, Device::Gpu, fixed) {
                Ok(m) => return Ok(m),
                Err(e) => gpu_error = Some(e),
            }
        }
        let mut m = Self::load_on(dir, Device::Cpu, fixed)?;
        m.gpu_error = gpu_error;
        Ok(m)
    }

    fn load_on(dir: &Path, device: Device, fixed: Option<(usize, usize)>) -> Result<Models, String> {
        let env = env()?;
        let threads = std::thread::available_parallelism().map(|n| n.get()).unwrap_or(4).clamp(2, 8);
        let open = |base: &str, dims: &[(&str, usize)]| -> Result<Session, String> {
            let b = Session::builder(env).map_err(err)?.with_optimization_level(GraphOptimizationLevel::Level3).map_err(err)?;
            let mut b = match device {
                Device::Gpu => b
                    .with_memory_pattern(false)
                    .map_err(err)?
                    .with_parallel_execution(false)
                    .map_err(err)?
                    .with_execution_providers([ort::ep::DirectML::default().build().error_on_failure()])
                    .map_err(err)?,
                Device::Cpu => b.with_intra_threads(threads).map_err(err)?,
            };
            for &(name, size) in dims {
                b = b.with_dimension_override(name, size as i64).map_err(err)?;
            }
            b.commit_from_file(model_path(dir, base, device)).map_err(err)
        };
        let (wav_dims, voc_dims, probe) = match fixed {
            Some((w, f)) => (vec![("batch", 1), ("time", w)], vec![("batch", 1), ("frames", f)], f),
            None => (Vec::new(), Vec::new(), 10),
        };
        let mut m = Models {
            wavlm: open("wavlm_layer6", &wav_dims)?,
            vocoder: open("hifigan_knnvc", &voc_dims)?,
            voc_hop: HOP,
            device,
            gpu_error: None,
        };
        m.voc_hop = (m.vocode(&vec![0.0f32; probe * DIM])?.len() / probe).max(1);
        Ok(m)
    }

    /// Input and output names and types of both networks (for diagnostics).
    pub fn describe(&self) -> String {
        let mut s = String::new();
        for (name, sess) in [("wavlm", &self.wavlm), ("vocoder", &self.vocoder)] {
            for i in sess.inputs() {
                s += &format!("{name} in  {}: {}\n", i.name(), i.dtype());
            }
            for o in sess.outputs() {
                s += &format!("{name} out {}: {}\n", o.name(), o.dtype());
            }
        }
        s
    }

    /// WavLM layer-6 features of 16 kHz audio, row-major (frames x 1024).
    pub fn features(&mut self, audio: &[f32]) -> Result<Vec<f32>, String> {
        if audio.len() < 400 {
            return Ok(Vec::new());
        }
        let t = Tensor::from_array(([1usize, audio.len()], audio.to_vec())).map_err(err)?;
        let out = self.wavlm.run(ort::inputs![t]).map_err(err)?;
        let (_, data) = out[0].try_extract_tensor::<f32>().map_err(err)?;
        Ok(data.to_vec())
    }

    /// HiFi-GAN: frames x 1024 features -> 16 kHz audio (`voc_hop` samples per frame).
    pub fn vocode(&mut self, feats: &[f32]) -> Result<Vec<f32>, String> {
        let frames = feats.len() / DIM;
        if frames == 0 {
            return Ok(Vec::new());
        }
        // The vocoder wants channels first: (1, 1024, frames).
        let mut t_major = vec![0.0f32; frames * DIM];
        for f in 0..frames {
            for c in 0..DIM {
                t_major[c * frames + f] = feats[f * DIM + c];
            }
        }
        let t = Tensor::from_array(([1usize, DIM, frames], t_major)).map_err(err)?;
        let out = self.vocoder.run(ort::inputs![t]).map_err(err)?;
        let (_, data) = out[0].try_extract_tensor::<f32>().map_err(err)?;
        Ok(data.to_vec())
    }
}

/// The woman's voice, as WavLM frames, with the inverse length of each frame for the cosine
/// search.
pub struct MatchingSet {
    raw: Vec<f32>,
    inv_norm: Vec<f32>,
    pub frames: usize,
}

fn insert_best(best: &mut [(f32, usize); K], score: f32, m: usize) {
    if score > best[K - 1].0 {
        let mut j = K - 1;
        while j > 0 && best[j - 1].0 < score {
            best[j] = best[j - 1];
            j -= 1;
        }
        best[j] = (score, m);
    }
}

/// Dot product of `row` with each of the query frames in `qs`.
fn dots(qs: &[f32], row: &[f32], out: &mut [f32]) {
    #[cfg(target_arch = "x86_64")]
    {
        if std::is_x86_feature_detected!("avx2") && std::is_x86_feature_detected!("fma") {
            // SAFETY: the processor supports AVX2 and FMA (checked just above).
            unsafe { dots_avx2(qs, row, out) };
            return;
        }
    }
    for (q, o) in qs.chunks_exact(DIM).zip(out.iter_mut()) {
        let mut acc = [0.0f32; 16];
        for (a, b) in q.chunks_exact(16).zip(row.chunks_exact(16)) {
            for i in 0..16 {
                acc[i] += a[i] * b[i];
            }
        }
        *o = acc.iter().sum();
    }
}

#[cfg(target_arch = "x86_64")]
#[target_feature(enable = "avx2,fma")]
unsafe fn dots_avx2(qs: &[f32], row: &[f32], out: &mut [f32]) {
    use std::arch::x86_64::*;
    assert!(row.len() >= DIM);
    for (q, o) in qs.chunks_exact(DIM).zip(out.iter_mut()) {
        let (qp, rp) = (q.as_ptr(), row.as_ptr());
        let mut a0 = _mm256_setzero_ps();
        let mut a1 = _mm256_setzero_ps();
        let mut a2 = _mm256_setzero_ps();
        let mut a3 = _mm256_setzero_ps();
        let mut i = 0;
        while i < DIM {
            // SAFETY: i + 32 <= DIM and both slices hold at least DIM values.
            unsafe {
                a0 = _mm256_fmadd_ps(_mm256_loadu_ps(qp.add(i)), _mm256_loadu_ps(rp.add(i)), a0);
                a1 = _mm256_fmadd_ps(_mm256_loadu_ps(qp.add(i + 8)), _mm256_loadu_ps(rp.add(i + 8)), a1);
                a2 = _mm256_fmadd_ps(_mm256_loadu_ps(qp.add(i + 16)), _mm256_loadu_ps(rp.add(i + 16)), a2);
                a3 = _mm256_fmadd_ps(_mm256_loadu_ps(qp.add(i + 24)), _mm256_loadu_ps(rp.add(i + 24)), a3);
            }
            i += 32;
        }
        let s = _mm256_add_ps(_mm256_add_ps(a0, a1), _mm256_add_ps(a2, a3));
        let mut buf = [0.0f32; 8];
        // SAFETY: buf holds 8 floats.
        unsafe { _mm256_storeu_ps(buf.as_mut_ptr(), s) };
        *o = buf.iter().sum();
    }
}

impl MatchingSet {
    pub fn new(raw: Vec<f32>) -> MatchingSet {
        let frames = raw.len() / DIM;
        let inv_norm = (0..frames)
            .map(|f| 1.0 / raw[f * DIM..(f + 1) * DIM].iter().map(|v| v * v).sum::<f32>().sqrt().max(1e-8))
            .collect();
        MatchingSet { raw, inv_norm, frames }
    }

    /// Best matches among reference frames r0..r1 for every query frame.
    fn search_range(&self, query: &[f32], r0: usize, r1: usize) -> Vec<[(f32, usize); K]> {
        let nq = query.len() / DIM;
        let mut best = vec![[(f32::MIN, 0usize); K]; nq];
        const QB: usize = 16;
        let mut scores = [0.0f32; QB];
        let mut qb = 0;
        while qb < nq {
            let qn = (nq - qb).min(QB);
            let qs = &query[qb * DIM..(qb + qn) * DIM];
            for m in r0..r1 {
                dots(qs, &self.raw[m * DIM..(m + 1) * DIM], &mut scores[..qn]);
                let inv = self.inv_norm[m];
                for j in 0..qn {
                    insert_best(&mut best[qb + j], scores[j] * inv, m);
                }
            }
            qb += QB;
        }
        best
    }

    /// The K nearest reference frames (cosine similarity) of each query frame.
    pub fn nearest(&self, query: &[f32]) -> Vec<[usize; K]> {
        let nq = query.len() / DIM;
        if nq == 0 || self.frames < K {
            return vec![[0; K]; nq];
        }
        let threads = std::thread::available_parallelism().map(|n| n.get()).unwrap_or(4).clamp(1, 12);
        let per = self.frames.div_ceil(threads);
        let partial: Vec<Vec<[(f32, usize); K]>> = std::thread::scope(|s| {
            let handles: Vec<_> = (0..threads)
                .map(|t| {
                    let r0 = (t * per).min(self.frames);
                    let r1 = ((t + 1) * per).min(self.frames);
                    s.spawn(move || self.search_range(query, r0, r1))
                })
                .collect();
            handles.into_iter().map(|h| h.join().unwrap_or_default()).collect()
        });
        (0..nq)
            .map(|qi| {
                let mut best = [(f32::MIN, 0usize); K];
                for p in &partial {
                    if let Some(b) = p.get(qi) {
                        for &(s, m) in b {
                            insert_best(&mut best, s, m);
                        }
                    }
                }
                best.map(|(_, m)| m)
            })
            .collect()
    }

    /// For each query frame, the mean cosine similarity of its K nearest reference frames:
    /// how close each moment of a recording is to this woman's voice, as WavLM hears it.
    pub fn similarity(&self, query: &[f32]) -> Vec<f32> {
        let nq = query.len() / DIM;
        if nq == 0 || self.frames < K {
            return vec![0.0; nq];
        }
        let threads = std::thread::available_parallelism().map(|n| n.get()).unwrap_or(4).clamp(1, 12);
        let per = self.frames.div_ceil(threads);
        let partial: Vec<Vec<[(f32, usize); K]>> = std::thread::scope(|s| {
            let handles: Vec<_> = (0..threads)
                .map(|t| {
                    let r0 = (t * per).min(self.frames);
                    let r1 = ((t + 1) * per).min(self.frames);
                    s.spawn(move || self.search_range(query, r0, r1))
                })
                .collect();
            handles.into_iter().map(|h| h.join().unwrap_or_default()).collect()
        });
        (0..nq)
            .map(|qi| {
                let mut best = [(f32::MIN, 0usize); K];
                for p in &partial {
                    if let Some(b) = p.get(qi) {
                        for &(s, m) in b {
                            insert_best(&mut best, s, m);
                        }
                    }
                }
                let q = &query[qi * DIM..(qi + 1) * DIM];
                let qn = q.iter().map(|v| v * v).sum::<f32>().sqrt().max(1e-8);
                best.iter().map(|(s, _)| s / qn).sum::<f32>() / K as f32
            })
            .collect()
    }

    /// Replace every query frame by the mean of its K nearest reference frames.
    pub fn convert(&self, query: &[f32]) -> Vec<f32> {
        let near = self.nearest(query);
        let mut out = vec![0.0f32; near.len() * DIM];
        for (o, idx) in out.chunks_mut(DIM).zip(&near) {
            for &m in idx {
                let row = &self.raw[m * DIM..(m + 1) * DIM];
                for i in 0..DIM {
                    o[i] += row[i] * (1.0 / K as f32);
                }
            }
        }
        out
    }

    pub fn save(&self, path: &Path) -> Result<(), String> {
        let mut bytes = Vec::with_capacity(self.raw.len() * 4 + 8);
        bytes.extend_from_slice(&(self.frames as u64).to_le_bytes());
        for v in &self.raw {
            bytes.extend_from_slice(&v.to_le_bytes());
        }
        if let Some(d) = path.parent() {
            let _ = std::fs::create_dir_all(d);
        }
        std::fs::write(path, bytes).map_err(err)
    }

    pub fn load(path: &Path) -> Result<MatchingSet, String> {
        let bytes = std::fs::read(path).map_err(err)?;
        if bytes.len() < 8 {
            return Err("fichier de voix abîmé".into());
        }
        let frames = u64::from_le_bytes(bytes[..8].try_into().unwrap()) as usize;
        if bytes.len() != 8 + frames * DIM * 4 {
            return Err("fichier de voix abîmé".into());
        }
        let raw = bytes[8..].chunks_exact(4).map(|c| f32::from_le_bytes([c[0], c[1], c[2], c[3]])).collect();
        Ok(MatchingSet::new(raw))
    }
}

/// Band-limited resampling of a whole recording (windowed sinc), same duration.
pub fn resample(signal: &[f32], from: f32, to: f32) -> Vec<f32> {
    if (from - to).abs() < 0.5 {
        return signal.to_vec();
    }
    let mut r = crate::ai_live::StreamResampler::new(from, to);
    let out_len = (signal.len() as f64 * to as f64 / from as f64).floor() as usize;
    let mut out = Vec::with_capacity(out_len + 64);
    r.process(signal, &mut out);
    r.process(&vec![0.0f32; r.flush_len()], &mut out);
    out.truncate(out_len);
    out
}

/// Features of a long recording, computed in overlapping 10 s windows (WavLM attends over
/// its whole input, so very long inputs are split; 1 s overlap on each side).
pub fn long_features(models: &mut Models, audio16: &[f32]) -> Result<Vec<f32>, String> {
    let win = (10.0 * SR) as usize;
    let ctx = (1.0 * SR) as usize;
    let mut feats = Vec::new();
    let mut start = 0usize;
    while start < audio16.len() {
        let a = start.saturating_sub(ctx);
        let b = (start + win + ctx).min(audio16.len());
        let f = models.features(&audio16[a..b])?;
        let skip = (start - a) / HOP;
        let keep = ((start + win).min(audio16.len()) - start) / HOP;
        let total = f.len() / DIM;
        let end = (skip + keep).min(total);
        if skip < end {
            feats.extend_from_slice(&f[skip * DIM..end * DIM]);
        }
        start += win;
    }
    Ok(feats)
}

/// Resample a feature sequence in time (linear interpolation) to `out_frames` frames.
pub fn stretch_features(feats: &[f32], out_frames: usize) -> Vec<f32> {
    let n = feats.len() / DIM;
    if n == 0 || out_frames == 0 {
        return Vec::new();
    }
    let mut out = vec![0.0f32; out_frames * DIM];
    let step = if out_frames > 1 { (n - 1) as f64 / (out_frames - 1) as f64 } else { 0.0 };
    for j in 0..out_frames {
        let t = j as f64 * step;
        let i0 = (t.floor() as usize).min(n - 1);
        let i1 = (i0 + 1).min(n - 1);
        let w = (t - i0 as f64) as f32;
        let (a, b) = (&feats[i0 * DIM..(i0 + 1) * DIM], &feats[i1 * DIM..(i1 + 1) * DIM]);
        let o = &mut out[j * DIM..(j + 1) * DIM];
        for c in 0..DIM {
            o[c] = a[c] * (1.0 - w) + b[c] * w;
        }
    }
    out
}

/// Convert a whole recording (any rate) to the woman's voice; returns 16 kHz audio of the
/// same duration.
pub fn convert_offline(models: &mut Models, set: &MatchingSet, audio: &[f32], fs: f32) -> Result<Vec<f32>, String> {
    let x = resample(audio, fs, SR);
    let q = long_features(models, &x)?;
    let conv = set.convert(&q);
    // The vocoder doesn't use the same frame step as WavLM: bring the features to its rate.
    let voc_frames = (x.len() as f64 / models.voc_hop as f64).round() as usize;
    let conv = stretch_features(&conv, voc_frames);
    // Vocode in pieces with context on each side.
    let frames = conv.len() / DIM;
    let piece = 1000usize;
    let ctx = 50usize;
    let hop = models.voc_hop;
    let mut out = Vec::with_capacity(frames * hop);
    let mut f0 = 0usize;
    while f0 < frames {
        let a = f0.saturating_sub(ctx);
        let b = (f0 + piece + ctx).min(frames);
        let y = models.vocode(&conv[a * DIM..b * DIM])?;
        let s = (f0 - a) * hop;
        let e = (((f0 + piece).min(frames)) - a) * hop;
        out.extend_from_slice(&y[s.min(y.len())..e.min(y.len())]);
        f0 += piece;
    }
    Ok(out)
}

/// Debug: how many samples the vocoder returns for a given number of frames.
pub fn probe_vocoder(models: &mut Models, frames: usize) -> Result<usize, String> {
    let feats = vec![0.01f32; frames * DIM];
    Ok(models.vocode(&feats)?.len())
}

/// Timings of each step on sizes the live voice uses.
pub fn bench(models: &mut Models, set: Option<&MatchingSet>) -> Result<String, String> {
    let mut rep = format!("device: {} (vocoder hop {})\n", models.device.label(), models.voc_hop);
    if let Some(e) = &models.gpu_error {
        rep += &format!("graphics card error: {e}\n");
    }
    let mut seed = 1u32;
    let mut noise = |n: usize| -> Vec<f32> {
        (0..n)
            .map(|i| {
                seed = seed.wrapping_mul(1664525).wrapping_add(1013904223);
                0.1 * ((i as f32 * 0.05).sin() + (seed >> 9) as f32 / (1u32 << 23) as f32 - 0.5)
            })
            .collect()
    };
    for secs in [0.64f32, 1.0, 1.28, 2.0, 10.0] {
        let x = noise((secs * SR) as usize);
        models.features(&x)?;
        let runs = if secs > 5.0 { 2 } else { 8 };
        let t = Instant::now();
        let mut frames = 0;
        for _ in 0..runs {
            frames = models.features(&x)?.len() / DIM;
        }
        rep += &format!("wavlm {secs:.2} s -> {frames} frames: {:.1} ms\n", t.elapsed().as_secs_f64() * 1000.0 / runs as f64);
    }
    for frames in [16usize, 24, 32, 48, 1000] {
        let f = noise(frames * DIM);
        models.vocode(&f)?;
        let runs = if frames > 100 { 2 } else { 8 };
        let t = Instant::now();
        for _ in 0..runs {
            models.vocode(&f)?;
        }
        rep += &format!("vocoder {frames} frames: {:.1} ms\n", t.elapsed().as_secs_f64() * 1000.0 / runs as f64);
    }
    if let Some(set) = set {
        for nq in [8usize, 16, 700] {
            let q = noise(nq * DIM);
            set.convert(&q);
            let runs = if nq > 100 { 2 } else { 8 };
            let t = Instant::now();
            for _ in 0..runs {
                set.convert(&q);
            }
            rep += &format!(
                "kNN {nq} frames x {} reference frames: {:.1} ms\n",
                set.frames,
                t.elapsed().as_secs_f64() * 1000.0 / runs as f64
            );
        }
    }
    Ok(rep)
}

/// Timings of networks loaded with `load_fixed` on their own sizes.
pub fn bench_fixed(models: &mut Models, wav_len: usize, frames: usize) -> Result<String, String> {
    let x: Vec<f32> = (0..wav_len).map(|i| 0.1 * (i as f32 * 0.05).sin()).collect();
    let f: Vec<f32> = (0..frames * DIM).map(|i| ((i % 97) as f32 - 48.0) * 0.01).collect();
    models.features(&x)?;
    models.vocode(&f)?;
    let runs = 20;
    let t = Instant::now();
    for _ in 0..runs {
        models.features(&x)?;
    }
    let tw = t.elapsed().as_secs_f64() * 1000.0 / runs as f64;
    let t = Instant::now();
    for _ in 0..runs {
        models.vocode(&f)?;
    }
    let tv = t.elapsed().as_secs_f64() * 1000.0 / runs as f64;
    Ok(format!(
        "fixed sizes on {}: wavlm {wav_len} samples {tw:.1} ms, vocoder {frames} frames {tv:.1} ms\n",
        models.device.label()
    ))
}
