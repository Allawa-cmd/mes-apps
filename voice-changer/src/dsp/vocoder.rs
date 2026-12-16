//! Classic voice, new engine: source-filter resynthesis ("vocoder").
//!
//! The PSOLA shifter cuts the voice into grains and squeezes them to move the resonances,
//! which leaves a slightly metallic, "robotic" trace. Here the voice is instead analysed
//! every 5 ms into
//! * its pitch (YIN, as before),
//! * a smooth spectral envelope, the resonances of the vocal tract without the harmonics,
//!   from an analysis window of three pitch periods and cepstral smoothing (after
//!   CheapTrick, M. Morise, Speech Communication 2015),
//! * how periodic each frequency band is (correlation at the pitch period), i.e. how much
//!   of it is breath noise,
//!
//! and rebuilt one glottal pulse at a time at the new pitch: each pulse is the minimum-phase
//! response of the moved envelope, plus breath noise shaped by the same envelope and
//! pulsing with the glottal cycle. The resonances are moved on the smooth envelope, so
//! nothing is squeezed in time; the voice source gets the traits of a female voice (softer
//! upper harmonics, stronger first harmonic, more breath in the upper bands, the small
//! cycle-to-cycle irregularities of a real voice); and the long-term spectrum is slowly
//! steered towards that of real women's speech.

use std::collections::VecDeque;
use std::f32::consts::PI;
use std::sync::Arc;

use rustfft::num_complex::Complex32;
use rustfft::{Fft, FftPlanner};

use super::biquad::Biquad;
use super::pitch::{PitchFrame, PitchTracker};
use super::psola::{out_f0, ShiftSettings};

const IN_CAP: usize = 1 << 16;
const IN_MASK: usize = IN_CAP - 1;
const ACC_CAP: usize = 1 << 15;
const ACC_MASK: usize = ACC_CAP - 1;

/// Lowest pitch the analysis window is sized for.
const F0_FLOOR: f32 = 72.0;
/// Window pitch used for unvoiced sounds (a short window).
const F0_UNVOICED: f32 = 500.0;
/// Edges of the bands whose periodicity is measured (Hz).
const AP_EDGES: [f32; NB + 1] = [0.0, 500.0, 1000.0, 2000.0, 3000.0, 4000.0, 6000.0, 8000.0, 12000.0, 1.0e9];
const NB: usize = 9;

/// Third-octave bands where the long-term spectrum is matched to real women's speech.
pub const FM_BANDS: usize = 16;
pub const FM_CENTERS: [f32; FM_BANDS] =
    [200.0, 250.0, 315.0, 400.0, 500.0, 630.0, 800.0, 1000.0, 1250.0, 1600.0, 2000.0, 2500.0, 3150.0, 4000.0, 5000.0, 6300.0];
/// Long-term spectrum of real women's speech (dB per third-octave band, the mean over
/// 315 Hz - 4 kHz removed): average of three real recorded women, the SIWIS speaker
/// (natural French speech) and the two CMU ARCTIC women (slt, clb), smoothed across bands
/// so only the general shape of a woman's voice is imposed, not one speaker's quirks.
/// (Until version 7: SIWIS and two Windows voices, Hortense and Zira, which have less
/// energy at 630 Hz - 1.25 kHz and more at 2-3 kHz than the real women.)
pub const FEMALE_LTAS: [f32; FM_BANDS] = [12.0, 8.6, 6.4, 5.9, 5.5, 6.0, 5.4, 2.1, -1.1, -3.0, -5.0, -6.7, -7.2, -8.3, -8.7, -6.8];
/// Where the matching starts (dB per band), so the voice is right from the first word:
/// where it settles on two male voices (Windows Paul and David) with the default voice.
pub const START_CORR: [f32; FM_BANDS] = [6.3, 2.2, -2.8, 2.2, -0.3, -2.5, 4.3, 4.8, -1.3, -1.4, -1.7, -0.6, 2.6, -3.2, -5.6, 0.1];

/// Settings of the female voice source.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct VocoderTone {
    /// Breath noise in the upper bands, 0..1.
    pub breath: f32,
    /// Softer upper harmonics and a stronger first harmonic, 0..1.
    pub softness: f32,
    /// "Air" shelf above 7 kHz (dB).
    pub brightness_db: f32,
    /// Low mids around 260 Hz (dB).
    pub body_db: f32,
    /// Steer the long-term spectrum towards real women's speech.
    pub female_match: bool,
}

/// Fine tuning of the female source (the defaults; `VOC_*` environment variables override
/// them for measurements).
#[derive(Clone, Copy, Debug)]
struct Knobs {
    /// Cycle-to-cycle pitch irregularity (share of the period).
    jitter: f32,
    /// Cycle-to-cycle loudness irregularity.
    shimmer: f32,
    /// How much the breath noise pulses with the glottal cycle (0..1).
    noise_mod: f32,
    /// Scale of the measured noisiness.
    ap_scale: f32,
    /// Boost of the first harmonic at full softness (dB).
    round_db: f32,
    /// Speed of the female-spectrum matching.
    match_rate: f32,
}

impl Knobs {
    fn from_env() -> Knobs {
        let get = |k: &str, d: f32| std::env::var(k).ok().and_then(|v| v.parse().ok()).unwrap_or(d);
        Knobs {
            jitter: get("VOC_JIT", 0.005),
            shimmer: get("VOC_SHIM", 0.03),
            noise_mod: get("VOC_NMOD", 0.65),
            ap_scale: get("VOC_APS", 0.5),
            round_db: get("VOC_ROUND", 4.0),
            match_rate: get("VOC_RATE", 0.03),
        }
    }
}

struct EnvFrame {
    t: f64,
    /// Natural log of the power envelope, bins 0..=n/2.
    lenv: Vec<f32>,
    /// Aperiodic share of each band (0 = perfectly periodic, 1 = noise).
    ap: [f32; NB],
}

pub struct Vocoder {
    fs: f32,
    n: usize,
    hop: usize,
    latency: usize,
    tracker: PitchTracker,
    inp: Vec<f32>,
    n_in: u64,
    frames: VecDeque<PitchFrame>,
    center_log2: f32,
    env: VecDeque<EnvFrame>,
    next_env: i64,
    acc: Vec<f32>,
    phase: Vec<f32>,
    n_out: i64,
    next_pulse: f64,
    rng: u64,
    spare: Option<f32>,
    fft: Arc<dyn Fft<f32>>,
    ifft: Arc<dyn Fft<f32>>,
    buf: Vec<Complex32>,
    buf2: Vec<Complex32>,
    spec: Vec<Complex32>,
    scratch: Vec<Complex32>,
    pw: Vec<f32>,
    /// Analysis window of the current frame.
    win: Vec<f32>,
    /// Scratch for the envelope smoothing, and storage of forgotten frames to reuse.
    cum: Vec<f64>,
    pool: Vec<Vec<f32>>,
    /// Hann window of the output measurement.
    mwin: Vec<f32>,
    lw: Vec<f32>,
    la: Vec<f32>,
    ap_bin: Vec<f32>,
    /// Per bin: band index and weight for interpolating the band aperiodicities.
    ap_w: Vec<(u8, f32)>,
    warp_idx: Vec<u32>,
    warp_frac: Vec<f32>,
    warp_key: (f32, f32, f32),
    /// ln-amplitude curves per bin: the person's tone (body + air, both parts), the female
    /// match (both parts), softness (periodic part only); and the breath noise share.
    tone_both: Vec<f32>,
    corr_ln: Vec<f32>,
    tone_per: Vec<f32>,
    breath_add: Vec<f32>,
    tone_key: Option<VocoderTone>,
    corr_db: [f32; FM_BANDS],
    corr_dirty: bool,
    ltas_acc: [f32; FM_BANDS],
    ltas_frames: u64,
    peak_energy: f32,
    match_on: bool,
    /// Output samples waiting to be measured, and the person's tone (body + air) per band.
    ltas_buf: Vec<f32>,
    measured: i64,
    user_band_db: [f32; FM_BANDS],
    knobs: Knobs,
    /// Scale of the periodic part so that analysis + resynthesis keeps the loudness.
    level_c: f32,
    pub new_frames: Vec<PitchFrame>,
    pub cur_f0_in: f32,
    pub cur_f0_out: f32,
    pub cur_voiced: bool,
    /// Pulses made without their envelope ready (should stay 0).
    pub late_pulses: u64,
}

fn hann(i: usize, len: usize) -> f32 {
    0.5 - 0.5 * (2.0 * PI * (i as f32 + 1.0) / (len as f32 + 1.0)).cos()
}

impl Vocoder {
    /// Same as `with_latency`, with the delay given in samples.
    pub fn with_latency_samples(fs: f32, latency: usize) -> Self {
        let mut v = Self::with_latency(fs, 0.0);
        v.latency = latency;
        v
    }

    pub fn with_latency(fs: f32, latency_s: f64) -> Self {
        let need = (3.0 * fs / F0_FLOOR) as usize + 2;
        let n = need.next_power_of_two().max(512);
        let mut planner = FftPlanner::<f32>::new();
        let fft = planner.plan_fft_forward(n);
        let ifft = planner.plan_fft_inverse(n);
        let nh = n / 2;
        let df = fs / n as f32;
        // Band interpolation: between band centres, linear in frequency.
        let centers: Vec<f32> = (0..NB)
            .map(|b| if AP_EDGES[b + 1] > 1.0e8 { AP_EDGES[b] + 2000.0 } else { 0.5 * (AP_EDGES[b] + AP_EDGES[b + 1]) })
            .collect();
        let ap_w = (0..=nh)
            .map(|k| {
                let f = k as f32 * df;
                if f <= centers[0] {
                    return (0u8, 0.0);
                }
                for b in 0..NB - 1 {
                    if f < centers[b + 1] {
                        return (b as u8, (f - centers[b]) / (centers[b + 1] - centers[b]));
                    }
                }
                ((NB - 2) as u8, 1.0)
            })
            .collect();
        let hop = ((0.005 * fs).round() as usize).max(16);
        Self {
            fs,
            n,
            hop,
            latency: (latency_s * fs as f64).round() as usize,
            tracker: PitchTracker::new(fs),
            inp: vec![0.0; IN_CAP],
            n_in: 0,
            frames: VecDeque::with_capacity(512),
            center_log2: 120f32.log2(),
            env: VecDeque::with_capacity(64),
            next_env: 0,
            acc: vec![0.0; ACC_CAP],
            phase: vec![-1.0; ACC_CAP],
            n_out: 0,
            next_pulse: 0.0,
            rng: 0x9E37_79B9_7F4A_7C15,
            spare: None,
            fft,
            ifft,
            buf: vec![Complex32::new(0.0, 0.0); n],
            buf2: vec![Complex32::new(0.0, 0.0); n],
            spec: vec![Complex32::new(0.0, 0.0); n],
            scratch: vec![Complex32::new(0.0, 0.0); n],
            pw: vec![0.0; nh + 1],
            win: vec![0.0; n],
            cum: Vec::with_capacity(n + 512),
            pool: Vec::with_capacity(64),
            mwin: (0..n).map(|i| 0.5 - 0.5 * (2.0 * PI * i as f32 / n as f32).cos()).collect(),
            lw: vec![0.0; nh + 1],
            la: vec![0.0; nh + 1],
            ap_bin: vec![1.0; nh + 1],
            ap_w,
            warp_idx: vec![0; nh + 1],
            warp_frac: vec![0.0; nh + 1],
            warp_key: (f32::NAN, 0.0, 0.0),
            tone_both: vec![0.0; nh + 1],
            corr_ln: vec![0.0; nh + 1],
            tone_per: vec![0.0; nh + 1],
            breath_add: vec![0.0; nh + 1],
            tone_key: None,
            corr_db: START_CORR,
            corr_dirty: true,
            ltas_acc: [0.0; FM_BANDS],
            ltas_frames: 0,
            peak_energy: 1e-9,
            match_on: true,
            ltas_buf: Vec::with_capacity(n + 4096),
            measured: 0,
            user_band_db: [0.0; FM_BANDS],
            knobs: Knobs::from_env(),
            level_c: 0.80,
            new_frames: Vec::with_capacity(256),
            cur_f0_in: 0.0,
            cur_f0_out: 0.0,
            cur_voiced: false,
            late_pulses: 0,
        }
    }

    pub fn center_hz(&self) -> f32 {
        2f32.powf(self.center_log2)
    }

    /// The female-spectrum correction reached so far (dB per band).
    pub fn correction(&self) -> [f32; FM_BANDS] {
        self.corr_db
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

    fn gauss(&mut self) -> f32 {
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
        let (s, c) = (2.0 * std::f64::consts::PI * u2).sin_cos();
        self.spare = Some((r * s) as f32);
        (r * c) as f32
    }

    // ------------------------------------------------------------------ pitch frames

    fn on_frame(&mut self, f: PitchFrame, s: &ShiftSettings) {
        if f.voiced && s.center_hz <= 0.0 {
            let target = f.f0.log2();
            self.center_log2 += (target - self.center_log2) * 0.0015;
            self.center_log2 = self.center_log2.clamp(70f32.log2(), 400f32.log2());
        }
        let mut f = f;
        f.center_log2 = self.center_log2;
        if self.frames.len() >= 600 {
            self.frames.pop_front();
        }
        self.frames.push_back(f);
        if self.new_frames.len() < self.new_frames.capacity() {
            self.new_frames.push(f);
        }
        let keep_after = self.n_out as f64 - 0.3 * self.fs as f64;
        while self.frames.len() > 4 && self.frames[1].time < keep_after {
            self.frames.pop_front();
        }
    }

    fn pitch_at(&self, t: f64) -> (bool, f32, f32) {
        let n = self.frames.len();
        if n == 0 {
            return (false, 0.0, self.center_log2);
        }
        if t <= self.frames[0].time {
            let f = self.frames[0];
            return (f.voiced, f.f0, f.center_log2);
        }
        if t >= self.frames[n - 1].time {
            let f = self.frames[n - 1];
            return (f.voiced, f.f0, f.center_log2);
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
            return (false, 0.0, a.center_log2);
        }
        let f0 = if a.voiced && b.voiced { (a.f0.ln() * (1.0 - frac) + b.f0.ln() * frac).exp() } else { near.f0 };
        (true, f0, a.center_log2)
    }

    // ---------------------------------------------------------------- settings curves

    fn update_curves(&mut self, s: &ShiftSettings, tone: &VocoderTone) {
        let nh = self.n / 2;
        let df = self.fs / self.n as f32;
        let key = (s.formant_ratio, s.band_lo, s.band_hi);
        if key != self.warp_key {
            self.warp_key = key;
            let t = s.formant_ratio.max(0.5);
            let a_lo = 1.0 + s.band_lo * (t - 1.0);
            let a_hi = 1.0 + s.band_hi * (t - 1.0);
            for k in 0..=nh {
                let f = k as f32 * df;
                let a = if f <= 1000.0 {
                    a_lo
                } else if f >= 2000.0 {
                    a_hi
                } else {
                    a_lo + (a_hi - a_lo) * (f - 1000.0) / 1000.0
                };
                let src = (f / a.max(0.3) / df).clamp(0.0, (nh - 1) as f32);
                self.warp_idx[k] = src.floor() as u32;
                self.warp_frac[k] = src - src.floor();
            }
        }
        if self.tone_key != Some(*tone) || self.corr_dirty {
            let ln20 = std::f32::consts::LN_10 / 20.0;
            let body = if tone.body_db.abs() < 0.05 { None } else { Some(Biquad::peaking(self.fs, 260.0, 0.7, tone.body_db.clamp(-8.0, 8.0))) };
            let air = if tone.brightness_db.abs() < 0.05 {
                None
            } else {
                Some(Biquad::high_shelf(self.fs, 7000.0f32.min(self.fs * 0.42), tone.brightness_db.clamp(-12.0, 12.0)))
            };
            let soft_db = -9.0 * tone.softness.clamp(0.0, 1.0);
            let soft = if soft_db.abs() < 0.05 { None } else { Some(Biquad::high_shelf(self.fs, 2000.0f32.min(self.fs * 0.4), soft_db)) };
            let breath = tone.breath.clamp(0.0, 1.0);
            self.match_on = tone.female_match;
            for k in 0..=nh {
                let f = (k as f32 * df).max(1.0);
                let mut both = 0.0;
                if let Some(b) = &body {
                    both += b.magnitude_db(self.fs, f);
                }
                if let Some(a) = &air {
                    both += a.magnitude_db(self.fs, f);
                }
                self.corr_ln[k] = if tone.female_match { corr_at(&self.corr_db, f) * ln20 } else { 0.0 };
                self.tone_both[k] = both * ln20;
                self.tone_per[k] = soft.as_ref().map(|b| b.magnitude_db(self.fs, f)).unwrap_or(0.0) * ln20;
                self.breath_add[k] = (breath * 1.25 * breath_profile(f)).clamp(0.0, 0.9);
            }
            for (b, &fc) in FM_CENTERS.iter().enumerate() {
                let mut db = 0.0;
                if let Some(bq) = &body {
                    db += bq.magnitude_db(self.fs, fc);
                }
                if let Some(a) = &air {
                    db += a.magnitude_db(self.fs, fc);
                }
                self.user_band_db[b] = db;
            }
            self.tone_key = Some(*tone);
            self.corr_dirty = false;
        }
    }

    // ------------------------------------------------------------------- analysis

    fn analyze(&mut self, t: i64) -> EnvFrame {
        let n = self.n;
        let nh = n / 2;
        let (voiced, f0, _) = self.pitch_at(t as f64);
        let f0w = if voiced { f0.clamp(F0_FLOOR, 800.0) } else { F0_UNVOICED };
        let half = ((1.5 * self.fs / f0w).round() as i64).min((n / 2) as i64 - 1);
        let len = (2 * half + 1) as usize;
        let (mut sw, mut sxw, mut sw2) = (0.0f32, 0.0f32, 0.0f32);
        for i in 0..len {
            let w = hann(i, len);
            self.win[i] = w;
            sw += w;
            sxw += self.at(t - half + i as i64) * w;
            sw2 += w * w;
        }
        let mean = sxw / sw.max(1e-9);
        let norm = 1.0 / sw2.max(1e-9).sqrt();
        for i in 0..n {
            self.buf[i] = if i < len {
                Complex32::new((self.at(t - half + i as i64) - mean) * self.win[i] * norm, 0.0)
            } else {
                Complex32::new(0.0, 0.0)
            };
        }
        self.fft.process_with_scratch(&mut self.buf, &mut self.scratch);
        for k in 0..=nh {
            self.pw[k] = self.buf[k].norm_sqr();
        }
        let ap = if voiced { self.aperiodicity(f0, len) } else { [1.0; NB] };
        let lenv = self.cheap_trick(f0w);
        EnvFrame { t: t as f64, lenv, ap }
    }

    /// Share of noise in each band: 1 - correlation of the band at the pitch period
    /// (normalised by what a perfectly periodic sound gives through the same window).
    fn aperiodicity(&mut self, f0: f32, len: usize) -> [f32; NB] {
        let n = self.n;
        let nh = n / 2;
        for k in 0..n {
            let kk = k.min(n - k);
            self.buf2[k] = Complex32::new(self.pw[kk], 0.0);
        }
        self.ifft.process_with_scratch(&mut self.buf2, &mut self.scratch);
        let t0 = self.fs / f0;
        let lo = ((t0 * 0.97).floor() as usize).max(2);
        let hi = ((t0 * 1.03).ceil() as usize).min(nh - 2);
        let mut best = lo;
        for tau in lo..=hi.max(lo) {
            if self.buf2[tau].re > self.buf2[best].re {
                best = tau;
            }
        }
        let (ym, y0, yp) = (self.buf2[best - 1].re, self.buf2[best].re, self.buf2[best + 1].re);
        let den = ym - 2.0 * y0 + yp;
        let delta = if den.abs() > 1e-20 { (0.5 * (ym - yp) / den).clamp(-0.5, 0.5) } else { 0.0 };
        let tau = best as f32 + delta;
        // Window autocorrelation at that lag (normalised).
        let ti = tau.floor() as usize;
        let tf = tau - ti as f32;
        let (mut r0, mut r1, mut e) = (0.0f32, 0.0f32, 0.0f32);
        for i in 0..len {
            let w = self.win[i];
            e += w * w;
            if i + ti < len {
                r0 += w * self.win[i + ti];
            }
            if i + ti + 1 < len {
                r1 += w * self.win[i + ti + 1];
            }
        }
        let rho = ((r0 * (1.0 - tf) + r1 * tf) / e.max(1e-9)).max(0.05);
        let df = self.fs / n as f32;
        let mut ap = [1.0f32; NB];
        let step = 2.0 * PI * tau / n as f32;
        for b in 0..NB {
            let ka = ((AP_EDGES[b] / df).ceil() as usize).max(1);
            let kb = ((AP_EDGES[b + 1] / df).floor() as usize).min(nh);
            if ka > kb {
                continue;
            }
            let (mut num, mut den) = (0.0f32, 0.0f32);
            // cos(step * k) by rotation.
            let (mut c, mut s) = ((step * ka as f32).cos(), (step * ka as f32).sin());
            let (cr, sr) = (step.cos(), step.sin());
            for k in ka..=kb {
                num += self.pw[k] * c;
                den += self.pw[k];
                let c2 = c * cr - s * sr;
                s = s * cr + c * sr;
                c = c2;
            }
            if den > 1e-20 {
                let h = (num / den / rho).clamp(0.0, 1.0);
                ap[b] = ((1.0 - h) * self.knobs.ap_scale).clamp(0.001, 1.0);
            }
        }
        ap
    }

    /// Smooth power envelope (natural log) of the analysed frame in `pw`, with the
    /// harmonics removed (linear smoothing over 2/3 of the pitch, then cepstral lifter).
    fn cheap_trick(&mut self, f0: f32) -> Vec<f32> {
        let n = self.n;
        let nh = n / 2;
        let df = self.fs / n as f32;
        // Below the pitch: hold the level (no dip towards DC).
        let kf0 = ((f0 / df).round() as usize).clamp(1, nh);
        let hold = self.pw[kf0];
        for k in 0..kf0 {
            self.pw[k] = hold.max(self.pw[k]);
        }
        // Linear smoothing over a width of 2/3 f0 (in bins), with mirrored edges.
        let wb = (2.0 * f0 / 3.0 / df).max(1.0);
        let ext = (wb.ceil() as usize) + 2;
        let total = nh + 1 + 2 * ext;
        self.cum.clear();
        self.cum.push(0.0);
        let mut acc = 0.0f64;
        for i in 0..total {
            let k = i as i64 - ext as i64;
            let kk = if k < 0 { (-k) as usize } else if k as usize > nh { 2 * nh - k as usize } else { k as usize };
            acc += self.pw[kk.min(nh)] as f64;
            self.cum.push(acc);
        }
        let cum = &self.cum;
        let cum_at = |x: f32| -> f64 {
            let pos = (x + ext as f32).clamp(0.0, total as f32);
            let i = pos.floor() as usize;
            let fr = (pos - i as f32) as f64;
            if i >= total {
                cum[total]
            } else {
                cum[i] + (cum[i + 1] - cum[i]) * fr
            }
        };
        for k in 0..=nh {
            let a = k as f32 - 0.5 * wb + 0.5;
            let b = k as f32 + 0.5 * wb + 0.5;
            let s = (cum_at(b) - cum_at(a)) / wb as f64;
            self.lw[k] = (s.max(1e-20) as f32).ln();
        }
        // Cepstral lifter: smoothing (zero at the pitch quefrency) + compensation.
        for k in 0..n {
            self.buf[k] = Complex32::new(self.lw[k.min(n - k)], 0.0);
        }
        self.ifft.process_with_scratch(&mut self.buf, &mut self.scratch);
        let q1 = -0.15f32;
        let inv_n = 1.0 / n as f32;
        self.buf[0] = Complex32::new(self.buf[0].re * inv_n, 0.0);
        for q in 1..=nh {
            let qf = q as f32 / self.fs;
            let x = PI * f0 * qf;
            let smooth = x.sin() / x;
            let comp = (1.0 - 2.0 * q1) + 2.0 * q1 * (2.0 * PI * qf * f0).cos();
            let v = self.buf[q].re * inv_n * smooth * comp;
            self.buf[q] = Complex32::new(v, 0.0);
            if q < nh {
                self.buf[n - q] = Complex32::new(v, 0.0);
            }
        }
        self.fft.process_with_scratch(&mut self.buf, &mut self.scratch);
        // Reuse the storage of a forgotten frame when there is one.
        let mut out = self.pool.pop().unwrap_or_default();
        out.clear();
        out.extend((0..=nh).map(|k| self.buf[k].re));
        out
    }

    /// Measure the long-term spectrum of what comes out (half-overlapping frames of the
    /// output) and steer it towards real women's speech. The person's own tone controls
    /// (body, air) are taken out of the measurement, so they stay on top of the match.
    /// Measure the output up to sample `upto` (all of it is final: pulses only sound from
    /// their own position on). Called before each pulse, so the matching always takes
    /// effect at the same moments, however the live audio is cut into blocks.
    fn measure_upto(&mut self, upto: i64) {
        if !self.match_on {
            self.measured = self.measured.max(upto);
            return;
        }
        let n = self.n;
        while self.measured < upto {
            let v = self.acc[(self.measured as usize) & ACC_MASK];
            self.measured += 1;
            self.ltas_buf.push(v);
            if self.ltas_buf.len() >= n {
                self.measure_frame();
                self.ltas_buf.drain(..n / 2);
            }
        }
    }

    fn measure_frame(&mut self) {
        let n = self.n;
        let nh = n / 2;
        let mut energy = 0.0f32;
        for i in 0..n {
            let w = self.mwin[i];
            self.buf2[i] = Complex32::new(self.ltas_buf[i] * w, 0.0);
        }
        self.fft.process_with_scratch(&mut self.buf2, &mut self.scratch);
        for k in 1..nh {
            energy += self.buf2[k].norm_sqr();
        }
        self.peak_energy = (self.peak_energy * 0.998).max(energy);
        if energy < self.peak_energy * 10f32.powf(-2.5) || energy < 1e-9 {
            return;
        }
        let df = self.fs / n as f32;
        let mut band = [0.0f32; FM_BANDS];
        for (b, &fc) in FM_CENTERS.iter().enumerate() {
            let ka = ((fc / 2f32.powf(1.0 / 6.0) / df).ceil() as usize).max(1);
            let kb = ((fc * 2f32.powf(1.0 / 6.0) / df).floor() as usize).min(nh - 1);
            for k in ka..=kb.max(ka) {
                band[b] += self.buf2[k].norm_sqr();
            }
        }
        // About 2 s of speech in the running average.
        let k_l = (n as f32 / 2.0 / self.fs) / 2.0;
        for b in 0..FM_BANDS {
            if self.ltas_frames == 0 {
                self.ltas_acc[b] = band[b];
            } else {
                self.ltas_acc[b] += (band[b] - self.ltas_acc[b]) * k_l;
            }
        }
        self.ltas_frames += 1;
        if self.ltas_frames > 40 && self.ltas_frames % 20 == 0 {
            let l: Vec<f32> = (0..FM_BANDS).map(|b| 10.0 * self.ltas_acc[b].max(1e-30).log10() - self.user_band_db[b]).collect();
            let norm = |x: &[f32]| -> f32 {
                let (mut s, mut c) = (0.0, 0.0);
                for b in 0..FM_BANDS {
                    if (315.0..=4000.0).contains(&FM_CENTERS[b]) {
                        s += x[b];
                        c += 1.0;
                    }
                }
                s / c
            };
            let (ml, mt) = (norm(&l), norm(&FEMALE_LTAS));
            let mut e = [0.0f32; FM_BANDS];
            for b in 0..FM_BANDS {
                e[b] = (FEMALE_LTAS[b] - mt) - (l[b] - ml);
            }
            // Correct the smooth part of the difference only (no band-to-band ripple).
            for b in 0..FM_BANDS {
                let a = e[b.saturating_sub(1)];
                let z = e[(b + 1).min(FM_BANDS - 1)];
                let es = 0.25 * a + 0.5 * e[b] + 0.25 * z;
                self.corr_db[b] = (self.corr_db[b] + self.knobs.match_rate * es).clamp(-8.0, 8.0);
            }
            // The overall level is the loudness match's job: keep the correction centred.
            let mean = norm(&self.corr_db);
            for v in self.corr_db.iter_mut() {
                *v -= mean;
            }
            self.corr_dirty = true;
        }
    }

    // ------------------------------------------------------------------ synthesis

    /// Envelope (into `self.la`) and band aperiodicities at time `t`.
    fn env_at(&mut self, t: f64) -> Option<[f32; NB]> {
        let n = self.env.len();
        if n == 0 {
            return None;
        }
        let first = self.env[0].t;
        let pos = (t - first) / self.hop as f64;
        let (a, b, w) = if pos <= 0.0 {
            (0, 0, 0.0)
        } else {
            let i = pos.floor() as usize;
            if i + 1 >= n {
                if i + 1 > n {
                    self.late_pulses += 1;
                }
                (n - 1, n - 1, 0.0)
            } else {
                (i, i + 1, (pos - i as f64) as f32)
            }
        };
        let (fa, fb) = (&self.env[a], &self.env[b]);
        for k in 0..self.la.len() {
            self.la[k] = fa.lenv[k] * (1.0 - w) + fb.lenv[k] * w;
        }
        let mut ap = [0.0f32; NB];
        for (i, v) in ap.iter_mut().enumerate() {
            *v = fa.ap[i] * (1.0 - w) + fb.ap[i] * w;
        }
        Some(ap)
    }

    /// Minimum-phase spectrum (into `self.spec`) of the log-amplitude in `self.la`.
    fn minphase(&mut self) {
        let n = self.n;
        let nh = n / 2;
        for k in 0..n {
            self.spec[k] = Complex32::new(self.la[k.min(n - k)], 0.0);
        }
        self.ifft.process_with_scratch(&mut self.spec, &mut self.scratch);
        let inv_n = 1.0 / n as f32;
        self.spec[0] = Complex32::new(self.spec[0].re * inv_n, 0.0);
        for q in 1..n {
            let v = if q < nh {
                2.0 * self.spec[q].re * inv_n
            } else if q == nh {
                self.spec[q].re * inv_n
            } else {
                0.0
            };
            self.spec[q] = Complex32::new(v, 0.0);
        }
        self.fft.process_with_scratch(&mut self.spec, &mut self.scratch);
        for v in self.spec.iter_mut() {
            let m = v.re.clamp(-60.0, 30.0).exp();
            let (s, c) = v.im.sin_cos();
            *v = Complex32::new(m * c, m * s);
        }
    }

    fn pulse(&mut self, tau: f64, period: f64, voiced: bool, f0_out: f32, softness: f32) {
        let n = self.n;
        let nh = n / 2;
        let Some(ap_bands) = self.env_at(tau) else { return };
        // Move the resonances on the smooth envelope.
        for k in 0..=nh {
            let i = self.warp_idx[k] as usize;
            let w = self.warp_frac[k];
            self.lw[k] = self.la[i] * (1.0 - w) + self.la[(i + 1).min(nh)] * w;
        }
        for k in 0..=nh {
            let (b, w) = self.ap_w[k];
            let apk = if voiced { ap_bands[b as usize] * (1.0 - w) + ap_bands[(b as usize + 1).min(NB - 1)] * w } else { 1.0 };
            self.ap_bin[k] = if voiced { 1.0 - (1.0 - apk) * (1.0 - self.breath_add[k]) } else { 1.0 };
        }
        let base = tau.floor() as i64;
        if voiced {
            // Periodic part: one minimum-phase pulse, with a little shimmer.
            let shimmer = (1.0 + self.knobs.shimmer * self.gauss()).clamp(0.85, 1.15);
            let ln_ct = (self.level_c * period as f32).max(1e-9).ln();
            let ln_sh = shimmer.ln();
            let round_db = self.knobs.round_db * softness.clamp(0.0, 1.0);
            let df = self.fs / n as f32;
            let ln20 = std::f32::consts::LN_10 / 20.0;
            for k in 0..=nh {
                let per = (1.0 - self.ap_bin[k]).max(1e-4);
                let mut v = 0.5 * (self.lw[k] + per.ln() + ln_ct) + self.tone_both[k] + self.corr_ln[k] + self.tone_per[k] + ln_sh;
                if round_db > 0.05 && f0_out > 0.0 {
                    let f = (k as f32 * df).max(1.0);
                    let o = (f / f0_out).log2() / 0.46;
                    if o.abs() < 4.0 {
                        v += round_db * (-0.5 * o * o).exp() * ln20;
                    }
                }
                self.la[k] = v;
            }
            self.minphase();
            // Fractional position of the pulse.
            let frac = (tau - base as f64) as f32;
            for k in 0..n {
                let kk = if k <= nh { k as f32 } else { k as f32 - n as f32 };
                let ph = -2.0 * PI * kk * frac / n as f32;
                let (s, c) = ph.sin_cos();
                let v = self.spec[k];
                self.buf[k] = Complex32::new(v.re * c - v.im * s, v.re * s + v.im * c);
            }
            self.ifft.process_with_scratch(&mut self.buf, &mut self.scratch);
            let inv_n = 1.0 / n as f32;
            let len = n * 3 / 4;
            for i in 0..len {
                let idx = ((base + i as i64) as usize) & ACC_MASK;
                self.acc[idx] += self.buf[i].re * inv_n;
            }
        }
        // Noise part: white noise for one period, pulsing with the glottal cycle when
        // voiced, shaped by the envelope.
        for k in 0..=nh {
            let ap = self.ap_bin[k].max(1e-4);
            self.la[k] = 0.5 * (self.lw[k] + ap.ln()) + self.tone_both[k] + self.corr_ln[k];
        }
        self.minphase();
        let seg = (period.round() as usize).clamp(1, nh);
        for i in 0..n {
            self.buf[i] = Complex32::new(0.0, 0.0);
        }
        for i in 0..seg {
            let m = if voiced {
                let u = 0.5 - 0.5 * (2.0 * PI * i as f32 / seg as f32).cos();
                let d = self.knobs.noise_mod;
                ((1.0 - d) + d * u) / ((1.0 - d) * (1.0 - d) + (1.0 - d) * d + 0.375 * d * d).sqrt()
            } else {
                1.0
            };
            let g = self.gauss();
            self.buf[i] = Complex32::new(g * m, 0.0);
        }
        self.fft.process_with_scratch(&mut self.buf, &mut self.scratch);
        for k in 0..n {
            self.buf[k] *= self.spec[k];
        }
        self.ifft.process_with_scratch(&mut self.buf, &mut self.scratch);
        let inv_n = 1.0 / n as f32;
        for i in 0..n {
            let idx = ((base + i as i64) as usize) & ACC_MASK;
            self.acc[idx] += self.buf[i].re * inv_n;
        }
    }

    /// Process one block: `out[i]` is the new voice at input time `i - latency`;
    /// `out_phase[i]` is the position in the new glottal cycle (0..1) or -1 when unvoiced.
    pub fn process(&mut self, input: &[f32], out: &mut [f32], out_phase: &mut [f32], s: &ShiftSettings, tone: &VocoderTone) {
        self.update_curves(s, tone);
        for &x in input {
            let idx = (self.n_in as usize) & IN_MASK;
            self.inp[idx] = x;
            self.n_in += 1;
            if let Some(f) = self.tracker.push(x) {
                self.on_frame(f, s);
            }
        }
        // Analysis frames whose window and pitch are known.
        let max_half = (1.5 * self.fs / F0_FLOOR).ceil() as i64 + 2;
        let last_pitch = self.frames.back().map(|f| f.time).unwrap_or(-1.0e18);
        while self.next_env + max_half < self.n_in as i64 && (self.next_env as f64) <= last_pitch {
            let fr = self.analyze(self.next_env);
            self.env.push_back(fr);
            self.next_env += self.hop as i64;
        }
        if self.corr_dirty {
            self.update_curves(s, tone);
        }
        // Pulses up to the output position.
        let end = self.n_in as i64 - self.latency as i64;
        while self.next_pulse < end as f64 {
            let tau = self.next_pulse;
            let (voiced, f0_in, center) = self.pitch_at(tau);
            let (period, f0o) = if voiced && f0_in > 0.0 {
                let f0o = out_f0(f0_in, center, s).clamp(50.0, 1000.0);
                let jitter = (1.0 + self.knobs.jitter * self.gauss()).clamp(0.97, 1.03);
                ((self.fs / f0o) as f64 * jitter as f64, f0o)
            } else {
                (self.hop as f64, 0.0)
            };
            self.measure_upto(tau.floor() as i64);
            if self.corr_dirty {
                self.update_curves(s, tone);
            }
            self.pulse(tau, period, voiced, f0o, tone.softness);
            let p0 = tau.ceil() as i64;
            let p1 = (tau + period).ceil() as i64;
            for m in p0..p1 {
                self.phase[(m as usize) & ACC_MASK] = if voiced { ((m as f64 - tau) / period) as f32 } else { -1.0 };
            }
            self.cur_voiced = voiced;
            if voiced {
                self.cur_f0_in = f0_in;
                self.cur_f0_out = f0o;
            }
            self.next_pulse = tau + period;
        }
        self.measure_upto(end);
        // Forget envelope frames the next pulses can no longer need.
        while self.env.len() > 2 && self.env[1].t < self.next_pulse - 2.0 * self.hop as f64 {
            if let Some(old) = self.env.pop_front() {
                self.pool.push(old.lenv);
            }
        }
        let len = input.len() as i64;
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
}

/// Breath noise added by the female source at frequency `f` (share of the power, before
/// the "Souffle" amount): little in the low band, most above 3 kHz.
fn breath_profile(f: f32) -> f32 {
    const PTS: [(f32, f32); 6] = [(300.0, 0.0), (1000.0, 0.06), (2000.0, 0.18), (3000.0, 0.32), (4500.0, 0.45), (8000.0, 0.55)];
    if f <= PTS[0].0 {
        return PTS[0].1;
    }
    for w in PTS.windows(2) {
        let ((f0, v0), (f1, v1)) = (w[0], w[1]);
        if f < f1 {
            let x = (f / f0).ln() / (f1 / f0).ln();
            return v0 + (v1 - v0) * x;
        }
    }
    PTS[PTS.len() - 1].1
}

/// Female-match correction (dB) at frequency `f`, interpolated between third-octave bands
/// in log frequency; it fades out below 200 Hz and above 6.3 kHz.
pub(crate) fn corr_at(c: &[f32; FM_BANDS], f: f32) -> f32 {
    if f <= FM_CENTERS[0] {
        let fade = ((f / 100.0).log2()).clamp(0.0, 1.0);
        return c[0] * fade;
    }
    if f >= FM_CENTERS[FM_BANDS - 1] {
        let fade = 1.0 - ((f / FM_CENTERS[FM_BANDS - 1]).log2() / 0.5).clamp(0.0, 1.0);
        return c[FM_BANDS - 1] * fade;
    }
    let x = (f / FM_CENTERS[0]).log2() * 3.0;
    let i = (x.floor() as usize).min(FM_BANDS - 2);
    let w = (x - i as f32).clamp(0.0, 1.0);
    c[i] * (1.0 - w) + c[i + 1] * w
}
