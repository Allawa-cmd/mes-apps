//! The "RVC" voice: Retrieval-based Voice Conversion (RVC-Project, MIT). HuBERT reads what is
//! said (16 kHz, 50 frames a second), the speaker's own melody is measured and moved into a
//! woman's range, and a neural generator (VITS-style flow + NSF-HiFiGAN, 48 kHz) speaks it with
//! a recorded voice. The generator is the RVC-Project's pretrained v2 model, trained on the
//! VCTK corpus (CC BY 4.0, 109 recorded speakers who agreed to its release); `sid` picks the
//! speaker. Nothing of the person's own timbre or room reaches the output: the voice is
//! entirely rebuilt, at the pitch the app chooses.
//!
//! The ONNX files (models/rvc) are exported by tools/rvc/export_rvc.py. The generator is
//! traced for a fixed window of `t` frames (100 a second) and decodes only its last `r`
//! frames, so the live voice always calls it with the same sizes (fast on the graphics card).

use std::path::{Path, PathBuf};

use ort::session::builder::GraphOptimizationLevel;
use ort::session::Session;
use ort::value::Tensor;

use crate::ai::{self, Device};
use crate::dsp::pitch::track_all;

pub const SR_IN: f32 = 16_000.0;
pub const SR_OUT: f32 = 48_000.0;
/// Generator frames per second, and output samples per frame.
pub const FPS: f32 = 100.0;
pub const HOP_OUT: usize = 480;
/// HuBERT feature size and hop (16 kHz samples per feature frame).
pub const FEAT_DIM: usize = 768;
pub const FEAT_HOP: usize = 320;
const NOISE_CH: usize = 192;

fn err<E: std::fmt::Display>(e: E) -> String {
    e.to_string()
}

/// Folder holding the RVC models, next to the AI models.
pub fn models_dir() -> Option<PathBuf> {
    let d = ai::models_dir()?.join("rvc");
    if d.join("hubert.onnx").exists() { Some(d) } else { None }
}

pub struct Rvc {
    hubert: Session,
    generator: Session,
    /// Window (frames) the generator was traced for, and how many of its last frames it decodes.
    pub t: usize,
    pub r: usize,
    pub device: Device,
}

impl Rvc {
    /// Load HuBERT and the generator traced for (`t`, `r`). `hubert_len` fixes HuBERT's input
    /// length (16 kHz samples) for the live voice; None accepts any length.
    pub fn load(dir: &Path, t: usize, r: usize, prefer_gpu: bool, hubert_len: Option<usize>) -> Result<Rvc, String> {
        if prefer_gpu {
            if let Ok(m) = Self::load_on(dir, t, r, Device::Gpu, hubert_len) {
                return Ok(m);
            }
        }
        Self::load_on(dir, t, r, Device::Cpu, hubert_len)
    }

    fn load_on(dir: &Path, t: usize, r: usize, device: Device, hubert_len: Option<usize>) -> Result<Rvc, String> {
        let env = ai::env()?;
        let threads = std::thread::available_parallelism().map(|n| n.get()).unwrap_or(4).clamp(2, 8);
        let open = |path: PathBuf, dims: &[(&str, usize)]| -> Result<Session, String> {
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
            if !path.exists() {
                return Err(format!("missing {}", path.display()));
            }
            b.commit_from_file(path).map_err(err)
        };
        let hdims: Vec<(&str, usize)> = hubert_len.map(|n| vec![("N", n)]).unwrap_or_default();
        Ok(Rvc {
            hubert: open(dir.join("hubert.onnx"), &hdims)?,
            generator: open(dir.join(format!("rvc_g48k_T{t}_R{r}.onnx")), &[])?,
            t,
            r,
            device,
        })
    }

    /// HuBERT layer-12 features of 16 kHz audio: frames x 768 (50 a second).
    pub fn features(&mut self, audio16: &[f32]) -> Result<Vec<f32>, String> {
        if audio16.len() < 400 {
            return Ok(Vec::new());
        }
        let t = Tensor::from_array(([1usize, audio16.len()], audio16.to_vec())).map_err(err)?;
        let out = self.hubert.run(ort::inputs![t]).map_err(err)?;
        let (_, data) = out[0].try_extract_tensor::<f32>().map_err(err)?;
        Ok(data.to_vec())
    }

    /// Features of a long recording, in 20 s pieces with 1 s of context on each side.
    pub fn long_features(&mut self, audio16: &[f32]) -> Result<Vec<f32>, String> {
        let win = (20.0 * SR_IN) as usize;
        let ctx = SR_IN as usize;
        let mut feats = Vec::new();
        let mut start = 0usize;
        while start < audio16.len() {
            let a = start.saturating_sub(ctx);
            let b = (start + win + ctx).min(audio16.len());
            let f = self.features(&audio16[a..b])?;
            let skip = (start - a) / FEAT_HOP;
            let keep = ((start + win).min(audio16.len()) - start) / FEAT_HOP;
            let total = f.len() / FEAT_DIM;
            let end = (skip + keep).min(total);
            if skip < end {
                feats.extend_from_slice(&f[skip * FEAT_DIM..end * FEAT_DIM]);
            }
            start += win;
        }
        Ok(feats)
    }

    /// One generator call: `phone` t x 768, `pitch` t coarse values, `pitchf` the r decoded
    /// frames' pitch (Hz), `phase` the sine source's phase at the first decoded frame, `rnd`
    /// 192 x t noise (channel-major). Returns 480 r samples at 48 kHz.
    pub fn generate(&mut self, phone: &[f32], pitch: &[i64], pitchf: &[f32], phase: f32, sid: i64, rnd: &[f32]) -> Result<Vec<f32>, String> {
        let (t, r) = (self.t, self.r);
        let ph = Tensor::from_array(([1usize, t, FEAT_DIM], phone.to_vec())).map_err(err)?;
        let pi = Tensor::from_array(([1usize, t], pitch.to_vec())).map_err(err)?;
        let pf = Tensor::from_array(([1usize, r], pitchf.to_vec())).map_err(err)?;
        let pz = Tensor::from_array(([1usize], vec![phase])).map_err(err)?;
        let sd = Tensor::from_array(([1usize], vec![sid])).map_err(err)?;
        let rn = Tensor::from_array(([1usize, NOISE_CH, t], rnd.to_vec())).map_err(err)?;
        let out = self
            .generator
            .run(ort::inputs!["phone" => ph, "pitch" => pi, "pitchf" => pf, "phase" => pz, "sid" => sd, "rnd" => rn])
            .map_err(err)?;
        let (_, data) = out[0].try_extract_tensor::<f32>().map_err(err)?;
        Ok(data.to_vec())
    }

    /// Convert a whole 48 kHz recording: pitch moved by `ratio`, voice `sid`.
    pub fn convert(&mut self, x48: &[f32], sid: i64, ratio: f32, seed: u64) -> Result<Vec<f32>, String> {
        let x16 = ai::resample(x48, SR_OUT, SR_IN);
        let feats = self.long_features(&x16)?;
        let nf = feats.len() / FEAT_DIM;
        let n = (x16.len() / 160).min(2 * nf);
        if n == 0 {
            return Ok(vec![0.0; x48.len()]);
        }
        let f0: Vec<f32> = f0_frames(x48, n).iter().map(|&f| if f > 0.0 { (f * ratio).clamp(50.0, 1100.0) } else { 0.0 }).collect();
        let (t, r) = (self.t, self.r);
        // Each window decodes its last r frames; `pad` silent frames before the start let the
        // first window decode the first frames, with the rest of the window as past context.
        let pad = (t - r) as i64;
        let overlap = (r / 5).clamp(2, 40);
        let step = r - overlap;
        let phone_at = |j: i64| -> Option<&[f32]> {
            if j < 0 || j as usize >= n {
                return None;
            }
            let i = (j as usize / 2).min(nf - 1);
            Some(&feats[i * FEAT_DIM..(i + 1) * FEAT_DIM])
        };
        let f0_at = |j: i64| if j >= 0 && (j as usize) < n { f0[j as usize] } else { 0.0 };
        // The sine source's phase at the start of every frame, so windows join smoothly.
        let mut phase = vec![0.0f32; n + r + 1];
        for j in 0..n + r {
            phase[j + 1] = (phase[j] + f0_at(j as i64) / FPS).fract();
        }
        let mut out = vec![0.0f32; (n + r) * HOP_OUT];
        let mut wsum = vec![0.0f32; (n + r) * HOP_OUT];
        let mut s = 0usize;
        let mut phone = Vec::with_capacity(t * FEAT_DIM);
        let mut pitch = Vec::with_capacity(t);
        let mut rnd = vec![0.0f32; NOISE_CH * t];
        let mut nz = [0.0f32; NOISE_CH];
        loop {
            // Window = real frames [s - pad, s + r); decoded = [s, s + r).
            phone.clear();
            pitch.clear();
            for k in 0..t {
                let j = s as i64 - pad + k as i64;
                match phone_at(j) {
                    Some(f) => phone.extend_from_slice(f),
                    None => phone.extend(std::iter::repeat_n(0.0f32, FEAT_DIM)),
                }
                pitch.push(coarse(f0_at(j)));
                frame_noise(seed, j, &mut nz);
                for c in 0..NOISE_CH {
                    rnd[c * t + k] = nz[c];
                }
            }
            let pitchf: Vec<f32> = (s..s + r).map(|j| f0_at(j as i64)).collect();
            let y = self.generate(&phone, &pitch, &pitchf, phase[s], sid, &rnd)?;
            // Triangular crossfade over the overlaps.
            let len = y.len().min(r * HOP_OUT);
            let fade = overlap * HOP_OUT;
            let last = s + r >= n;
            for i in 0..len {
                let w_in = if s > 0 && i < fade { (i as f32 + 0.5) / fade as f32 } else { 1.0 };
                let w_out = if !last && i + fade >= len { (len - i) as f32 / fade as f32 } else { 1.0 };
                let w = w_in.min(w_out).max(1e-4);
                let o = s * HOP_OUT + i;
                if o < out.len() {
                    out[o] += y[i] * w;
                    wsum[o] += w;
                }
            }
            if last {
                break;
            }
            s += step;
        }
        let mut y: Vec<f32> = out.iter().zip(&wsum).map(|(v, w)| if *w > 0.0 { v / w } else { 0.0 }).collect();
        y.resize(x48.len(), 0.0);
        Ok(y)
    }
}

/// RVC's coarse pitch: mel-scale 50-1100 Hz mapped to 1..255 (1 = unvoiced).
pub fn coarse(f0: f32) -> i64 {
    if f0 <= 0.0 {
        return 1;
    }
    let mel = |f: f32| 1127.0 * (1.0 + f / 700.0).ln();
    let (lo, hi) = (mel(50.0), mel(1100.0));
    let v = (mel(f0) - lo) * 254.0 / (hi - lo) + 1.0;
    v.round().clamp(1.0, 255.0) as i64
}

/// The speaker's pitch at 100 frames a second (frame j centred on 48 kHz sample 480 j + 240),
/// 0 where unvoiced.
pub fn f0_frames(x48: &[f32], n: usize) -> Vec<f32> {
    let all = track_all(x48, SR_OUT);
    // (The tracker's very first frames can carry no usable time.)
    let frames: Vec<&crate::dsp::pitch::PitchFrame> = all.iter().filter(|f| f.time.is_finite()).collect();
    let mut out = vec![0.0f32; n];
    let mut k = 0usize;
    for (j, o) in out.iter_mut().enumerate() {
        let t = (j * HOP_OUT + HOP_OUT / 2) as f64;
        while k < frames.len() && frames[k].time < t {
            k += 1;
        }
        // The nearer of the frames just before and just after.
        let mut best: Option<&crate::dsp::pitch::PitchFrame> = None;
        for c in [k.wrapping_sub(1), k] {
            if let Some(f) = frames.get(c) {
                if best.is_none_or(|b| (f.time - t).abs() < (b.time - t).abs()) {
                    best = Some(f);
                }
            }
        }
        if let Some(f) = best {
            if f.voiced && (f.time - t).abs() < 480.0 {
                *o = f.f0;
            }
        }
    }
    out
}

/// The flow's noise for one frame (normal, x 0.66666), the same every time that frame is
/// computed, so overlapping windows agree where they overlap.
pub fn frame_noise(seed: u64, frame: i64, out: &mut [f32; NOISE_CH]) {
    let mut s = seed ^ (frame as u64).wrapping_mul(0x9E37_79B9_7F4A_7C15) ^ 0xD1B5_4A32_D192_ED03;
    let mut next = || {
        // SplitMix64.
        s = s.wrapping_add(0x9E37_79B9_7F4A_7C15);
        let mut z = s;
        z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
        z ^ (z >> 31)
    };
    let mut i = 0;
    while i < NOISE_CH {
        let u1 = ((next() >> 40) as f32 + 0.5) / (1u64 << 24) as f32;
        let u2 = ((next() >> 40) as f32 + 0.5) / (1u64 << 24) as f32;
        let r = (-2.0 * u1.ln()).sqrt() * 0.66666;
        let a = std::f32::consts::TAU * u2;
        out[i] = r * a.cos();
        if i + 1 < NOISE_CH {
            out[i + 1] = r * a.sin();
        }
        i += 2;
    }
}

// ---------------------------------------------------------------------------------------
// Live voice
// ---------------------------------------------------------------------------------------

/// Generator window of the live voice (frames of 10 ms) and the frames it decodes per call.
pub const LIVE_T: usize = 100;
pub const LIVE_R: usize = 24;
/// HuBERT input of the live voice: 1.2 s of 16 kHz sound (covers the window plus its future).
pub const LIVE_HUBERT_LEN: usize = 19_200;
const FRAME16: usize = 160;

/// How the live voice is cut, in frames of 10 ms.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct RvcShape {
    /// Frames converted per step.
    pub step: usize,
    /// Frames of future sound waited for before a frame is converted.
    pub look: usize,
    /// Frames crossfaded between consecutive steps.
    pub xfade: usize,
}

impl RvcShape {
    /// Longest wait from a sound entering to its converted version, in 16 kHz samples
    /// (without computing time): a step's oldest frame waited for the step, the look-ahead
    /// and the crossfade tail.
    pub fn delay_samples(&self) -> usize {
        (self.step + self.look + self.xfade) * FRAME16
    }
}

/// Steps for each "audio delay" choice of the settings.
pub fn shape_for(latency_choice: u8) -> RvcShape {
    match latency_choice {
        0 => RvcShape { step: 8, look: 3, xfade: 4 },
        2 => RvcShape { step: 16, look: 5, xfade: 5 },
        _ => RvcShape { step: 12, look: 4, xfade: 5 },
    }
}

/// Live conversion: 16 kHz input goes in as it arrives; 48 kHz output comes out in steps,
/// frame-aligned with the input (output frame j = input frame j, 10 ms each).
pub struct RvcStream {
    shape: RvcShape,
    pub sid: i64,
    /// Average pitch the voice aims for (Hz).
    pub target_hz: f32,
    /// The speaker's average pitch when calibrated; otherwise it is followed.
    pub fixed_center: Option<f32>,
    center_log2: f32,
    hist: Vec<f32>,
    n_in: i64,
    since_step: usize,
    tracker: crate::dsp::pitch::PitchTracker,
    /// Input pitch per frame (0 = unvoiced) from `f0_first`, and how far the tracker got.
    f0: std::collections::VecDeque<f32>,
    f0_first: i64,
    f0_known: i64,
    /// Sine phase at the start of each frame from `phase_first` (fixed once computed).
    phase: std::collections::VecDeque<f32>,
    phase_first: i64,
    /// The previous step's last decoded frames, faded into this step's first ones.
    tail: Vec<f32>,
    next_out: i64,
    seed: u64,
    /// The 16 kHz input samples at the same moments as the output of the last push.
    pub last_input: Vec<f32>,
    /// Computing time of the last step (ms).
    pub last_step_ms: f32,
}

impl RvcStream {
    pub fn new(shape: RvcShape, sid: i64, target_hz: f32, fixed_center: Option<f32>) -> RvcStream {
        RvcStream {
            shape,
            sid,
            target_hz,
            fixed_center,
            center_log2: fixed_center.unwrap_or(120.0).log2(),
            hist: vec![0.0; LIVE_HUBERT_LEN],
            n_in: 0,
            since_step: 0,
            tracker: crate::dsp::pitch::PitchTracker::new(SR_IN),
            f0: std::collections::VecDeque::new(),
            f0_first: 0,
            f0_known: 0,
            phase: std::collections::VecDeque::from(vec![0.0f32]),
            phase_first: 0,
            tail: Vec::new(),
            next_out: 0,
            seed: 7,
            last_input: Vec::new(),
            last_step_ms: 0.0,
        }
    }

    /// The pitch ratio applied now.
    pub fn ratio(&self) -> f32 {
        let c = self.fixed_center.map(|c| c.log2()).unwrap_or(self.center_log2);
        self.target_hz / 2f32.powf(c)
    }

    fn f0_in(&self, j: i64) -> f32 {
        if j < self.f0_first {
            return 0.0;
        }
        let k = (j - self.f0_first) as usize;
        if j < self.f0_known {
            return self.f0.get(k).copied().unwrap_or(0.0);
        }
        // Not measured yet (the newest frames): hold the last measured value.
        if self.f0_known > self.f0_first {
            let last = (self.f0_known - 1 - self.f0_first) as usize;
            return self.f0.get(last).copied().unwrap_or(0.0);
        }
        0.0
    }

    fn f0_out(&self, j: i64, ratio: f32) -> f32 {
        let f = self.f0_in(j);
        if f > 0.0 { (f * ratio).clamp(60.0, 1000.0) } else { 0.0 }
    }

    fn add_pitch(&mut self, fr: crate::dsp::pitch::PitchFrame) {
        if !fr.time.is_finite() {
            return;
        }
        let j = ((fr.time - 80.0) / FRAME16 as f64).round() as i64;
        if j < self.f0_first {
            return;
        }
        let k = (j - self.f0_first) as usize;
        while self.f0.len() <= k {
            self.f0.push_back(0.0);
        }
        self.f0[k] = if fr.voiced { fr.f0 } else { 0.0 };
        self.f0_known = self.f0_known.max(j + 1);
        if fr.voiced && self.fixed_center.is_none() {
            let c = fr.f0.clamp(60.0, 400.0).log2();
            self.center_log2 = (self.center_log2 + (c - self.center_log2) * 0.003).clamp(70f32.log2(), 300f32.log2());
        }
    }

    /// Feed 16 kHz input; converted 48 kHz sound is appended to `out`.
    pub fn push(&mut self, rvc: &mut Rvc, input: &[f32], out: &mut Vec<f32>) -> Result<(), String> {
        let step = self.shape.step * FRAME16;
        self.last_input.clear();
        let mut i = 0;
        while i < input.len() {
            let take = (step - self.since_step).min(input.len() - i);
            for &x in &input[i..i + take] {
                if let Some(fr) = self.tracker.push(x) {
                    self.add_pitch(fr);
                }
            }
            self.hist.drain(..take);
            self.hist.extend_from_slice(&input[i..i + take]);
            self.since_step += take;
            self.n_in += take as i64;
            i += take;
            if self.since_step == step {
                self.since_step = 0;
                self.step(rvc, out)?;
            }
        }
        Ok(())
    }

    fn step(&mut self, rvc: &mut Rvc, out: &mut Vec<f32>) -> Result<(), String> {
        let t0 = std::time::Instant::now();
        let (t, r) = (rvc.t, rvc.r);
        let sh = self.shape;
        let n = self.n_in;
        let f_last = n / FRAME16 as i64 - 1;
        let e = f_last - sh.look as i64;
        let out_end = e - sh.xfade as i64;
        let rs = e - r as i64 + 1;
        let ratio = self.ratio();
        // Fix the phase of every frame before the decoded region (their pitch is final).
        while self.phase_first + self.phase.len() as i64 - 1 < rs {
            let j = self.phase_first + self.phase.len() as i64 - 1;
            let p = *self.phase.back().unwrap_or(&0.0);
            self.phase.push_back((p + self.f0_out(j, ratio) / FPS).fract());
        }
        let phase_rs = if rs >= self.phase_first { self.phase[(rs - self.phase_first) as usize] } else { 0.0 };

        let feats = rvc.features(&self.hist)?;
        let nf = feats.len() / FEAT_DIM;
        if nf == 0 {
            return Err("HuBERT n'a rien rendu".into());
        }
        let base = n - self.hist.len() as i64;
        let mut phone = Vec::with_capacity(t * FEAT_DIM);
        let mut pitch = Vec::with_capacity(t);
        let mut rnd = vec![0.0f32; NOISE_CH * t];
        let mut nz = [0.0f32; NOISE_CH];
        for k in 0..t {
            let j = e - t as i64 + 1 + k as i64;
            if j < 0 {
                phone.extend(std::iter::repeat_n(0.0f32, FEAT_DIM));
            } else {
                // Feature i covers 16 kHz samples base + 320 i .. + 400 (centre + 200).
                let c = (j * FRAME16 as i64 + 80 - base - 200) as f64 / FEAT_HOP as f64;
                let i = (c.round().max(0.0) as usize).min(nf - 1);
                phone.extend_from_slice(&feats[i * FEAT_DIM..(i + 1) * FEAT_DIM]);
            }
            pitch.push(coarse(self.f0_out(j, ratio)));
            frame_noise(self.seed, j, &mut nz);
            for ch in 0..NOISE_CH {
                rnd[ch * t + k] = nz[ch];
            }
        }
        let pitchf: Vec<f32> = (rs..=e).map(|j| self.f0_out(j, ratio)).collect();
        let y = rvc.generate(&phone, &pitch, &pitchf, phase_rs, self.sid, &rnd)?;

        // Output frames [next_out, out_end]; the last `xfade` frames wait as the tail.
        if out_end >= self.next_out {
            let a = self.next_out;
            let mut seg: Vec<f32> = Vec::with_capacity(((out_end - a + 1) as usize) * HOP_OUT);
            for j in a..=out_end {
                let loc = j - rs;
                if loc >= 0 && (loc as usize) < r {
                    let s0 = loc as usize * HOP_OUT;
                    seg.extend_from_slice(&y[s0..(s0 + HOP_OUT).min(y.len())]);
                } else {
                    seg.extend(std::iter::repeat_n(0.0f32, HOP_OUT));
                }
            }
            if !self.tail.is_empty() {
                let m = self.tail.len().min(seg.len());
                for (i, v) in seg.iter_mut().enumerate().take(m) {
                    let w = 0.5 - 0.5 * (std::f32::consts::PI * (i as f32 + 0.5) / m as f32).cos();
                    *v = self.tail[i] * (1.0 - w) + *v * w;
                }
            }
            let tl = ((out_end + 1 - rs).max(0) as usize * HOP_OUT).min(y.len());
            self.tail = y[tl..].to_vec();
            out.extend_from_slice(&seg);
            for s in a * FRAME16 as i64..(out_end + 1) * FRAME16 as i64 {
                let idx = s - base;
                self.last_input.push(if idx >= 0 && (idx as usize) < self.hist.len() { self.hist[idx as usize] } else { 0.0 });
            }
            self.next_out = out_end + 1;
        }
        // Forget what no future window will need.
        let keep_from = e - t as i64 - 8;
        while self.f0_first < keep_from && !self.f0.is_empty() {
            self.f0.pop_front();
            self.f0_first += 1;
        }
        while self.phase_first < keep_from && self.phase.len() > 1 {
            self.phase.pop_front();
            self.phase_first += 1;
        }
        self.last_step_ms = t0.elapsed().as_secs_f32() * 1000.0;
        Ok(())
    }
}

/// A voice of the RVC model: a VCTK speaker, by number.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct RvcVoice {
    pub sid: i64,
    pub name: &'static str,
    pub description: &'static str,
}

/// The voices offered, picked by measurement among the model's 109 speakers (round 18,
/// shots/r18/rvc_screen.txt, rvc_noisy.txt, rvc_echo.txt): on five real recorded men, each
/// one's sound quality, voice identity on the men -> women axis (classic voice 0.59, real
/// women 0.96-1.04), resonances and first-harmonic dominance against two real women, clean,
/// with room noise and with a room's echo.
pub const VOICES: [RvcVoice; 4] = [
    RvcVoice { sid: 73, name: "Naturelle", description: "La plus réaliste" },
    RvcVoice { sid: 77, name: "Claire", description: "Nette, résiste le mieux à l'écho" },
    RvcVoice { sid: 5, name: "Équilibrée", description: "Timbre plein, posé" },
    RvcVoice { sid: 13, name: "Douce", description: "Un peu soufflée, plus douce" },
];

/// Average pitch of the neural voice by default (Hz): an adult woman's speaking pitch.
pub const DEFAULT_PITCH_HZ: f32 = 200.0;

pub fn voice(sid: i64) -> RvcVoice {
    VOICES.iter().copied().find(|v| v.sid == sid).unwrap_or(VOICES[0])
}

/// What the live RVC voice runs on.
pub struct RvcRuntime {
    pub rvc: Rvc,
}

impl std::fmt::Debug for RvcRuntime {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "RvcRuntime(t {}, r {})", self.rvc.t, self.rvc.r)
    }
}

/// Shared between the window (which loads it) and the audio worker (which uses it).
pub type RvcSlot = std::sync::Arc<std::sync::Mutex<Option<RvcRuntime>>>;

/// The networks for the live voice, on the graphics card only (the processor is far too slow).
pub fn load_live(dir: &Path) -> Result<Rvc, String> {
    Rvc::load_on(dir, LIVE_T, LIVE_R, Device::Gpu, Some(LIVE_HUBERT_LEN))
}
