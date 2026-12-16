//! Real-time pitch tracker: YIN (de Cheveigné & Kawahara 2002) on a decimated,
//! low-passed copy of the voice, with octave-jump correction and a 3-frame
//! median smoother that removes isolated voicing errors.

use super::biquad::Biquad;

pub const F0_MIN: f32 = 70.0;
pub const F0_MAX: f32 = 900.0;

#[derive(Clone, Copy, Debug, Default)]
pub struct PitchFrame {
    /// Absolute input sample index (full rate) the estimate refers to.
    pub time: f64,
    /// Fundamental frequency in Hz (meaningful only when `voiced`).
    pub f0: f32,
    pub voiced: bool,
    /// YIN aperiodicity (0 = perfectly periodic).
    #[allow(dead_code)]
    pub aperiodicity: f32,
    pub rms: f32,
    /// Speaker's average pitch (log2 Hz) followed up to this frame (set by the shifter).
    pub center_log2: f32,
}

#[derive(Clone, Copy, Debug, Default)]
struct RawFrame {
    time: f64,
    f0: f32,
    voiced: bool,
    aper: f32,
    rms: f32,
}

pub struct PitchTracker {
    fs: f32,
    dec: usize,
    fs_d: f32,
    lp: [Biquad; 2],
    dec_phase: usize,
    buf: Vec<f32>,
    mask: usize,
    written: u64,
    samples_in: u64,
    hop: usize,
    since_hop: usize,
    w: usize,
    tau_min: usize,
    tau_max: usize,
    frame: Vec<f32>,
    diff: Vec<f32>,
    cmnd: Vec<f32>,
    voiced_state: bool,
    prev_f0: f32,
    prev_time: f64,
    hist: [RawFrame; 3],
    hist_len: usize,
    filter_delay: f64,
    /// Voicing thresholds (aperiodicity) to enter / stay voiced.
    pub enter_aper: f32,
    pub stay_aper: f32,
    /// Minimum RMS (of the low-passed signal) to call a frame voiced.
    pub min_rms: f32,
}

impl PitchTracker {
    pub fn new(fs: f32) -> Self {
        let dec = ((fs / 12_000.0).round() as usize).max(1);
        let fs_d = fs / dec as f32;
        let cutoff = 1500.0f32.min(0.4 * fs_d);
        let lp = [
            Biquad::lowpass(fs, cutoff, 0.5412),
            Biquad::lowpass(fs, cutoff, 1.3066),
        ];
        let tau_min = ((fs_d / F0_MAX).floor() as usize).max(2);
        let tau_max = (fs_d / F0_MIN).ceil() as usize + 2;
        let w = tau_max.max((0.010 * fs_d).round() as usize);
        let cap = (w + tau_max + 64).next_power_of_two().max(1024);
        let hop = ((0.005 * fs_d).round() as usize).max(8);
        let filter_delay = 2.613 / (2.0 * std::f64::consts::PI * cutoff as f64) * fs as f64;
        Self {
            fs,
            dec,
            fs_d,
            lp,
            dec_phase: 0,
            buf: vec![0.0; cap],
            mask: cap - 1,
            written: 0,
            samples_in: 0,
            hop,
            since_hop: 0,
            w,
            tau_min,
            tau_max,
            frame: vec![0.0; w + tau_max + 1],
            diff: vec![0.0; tau_max + 2],
            cmnd: vec![1.0; tau_max + 2],
            voiced_state: false,
            prev_f0: 0.0,
            prev_time: -1e12,
            hist: [RawFrame::default(); 3],
            hist_len: 0,
            filter_delay,
            enter_aper: 0.22,
            stay_aper: 0.32,
            min_rms: 0.001,
        }
    }

    /// Feed one full-rate sample. Returns a smoothed frame when one is ready.
    #[inline]
    pub fn push(&mut self, x: f32) -> Option<PitchFrame> {
        self.samples_in += 1;
        let y0 = self.lp[0].process(x);
        let y = self.lp[1].process(y0);
        self.dec_phase += 1;
        if self.dec_phase < self.dec {
            return None;
        }
        self.dec_phase = 0;
        let idx = (self.written as usize) & self.mask;
        self.buf[idx] = y;
        self.written += 1;
        self.since_hop += 1;
        if self.since_hop < self.hop {
            return None;
        }
        self.since_hop = 0;
        if (self.written as usize) < self.w + self.tau_max {
            return None;
        }
        let raw = self.analyze();
        self.smooth(raw)
    }

    fn analyze(&mut self) -> RawFrame {
        let n = self.w + self.tau_max;
        let start = self.written - n as u64;
        for j in 0..n {
            self.frame[j] = self.buf[((start + j as u64) as usize) & self.mask];
        }
        // Energy of the analysed window.
        let mut e = 0.0f32;
        for j in 0..n {
            e += self.frame[j] * self.frame[j];
        }
        let rms = (e / n as f32).sqrt();

        // Difference function.
        let w = self.w;
        let f = &self.frame;
        for tau in 1..=self.tau_max {
            let mut s = 0.0f32;
            for j in 0..w {
                let d = f[j] - f[j + tau];
                s += d * d;
            }
            self.diff[tau] = s;
        }
        // Cumulative mean normalised difference.
        self.cmnd[0] = 1.0;
        let mut running = 0.0f32;
        for tau in 1..=self.tau_max {
            running += self.diff[tau];
            self.cmnd[tau] = if running > 1e-12 { self.diff[tau] * tau as f32 / running } else { 1.0 };
        }

        let (mut tau_best, mut aper) = self.pick_tau(0.15);

        // Half-period trap: a strong 2nd harmonic (low first formant, as in "i" or "ou")
        // can make the first dip fall at half the period. The real period is then clearly
        // more periodic, whatever the previous frames said, so this never "sticks".
        if tau_best > 0 && aper > 0.02 {
            if let Some((t2, a2)) = self.local_min_near(tau_best * 2, 3) {
                if a2 < 0.5 * aper {
                    tau_best = t2;
                    aper = a2;
                }
            }
        }

        // Octave-down slip (only towards the higher octave, so it cannot lock a wrong
        // low octave): the new estimate fell to half the recent pitch while half the lag
        // is still well periodic.
        let est_time_dec = start as f64 + (w as f64 + tau_best as f64) * 0.5;
        let time = est_time_dec * self.dec as f64 + (self.dec as f64 - 1.0) * 0.5 - self.filter_delay;
        if self.prev_f0 > 0.0 && time - self.prev_time < 0.04 * self.fs as f64 && tau_best > 0 {
            let f0_now = self.fs_d / tau_best as f32;
            let ratio = f0_now / self.prev_f0;
            if ratio > 0.41 && ratio < 0.59 {
                if let Some((t2, a2)) = self.local_min_near(tau_best / 2, 2) {
                    if a2 < (aper + 0.05).max(0.22) {
                        tau_best = t2;
                        aper = a2;
                    }
                }
            }
        }

        // Parabolic interpolation around the minimum.
        let mut tau_f = tau_best as f32;
        if tau_best > 1 && tau_best < self.tau_max {
            let a = self.cmnd[tau_best - 1];
            let b = self.cmnd[tau_best];
            let c = self.cmnd[tau_best + 1];
            let den = a - 2.0 * b + c;
            if den.abs() > 1e-9 {
                let delta = (0.5 * (a - c) / den).clamp(-0.5, 0.5);
                tau_f += delta;
            }
        }
        let f0 = if tau_f > 0.0 { self.fs_d / tau_f } else { 0.0 };

        let voiced = if self.voiced_state {
            aper < self.stay_aper && rms > self.min_rms * 0.65
        } else {
            aper < self.enter_aper && rms > self.min_rms
        } && f0 >= F0_MIN * 0.97
            && f0 <= F0_MAX;
        self.voiced_state = voiced;
        if voiced {
            self.prev_f0 = f0;
            self.prev_time = time;
        }
        RawFrame { time, f0, voiced, aper, rms }
    }

    fn pick_tau(&self, threshold: f32) -> (usize, f32) {
        let lo = self.tau_min;
        let hi = self.tau_max;
        let mut tau = lo;
        while tau < hi {
            if self.cmnd[tau] < threshold {
                while tau + 1 < hi && self.cmnd[tau + 1] < self.cmnd[tau] {
                    tau += 1;
                }
                return (tau, self.cmnd[tau]);
            }
            tau += 1;
        }
        let mut best = lo;
        for t in lo..hi {
            if self.cmnd[t] < self.cmnd[best] {
                best = t;
            }
        }
        (best, self.cmnd[best])
    }

    fn local_min_near(&self, center: usize, radius: usize) -> Option<(usize, f32)> {
        if center < self.tau_min || center + 1 >= self.tau_max {
            return None;
        }
        let lo = center.saturating_sub(radius).max(self.tau_min);
        let hi = (center + radius).min(self.tau_max - 1);
        let mut best = lo;
        for t in lo..=hi {
            if self.cmnd[t] < self.cmnd[best] {
                best = t;
            }
        }
        Some((best, self.cmnd[best]))
    }

    /// 3-frame median smoothing, output delayed by one hop.
    fn smooth(&mut self, raw: RawFrame) -> Option<PitchFrame> {
        self.hist[0] = self.hist[1];
        self.hist[1] = self.hist[2];
        self.hist[2] = raw;
        if self.hist_len < 3 {
            self.hist_len += 1;
            if self.hist_len < 3 {
                return None;
            }
        }
        let [a, b, c] = self.hist;
        let nv = a.voiced as u8 + b.voiced as u8 + c.voiced as u8;
        let voiced = nv >= 2;
        let mut f0 = 0.0;
        if voiced {
            let mut vals = [0.0f32; 3];
            let mut k = 0;
            for fr in [a, b, c] {
                if fr.voiced {
                    vals[k] = fr.f0;
                    k += 1;
                }
            }
            if k == 3 {
                vals.sort_by(|x, y| x.partial_cmp(y).unwrap_or(std::cmp::Ordering::Equal));
                f0 = vals[1];
            } else if b.voiced {
                f0 = b.f0;
            } else {
                f0 = (vals[0] * vals[1]).sqrt();
            }
        }
        Some(PitchFrame { time: b.time, f0, voiced, aperiodicity: b.aper, rms: b.rms, center_log2: 0.0 })
    }
}

/// Offline helper: estimate pitch frames for a whole signal.
pub fn track_all(signal: &[f32], fs: f32) -> Vec<PitchFrame> {
    let mut t = PitchTracker::new(fs);
    let mut out = Vec::new();
    for &x in signal {
        if let Some(f) = t.push(x) {
            out.push(f);
        }
    }
    out
}
