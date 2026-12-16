//! Real-time pitch and formant shifter.
//!
//! Method: TD-PSOLA (pitch-synchronous overlap-add).
//! * the input pitch is tracked with YIN ([`PitchTracker`]);
//! * analysis marks are placed once per glottal period, on the energy peak at the
//!   start of each voiced stretch, then period by period with a cross-correlation
//!   refinement so that every grain is cut at the same point of the cycle;
//! * synthesis marks are spaced by the *new* period, each one copies the nearest
//!   analysis grain (Hann-windowed, about one period each side);
//! * the formants are moved independently of the pitch by resampling each grain
//!   (reading it `beta` times faster raises every resonance by `beta`), which is what
//!   turns a "man speaking high" into a shorter, female vocal tract;
//! * unvoiced sounds (s, f, ch, breath) keep their timing and only get the formant
//!   resampling, with constant-overlap grains so no buzz is added.
//!
//! The output is delayed by a fixed latency so the analysis can look ahead.

use std::collections::VecDeque;
use std::f64::consts::PI;

use super::biquad::Biquad;
use super::pitch::{PitchFrame, PitchTracker};

const IN_CAP: usize = 1 << 16;
const IN_MASK: usize = IN_CAP - 1;
const ACC_CAP: usize = 1 << 15;
const ACC_MASK: usize = ACC_CAP - 1;

/// Delay between the voice going in and coming out (look-ahead for the analysis).
pub const DEFAULT_LATENCY_S: f64 = 0.042;

/// Split between the "low" band (first resonance, back-vowel second resonance) and the
/// "high" band (front-vowel second resonance, third resonance), in Hz.
const BAND_SPLIT_HZ: f32 = 1300.0;
/// Above this, a new cycle takes its breath and turbulence from a fresh analysis cycle
/// (measured on five real men: 700 Hz brings the cycle-to-cycle likeness of the 1-6 kHz
/// bands to a real woman's at no cost in sound quality; lower makes the voice rough).
const FRESH_SPLIT_HZ: f32 = 700.0;

fn fresh_split_hz(fs: f32) -> f32 {
    let hz = std::env::var("PS_FX").ok().and_then(|v| v.parse::<f32>().ok()).unwrap_or(FRESH_SPLIT_HZ);
    hz.clamp(100.0, 0.4 * fs)
}

/// How much of the "Timbre" scaling each band gets. Women vs men (Peterson & Barney
/// averages): about x1.11 below 1.3 kHz, about x1.20 to 1.25 above, x1.17 overall.
pub const BAND_LO_FACTOR: f64 = 0.8;
pub const BAND_HI_FACTOR: f64 = 1.45;

/// Settings read once per processed block.
#[derive(Clone, Copy, Debug)]
pub struct ShiftSettings {
    /// Base pitch ratio (2^(semitones/12)).
    pub pitch_ratio: f32,
    /// Formant (vocal tract) ratio; > 1 = shorter tract = more feminine.
    pub formant_ratio: f32,
    /// 1 = keep the speaker's intonation as is, > 1 = livelier melody.
    pub expressiveness: f32,
    /// Speaker's average pitch in Hz for the expressiveness centre; 0 = follow automatically.
    pub center_hz: f32,
    /// Share of the "Timbre" scaling given to the low band (below the split) and the high band.
    pub band_lo: f32,
    pub band_hi: f32,
    /// Standard engine only: how much the shifter itself moves the first resonance (the
    /// band under the split), the rest being moved by the resonance filter afterwards.
    pub low_formant: f32,
}

impl Default for ShiftSettings {
    fn default() -> Self {
        Self { pitch_ratio: 1.0, formant_ratio: 1.0, expressiveness: 1.0, center_hz: 0.0, band_lo: BAND_LO_FACTOR as f32, band_hi: BAND_HI_FACTOR as f32, low_formant: 1.0 }
    }
}

/// How much natural irregularity the shifter keeps and adds (`PS_*` environment variables
/// override the defaults for measurements).
#[derive(Clone, Copy, Debug)]
struct Natural {
    /// Follow the real length of each glottal cycle (from the analysis marks).
    use_marks: bool,
    /// Extra random cycle-to-cycle pitch variation (share of the period; off: on real men
    /// it lowered the sound-quality score and the real cycle lengths already vary).
    jitter: f64,
    /// Blend the two analysis cycles around each new cycle (off: measured on real men it
    /// makes the voice more regular, not less, and it needs more look-ahead than the delay).
    interp: bool,
    /// Extra random cycle-to-cycle loudness variation (off, for the same reason).
    shimmer: f64,
    /// When the pitch goes up, take each new cycle's upper band (breath, turbulence) from a
    /// different analysis cycle than the previous one, so it never repeats identically.
    fresh_hi: bool,
    /// Blend the upper band too (only without `fresh_hi`).
    interp_hi: bool,
    /// How far (in periods) the fresh cycle may be from the new cycle's instant.
    reach: f64,
    /// Look-ahead (in periods) of known analysis marks the synthesis waits for (1.2 still
    /// fits the fixed delay for a 70 Hz voice; 1.4 makes grains late).
    need: f64,
    /// The whole new cycle (not only its upper band) from the fresh analysis cycle.
    fresh_all: bool,
}

impl Natural {
    fn from_env() -> Natural {
        let get = |k: &str, d: f64| std::env::var(k).ok().and_then(|v| v.parse().ok()).unwrap_or(d);
        Natural {
            use_marks: get("PS_MARKS", 1.0) > 0.5,
            interp: get("PS_INTERP", 0.0) > 0.5,
            jitter: get("PS_JIT", 0.0),
            shimmer: get("PS_SHIM", 0.0),
            fresh_hi: get("PS_FRESH", 1.0) > 0.5,
            interp_hi: get("PS_INTERP_HI", 1.0) > 0.5,
            reach: get("PS_REACH", 1.1),
            need: get("PS_NEED", 1.0),
            fresh_all: get("PS_FRESH_ALL", 0.0) > 0.5,
        }
    }
}

pub struct Shifter {
    fs: f64,
    tracker: PitchTracker,
    inp: Vec<f32>,
    /// Low band of the input (the high band is `inp - inp_lo`).
    /// The standard engine's split for the fresh upper band (steep Linkwitz-Riley bands).
    inp_flo: Vec<f32>,
    inp_fhi: Vec<f32>,
    fx_lp: [Biquad; 2],
    fx_hp: [Biquad; 2],
    /// Grains read the steep bands (standard engine) instead of the old split.
    fx_mode: bool,
    inp_lo: Vec<f32>,
    xover: Biquad,
    n_in: u64,
    frames: VecDeque<PitchFrame>,
    marks: VecDeque<i64>,
    last_mark: Option<i64>,
    last_mark_period: f64,
    mark_frontier: f64,
    syn_t: f64,
    acc: Vec<f32>,
    phase: Vec<f32>,
    n_out: i64,
    latency: usize,
    center_log2: f32,
    scratch: Vec<f32>,
    /// Pitch frames produced since the caller last drained them.
    pub new_frames: Vec<PitchFrame>,
    pub cur_f0_in: f32,
    pub cur_f0_out: f32,
    pub cur_voiced: bool,
    /// Samples of grains that arrived too late to be played (should stay 0).
    pub late_samples: u64,
    /// Debug: record every analysis mark (position, 0 = continued, 1 = new run).
    pub log_marks: bool,
    pub mark_log: Vec<(i64, u8)>,
    natural: Natural,
    rng: u64,
    spare: Option<f64>,
    /// The analysis cycle the previous grain's upper band came from.
    last_hi_mark: Option<i64>,
}

impl Shifter {
    pub fn with_latency(fs: f32, latency_s: f64) -> Self {
        let fs64 = fs as f64;
        Self {
            fs: fs64,
            tracker: PitchTracker::new(fs),
            inp: vec![0.0; IN_CAP],
            inp_lo: vec![0.0; IN_CAP],
            inp_flo: vec![0.0; IN_CAP],
            inp_fhi: vec![0.0; IN_CAP],
            fx_lp: [Biquad::lowpass(fs, fresh_split_hz(fs), 0.7071), Biquad::lowpass(fs, fresh_split_hz(fs), 0.7071)],
            fx_hp: [Biquad::highpass(fs, fresh_split_hz(fs), 0.7071), Biquad::highpass(fs, fresh_split_hz(fs), 0.7071)],
            fx_mode: false,
            xover: Biquad::lowpass(fs, BAND_SPLIT_HZ, 0.707),
            n_in: 0,
            frames: VecDeque::with_capacity(512),
            marks: VecDeque::with_capacity(512),
            last_mark: None,
            last_mark_period: fs64 / 120.0,
            mark_frontier: 0.0,
            syn_t: 0.0,
            acc: vec![0.0; ACC_CAP],
            phase: vec![-1.0; ACC_CAP],
            n_out: 0,
            latency: (latency_s * fs64).round() as usize,
            center_log2: 120f32.log2(),
            scratch: vec![0.0; 2048],
            new_frames: Vec::with_capacity(256),
            cur_f0_in: 0.0,
            cur_f0_out: 0.0,
            cur_voiced: false,
            late_samples: 0,
            log_marks: false,
            mark_log: Vec::new(),
            natural: Natural::from_env(),
            rng: std::env::var("PS_SEED").ok().and_then(|v| v.parse::<u64>().ok()).filter(|&s| s != 0).unwrap_or(0x2545_F491_4F6C_DD1D),
            spare: None,
            last_hi_mark: None,
        }
    }

    /// Fixed delay between input and output, in samples.
    pub fn latency(&self) -> usize {
        self.latency
    }

    /// The speaker's tracked average pitch (Hz).
    pub fn center_hz(&self) -> f32 {
        2f32.powf(self.center_log2)
    }

    /// Process one block. `out[i]` is the shifted signal at input time `i - latency`.
    /// `out_phase[i]` is the position in the new glottal cycle (0..1) or -1 when unvoiced.
    pub fn process(&mut self, input: &[f32], out: &mut [f32], out_phase: &mut [f32], s: &ShiftSettings) {
        debug_assert_eq!(input.len(), out.len());
        for &x in input {
            let idx = (self.n_in as usize) & IN_MASK;
            self.inp[idx] = x;
            self.inp_lo[idx] = self.xover.process(x);
            let l = self.fx_lp[0].process(x);
            self.inp_flo[idx] = self.fx_lp[1].process(l);
            let h = self.fx_hp[0].process(x);
            self.inp_fhi[idx] = self.fx_hp[1].process(h);
            self.n_in += 1;
            if let Some(f) = self.tracker.push(x) {
                self.on_frame(f, s);
            }
        }
        self.guard_progress();
        self.update_marks();
        self.synthesize(s);

        let len = input.len() as i64;
        let end = self.n_in as i64 - self.latency as i64;
        for i in 0..input.len() {
            let m = end - len + i as i64;
            if m < 0 {
                out[i] = 0.0;
                out_phase[i] = -1.0;
                continue;
            }
            let idx = (m as usize) & ACC_MASK;
            out[i] = self.acc[idx];
            out_phase[i] = self.phase[idx];
            self.acc[idx] = 0.0;
            self.phase[idx] = -1.0;
            self.n_out = m + 1;
        }
    }

    fn on_frame(&mut self, f: PitchFrame, s: &ShiftSettings) {
        if f.voiced && s.center_hz <= 0.0 {
            // Follow the speaker's average pitch over a few seconds.
            let target = f.f0.log2();
            self.center_log2 += (target - self.center_log2) * 0.0015;
            self.center_log2 = self.center_log2.clamp(70f32.log2(), 400f32.log2());
        }
        // Each frame remembers the centre of its own time, so the result does not depend
        // on how the live audio happens to be cut into blocks.
        let mut f = f;
        f.center_log2 = self.center_log2;
        if self.frames.len() >= 500 {
            self.frames.pop_front();
        }
        self.frames.push_back(f);
        if self.new_frames.len() < self.new_frames.capacity() {
            self.new_frames.push(f);
        }
        // Forget frames that are far in the past.
        let keep_after = self.n_out as f64 - 0.3 * self.fs;
        while self.frames.len() > 4 && self.frames[1].time < keep_after {
            self.frames.pop_front();
        }
    }

    /// Never let the analysis or synthesis fall hopelessly behind the output.
    fn guard_progress(&mut self) {
        let floor = self.n_out as f64;
        if self.syn_t < floor - 0.002 * self.fs {
            self.syn_t = floor;
        }
        if let Some(lm) = self.last_mark {
            if (lm as f64) < floor - 0.1 * self.fs {
                self.last_mark = None;
                self.mark_frontier = floor;
            }
        } else if self.mark_frontier < floor - 0.1 * self.fs {
            self.mark_frontier = floor;
        }
        while self.marks.len() > 2 && (self.marks[1] as f64) < self.syn_t - 0.05 * self.fs {
            self.marks.pop_front();
        }
        while self.marks.len() > 400 {
            self.marks.pop_front();
        }
    }

    fn pitch_at(&self, t: f64) -> Option<(bool, f32)> {
        let n = self.frames.len();
        if n == 0 {
            return None;
        }
        let last = self.frames[n - 1];
        if t > last.time {
            return None;
        }
        let first = self.frames[0];
        if t <= first.time {
            return Some((first.voiced, first.f0));
        }
        let (mut lo, mut hi) = (0usize, n - 1);
        while hi - lo > 1 {
            let mid = (lo + hi) / 2;
            if self.frames[mid].time <= t {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        let a = self.frames[lo];
        let b = self.frames[hi];
        let frac = ((t - a.time) / (b.time - a.time).max(1e-9)).clamp(0.0, 1.0) as f32;
        let near = if frac < 0.5 { a } else { b };
        if !near.voiced {
            return Some((false, 0.0));
        }
        let f0 = if a.voiced && b.voiced {
            (a.f0.ln() * (1.0 - frac) + b.f0.ln() * frac).exp()
        } else {
            near.f0
        };
        Some((true, f0))
    }

    /// Expressiveness centre (log2 Hz) that was current at time `t`.
    fn center_at(&self, t: f64) -> f32 {
        let n = self.frames.len();
        if n == 0 {
            return self.center_log2;
        }
        let (mut lo, mut hi) = (0usize, n - 1);
        if t <= self.frames[0].time {
            return self.frames[0].center_log2;
        }
        if t >= self.frames[hi].time {
            return self.frames[hi].center_log2;
        }
        while hi - lo > 1 {
            let mid = (lo + hi) / 2;
            if self.frames[mid].time <= t {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        self.frames[lo].center_log2
    }

    #[inline]
    fn at(&self, i: i64) -> f32 {
        let n = self.n_in as i64;
        if i < 0 || i >= n || i < n - IN_CAP as i64 {
            0.0
        } else {
            self.inp[(i as usize) & IN_MASK]
        }
    }

    fn marks_complete_until(&self) -> f64 {
        match self.last_mark {
            Some(lm) => lm as f64 + 0.7 * self.last_mark_period,
            None => self.mark_frontier,
        }
    }

    fn update_marks(&mut self) {
        let Some(t_p) = self.frames.back().map(|f| f.time) else {
            return;
        };
        let n_in = self.n_in as f64;
        let fs = self.fs;
        // Marks run ahead of the pitch track: the next mark is predicted from the
        // period measured at the previous one, so only the waveform is needed ahead.
        // Invariant: every mark before `marks_complete_until()` is already placed.
        for _guard in 0..10_000 {
            if let Some(lm) = self.last_mark {
                let lmf = lm as f64;
                if lmf > t_p {
                    break;
                }
                let p_prev = self.last_mark_period;
                match self.pitch_at(lmf) {
                    Some((true, f0)) => {
                        let p_here = fs / f0 as f64;
                        if (p_here / p_prev - 1.0).abs() > 0.25 {
                            // Pitch jumped: start a fresh run of marks.
                            self.last_mark = None;
                            self.mark_frontier = lmf + 0.7 * p_prev;
                            continue;
                        }
                        let p = 0.5 * (p_here + p_prev);
                        let pred = lmf + p;
                        if pred + 0.75 * p + 4.0 > n_in {
                            break;
                        }
                        let min_next = lm + (0.7 * p_prev).ceil() as i64;
                        let k = self.refine_mark(lm, pred, p).max(min_next);
                        self.marks.push_back(k);
                        if self.log_marks {
                            self.mark_log.push((k, 0));
                        }
                        self.last_mark = Some(k);
                        self.last_mark_period = p;
                        self.mark_frontier = k as f64;
                    }
                    Some((false, _)) => {
                        self.last_mark = None;
                        self.mark_frontier = lmf + 0.7 * p_prev;
                    }
                    None => break,
                }
            } else {
                let t = self.mark_frontier;
                if t > t_p {
                    break;
                }
                match self.pitch_at(t) {
                    Some((true, f0)) => {
                        let p = fs / f0 as f64;
                        if t + 1.2 * p + 4.0 > n_in {
                            break;
                        }
                        let k = self.energy_peak(t, t + p, p);
                        self.marks.push_back(k);
                        if self.log_marks {
                            self.mark_log.push((k, 1));
                        }
                        self.last_mark = Some(k);
                        self.last_mark_period = p;
                        self.mark_frontier = k as f64;
                    }
                    Some((false, _)) => {
                        self.mark_frontier = t + 0.002 * fs;
                    }
                    None => break,
                }
            }
        }
    }

    /// Position of maximum short-time energy in [t0, t1].
    fn energy_peak(&self, t0: f64, t1: f64, p: f64) -> i64 {
        let q = (p / 8.0).round().max(2.0) as i64;
        let a = t0.round() as i64;
        let b = t1.round() as i64;
        let mut s = 0.0f32;
        for j in (a - q)..=(a + q) {
            let v = self.at(j);
            s += v * v;
        }
        let mut best = a;
        let mut best_s = s;
        for k in (a + 1)..=b {
            let add = self.at(k + q);
            let rem = self.at(k - q - 1);
            s += add * add - rem * rem;
            if s > best_s {
                best_s = s;
                best = k;
            }
        }
        best
    }

    /// Next analysis mark: the position near `pred` whose surrounding period best matches
    /// the previous mark's, nudged towards the energy peak of the cycle.
    fn refine_mark(&mut self, lm: i64, pred: f64, p: f64) -> i64 {
        let radius = (0.2 * p).round().max(2.0) as i64;
        let half = (0.5 * p).round().max(8.0) as i64;
        let q = (p / 8.0).round().max(2.0) as i64;
        let center = pred.round() as i64;
        let ncand = (2 * radius + 1) as usize;
        if ncand > self.scratch.len() {
            return center;
        }
        // Short-time energy of every candidate (for the energy bias).
        let first = center - radius;
        let mut s = 0.0f32;
        for j in (first - q)..=(first + q) {
            let v = self.at(j);
            s += v * v;
        }
        let mut emax = s;
        self.scratch[0] = s;
        for c in 1..ncand {
            let k = first + c as i64;
            let add = self.at(k + q);
            let rem = self.at(k - q - 1);
            s += add * add - rem * rem;
            self.scratch[c] = s;
            emax = emax.max(s);
        }
        let emax = emax.max(1e-12);

        let mut et = 0.0f32;
        for j in -half..=half {
            let v = self.at(lm + j);
            et += v * v;
        }
        let score = |this: &Self, k: i64, e: f32| -> f32 {
            let mut num = 0.0f32;
            let mut ek = 0.0f32;
            for j in -half..=half {
                let a = this.at(lm + j);
                let b = this.at(k + j);
                num += a * b;
                ek += b * b;
            }
            let ncc = num / (et * ek).sqrt().max(1e-12);
            ncc + 0.25 * (e / emax)
        };
        let mut best_k = center;
        let mut best_s = f32::MIN;
        let mut c = 0usize;
        while c < ncand {
            let k = first + c as i64;
            let sc = score(self, k, self.scratch[c]);
            if sc > best_s {
                best_s = sc;
                best_k = k;
            }
            c += 2;
        }
        // Fine search around the coarse best.
        for dk in [-1i64, 1] {
            let k = best_k + dk;
            let ci = k - first;
            if ci >= 0 && (ci as usize) < ncand {
                let sc = score(self, k, self.scratch[ci as usize]);
                if sc > best_s {
                    best_s = sc;
                    best_k = k;
                }
            }
        }
        best_k
    }

    /// Mark nearest to `t` and the length of the glottal cycle ending at it (from the mark
    /// before it; the tracked period when it is the first of its run or looks wrong).
    fn mark_cycle(&self, t: f64, p_track: f64) -> Option<(i64, f64)> {
        let n = self.marks.len();
        if n == 0 {
            return None;
        }
        let mut best = n - 1;
        let mut best_d = f64::MAX;
        for i in (0..n).rev() {
            let m = self.marks[i];
            let d = (m as f64 - t).abs();
            if d < best_d {
                best_d = d;
                best = i;
            } else if (m as f64) < t {
                break;
            }
        }
        let m = self.marks[best];
        let p = if best > 0 { (m - self.marks[best - 1]) as f64 } else { p_track };
        let p = if p > 0.75 * p_track && p < 1.33 * p_track { p } else { p_track };
        Some((m, p))
    }

    /// The two consecutive marks of one voiced run around `t`, and where `t` falls between
    /// them (0 = on the first, 1 = on the second).
    fn bracket(&self, t: f64, p_track: f64) -> Option<(f64, f64, f64)> {
        let n = self.marks.len();
        let i = self.marks.partition_point(|&m| (m as f64) <= t);
        if i == 0 || i >= n {
            return None;
        }
        let (a, b) = (self.marks[i - 1] as f64, self.marks[i] as f64);
        let d = b - a;
        if d < 0.6 * p_track || d > 1.6 * p_track {
            return None;
        }
        Some((a, b, ((t - a) / d).clamp(0.0, 1.0)))
    }

    /// The analysis cycle nearest to `t` other than `avoid` (within 1.5 periods and not after
    /// `latest`, the last instant whose marks are surely known: later ones may not be yet,
    /// and using them would make the result depend on how the audio is cut), for the
    /// upper band of a new cycle. When the pitch goes up, the new voice has more cycles than
    /// the old one, so cycles are used more than once; their breath noise would then repeat
    /// identically from one new cycle to the next, which turns it into a buzz (the metallic,
    /// "robot" sound). A neighbouring cycle has the same resonances but breath of its own.
    fn fresh_mark(&self, t: f64, p_track: f64, avoid: Option<i64>, latest: f64) -> Option<i64> {
        let n = self.marks.len();
        let i = self.marks.partition_point(|&m| (m as f64) <= t);
        let mut best: Option<(i64, f64)> = None;
        for j in i.saturating_sub(2)..(i + 2).min(n) {
            let m = self.marks[j];
            if Some(m) == avoid {
                continue;
            }
            let d = (m as f64 - t).abs();
            if d <= self.natural.reach * p_track && (m as f64) <= latest && best.is_none_or(|(_, bd)| d < bd) {
                best = Some((m, d));
            }
        }
        best.map(|(m, _)| m)
    }

    fn gauss(&mut self) -> f64 {
        if let Some(v) = self.spare.take() {
            return v;
        }
        let mut next = || {
            self.rng ^= self.rng << 13;
            self.rng ^= self.rng >> 7;
            self.rng ^= self.rng << 17;
            ((self.rng >> 11) as f64 / (1u64 << 53) as f64).max(1e-12)
        };
        let (u1, u2) = (next(), next());
        let r = (-2.0 * u1.ln()).sqrt();
        let (s, c) = (2.0 * PI * u2).sin_cos();
        self.spare = Some(r * s);
        r * c
    }

    fn alpha_for(&self, f0: f32, auto_center_log2: f32, s: &ShiftSettings) -> f32 {
        out_f0(f0, auto_center_log2, s) / f0.max(1.0)
    }

    fn synthesize(&mut self, s: &ShiftSettings) {
        let Some(t_p) = self.frames.back().map(|f| f.time) else {
            return;
        };
        let n_in = self.n_in as f64;
        let fs = self.fs;
        // "Timbre" is the average resonance scaling; the low band moves less, the high band more.
        let t_ratio = (s.formant_ratio as f64).clamp(0.6, 1.8);
        let beta_lo = 1.0 + (t_ratio - 1.0) * s.band_lo as f64;
        let beta_hi = 1.0 + (t_ratio - 1.0) * s.band_hi as f64;
        // The standard engine (pitch only, resonances moved afterwards) reads the steep bands.
        self.fx_mode = self.natural.fresh_hi && (beta_lo - 1.0).abs() < 1e-9 && (beta_hi - 1.0).abs() < 1e-9;
        // There the low band (first resonance) is still moved here, by reading its grains
        // faster: the smooth resonance filter after the shifter can't move F1, which shifts
        // by less than its resolution (measured: it moved F1 by about 0.7 of what it asked).
        let (beta_lo, beta_hi) = if self.fx_mode { ((s.low_formant as f64).clamp(0.7, 1.8), 1.0) } else { (beta_lo, beta_hi) };
        let beta = if self.fx_mode { beta_lo.max(beta_hi) } else { 0.5 * (beta_lo + beta_hi) };
        let beta_max = beta_lo.max(beta_hi);
        for _guard in 0..100_000 {
            let st = self.syn_t;
            if st > t_p {
                break;
            }
            let Some((voiced, f0)) = self.pitch_at(st) else {
                break;
            };
            if voiced {
                let p_in = fs / f0 as f64;
                // Marks must be known up to the next cycle (the grain may blend with it, and
                // its upper band may come from the cycle after).
                let need = if self.natural.interp { 1.4 } else { self.natural.need };
                if st + need * p_in > self.marks_complete_until() {
                    break;
                }
                // The grain's own glottal cycle: its mark and the real length of the cycle
                // before it, so the new voice keeps the natural cycle-to-cycle irregularity
                // of the speaker instead of the smoothed pitch (machine-regular = robotic).
                let (c, p_cycle, c_mark) = match self.mark_cycle(st, p_in) {
                    Some((m, p)) if (m as f64 - st).abs() <= p_in => (m as f64, if self.natural.use_marks { p } else { p_in }, Some(m)),
                    _ => (st, p_in, None),
                };
                let alpha = self.alpha_for(f0, self.center_at(st), s) as f64;
                let p_nom = p_cycle / alpha;
                let gamma = if alpha > 1.0 { alpha.powf(-0.5).clamp(0.7, 1.0) } else { 1.0 };
                let h_in = gamma * p_in;
                // Blend the two analysis cycles around this instant, weighted by where it
                // falls between them: when the pitch goes up a cycle is used more than once,
                // and a plain copy would repeat it identically (the metallic "robot" sound).
                let blend = if self.natural.interp { self.bracket(st, p_in) } else { None };
                // The upper band (breath, turbulence) from a cycle the previous new cycle's
                // upper band did not use, so it never repeats identically.
                let hi_mark = if self.fx_mode && alpha > 1.02 { self.fresh_mark(st, p_in, self.last_hi_mark, st + (need - 0.05) * p_in) } else { None };
                // Enough input for the widest grain (with the largest jitter) of every cycle?
                let h_max = if alpha >= 1.0 { (h_in / beta).max(1.03 * p_nom) } else { (h_in / beta).max(0.5 * 1.03 * p_nom) };
                let far = blend.map(|(_, mb, _)| mb).unwrap_or(c).max(c).max(hi_mark.map_or(c, |m| m as f64));
                if far + beta_max * h_max + 3.0 > n_in {
                    break;
                }
                // Optional extra irregularity (off by default; always two draws per cycle, so
                // the result never depends on how the audio is cut into blocks).
                let jitter = (1.0 + self.natural.jitter * self.gauss()).clamp(0.97, 1.03);
                let shimmer = (1.0 + self.natural.shimmer * self.gauss()).clamp(0.85, 1.15) as f32;
                let p_out = p_nom * jitter;
                let h_out = if alpha >= 1.0 { (h_in / beta).max(p_out) } else { (h_in / beta).max(0.5 * p_out) };
                let g_pulse = (beta / alpha).sqrt();
                let g_smooth = (p_out / h_out).min(1.0);
                let gain = (g_pulse * g_smooth).sqrt() as f32 * shimmer;
                let (ga, gb) = blend.map_or((gain, 0.0), |(_, _, w)| (gain * (1.0 - w) as f32, gain * w as f32));
                let (ma, mb) = blend.map_or((c, c), |(ma, mb, _)| (ma, mb));
                match hi_mark {
                    Some(hm) if self.natural.fresh_all => {
                        self.add_grain(st, hm as f64, hm as f64, h_out, beta_lo, beta_hi, gain, gain);
                    }
                    Some(hm) => {
                        // Lower band from this instant's cycle(s), upper band from the fresh one.
                        self.add_grain(st, ma, ma, h_out, beta_lo, beta_hi, ga, 0.0);
                        if gb != 0.0 {
                            self.add_grain(st, mb, mb, h_out, beta_lo, beta_hi, gb, 0.0);
                        }
                        self.add_grain(st, hm as f64, hm as f64, h_out, beta_lo, beta_hi, 0.0, gain);
                    }
                    None if blend.is_some() && !self.natural.interp_hi => {
                        self.add_grain(st, ma, c, h_out, beta_lo, beta_hi, ga, gain);
                        self.add_grain(st, mb, mb, h_out, beta_lo, beta_hi, gb, 0.0);
                    }
                    None => {
                        self.add_grain(st, ma, ma, h_out, beta_lo, beta_hi, ga, ga);
                        if gb != 0.0 {
                            self.add_grain(st, mb, mb, h_out, beta_lo, beta_hi, gb, gb);
                        }
                    }
                }
                self.last_hi_mark = hi_mark.or(c_mark);
                let next = st + p_out;
                self.fill_phase(st, next, true);
                self.syn_t = next;
                self.cur_f0_in = f0;
                self.cur_f0_out = (f0 as f64 * alpha) as f32;
                self.cur_voiced = true;
            } else {
                let p_u = 0.004 * fs;
                let span = beta_max * p_u;
                if st + span + 3.0 > n_in {
                    break;
                }
                // (The standard engine leaves unvoiced sounds to the resonance filter.)
                let (ub_lo, ub_hi) = if self.fx_mode { (1.0, 1.0) } else { (beta_lo, beta_hi) };
                self.add_grain(st, st, st, p_u, ub_lo, ub_hi, 1.0, 1.0);
                self.last_hi_mark = None;
                let next = st + p_u;
                self.fill_phase(st, next, false);
                self.syn_t = next;
                self.cur_voiced = false;
            }
        }
    }

    /// Overlap-add one grain at output position `s`: its low band centred on input position
    /// `c_lo` (gain `g_lo`) and its high band on `c_hi` (gain `g_hi`). The low band (first
    /// resonance) is read `beta_lo` times faster and the high band (2nd and 3rd resonances)
    /// `beta_hi` times faster: a woman's vocal tract is not just a scaled-down man's, her
    /// upper resonances sit proportionally higher than her first one.
    #[allow(clippy::too_many_arguments)]
    fn add_grain(&mut self, s: f64, c_lo: f64, c_hi: f64, h: f64, beta_lo: f64, beta_hi: f64, g_lo: f32, g_hi: f32) {
        let first = (s - h).ceil() as i64;
        if first < self.n_out && self.n_out > 0 {
            // Part of this grain should already have been played: the look-ahead was too short.
            self.late_samples += (self.n_out - first) as u64;
        }
        let start = first.max(self.n_out).max(0);
        let end = (s + h).floor() as i64;
        let inv_h = 1.0 / h;
        for m in start..=end {
            let u = (m as f64 - s) * inv_h;
            if u <= -1.0 || u >= 1.0 {
                continue;
            }
            let w = 0.5 + 0.5 * (PI * u).cos();
            let d = m as f64 - s;
            let mut v = 0.0f32;
            if g_lo != 0.0 {
                v += g_lo * self.read_band(c_lo + beta_lo * d, false);
            }
            if g_hi != 0.0 {
                v += g_hi * self.read_band(c_hi + beta_hi * d, true);
            }
            self.acc[(m as usize) & ACC_MASK] += (w as f32) * v;
        }
    }

    /// One band of the input (low = below the crossover, high = the rest), interpolated.
    #[inline]
    fn read_band(&self, pos: f64, high: bool) -> f32 {
        let fl = pos.floor();
        let t = (pos - fl) as f32;
        let i = fl as i64;
        let n = self.n_in as i64;
        let get = |k: i64| -> f32 {
            if k < 0 || k >= n || k < n - IN_CAP as i64 {
                0.0
            } else {
                let idx = (k as usize) & IN_MASK;
                if self.fx_mode {
                    if high { self.inp_fhi[idx] } else { self.inp_flo[idx] }
                } else if high {
                    self.inp[idx] - self.inp_lo[idx]
                } else {
                    self.inp_lo[idx]
                }
            }
        };
        let (x0, x1, x2, x3) = (get(i - 1), get(i), get(i + 1), get(i + 2));
        let c1 = 0.5 * (x2 - x0);
        let c2 = x0 - 2.5 * x1 + 2.0 * x2 - 0.5 * x3;
        let c3 = 0.5 * (x3 - x0) + 1.5 * (x1 - x2);
        ((c3 * t + c2) * t + c1) * t + x1
    }

    fn fill_phase(&mut self, from: f64, to: f64, voiced: bool) {
        let a = (from.ceil() as i64).max(self.n_out).max(0);
        let b = to.ceil() as i64;
        let len = (to - from).max(1e-9);
        for m in a..b {
            self.phase[(m as usize) & ACC_MASK] = if voiced { ((m as f64 - from) / len) as f32 } else { -1.0 };
        }
    }
}

/// Output pitch for an input pitch: base ratio, plus the expressiveness that widens
/// the melody around the speaker's average (`auto_center_log2` unless calibrated).
pub fn out_f0(f0: f32, auto_center_log2: f32, s: &ShiftSettings) -> f32 {
    let center = if s.center_hz > 0.0 { s.center_hz.log2() } else { auto_center_log2 };
    let dev = (f0.max(1.0).log2() - center).clamp(-1.0, 1.0);
    let a = s.pitch_ratio * 2f32.powf((s.expressiveness - 1.0) * dev);
    (f0 * a).clamp(55.0, 750.0)
}
