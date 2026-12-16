//! A small formant synthesiser that produces a male-like test voice, used by the
//! self-test to measure what the voice chain does (the builder can't listen).

use super::biquad::Biquad;

#[derive(Clone, Copy, Debug)]
pub enum SegKind {
    Voiced,
    Fricative,
    Silence,
}

#[derive(Clone, Copy, Debug)]
pub struct Segment {
    pub dur: f32,
    pub kind: SegKind,
    pub f0: (f32, f32),
    /// Formant frequencies at the start and the end of the segment.
    pub formants: ([f32; 4], [f32; 4]),
}

/// Male vowel formants (Peterson & Barney averages, Hz).
pub const MALE_A: [f32; 4] = [730.0, 1090.0, 2440.0, 3400.0];
pub const MALE_I: [f32; 4] = [270.0, 2290.0, 3010.0, 3500.0];
pub const MALE_U: [f32; 4] = [300.0, 870.0, 2240.0, 3300.0];
pub const MALE_E: [f32; 4] = [530.0, 1840.0, 2480.0, 3500.0];
pub const MALE_O: [f32; 4] = [570.0, 840.0, 2410.0, 3300.0];
const BANDWIDTHS: [f32; 4] = [90.0, 110.0, 170.0, 250.0];

struct Resonator {
    a: f32,
    b: f32,
    c: f32,
    y1: f32,
    y2: f32,
}

impl Resonator {
    fn new() -> Self {
        Self { a: 1.0, b: 0.0, c: 0.0, y1: 0.0, y2: 0.0 }
    }
    fn set(&mut self, fs: f32, f: f32, bw: f32) {
        let r = (-std::f32::consts::PI * bw / fs).exp();
        self.c = -r * r;
        self.b = 2.0 * r * (std::f32::consts::TAU * f / fs).cos();
        self.a = 1.0 - self.b - self.c;
    }
    #[inline]
    fn process(&mut self, x: f32) -> f32 {
        let y = self.a * x + self.b * self.y1 + self.c * self.y2;
        self.y2 = self.y1;
        self.y1 = y;
        y
    }
}

struct Rng(u64);
impl Rng {
    fn uniform(&mut self) -> f32 {
        self.0 ^= self.0 << 13;
        self.0 ^= self.0 >> 7;
        self.0 ^= self.0 << 17;
        ((self.0 >> 40) as f32 / (1u64 << 24) as f32) * 2.0 - 1.0
    }
    fn gauss(&mut self) -> f32 {
        (self.uniform() + self.uniform() + self.uniform() + self.uniform()) * 0.866
    }
}

/// Rosenberg glottal flow for a phase in [0, 1).
fn glottal_flow(phase: f32) -> f32 {
    let op = 0.42;
    let cl = 0.16;
    if phase < op {
        0.5 * (1.0 - (std::f32::consts::PI * phase / op).cos())
    } else if phase < op + cl {
        (std::f32::consts::FRAC_PI_2 * (phase - op) / cl).cos()
    } else {
        0.0
    }
}

pub fn synthesize(fs: f32, segments: &[Segment], seed: u64) -> Vec<f32> {
    let mut rng = Rng(seed | 1);
    let total: usize = segments.iter().map(|s| (s.dur * fs) as usize).sum();
    let mut out = Vec::with_capacity(total);
    let mut res: Vec<Resonator> = (0..4).map(|_| Resonator::new()).collect();
    let mut phase = 0.0f32;
    let mut prev_flow = 0.0f32;
    let mut period_jitter = 1.0f32;
    let mut period_amp = 1.0f32;
    let mut fric_hp = [Biquad::highpass(fs, 3800.0, 0.707), Biquad::highpass(fs, 3800.0, 0.707)];
    let mut fric_pk = Biquad::peaking(fs, 6000.0f32.min(fs * 0.4), 1.5, 8.0);
    let mut env = 0.0f32;
    for seg in segments {
        let n = (seg.dur * fs) as usize;
        for i in 0..n {
            let t = i as f32 / n.max(1) as f32;
            if i % 32 == 0 {
                for k in 0..4 {
                    let f = seg.formants.0[k] + (seg.formants.1[k] - seg.formants.0[k]) * t;
                    res[k].set(fs, f, BANDWIDTHS[k]);
                }
            }
            let (target_env, voiced, fric) = match seg.kind {
                SegKind::Voiced => (1.0, true, false),
                SegKind::Fricative => (1.0, false, true),
                SegKind::Silence => (0.0, false, false),
            };
            env += (target_env - env) * (1.0 / (0.012 * fs));
            let mut x = 0.0;
            if voiced || env > 0.001 {
                let f0 = seg.f0.0 + (seg.f0.1 - seg.f0.0) * t;
                // slight natural vibrato
                let f0 = f0 * (1.0 + 0.006 * (std::f32::consts::TAU * 5.0 * (out.len() as f32 / fs)).sin());
                phase += f0 * period_jitter / fs;
                if phase >= 1.0 {
                    phase -= 1.0;
                    period_jitter = 1.0 + 0.004 * rng.gauss();
                    period_amp = 1.0 + 0.03 * rng.gauss();
                }
                let flow = glottal_flow(phase);
                let dflow = (flow - prev_flow) * fs / f0.max(50.0) * 0.15;
                prev_flow = flow;
                let asp = rng.gauss() * 0.02 * flow;
                if voiced {
                    x = (dflow * period_amp + asp) * env;
                } else {
                    x = asp * env * 0.2;
                }
            }
            let mut y = x;
            for r in res.iter_mut() {
                y = r.process(y);
            }
            if fric {
                let nz = rng.gauss() * 0.06 * env;
                let f0h = fric_hp[0].process(nz);
                let f1h = fric_hp[1].process(f0h);
                let f = fric_pk.process(f1h);
                y += f;
            }
            y += rng.gauss() * 0.0004; // faint background noise
            out.push(y);
        }
    }
    let peak = out.iter().fold(0.0f32, |m, v| m.max(v.abs())).max(1e-6);
    for v in out.iter_mut() {
        *v *= 0.5 / peak;
    }
    out
}

/// A short male "phrase": vowels with pitch movement, a fricative and pauses.
pub fn male_phrase(fs: f32) -> Vec<f32> {
    let segs = [
        Segment { dur: 0.25, kind: SegKind::Silence, f0: (115.0, 115.0), formants: (MALE_A, MALE_A) },
        Segment { dur: 0.60, kind: SegKind::Voiced, f0: (122.0, 108.0), formants: (MALE_A, MALE_A) },
        Segment { dur: 0.12, kind: SegKind::Fricative, f0: (110.0, 110.0), formants: (MALE_I, MALE_I) },
        Segment { dur: 0.55, kind: SegKind::Voiced, f0: (102.0, 140.0), formants: (MALE_I, MALE_E) },
        Segment { dur: 0.20, kind: SegKind::Silence, f0: (115.0, 115.0), formants: (MALE_U, MALE_U) },
        Segment { dur: 0.70, kind: SegKind::Voiced, f0: (118.0, 112.0), formants: (MALE_U, MALE_O) },
        Segment { dur: 0.25, kind: SegKind::Silence, f0: (115.0, 115.0), formants: (MALE_O, MALE_O) },
    ];
    synthesize(fs, &segs, 0x5eed)
}

/// A steady vowel for precise measurements.
pub fn steady_vowel(fs: f32, f0: f32, formants: [f32; 4], secs: f32) -> Vec<f32> {
    let segs = [
        Segment { dur: 0.1, kind: SegKind::Silence, f0: (f0, f0), formants: (formants, formants) },
        Segment { dur: secs, kind: SegKind::Voiced, f0: (f0, f0), formants: (formants, formants) },
        Segment { dur: 0.1, kind: SegKind::Silence, f0: (f0, f0), formants: (formants, formants) },
    ];
    synthesize(fs, &segs, 0xabc)
}
