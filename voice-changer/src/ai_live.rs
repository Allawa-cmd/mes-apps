//! The AI voice in real time: the microphone's sound is converted in short steps (a few
//! tens of milliseconds each), with about two and a half seconds of past sound as context
//! for WavLM and a short wait for the future sound, then joined seamlessly.

use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::Instant;

use crate::ai::{MatchingSet, Models, DIM, HOP};

/// Default WavLM window of the live voice: 128 frames of 20 ms (2.56 s), mostly past context.
pub const LIVE_WIN_FRAMES: usize = 128;

/// Vocoder window of the live voice: 16 frames of context before the new sound.
pub const LIVE_VOC_LEFT: usize = 16;
pub const LIVE_VOC_FRAMES: usize = 28;
/// Converted frames kept for the vocoder's left context.
const KEEP_FINALS: usize = 40;
/// Crossfade between consecutive pieces of sound (16 kHz samples).
const XFADE: usize = 128;

/// How the live voice is cut: the size of each step, how much future it waits for, and how
/// much sound WavLM hears at once.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct LiveShape {
    /// WavLM frames (20 ms each) converted per step.
    pub chunk: usize,
    /// WavLM frames of future sound a frame waits for before it is converted.
    pub lookahead: usize,
    /// WavLM window, in frames of 20 ms.
    pub win_frames: usize,
}

impl LiveShape {
    /// WavLM window in 16 kHz samples.
    pub fn win(&self) -> usize {
        self.win_frames * HOP
    }

    /// Longest wait between a sound entering and its converted version being ready, in
    /// 16 kHz samples (without the computing time).
    pub fn delay_samples(&self, voc_hop: usize) -> usize {
        let step = (self.chunk * HOP) as i64;
        let ratio = HOP as f64 / voc_hop as f64;
        let max_new = (LIVE_VOC_FRAMES - LIVE_VOC_LEFT - 1) as i64;
        let mut worst = 0i64;
        let mut next_j = 0i64;
        for m in 1..200i64 {
            let n = m * step;
            let last_final = n / HOP as i64 - 2 - self.lookahead as i64;
            let j_max = (last_final as f64 * ratio).floor() as i64;
            if j_max >= next_j {
                let count = (j_max - next_j + 1).min(max_new);
                // The oldest sample of this piece waited from its arrival until now.
                worst = worst.max(n - next_j * voc_hop as i64);
                next_j += count;
            }
        }
        worst.max(0) as usize
    }
}

/// Live conversion at 16 kHz: input goes in as it arrives; converted sound comes out in
/// steps, sample for sample aligned with the input (output sample s is input sample s).
pub struct AiStream {
    shape: LiveShape,
    voc_hop: usize,
    hist: Vec<f32>,
    n_in: i64,
    since_step: usize,
    finals: Vec<f32>,
    finals_first: i64,
    prov: Vec<f32>,
    next_j: i64,
    tail: Vec<f32>,
    /// The input samples at the same moments as the output of the last step.
    pub last_input: Vec<f32>,
    /// Computing time of the last step, in ms.
    pub last_step_ms: f32,
    /// Unconverted features of the frames made final (for the quality test).
    pub keep_raw: Option<Vec<(i64, Vec<f32>)>>,
}

impl AiStream {
    pub fn new(shape: LiveShape, voc_hop: usize) -> AiStream {
        AiStream {
            shape,
            voc_hop,
            hist: vec![0.0; shape.win()],
            n_in: 0,
            since_step: 0,
            finals: Vec::new(),
            finals_first: 0,
            prov: Vec::new(),
            next_j: 0,
            tail: Vec::new(),
            last_input: Vec::new(),
            last_step_ms: 0.0,
            keep_raw: None,
        }
    }

    /// Feed 16 kHz input; converted 16 kHz sound is appended to `out`.
    pub fn push(&mut self, models: &mut Models, set: &MatchingSet, input: &[f32], out: &mut Vec<f32>) -> Result<(), String> {
        let step = self.shape.chunk * HOP;
        self.last_input.clear();
        let mut i = 0;
        while i < input.len() {
            let take = (step - self.since_step).min(input.len() - i);
            self.hist.drain(..take);
            self.hist.extend_from_slice(&input[i..i + take]);
            self.since_step += take;
            self.n_in += take as i64;
            i += take;
            if self.since_step == step {
                self.since_step = 0;
                self.step(models, set, out)?;
            }
        }
        Ok(())
    }

    /// Converted frame k (final, else provisional, clamped at both ends).
    fn frame(&self, k: i64) -> &[f32] {
        let nfin = self.finals.len() / DIM;
        let np = self.prov.len() / DIM;
        if nfin == 0 {
            return &self.prov[..DIM.min(self.prov.len())];
        }
        let rel = k - self.finals_first;
        if rel < 0 {
            return &self.finals[..DIM];
        }
        let rel = rel as usize;
        if rel < nfin {
            return &self.finals[rel * DIM..(rel + 1) * DIM];
        }
        let p = rel - nfin;
        if p < np {
            &self.prov[p * DIM..(p + 1) * DIM]
        } else if np > 0 {
            &self.prov[(np - 1) * DIM..np * DIM]
        } else {
            &self.finals[(nfin - 1) * DIM..nfin * DIM]
        }
    }

    fn step(&mut self, models: &mut Models, set: &MatchingSet, out: &mut Vec<f32>) -> Result<(), String> {
        let t0 = Instant::now();
        let n = self.n_in;
        let feats = models.features(&self.hist)?;
        let nf = feats.len() / DIM;
        let c = self.shape.chunk as i64;
        let r = self.shape.lookahead as i64;
        if nf < (c + r) as usize + 1 {
            return Err(format!("WavLM a rendu {nf} trames"));
        }
        // Global index of the window's frames: the last one is n/HOP - 2.
        let k_new = n / HOP as i64 - 2;
        let k_first = k_new - nf as i64 + 1;
        let last_final = k_new - r;
        let first_final = last_final - c + 1;
        let q0 = (first_final - k_first) as usize;
        let query = &feats[q0 * DIM..nf * DIM];
        if let Some(raw) = &mut self.keep_raw {
            for f in 0..c as usize {
                raw.push((first_final + f as i64, query[f * DIM..(f + 1) * DIM].to_vec()));
            }
        }
        let conv = set.convert(query);
        let cf = c as usize;
        if self.finals.is_empty() {
            self.finals_first = first_final;
        }
        self.finals.extend_from_slice(&conv[..cf * DIM]);
        self.prov = conv[cf * DIM..].to_vec();
        let have = self.finals.len() / DIM;
        if have > KEEP_FINALS {
            let drop = have - KEEP_FINALS;
            self.finals.drain(..drop * DIM);
            self.finals_first += drop as i64;
        }

        // Vocoder frames whose features are now final.
        let ratio = HOP as f64 / self.voc_hop as f64;
        let j_max = (last_final as f64 * ratio).floor() as i64;
        if j_max < self.next_j {
            self.last_step_ms = t0.elapsed().as_secs_f32() * 1000.0;
            return Ok(());
        }
        let j0 = self.next_j;
        let count = ((j_max - j0 + 1) as usize).min(LIVE_VOC_FRAMES - LIVE_VOC_LEFT - 1);
        let jw = j0 - LIVE_VOC_LEFT as i64;
        let mut vf = vec![0.0f32; LIVE_VOC_FRAMES * DIM];
        for (idx, row) in vf.chunks_mut(DIM).enumerate() {
            let t = (jw + idx as i64) as f64 / ratio;
            let i0 = t.floor() as i64;
            let w = (t - i0 as f64) as f32;
            let a = self.frame(i0);
            let b = self.frame(i0 + 1);
            for ch in 0..DIM.min(a.len()).min(b.len()) {
                row[ch] = a[ch] * (1.0 - w) + b[ch] * w;
            }
        }
        let y = models.vocode(&vf)?;
        let h = self.voc_hop;
        let s0 = LIVE_VOC_LEFT * h;
        let s1 = (s0 + count * h).min(y.len());
        let mut region = y[s0.min(s1)..s1].to_vec();
        if !self.tail.is_empty() {
            let m = self.tail.len().min(region.len());
            for (i, v) in region.iter_mut().enumerate().take(m) {
                let w = 0.5 - 0.5 * (std::f32::consts::PI * (i as f32 + 0.5) / m as f32).cos();
                *v = self.tail[i] * (1.0 - w) + *v * w;
            }
        }
        self.tail = y[s1..(s1 + XFADE).min(y.len())].to_vec();
        // The input samples at the same moments (still inside the window).
        let start = j0 * h as i64;
        let hist_first = n - self.hist.len() as i64;
        for s in start..start + region.len() as i64 {
            let idx = s - hist_first;
            self.last_input.push(if idx >= 0 && (idx as usize) < self.hist.len() { self.hist[idx as usize] } else { 0.0 });
        }
        out.extend_from_slice(&region);
        self.next_j = j0 + count as i64;
        self.last_step_ms = t0.elapsed().as_secs_f32() * 1000.0;
        Ok(())
    }
}

/// Streaming band-limited resampler (windowed sinc, table-driven) between any two rates.
pub struct StreamResampler {
    step: f64,
    pos: f64,
    buf: Vec<f32>,
    half: usize,
    table: Vec<f32>,
    res: usize,
}

impl StreamResampler {
    pub fn new(from: f32, to: f32) -> StreamResampler {
        let ratio = to as f64 / from as f64;
        let cutoff = ratio.min(1.0) * 0.92;
        let half = (12.0 / cutoff).ceil() as usize;
        let res = 64usize;
        // Kernel sampled every 1/res input sample over [-(half+1), half+1].
        let span = (half + 1) * res;
        let mut table = vec![0.0f32; 2 * span + 2];
        for (i, v) in table.iter_mut().enumerate() {
            let x = (i as f64 - span as f64) / res as f64;
            let w_pos = x / (half as f64 + 1.0);
            if w_pos.abs() >= 1.0 {
                continue;
            }
            let sx = x * cutoff;
            let sinc = if sx.abs() < 1e-9 { 1.0 } else { (std::f64::consts::PI * sx).sin() / (std::f64::consts::PI * sx) };
            let w = 0.42 + 0.5 * (std::f64::consts::PI * w_pos).cos() + 0.08 * (2.0 * std::f64::consts::PI * w_pos).cos();
            *v = (sinc * w * cutoff) as f32;
        }
        StreamResampler { step: 1.0 / ratio, pos: half as f64, buf: vec![0.0; half], half, table, res }
    }

    #[inline]
    fn kernel(&self, x: f64) -> f32 {
        let span = ((self.half + 1) * self.res) as f64;
        let p = x * self.res as f64 + span;
        if p < 0.0 || p >= (self.table.len() - 1) as f64 {
            return 0.0;
        }
        let i = p as usize;
        let f = (p - i as f64) as f32;
        self.table[i] * (1.0 - f) + self.table[i + 1] * f
    }

    /// Resample `input` and append the result to `out` (the two timelines stay aligned:
    /// output sample m is input time m * from / to).
    pub fn process(&mut self, input: &[f32], out: &mut Vec<f32>) {
        self.buf.extend_from_slice(input);
        let half = self.half as isize;
        while self.pos + self.half as f64 + 1.0 < self.buf.len() as f64 {
            let c = self.pos.floor() as isize;
            let mut acc = 0.0f32;
            for i in (c - half + 1)..=(c + half) {
                if i >= 0 {
                    acc += self.buf[i as usize] * self.kernel(self.pos - i as f64);
                }
            }
            out.push(acc);
            self.pos += self.step;
        }
        let drop = (self.pos.floor() as usize).saturating_sub(self.half + 1);
        if drop > 0 {
            self.buf.drain(..drop);
            self.pos -= drop as f64;
        }
    }

    /// Input samples to feed (zeros) at the end of a recording to get all of its output.
    pub fn flush_len(&self) -> usize {
        self.half + 2
    }

    /// How long the filter holds sound back, in output samples.
    pub fn delay(&self) -> f64 {
        (self.half as f64 + 1.0) / self.step
    }
}

/// Convert a recording the way the live voice would (in steps), for testing: returns the
/// output aligned with the input, the unconverted final features (global frame, values)
/// and the slowest step in ms.
pub fn convert_streaming(
    models: &mut Models,
    set: &MatchingSet,
    audio16: &[f32],
    shape: LiveShape,
) -> Result<(Vec<f32>, Vec<(i64, Vec<f32>)>, f32), String> {
    let mut st = AiStream::new(shape, models.voc_hop);
    st.keep_raw = Some(Vec::new());
    let mut out = Vec::with_capacity(audio16.len() + 4096);
    let mut worst = 0.0f32;
    let block = 320usize;
    let total = audio16.len() + shape.delay_samples(models.voc_hop) + shape.win();
    let mut fed = 0usize;
    let mut steps = 0usize;
    while fed < total && out.len() < audio16.len() {
        let end = (fed + block).min(total);
        let piece: Vec<f32> = (fed..end).map(|i| if i < audio16.len() { audio16[i] } else { 0.0 }).collect();
        st.push(models, set, &piece, &mut out)?;
        if steps > 20 {
            worst = worst.max(st.last_step_ms);
        }
        steps += 1;
        fed = end;
    }
    out.truncate(audio16.len());
    let raw = st.keep_raw.take().unwrap_or_default();
    Ok((out, raw, worst))
}

/// Average difference between the spectra of two signals (dB), over the frames where at
/// least one of them is not silent: 0 means identical sound.
pub fn log_spectral_distance(a: &[f32], b: &[f32]) -> f32 {
    use rustfft::{num_complex::Complex32, FftPlanner};
    let n = 512usize;
    let hop = 160usize;
    let len = a.len().min(b.len());
    let fft = FftPlanner::<f32>::new().plan_fft_forward(n);
    let win: Vec<f32> = (0..n).map(|i| 0.5 - 0.5 * (std::f32::consts::TAU * i as f32 / n as f32).cos()).collect();
    let spec = |x: &[f32], start: usize| -> Vec<f32> {
        let mut buf: Vec<Complex32> = (0..n).map(|i| Complex32::new(x[start + i] * win[i], 0.0)).collect();
        fft.process(&mut buf);
        buf[2..256].iter().map(|c| 10.0 * (c.norm_sqr() + 1e-9).log10()).collect()
    };
    let mut total = 0.0f64;
    let mut frames = 0usize;
    let mut start = 0usize;
    while start + n <= len {
        let ea: f32 = a[start..start + n].iter().map(|v| v * v).sum::<f32>() / n as f32;
        let eb: f32 = b[start..start + n].iter().map(|v| v * v).sum::<f32>() / n as f32;
        if ea.max(eb) > 1e-5 {
            let sa = spec(a, start);
            let sb = spec(b, start);
            let d: f32 = sa.iter().zip(&sb).map(|(x, y)| (x - y) * (x - y)).sum::<f32>() / sa.len() as f32;
            total += d.sqrt() as f64;
            frames += 1;
        }
        start += hop;
    }
    if frames == 0 { 0.0 } else { (total / frames as f64) as f32 }
}

// ---------------------------------------------------------------------------------------
// What the app keeps loaded, and the voices it offers
// ---------------------------------------------------------------------------------------

/// What the live AI voice runs on: the networks (sized for the live steps) and the voice.
pub struct AiRuntime {
    pub models: Models,
    pub set: Arc<MatchingSet>,
    pub voice_id: String,
}

impl std::fmt::Debug for AiRuntime {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "AiRuntime({}, {} frames)", self.voice_id, self.set.frames)
    }
}

/// Shared between the window (which loads it) and the audio worker (which uses it).
pub type AiSlot = Arc<Mutex<Option<AiRuntime>>>;

/// The networks for the live voice, on the graphics card only (the processor is far too
/// slow for real time).
pub fn load_live_models(dir: &Path) -> Result<Models, String> {
    Models::load_fixed_gpu(dir, LIVE_WIN_FRAMES * HOP, LIVE_VOC_FRAMES)
}

/// Steps and waiting time for each "audio delay" choice of the settings.
pub fn shape_for(latency_choice: u8) -> LiveShape {
    match latency_choice {
        0 => LiveShape { chunk: 3, lookahead: 2, win_frames: LIVE_WIN_FRAMES },
        2 => LiveShape { chunk: 6, lookahead: 3, win_frames: LIVE_WIN_FRAMES },
        _ => LiveShape { chunk: 4, lookahead: 3, win_frames: LIVE_WIN_FRAMES },
    }
}

/// A voice the AI can speak with.
#[derive(Clone, Debug, PartialEq)]
pub struct VoiceEntry {
    pub id: String,
    pub name: String,
    pub description: String,
    /// Who recorded it and under which licence (built-in voices).
    pub credit: Option<String>,
    pub path: PathBuf,
    pub builtin: bool,
    pub minutes: f32,
}

#[derive(serde::Serialize, serde::Deserialize, Default)]
struct VoiceInfo {
    #[serde(default)]
    name: String,
    #[serde(default)]
    description: String,
    #[serde(default)]
    credit: Option<String>,
}

/// Where the voices the person adds are kept.
pub fn custom_voices_dir() -> Option<PathBuf> {
    dirs::config_dir().map(|d| d.join("VoixElle").join("voices"))
}

fn minutes_of(path: &Path) -> f32 {
    let bytes = std::fs::metadata(path).map(|m| m.len()).unwrap_or(0);
    (bytes.saturating_sub(8) / (DIM as u64 * 4)) as f32 * HOP as f32 / 16_000.0 / 60.0
}

/// Built-in voices (`models/voices/<id>/voice.bin` + `voice.json`), then the person's own.
pub fn list_voices(models_dir: Option<&Path>) -> Vec<VoiceEntry> {
    let mut out = Vec::new();
    if let Some(m) = models_dir {
        if let Ok(rd) = std::fs::read_dir(m.join("voices")) {
            let mut dirs: Vec<PathBuf> = rd.flatten().map(|e| e.path()).filter(|p| p.join("voice.bin").exists()).collect();
            dirs.sort();
            for d in dirs {
                let id = d.file_name().map(|n| n.to_string_lossy().to_string()).unwrap_or_default();
                let info: VoiceInfo = std::fs::read_to_string(d.join("voice.json")).ok().and_then(|s| serde_json::from_str(&s).ok()).unwrap_or_default();
                let path = d.join("voice.bin");
                out.push(VoiceEntry {
                    name: if info.name.is_empty() { id.clone() } else { info.name },
                    description: info.description,
                    credit: info.credit,
                    minutes: minutes_of(&path),
                    path,
                    builtin: true,
                    id,
                });
            }
        }
    }
    if let Some(d) = custom_voices_dir() {
        if let Ok(rd) = std::fs::read_dir(&d) {
            let mut files: Vec<PathBuf> = rd.flatten().map(|e| e.path()).filter(|p| p.extension().map(|x| x == "bin").unwrap_or(false)).collect();
            files.sort();
            for path in files {
                let stem = path.file_stem().map(|n| n.to_string_lossy().to_string()).unwrap_or_default();
                let info: VoiceInfo =
                    std::fs::read_to_string(path.with_extension("json")).ok().and_then(|s| serde_json::from_str(&s).ok()).unwrap_or_default();
                out.push(VoiceEntry {
                    id: format!("perso:{stem}"),
                    name: if info.name.is_empty() { stem.clone() } else { info.name },
                    description: info.description,
                    credit: None,
                    minutes: minutes_of(&path),
                    path,
                    builtin: false,
                });
            }
        }
    }
    out
}

/// Turn a recording of a (consenting) woman into a voice for the AI, saved with the
/// person's voices (`dest_dir`). `progress` gets values 0..1. Returns the new voice.
pub fn create_voice(
    models_dir: &Path,
    source: &Path,
    name: &str,
    dest_dir: &Path,
    mut progress: impl FnMut(f32),
) -> Result<VoiceEntry, String> {
    let (x, fs) = crate::audio_file::load_audio(source)?;
    let secs = x.len() as f32 / fs;
    if secs < 30.0 {
        return Err(format!(
            "L'enregistrement ne dure que {:.0} secondes : il en faut au moins 30 (idéalement 5 minutes ou plus de parole).",
            secs
        ));
    }
    progress(0.05);
    let x16 = crate::ai::resample(&x[..x.len().min((20.0 * 60.0 * fs) as usize)], fs, crate::ai::SR);
    progress(0.15);
    let mut models = Models::load(models_dir, true)?;
    progress(0.3);
    // Features in 10 s pieces, reporting progress as they come.
    let win = (10.0 * crate::ai::SR) as usize;
    let mut feats = Vec::new();
    let mut start = 0usize;
    while start < x16.len() {
        let end = (start + win).min(x16.len());
        let piece = crate::ai::long_features(&mut models, &x16[start..end])?;
        feats.extend_from_slice(&piece);
        start = end;
        progress(0.3 + 0.65 * start as f32 / x16.len() as f32);
    }
    let set = MatchingSet::new(feats);
    let dir = dest_dir.to_path_buf();
    std::fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
    let mut stem: String = name
        .chars()
        .map(|c| if c.is_alphanumeric() { c.to_ascii_lowercase() } else { '-' })
        .collect::<String>()
        .trim_matches('-')
        .to_string();
    if stem.is_empty() {
        stem = "voix".into();
    }
    let mut path = dir.join(format!("{stem}.bin"));
    let mut n = 2;
    while path.exists() {
        path = dir.join(format!("{stem}-{n}.bin"));
        n += 1;
    }
    set.save(&path)?;
    let info = VoiceInfo {
        name: name.to_string(),
        description: format!("Créée à partir de « {} » ({:.0} min).", source.file_name().map(|n| n.to_string_lossy().to_string()).unwrap_or_default(), secs / 60.0),
        credit: None,
    };
    let _ = std::fs::write(path.with_extension("json"), serde_json::to_string_pretty(&info).unwrap_or_default());
    progress(1.0);
    let stem = path.file_stem().map(|n| n.to_string_lossy().to_string()).unwrap_or_default();
    Ok(VoiceEntry {
        id: format!("perso:{stem}"),
        name: name.to_string(),
        description: info.description,
        credit: None,
        minutes: minutes_of(&path),
        path,
        builtin: false,
    })
}

/// Remove one of the person's own voices.
pub fn delete_voice(v: &VoiceEntry) -> Result<(), String> {
    if v.builtin {
        return Err("Les voix fournies ne peuvent pas être supprimées.".into());
    }
    std::fs::remove_file(&v.path).map_err(|e| e.to_string())?;
    let _ = std::fs::remove_file(v.path.with_extension("json"));
    Ok(())
}
