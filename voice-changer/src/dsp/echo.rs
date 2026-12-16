//! How much room echo the microphone picks up, measured live from the voice itself.
//!
//! A microphone across the room (a laptop's) hears every sound again for a fraction of a
//! second. The pitch shifter copies that echo into each new cycle and the woman's voice
//! comes out metallic: measured on real men with a 0.5 s room echo, the quality score fell
//! from about 3.3 to 2.5-2.8 and only 60-75 % of the voiced speech kept a clear woman's
//! pitch (85-91 % without echo). No filter tried here undid it, so the person is told.
//!
//! Method: at the end of words the sound dies away; a close microphone hears it stop at
//! once, a far one hears the room ring on. The time the 1-4 kHz energy takes to fall from
//! 5 to 25 dB under the last peak (T20) is collected over many word endings with enough
//! level above the background; the median, times 3, is a reverberation time.

use super::biquad::Biquad;

const MAX_SAMPLES: usize = 48;

pub struct EchoMeter {
    hp: Biquad,
    lp: Biquad,
    frame_len: usize,
    acc: f32,
    count: usize,
    frame_s: f32,
    floor_db: f32,
    peak_db: f32,
    min_db: f32,
    start: Option<u64>,
    frames: u64,
    samples: Vec<f32>,
    next: usize,
}

impl EchoMeter {
    pub fn new(fs: f32) -> Self {
        let frame_len = ((0.005 * fs) as usize).max(1);
        Self {
            hp: Biquad::highpass(fs, 1000.0, 0.707),
            lp: Biquad::lowpass(fs, 4000.0f32.min(0.45 * fs), 0.707),
            frame_len,
            acc: 0.0,
            count: 0,
            frame_s: frame_len as f32 / fs,
            floor_db: -120.0,
            peak_db: -200.0,
            min_db: -200.0,
            start: None,
            frames: 0,
            samples: Vec::with_capacity(MAX_SAMPLES),
            next: 0,
        }
    }

    #[inline]
    pub fn push(&mut self, x: f32) {
        let y = self.lp.process(self.hp.process(x));
        self.acc += y * y;
        self.count += 1;
        if self.count == self.frame_len {
            let e = 10.0 * (self.acc / self.frame_len as f32).max(1e-14).log10();
            self.acc = 0.0;
            self.count = 0;
            self.frame(e);
        }
    }

    fn frame(&mut self, e: f32) {
        self.frames += 1;
        // Background level: follows quiet moments at once, louder ones slowly (~2 dB/s).
        if e < self.floor_db {
            self.floor_db = e;
        } else {
            self.floor_db += 2.0 * self.frame_s;
        }
        if e > self.peak_db {
            self.peak_db = e;
            self.min_db = e;
            self.start = None;
            return;
        }
        self.min_db = self.min_db.min(e);
        if self.start.is_none() && e < self.peak_db - 5.0 {
            self.start = Some(self.frames);
        }
        if let Some(s) = self.start {
            if e > self.min_db + 6.0 {
                // The voice came back before the sound died away.
                self.reset_to(e);
            } else if e < self.peak_db - 25.0 {
                let t20 = (self.frames - s) as f32 * self.frame_s;
                if self.peak_db - self.floor_db >= 35.0 && (0.01..=0.8).contains(&t20) {
                    if self.samples.len() < MAX_SAMPLES {
                        self.samples.push(t20);
                    } else {
                        self.samples[self.next] = t20;
                    }
                    self.next = (self.next + 1) % MAX_SAMPLES;
                }
                self.reset_to(e);
            }
        } else if e < self.peak_db - 40.0 {
            self.reset_to(e);
        }
    }

    fn reset_to(&mut self, e: f32) {
        self.peak_db = e;
        self.min_db = e;
        self.start = None;
    }

    /// The room's reverberation time as the microphone hears it (seconds) and how many word
    /// endings it rests on; None until 8 have been measured.
    pub fn estimate(&self) -> Option<(f32, usize)> {
        if self.samples.len() < 8 {
            return None;
        }
        let mut v = self.samples.clone();
        v.sort_by(|a, b| a.partial_cmp(b).unwrap());
        Some((3.0 * v[v.len() / 2], v.len()))
    }
}
