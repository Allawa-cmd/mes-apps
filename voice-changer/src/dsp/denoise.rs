//! Real-time background-noise reduction: short-time spectrum (512-point frames, half
//! overlap, square-root Hann windows), a noise estimate learnt while nobody speaks, and a
//! Wiener gain with a "decision-directed" SNR estimate (Ephraim & Malah) and a gain floor,
//! which removes steady hiss and hum without the warbling "musical noise" of plain
//! spectral subtraction. Fixed delay of `latency()` samples, also when turned off.

use std::sync::Arc;

use rustfft::num_complex::Complex32;
use rustfft::{Fft, FftPlanner};

const N: usize = 512;
const HOP: usize = N / 2;
const BINS: usize = N / 2 + 1;

pub struct Wiener {
    fft: Arc<dyn Fft<f32>>,
    ifft: Arc<dyn Fft<f32>>,
    window: Vec<f32>,
    inbuf: Vec<f32>,
    ola: Vec<f32>,
    pending: Vec<f32>,
    pending_pos: usize,
    count: usize,
    spec: Vec<Complex32>,
    scratch: Vec<Complex32>,
    noise: Vec<f32>,
    prev_gain: Vec<f32>,
    prev_pow: Vec<f32>,
    gains: Vec<f32>,
    frames: u64,
    speech_in_hop: bool,
}

impl Default for Wiener {
    fn default() -> Self {
        Self::new()
    }
}

impl Wiener {
    pub fn new() -> Self {
        let mut planner = FftPlanner::<f32>::new();
        let fft = planner.plan_fft_forward(N);
        let ifft = planner.plan_fft_inverse(N);
        let scratch_len = fft.get_inplace_scratch_len().max(ifft.get_inplace_scratch_len());
        let window = (0..N)
            .map(|i| (0.5 - 0.5 * (std::f32::consts::TAU * i as f32 / N as f32).cos()).sqrt())
            .collect();
        Self {
            fft,
            ifft,
            window,
            inbuf: vec![0.0; N],
            ola: vec![0.0; N],
            pending: vec![0.0; HOP],
            pending_pos: HOP,
            count: 0,
            spec: vec![Complex32::new(0.0, 0.0); N],
            scratch: vec![Complex32::new(0.0, 0.0); scratch_len],
            noise: vec![0.0; BINS],
            prev_gain: vec![1.0; BINS],
            prev_pow: vec![0.0; BINS],
            gains: vec![1.0; BINS],
            frames: 0,
            speech_in_hop: false,
        }
    }

    /// Delay between a sample going in and coming out.
    pub fn latency() -> usize {
        N - 1
    }

    /// One sample in, one sample out. `speaking` (from the level detector) stops the noise
    /// estimate from learning the voice; `amount` 0 = off, 1 = full reduction.
    #[inline]
    pub fn process(&mut self, x: f32, speaking: bool, amount: f32) -> f32 {
        // Input history (shift-free: the newest HOP samples are appended at a frame).
        self.inbuf[N - HOP + self.count] = x;
        self.speech_in_hop |= speaking;
        self.count += 1;
        if self.count == HOP {
            self.count = 0;
            self.frame(amount);
            self.inbuf.copy_within(HOP.., 0);
        }
        let y = if self.pending_pos < HOP { self.pending[self.pending_pos] } else { 0.0 };
        self.pending_pos += 1;
        y
    }

    fn frame(&mut self, amount: f32) {
        for i in 0..N {
            self.spec[i] = Complex32::new(self.inbuf[i] * self.window[i], 0.0);
        }
        self.fft.process_with_scratch(&mut self.spec, &mut self.scratch);

        let learn_fast = self.frames < 12;
        let speech = self.speech_in_hop;
        self.speech_in_hop = false;
        for k in 0..BINS {
            let p = self.spec[k].norm_sqr();
            let n = &mut self.noise[k];
            if self.frames == 0 {
                // If someone is already talking, don't take the voice for noise.
                *n = if speech { 0.05 * p } else { p };
            } else if learn_fast && !speech {
                *n = 0.75 * *n + 0.25 * p;
            } else if !speech {
                *n = 0.92 * *n + 0.08 * p;
            } else if p < *n {
                // Even while speaking, quieter-than-noise bins pull the estimate down.
                *n = 0.85 * *n + 0.15 * p;
            }
            let noise = n.max(1e-12);
            let gamma = p / noise;
            let xi = 0.98 * self.prev_gain[k] * self.prev_gain[k] * self.prev_pow[k] / noise + 0.02 * (gamma - 1.0).max(0.0);
            let g = (xi / (1.0 + xi)).max(0.16);
            self.prev_gain[k] = g;
            self.prev_pow[k] = p;
            self.gains[k] = g;
        }
        self.frames += 1;
        // Light smoothing across frequency, then blend with "off".
        let mut prev = self.gains[0];
        for k in 0..BINS {
            let next = if k + 1 < BINS { self.gains[k + 1] } else { self.gains[k] };
            let cur = self.gains[k];
            let g = 0.25 * prev + 0.5 * cur + 0.25 * next;
            prev = cur;
            let g = 1.0 - amount.clamp(0.0, 1.0) * (1.0 - g);
            self.spec[k] *= g;
            if k > 0 && k < N / 2 {
                self.spec[N - k] *= g;
            }
        }
        self.ifft.process_with_scratch(&mut self.spec, &mut self.scratch);

        let scale = 1.0 / N as f32;
        for i in 0..N {
            self.ola[i] += self.spec[i].re * scale * self.window[i];
        }
        // The first half is now complete.
        self.pending.copy_from_slice(&self.ola[..HOP]);
        self.pending_pos = 0;
        self.ola.copy_within(HOP.., 0);
        for v in self.ola[N - HOP..].iter_mut() {
            *v = 0.0;
        }
    }
}

/// RNNoise works on 10 ms frames at 48 kHz; its output is one frame late, and collecting
/// a frame takes another: 20 ms in all.
const RNN_FRAME: usize = nnnoiseless::DenoiseState::FRAME_SIZE;
const DELAY: usize = 2 * RNN_FRAME;

/// Background-noise removal before the voice is changed. At 48 kHz it is RNNoise (Valin
/// 2018, a small recurrent network trained on real speech and real noises; the pure-Rust
/// port nnnoiseless, BSD-3-Clause), which removes room noise, fans and keyboards where the
/// spectral filter above barely helped (measured on a quiet microphone with room noise:
/// that filter left the sound-quality score where it was). Other rates use that filter.
/// Either way the delay is the same `latency()` samples, also when turned off.
pub struct Denoiser {
    rnn: Option<RnnStage>,
    wiener: Wiener,
    /// Pads the spectral filter's delay up to `DELAY`.
    pad: Vec<f32>,
    pad_pos: usize,
}

struct RnnStage {
    st: Box<nnnoiseless::DenoiseState<'static>>,
    /// The frame being collected (16-bit scale, as RNNoise expects).
    inbuf: Vec<f32>,
    count: usize,
    /// The last frame RNNoise gave back, and the original frame it matches (for "off").
    out: Vec<f32>,
    dry: Vec<f32>,
    prev_in: Vec<f32>,
    pos: usize,
    frame: Vec<f32>,
    scaled: Vec<f32>,
}

impl Default for Denoiser {
    fn default() -> Self {
        Self::with_rate(48_000.0)
    }
}

impl Denoiser {
    pub fn with_rate(fs: f32) -> Self {
        // (`VX_WIENER=1` keeps the old spectral filter, for comparisons.)
        let use_rnn = (fs - 48_000.0).abs() < 1.0 && std::env::var("VX_WIENER").map_or(true, |v| v != "1");
        let rnn = use_rnn.then(|| RnnStage {
            st: nnnoiseless::DenoiseState::new(),
            inbuf: vec![0.0; RNN_FRAME],
            count: 0,
            out: vec![0.0; RNN_FRAME],
            dry: vec![0.0; RNN_FRAME],
            prev_in: vec![0.0; RNN_FRAME],
            pos: 0,
            frame: vec![0.0; RNN_FRAME],
            scaled: vec![0.0; RNN_FRAME],
        });
        Self {
            rnn,
            wiener: Wiener::new(),
            pad: vec![0.0; DELAY - Wiener::latency()],
            pad_pos: 0,
        }
    }

    /// Delay between a sample going in and coming out.
    pub fn latency() -> usize {
        DELAY
    }


    /// One sample in, one sample out. `speaking` (from the level detector) only matters to
    /// the spectral filter; `amount` 0 = off (only delayed), 1 = full reduction.
    #[inline]
    pub fn process(&mut self, x: f32, speaking: bool, amount: f32) -> f32 {
        let amount = amount.clamp(0.0, 1.0);
        match self.rnn.as_mut() {
            Some(r) => {
                r.inbuf[r.count] = x;
                r.count += 1;
                let y = r.dry[r.pos] + amount * (r.out[r.pos] - r.dry[r.pos]);
                r.pos += 1;
                if r.count == RNN_FRAME {
                    for (s, v) in r.scaled.iter_mut().zip(r.inbuf.iter()) {
                        *s = v * 32768.0;
                    }
                    r.st.process_frame(&mut r.frame, &r.scaled);
                    for (o, v) in r.out.iter_mut().zip(r.frame.iter()) {
                        *o = v / 32768.0;
                    }
                    // RNNoise's output belongs to the frame before this one.
                    std::mem::swap(&mut r.dry, &mut r.prev_in);
                    r.prev_in.copy_from_slice(&r.inbuf);
                    r.count = 0;
                    r.pos = 0;
                }
                y
            }
            None => {
                let w = self.wiener.process(x, speaking, amount);
                let y = self.pad[self.pad_pos];
                self.pad[self.pad_pos] = w;
                self.pad_pos = (self.pad_pos + 1) % self.pad.len();
                y
            }
        }
    }
}
