//! Resonance mover for the classic voice ("standard" engine): after the pitch has been
//! raised by PSOLA (which keeps the real waveform of the voice, so the sound stays clean),
//! the resonances are moved by a smooth, slowly changing filter instead of by squeezing
//! grains of voice. Every 5 ms, on 75 %-overlapping windows of 21 ms:
//! the spectrum's smooth envelope is estimated (cepstral smoothing, harmonics removed),
//! moved up by the "Timbre" ratio, and the frame is filtered by "moved envelope / envelope".
//! The long-term spectrum is also steered towards real women's speech, as in the vocoder.

use std::sync::Arc;

use rustfft::num_complex::Complex32;
use rustfft::{Fft, FftPlanner};

use super::vocoder::{FEMALE_LTAS, FM_BANDS, FM_CENTERS};

/// Where the matching starts (dB per band), so the voice is right from the first words:
/// the average of where it settles on five real recorded men (CMU ARCTIC bdl, rms, jmk,
/// awb, ksp, each calibrated) with the default voice (relearnt for the version-8 voices).
pub const WARP_START_CORR: [f32; FM_BANDS] = [3.4, 1.3, 2.0, -3.0, -0.5, -1.3, 0.5, 2.3, -0.4, 0.7, 1.1, 0.3, 0.1, -1.8, -0.4, 1.6];

pub struct EnvWarp {
    fs: f32,
    n: usize,
    hop: usize,
    win: Vec<f32>,
    /// Last `n` input samples (a ring: `ring_pos` is the oldest).
    ring: Vec<f32>,
    ring_pos: usize,
    since: usize,
    acc: Vec<f32>,
    queue: std::collections::VecDeque<f32>,
    fft: Arc<dyn Fft<f32>>,
    ifft: Arc<dyn Fft<f32>>,
    buf: Vec<Complex32>,
    cep: Vec<Complex32>,
    scratch: Vec<Complex32>,
    lp: Vec<f32>,
    env: Vec<f32>,
    lifter_q: (usize, usize),
    warp_key: (f32, f32, f32),
    warp_idx: Vec<u32>,
    warp_frac: Vec<f32>,
    corr_db: [f32; FM_BANDS],
    /// The long-term spectrum the filtered frames are steered to (dB per band): real
    /// women's speech, minus what the tone stage after this filter adds.
    target: [f32; FM_BANDS],
    corr_ln: Vec<f32>,
    corr_dirty: bool,
    corr_on: bool,
    ltas_acc: [f32; FM_BANDS],
    ltas_frames: u64,
    peak_energy: f32,
    /// Plain delay used when nothing is moved (keeps the same delay).
    delay: std::collections::VecDeque<f32>,
}

impl EnvWarp {
    pub fn new(fs: f32) -> EnvWarp {
        let n = if fs > 32_000.0 { 1024 } else { 512 };
        let hop = n / 4;
        let nh = n / 2;
        let mut planner = FftPlanner::<f32>::new();
        let fft = planner.plan_fft_forward(n);
        let ifft = planner.plan_fft_inverse(n);
        // sqrt-Hann analysis and synthesis windows: their product (Hann) adds up to 2 at
        // 75 % overlap, so the output is scaled by 1/2.
        let win: Vec<f32> = (0..n).map(|i| (0.5 - 0.5 * (2.0 * std::f32::consts::PI * i as f32 / n as f32).cos()).sqrt()).collect();
        // Default cepstral lifter (unvoiced frames): keep the envelope below 1.6 ms, fade out
        // by 3 ms, so the harmonics of any pitch up to about 330 Hz are removed.
        let lifter_q = ((0.0016 * fs) as usize, (0.0030 * fs) as usize);
        let mut queue = std::collections::VecDeque::with_capacity(4 * n);
        queue.extend(std::iter::repeat_n(0.0f32, hop));
        let mut delay = std::collections::VecDeque::with_capacity(2 * n);
        delay.extend(std::iter::repeat_n(0.0f32, n));
        EnvWarp {
            fs,
            n,
            hop,
            win,
            ring: vec![0.0; n],
            ring_pos: 0,
            since: 0,
            acc: vec![0.0; n],
            queue,
            fft,
            ifft,
            buf: vec![Complex32::new(0.0, 0.0); n],
            cep: vec![Complex32::new(0.0, 0.0); n],
            scratch: vec![Complex32::new(0.0, 0.0); n],
            lp: vec![0.0; nh + 1],
            env: vec![0.0; nh + 1],
            lifter_q,
            warp_key: (f32::NAN, 0.0, 0.0),
            warp_idx: vec![0; nh + 1],
            warp_frac: vec![0.0; nh + 1],
            corr_db: start_corr(),
            target: FEMALE_LTAS,
            corr_ln: vec![0.0; nh + 1],
            corr_dirty: true,
            corr_on: false,
            ltas_acc: [0.0; FM_BANDS],
            ltas_frames: 0,
            peak_energy: 1e-9,
            delay,
        }
    }

    /// Delay added, in samples.
    pub fn latency(&self) -> usize {
        self.n
    }

    /// Spectrum (dB per band) the filtered frames are steered to.
    pub fn set_target(&mut self, target: [f32; FM_BANDS]) {
        self.target = target;
    }

    /// The female-spectrum correction reached so far (dB per band).
    pub fn correction(&self) -> [f32; FM_BANDS] {
        self.corr_db
    }

    fn update_warp(&mut self, ratio: f32, band_lo: f32, band_hi: f32) {
        let key = (ratio, band_lo, band_hi);
        if key == self.warp_key {
            return;
        }
        self.warp_key = key;
        let nh = self.n / 2;
        let df = self.fs / self.n as f32;
        let t = ratio.max(0.5);
        let a_lo = 1.0 + band_lo * (t - 1.0);
        let a_hi = 1.0 + band_hi * (t - 1.0);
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

    fn update_corr(&mut self, on: bool) {
        let nh = self.n / 2;
        let df = self.fs / self.n as f32;
        let ln20 = std::f32::consts::LN_10 / 20.0;
        for k in 0..=nh {
            let f = (k as f32 * df).max(1.0);
            self.corr_ln[k] = if on { super::vocoder::corr_at(&self.corr_db, f) * ln20 } else { 0.0 };
        }
        self.corr_dirty = false;
    }

    /// Move the resonances of `input` by `ratio` (and steer towards real women's speech when
    /// `female_match`); `out[i]` is the result at input time `i - latency`. With ratio 1 and
    /// no matching, the sound is only delayed.
    pub fn process(&mut self, input: &[f32], out: &mut [f32], ratio: f32, band_lo: f32, band_hi: f32, female_match: bool) {
        let bypass = (ratio - 1.0).abs() < 1e-4 && !female_match;
        if !bypass {
            self.update_warp(ratio, band_lo, band_hi);
        }
        for (i, &x) in input.iter().enumerate() {
            // The plain delay always runs, so switching never jumps in time.
            self.delay.push_back(x);
            let d = self.delay.pop_front().unwrap_or(0.0);
            self.ring[self.ring_pos] = x;
            self.ring_pos = (self.ring_pos + 1) % self.n;
            self.since += 1;
            if self.since == self.hop {
                self.since = 0;
                self.frame(female_match);
            }
            let y = self.queue.pop_front().unwrap_or(0.0);
            out[i] = if bypass { d } else { y };
        }
    }

    fn frame(&mut self, female_match: bool) {
        let n = self.n;
        let nh = n / 2;
        if self.corr_dirty || self.corr_on != female_match {
            self.corr_on = female_match;
            self.update_corr(female_match);
        }
        for i in 0..n {
            let x = self.ring[(self.ring_pos + i) % n];
            self.buf[i] = Complex32::new(x * self.win[i], 0.0);
        }
        self.fft.process_with_scratch(&mut self.buf, &mut self.scratch);
        let mut energy = 0.0f32;
        let mut maxp = 0.0f32;
        for k in 0..=nh {
            let p = self.buf[k].norm_sqr();
            energy += p;
            maxp = maxp.max(p);
            self.lp[k] = p;
        }
        let floor = maxp * 1e-9 + 1e-16;
        for k in 0..=nh {
            self.lp[k] = (self.lp[k] + floor).ln();
        }
        // Smooth envelope: cepstrum, lifter, back.
        for k in 0..n {
            self.cep[k] = Complex32::new(self.lp[k.min(n - k)], 0.0);
        }
        self.ifft.process_with_scratch(&mut self.cep, &mut self.scratch);
        let inv_n = 1.0 / n as f32;
        // On voiced frames the pitch period shows as a cepstral peak: keep the envelope
        // detail up to just under it (close resonances such as the first two of "a" stay
        // apart, so each is moved precisely). Otherwise the default lifter.
        let q_lo = (self.fs / 450.0) as usize;
        let q_hi = ((self.fs / 110.0) as usize).min(nh - 1);
        let (mut best_q, mut best_v) = (0usize, 0.0f32);
        for q in q_lo..=q_hi {
            let v = self.cep[q].re * inv_n;
            if v > best_v {
                best_v = v;
                best_q = q;
            }
        }
        let (d1, d2) = (self.lifter_q.0, self.lifter_q.1);
        let (l1, l2) = if best_v > 0.1 { (((0.55 * best_q as f32) as usize).max(d1), ((0.8 * best_q as f32) as usize).max(d2)) } else { (d1, d2) };
        for q in 0..n {
            let qq = q.min(n - q);
            let lift = if qq <= l1 {
                1.0
            } else if qq >= l2 {
                0.0
            } else {
                0.5 + 0.5 * (std::f32::consts::PI * (qq - l1) as f32 / (l2 - l1).max(1) as f32).cos()
            };
            let v = self.cep[q].re * inv_n * lift;
            self.cep[q] = Complex32::new(v, 0.0);
        }
        self.fft.process_with_scratch(&mut self.cep, &mut self.scratch);
        for k in 0..=nh {
            self.env[k] = self.cep[k].re;
        }
        // Filter: moved envelope over envelope (log power -> amplitude), limited.
        // At most -18 dB / +12 dB, and no more than +4 dB of boost at the very top (from
        // 4 kHz on, down to +4 dB at 8 kHz), so hard consonants never get harsh.
        let ln20 = std::f32::consts::LN_10 / 20.0;
        let gmin = -18.0 * ln20;
        let df = self.fs / n as f32;
        for k in 0..=nh {
            let i = self.warp_idx[k] as usize;
            let w = self.warp_frac[k];
            let target = self.env[i] * (1.0 - w) + self.env[(i + 1).min(nh)] * w;
            let f = k as f32 * df;
            let top_db = if f <= 4000.0 { 12.0 } else { (12.0 - 8.0 * (f - 4000.0) / 4000.0).max(4.0) };
            let g = (0.5 * (target - self.env[k]) + self.corr_ln[k]).clamp(gmin, top_db * ln20).exp();
            self.buf[k] *= g;
            if k > 0 && k < nh {
                self.buf[n - k] = self.buf[k].conj();
            }
        }
        if female_match {
            self.measure(energy);
        }
        self.ifft.process_with_scratch(&mut self.buf, &mut self.scratch);
        let scale = 0.5 * inv_n;
        for i in 0..n {
            self.acc[i] += self.buf[i].re * self.win[i] * scale;
        }
        for i in 0..self.hop {
            self.queue.push_back(self.acc[i]);
        }
        self.acc.copy_within(self.hop.., 0);
        let start = n - self.hop;
        for v in self.acc[start..].iter_mut() {
            *v = 0.0;
        }
    }

    /// Long-term spectrum of the filtered frames, steered towards real women's speech.
    fn measure(&mut self, energy_in: f32) {
        let n = self.n;
        let nh = n / 2;
        self.peak_energy = (self.peak_energy * 0.999).max(energy_in);
        if energy_in < self.peak_energy * 10f32.powf(-2.5) || energy_in < 1e-9 {
            return;
        }
        let df = self.fs / n as f32;
        let mut band = [0.0f32; FM_BANDS];
        for (b, &fc) in FM_CENTERS.iter().enumerate() {
            let ka = ((fc / 2f32.powf(1.0 / 6.0) / df).ceil() as usize).max(1);
            let kb = ((fc * 2f32.powf(1.0 / 6.0) / df).floor() as usize).min(nh - 1);
            for k in ka..=kb.max(ka) {
                band[b] += self.buf[k].norm_sqr();
            }
        }
        let k_l = (self.hop as f32 / self.fs) / 2.0;
        for b in 0..FM_BANDS {
            if self.ltas_frames == 0 {
                self.ltas_acc[b] = band[b];
            } else {
                self.ltas_acc[b] += (band[b] - self.ltas_acc[b]) * k_l;
            }
        }
        self.ltas_frames += 1;
        if self.ltas_frames > 160 && self.ltas_frames % 80 == 0 {
            let l: Vec<f32> = self.ltas_acc.iter().map(|v| 10.0 * v.max(1e-30).log10()).collect();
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
            let (ml, mt) = (norm(&l), norm(&self.target));
            let mut e = [0.0f32; FM_BANDS];
            for b in 0..FM_BANDS {
                e[b] = (self.target[b] - mt) - (l[b] - ml);
            }
            for b in 0..FM_BANDS {
                let a = e[b.saturating_sub(1)];
                let z = e[(b + 1).min(FM_BANDS - 1)];
                let es = 0.25 * a + 0.5 * e[b] + 0.25 * z;
                self.corr_db[b] = (self.corr_db[b] + 0.03 * es).clamp(-6.0, 6.0);
            }
            let mean = norm(&self.corr_db);
            for v in self.corr_db.iter_mut() {
                *v -= mean;
            }
            self.corr_dirty = true;
        }
    }
}

/// The starting correction (`WARP_CORR=a,b,...` with 16 values overrides it for measurements).
fn start_corr() -> [f32; FM_BANDS] {
    if let Ok(s) = std::env::var("WARP_CORR") {
        let v: Vec<f32> = s.split(',').filter_map(|x| x.trim().parse().ok()).collect();
        if v.len() == FM_BANDS {
            let mut c = [0.0f32; FM_BANDS];
            c.copy_from_slice(&v);
            return c;
        }
    }
    WARP_START_CORR
}
