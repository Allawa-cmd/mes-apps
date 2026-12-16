//! The complete voice chain: clean-up, pitch + formant shift, breathiness,
//! tone shaping, loudness matching, noise gate, A/B switch and limiter.

use std::f32::consts::TAU;

use super::biquad::{db_to_lin, one_pole_coef, Biquad};
use super::pitch::PitchFrame;
use super::denoise::Denoiser;
use super::psola::{ShiftSettings, Shifter};
use super::echo::EchoMeter;
use super::envwarp::EnvWarp;
use super::vocoder::{Vocoder, VocoderTone, FEMALE_LTAS, FM_BANDS, FM_CENTERS};

/// Everything the person can change, as plain numbers.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct VoiceParams {
    /// false = let the original voice through (same delay), for comparing.
    pub active: bool,
    pub pitch_semitones: f32,
    pub formant_ratio: f32,
    /// Breathiness 0..1.
    pub breath: f32,
    /// Intonation range: 1 = unchanged.
    pub expressiveness: f32,
    /// Softness 0..1 (gently tames harsh upper harmonics).
    pub softness: f32,
    /// "Air" above ~7 kHz, in dB.
    pub brightness_db: f32,
    /// Warmth around 260 Hz, in dB: a fuller, more adult voice.
    pub body_db: f32,
    pub input_gain_db: f32,
    pub output_gain_db: f32,
    /// Noise gate threshold; at or below -80 dB the gate is off.
    pub gate_db: f32,
    /// Speaker's measured average pitch (Hz); 0 = follow automatically.
    pub center_hz: f32,
    pub match_loudness: bool,
    /// Bring a quiet (or loud) microphone to a steady speaking level automatically.
    pub auto_gain: bool,
    /// Remove steady background noise (fan, hiss) before transforming the voice.
    pub denoise: bool,
    /// New engine for the classic voice (source-filter resynthesis) instead of PSOLA.
    pub vocoder: bool,
    /// Standard engine: move the resonances with a smooth filter after the PSOLA pitch shift
    /// (false = the old engine, which squeezes grains).
    pub env_warp: bool,
    /// Steer the long-term spectrum towards real women's speech.
    pub female_match: bool,
    /// Share of the timbre scaling for the low band (< 1.3 kHz) and the high band (internal tuning).
    pub band_lo: f32,
    pub band_hi: f32,
}

impl Default for VoiceParams {
    fn default() -> Self {
        Self {
            active: true,
            pitch_semitones: 8.0,
            formant_ratio: 1.16,
            breath: 0.35,
            expressiveness: 1.03,
            softness: 0.45,
            brightness_db: 1.5,
            body_db: 1.0,
            input_gain_db: 0.0,
            output_gain_db: 0.0,
            gate_db: -65.0,
            center_hz: 0.0,
            match_loudness: true,
            auto_gain: true,
            denoise: true,
            vocoder: false,
            female_match: true,
            env_warp: true,
            // Same scaling at all frequencies: adult women are about x1.15 on every resonance
            // (Peterson & Barney); more in the upper band sounds like a child.
            band_lo: 1.0,
            band_hi: 1.0,
        }
    }
}

/// Speaking level the automatic microphone gain aims for (RMS of 10 ms windows).
pub const AGC_TARGET_DB: f32 = -23.0;
/// Most the automatic gain may add / remove.
pub const AGC_MAX_DB: f32 = 36.0;
pub const AGC_MIN_DB: f32 = -12.0;

impl VoiceParams {
    pub fn shift_settings(&self) -> ShiftSettings {
        ShiftSettings {
            pitch_ratio: 2f32.powf(self.pitch_semitones / 12.0),
            formant_ratio: self.formant_ratio,
            expressiveness: self.expressiveness,
            center_hz: self.center_hz,
            band_lo: self.band_lo,
            band_hi: self.band_hi,
            low_formant: 1.0,
        }
    }
}

#[derive(Clone, Copy, Debug, Default)]
pub struct BlockStats {
    /// Microphone peak before the automatic gain (what the mic really delivers).
    pub in_peak: f32,
    pub out_peak: f32,
    pub f0_in: f32,
    pub f0_out: f32,
    pub voiced: bool,
    pub gate_open: bool,
    /// Gain the automatic microphone level currently applies (dB).
    pub agc_db: f32,
    /// Room echo the microphone picks up (reverberation time, s; 0 = not measured yet).
    pub echo_rt60: f32,
    /// Someone is speaking (level clearly above the room's background noise).
    pub speaking: bool,
}

const MAX_BLOCK: usize = 2048;

/// How much of the softness (a tilt applied to voiced sounds only, so consonants keep
/// their crispness) the female-spectrum matching counts as applied to everything.
const TONE_SOFT_WEIGHT: f32 = 0.5;

/// What the tone stage after the resonance filter (body, softness, air, output high-pass)
/// does to each band of the female-spectrum matching, in dB (power average over the
/// third-octave band), for these settings. `soft_weight` is the share of the voiced-only
/// softness to count. The roundness boost on the first harmonic is left out: it shapes the
/// voice quality (a breathier, rounder source, H1 over H2) and the matching, which works
/// on whole bands, would otherwise undo it (measured: H1-H2 +5.6 dB with it counted, +6.4
/// without; real women +6 to +13).
pub fn tone_response(p: &VoiceParams, fs: f32, soft_weight: f32) -> [f32; FM_BANDS] {
    let soft = p.softness.clamp(0.0, 1.0);
    let mut filters = vec![Biquad::highpass(fs, 100.0, 0.707)];
    let body = p.body_db.clamp(-6.0, 8.0);
    if body.abs() >= 0.05 {
        filters.push(Biquad::peaking(fs, 260.0, 0.7, body));
    }
    filters.push(Biquad::high_shelf(fs, 7000.0f32.min(fs * 0.42), p.brightness_db.clamp(-12.0, 12.0)));
    filters.push(Biquad::high_shelf(fs, 2000.0f32.min(fs * 0.4), -9.0 * soft * soft_weight));
    let mut out = [0.0f32; FM_BANDS];
    for (b, &fc) in FM_CENTERS.iter().enumerate() {
        let (mut s, mut n) = (0.0f64, 0usize);
        for k in 0..9 {
            let f = fc * 2f32.powf((k as f32 - 4.0) / 24.0);
            if f >= 0.45 * fs {
                continue;
            }
            let db: f32 = filters.iter().map(|q| q.magnitude_db(fs, f)).sum();
            s += 10f64.powf(db as f64 / 10.0);
            n += 1;
        }
        out[b] = if n > 0 { (10.0 * (s / n as f64).log10()) as f32 } else { 0.0 };
    }
    out
}

/// Breath noise is made in these bands, each following the voice's own level there,
/// so it carries the voice's resonances instead of sounding like a separate hiss.
const BREATH_BANDS: usize = 6;
const BREATH_CENTERS: [f32; BREATH_BANDS] = [1250.0, 1800.0, 2600.0, 3700.0, 5200.0, 7400.0];
const BREATH_Q: f32 = 1.4;
/// Aspiration in breathy female voices sits mostly between 2 and 5 kHz.
const BREATH_WEIGHTS: [f32; BREATH_BANDS] = [0.6, 0.8, 1.0, 1.1, 1.0, 0.8];

pub struct VoiceChain {
    fs: f32,
    shifter: Shifter,
    /// New engine for the classic voice (source-filter resynthesis).
    vocoder: Vocoder,
    /// Which engine ran last (for the readings).
    use_vocoder: bool,
    /// Standard engine: moves the resonances after the PSOLA pitch shift (smooth filter).
    warp: EnvWarp,
    /// The glottal phase of the PSOLA output, delayed like the filtered voice.
    ph_ring: Vec<f32>,
    ph_pos: usize,
    latency: usize,
    hpf_in: Biquad,
    denoiser: Denoiser,
    /// How much room echo the microphone picks up (from word endings).
    echo: EchoMeter,
    dry: Vec<f32>,
    dry_pos: usize,
    // automatic microphone level (also tells speech from the room's background noise)
    p_short: f32,
    noise_floor: f32,
    nf_block_min: f32,
    nf_block_count: usize,
    nf_block_len: usize,
    nf_mins: [f32; 6],
    nf_idx: usize,
    k_nf_up: f32,
    level_db: f32,
    agc_db: f32,
    agc_lin: f32,
    agc_ctr: usize,
    active_updates: u64,
    level_updates: u64,
    settle_updates: u64,
    voice_active: bool,
    k_short: f32,
    k_nf_down: f32,
    k_lvl_fast: f32,
    k_lvl_slow: f32,
    agc_up_fast: f32,
    agc_up_slow: f32,
    agc_down: f32,
    // gate
    gate_open: bool,
    gate_hold: usize,
    gate_gain: f32,
    gate_ring: Vec<f32>,
    gate_pos: usize,
    gate_look: usize,
    // breath (noise shaped band by band like the voice itself)
    rng: u32,
    // two cascaded band-passes per band so strong low harmonics do not leak in
    br_voice: [[Biquad; 2]; BREATH_BANDS],
    br_noise: [[Biquad; 2]; BREATH_BANDS],
    br_env: [f32; BREATH_BANDS],
    br_norm: [f32; BREATH_BANDS],
    br_amp: [f32; BREATH_BANDS],
    k_band_env: f32,
    counter: u64,
    voicing: f32,
    // tone
    hpf_out: Biquad,
    // "roundness": a gentle boost on the new fundamental (female voices have a stronger
    // first harmonic than male ones)
    round_peak: Biquad,
    prev_ph: f32,
    f0_smooth: f32,
    round_f0: f32,
    round_db: f32,
    k_f0: f32,
    soft_shelf: Biquad,
    bright_shelf: Biquad,
    cached_soft: f32,
    cached_bright: f32,
    // "body": warmth in the low mids (an adult voice, not a small one)
    body_peak: Biquad,
    cached_body: f32,
    // loudness match
    ms_in: f32,
    ms_out: f32,
    lm_gain: f32,
    // A/B + limiter
    wet_mix: f32,
    lim_env: f32,
    // coefficients
    k_gain_open: f32,
    k_gain_close: f32,
    k_voicing: f32,
    k_ms: f32,
    k_lm: f32,
    k_lim_rel: f32,
    mix_step: f32,
    // scratch
    buf_a: Vec<f32>,
    buf_y: Vec<f32>,
    buf_ph: Vec<f32>,
    /// Per sample: microphone level (before auto gain) when speaking, 0 otherwise.
    buf_speech: Vec<f32>,
    buf_yt: Vec<f32>,
    buf_pht: Vec<f32>,
}

/// How often (in samples) the automatic level is updated.
const LEVEL_STEP: usize = 32;

impl VoiceChain {
    pub fn new(fs: f32) -> Self {
        // (`PS_LAT` overrides the look-ahead for measurements.)
        let lat = std::env::var("PS_LAT").ok().and_then(|v| v.parse().ok()).unwrap_or(super::psola::DEFAULT_LATENCY_S);
        Self::with_latency(fs, lat)
    }

    pub fn with_latency(fs: f32, latency_s: f64) -> Self {
        let shifter = Shifter::with_latency(fs, latency_s);
        let mut warp = EnvWarp::new(fs);
        // The filter steers its output to real women's spectrum minus what the tone stage
        // after it adds with the default voice, so the finished voice lands on the women's
        // spectrum (other tone settings still change it, as the person asks).
        let tone = tone_response(&VoiceParams::default(), fs, TONE_SOFT_WEIGHT);
        let mut target = FEMALE_LTAS;
        for (t, d) in target.iter_mut().zip(tone.iter()) {
            *t -= d;
        }
        warp.set_target(target);
        let warp_lat = warp.latency();
        // Every engine has the same delay, so switching (or comparing) never jumps in time.
        let vocoder = Vocoder::with_latency_samples(fs, shifter.latency() + warp_lat);
        let latency = shifter.latency() + warp_lat;
        // The noise reduction runs before the shifter and adds its own fixed delay.
        let total_latency = latency + Denoiser::latency();
        let mut br_voice = [[Biquad::identity(); 2]; BREATH_BANDS];
        let mut br_noise = [[Biquad::identity(); 2]; BREATH_BANDS];
        let mut br_norm = [0.0f32; BREATH_BANDS];
        for b in 0..BREATH_BANDS {
            let fc = BREATH_CENTERS[b];
            if fc < fs * 0.42 {
                br_voice[b] = [Biquad::bandpass(fs, fc, BREATH_Q), Biquad::bandpass(fs, fc, BREATH_Q)];
                br_noise[b] = [Biquad::bandpass(fs, fc, BREATH_Q), Biquad::bandpass(fs, fc, BREATH_Q)];
                // Unit-RMS noise after the two band-passes (uniform noise has variance 1/3;
                // the equivalent noise bandwidth of the pair is pi/4 * fc / Q).
                let enbw = std::f32::consts::FRAC_PI_4 * fc / BREATH_Q;
                br_norm[b] = (3.0 * fs / (2.0 * enbw)).sqrt() * BREATH_WEIGHTS[b];


            }
        }
        Self {
            fs,
            shifter,
            vocoder,
            use_vocoder: true,
            warp,
            ph_ring: vec![-1.0; warp_lat.max(1)],
            ph_pos: 0,
            latency: total_latency,
            denoiser: Denoiser::with_rate(fs),
            echo: EchoMeter::new(fs),
            hpf_in: Biquad::highpass(fs, 70.0, 0.707),
            dry: vec![0.0; latency.max(1)],
            dry_pos: 0,
            p_short: 0.0,
            noise_floor: 1e-3,
            nf_block_min: f32::MAX,
            nf_block_count: 0,
            nf_block_len: ((0.25 * fs) as usize / LEVEL_STEP).max(1),
            nf_mins: [f32::MAX; 6],
            nf_idx: 0,
            k_nf_up: one_pole_coef(fs / LEVEL_STEP as f32, 0.03),
            level_db: AGC_TARGET_DB,
            agc_db: 0.0,
            agc_lin: 1.0,
            agc_ctr: 0,
            active_updates: 0,
            level_updates: 0,
            settle_updates: ((0.03 * fs) as usize / LEVEL_STEP) as u64,
            voice_active: false,
            k_short: one_pole_coef(fs, 0.010),
            // per level update (every LEVEL_STEP samples)
            k_nf_down: one_pole_coef(fs / LEVEL_STEP as f32, 0.05),
            k_lvl_fast: one_pole_coef(fs / LEVEL_STEP as f32, 0.08),
            k_lvl_slow: one_pole_coef(fs / LEVEL_STEP as f32, 0.40),
            agc_up_fast: 30.0 * LEVEL_STEP as f32 / fs,
            agc_up_slow: 8.0 * LEVEL_STEP as f32 / fs,
            agc_down: 30.0 * LEVEL_STEP as f32 / fs,
            gate_open: false,
            gate_hold: 0,
            gate_gain: 0.0,
            gate_ring: vec![0.0; total_latency.max(1)],
            gate_pos: 0,
            gate_look: ((0.004 * fs) as usize).min(total_latency.saturating_sub(1)),
            rng: 0x1234_5678,
            br_voice,
            br_noise,
            br_env: [0.0; BREATH_BANDS],
            br_norm,
            br_amp: [0.0; BREATH_BANDS],
            k_band_env: one_pole_coef(fs, 0.008),
            counter: 0,
            voicing: 0.0,
            hpf_out: Biquad::highpass(fs, 100.0, 0.707),
            round_peak: Biquad::identity(),
            prev_ph: -1.0,
            f0_smooth: 190.0,
            round_f0: 0.0,
            round_db: 0.0,
            k_f0: one_pole_coef(fs, 0.02),
            soft_shelf: Biquad::identity(),
            bright_shelf: Biquad::identity(),
            cached_soft: f32::NAN,
            cached_bright: f32::NAN,
            body_peak: Biquad::identity(),
            cached_body: f32::NAN,
            ms_in: 0.0,
            ms_out: 0.0,
            lm_gain: 1.0,
            wet_mix: 1.0,
            lim_env: 0.0,
            k_gain_open: one_pole_coef(fs, 0.002),
            k_gain_close: one_pole_coef(fs, 0.080),
            k_voicing: one_pole_coef(fs, 0.015),
            k_ms: one_pole_coef(fs, 0.300),
            k_lm: one_pole_coef(fs, 0.250),
            k_lim_rel: one_pole_coef(fs, 0.080),
            mix_step: 1.0 / (0.03 * fs),
            buf_a: vec![0.0; MAX_BLOCK],
            buf_y: vec![0.0; MAX_BLOCK],
            buf_ph: vec![0.0; MAX_BLOCK],
            buf_speech: vec![0.0; MAX_BLOCK],
            buf_yt: vec![0.0; MAX_BLOCK],
            buf_pht: vec![0.0; MAX_BLOCK],
        }
    }

    /// Steer the female-spectrum matching as if `reference` were the default voice (for
    /// measuring a candidate tuning; the app always uses the shipped default).
    pub fn set_tone_reference(&mut self, reference: &VoiceParams) {
        let tone = tone_response(reference, self.fs, TONE_SOFT_WEIGHT);
        let mut target = FEMALE_LTAS;
        for (t, d) in target.iter_mut().zip(tone.iter()) {
            *t -= d;
        }
        self.warp.set_target(target);
    }

    /// Start the automatic microphone gain at a known value (e.g. learnt last time).
    pub fn set_initial_gain_db(&mut self, db: f32) {
        self.agc_db = db.clamp(AGC_MIN_DB, AGC_MAX_DB);
        self.level_db = AGC_TARGET_DB - self.agc_db;
        self.agc_lin = db_to_lin(self.agc_db);
    }

    /// Update the background-noise floor, speech detection and automatic gain from the
    /// last 10 ms of microphone level.
    fn update_level(&mut self, auto_gain: bool) {
        let rms = self.p_short.sqrt().max(1e-7);
        // Background noise = the quietest 10 ms seen over the last ~1.5 s (minimum
        // statistics): it follows a louder room within 1.5 s and a quieter one at once.
        // (skip the first 30 ms, while the 10 ms level meter is still rising from zero)
        self.level_updates += 1;
        if self.level_updates > self.settle_updates {
            self.nf_block_min = self.nf_block_min.min(rms);
        }
        self.nf_block_count += 1;
        if self.nf_block_count >= self.nf_block_len {
            self.nf_mins[self.nf_idx] = self.nf_block_min;
            self.nf_idx = (self.nf_idx + 1) % self.nf_mins.len();
            self.nf_block_min = f32::MAX;
            self.nf_block_count = 0;
        }
        let mut m = self.nf_block_min;
        for &v in &self.nf_mins {
            m = m.min(v);
        }
        // The quietest windows sit a little under the average noise level.
        let target = (m * 1.2).clamp(1e-6, 0.2);
        let k = if target < self.noise_floor { self.k_nf_down } else { self.k_nf_up };
        self.noise_floor += (target - self.noise_floor) * k;
        // Speech = clearly (about 9 dB) above the room's background noise.
        self.voice_active = rms > self.noise_floor * 2.8 && rms > 3e-5;
        if self.voice_active {
            let l = 20.0 * rms.log10();
            let fast = self.active_updates < (0.8 * self.fs / LEVEL_STEP as f32) as u64;
            let k = if fast { self.k_lvl_fast } else { self.k_lvl_slow };
            self.level_db += (l - self.level_db) * k;
            self.active_updates += 1;
        }
        let desired = (AGC_TARGET_DB - self.level_db).clamp(AGC_MIN_DB, AGC_MAX_DB);
        if desired > self.agc_db {
            let fast = self.active_updates < (1.5 * self.fs / LEVEL_STEP as f32) as u64;
            let step = if fast { self.agc_up_fast } else { self.agc_up_slow };
            self.agc_db = (self.agc_db + step).min(desired);
        } else {
            self.agc_db = (self.agc_db - self.agc_down).max(desired);
        }
        // Never push a 10 ms window above -6 dBFS.
        let cap = 20.0 * (0.5 / rms).log10();
        if self.agc_db > cap {
            self.agc_db = cap.max(AGC_MIN_DB);
        }
        self.agc_lin = if auto_gain { db_to_lin(self.agc_db) } else { 1.0 };
    }

    /// Delay added by the processing, in samples.
    pub fn latency(&self) -> usize {
        self.latency
    }

    /// Grain samples that came too late to be played (0 when the look-ahead is enough).
    pub fn late_samples(&self) -> u64 {
        self.shifter.late_samples
    }

    /// The speaker's average pitch as followed by the shifter (Hz).
    /// The new engine's female-spectrum correction reached so far (dB per band).
    pub fn female_correction(&self) -> [f32; super::vocoder::FM_BANDS] {
        if self.use_vocoder { self.vocoder.correction() } else { self.warp.correction() }
    }

    pub fn tracked_center_hz(&self) -> f32 {
        if self.use_vocoder { self.vocoder.center_hz() } else { self.shifter.center_hz() }
    }

    /// Pitch frames produced since the last call (oldest first), each with the output
    /// pitch the current settings give it.
    pub fn drain_frames(&mut self, p: &VoiceParams, mut f: impl FnMut(PitchFrame, f32)) {
        let s = p.shift_settings();
        let frames = if self.use_vocoder { &mut self.vocoder.new_frames } else { &mut self.shifter.new_frames };
        for fr in frames.drain(..) {
            let out = if fr.voiced { super::psola::out_f0(fr.f0, fr.center_log2, &s) } else { 0.0 };
            f(fr, out);
        }
    }

    #[inline]
    fn noise(&mut self) -> f32 {
        let mut x = self.rng;
        x ^= x << 13;
        x ^= x >> 17;
        x ^= x << 5;
        self.rng = x;
        (x as f32 / u32::MAX as f32) * 2.0 - 1.0
    }

    /// Retune the "roundness" boost to the current output pitch (up to +8 dB with Douceur).
    fn update_round(&mut self, p: &VoiceParams) {
        let db = 8.0 * p.softness.clamp(0.0, 1.0);
        let f0 = self.f0_smooth.clamp(80.0, 600.0);
        let moved = (f0 / self.round_f0.max(1.0) - 1.0).abs() > 0.02;
        if (db - self.round_db).abs() > 0.05 || moved {
            self.round_db = db;
            self.round_f0 = f0;
            let f = if db.abs() < 0.05 { Biquad::identity() } else { Biquad::peaking(self.fs, f0, 1.3, db) };
            self.round_peak.set_coeffs(&f);
        }
    }

    fn update_tone(&mut self, p: &VoiceParams) {
        let soft = p.softness.clamp(0.0, 1.0);
        if soft != self.cached_soft {
            self.cached_soft = soft;
            // A breathy female source has weaker upper harmonics than a pressed male one:
            // tilt down from 2 kHz (up to -9 dB); the breath fills that region with air.
            let f = Biquad::high_shelf(self.fs, 2000.0f32.min(self.fs * 0.4), -9.0 * soft);
            self.soft_shelf.set_coeffs(&f);
        }
        let body = p.body_db.clamp(-6.0, 8.0);
        if body != self.cached_body {
            self.cached_body = body;
            let f = if body.abs() < 0.05 { Biquad::identity() } else { Biquad::peaking(self.fs, 260.0, 0.7, body) };
            self.body_peak.set_coeffs(&f);
        }
        let bright = p.brightness_db.clamp(-12.0, 12.0);
        if bright != self.cached_bright {
            self.cached_bright = bright;
            let f = Biquad::high_shelf(self.fs, 7000.0f32.min(self.fs * 0.42), bright);
            self.bright_shelf.set_coeffs(&f);
        }
    }

    /// Microphone clean-up only, for the AI voice: automatic level, noise reduction and the
    /// gate (closed = silence, so the AI hears nothing between words). The voice comes out
    /// delayed only by the noise reduction (about 11 ms).
    pub fn process_front(&mut self, input: &[f32], output: &mut [f32], p: &VoiceParams) -> BlockStats {
        let mut stats = BlockStats::default();
        let gin = db_to_lin(p.input_gain_db);
        let gate_on = p.gate_db > -80.0;
        let thr_abs = db_to_lin(p.gate_db);
        let hold_len = (0.20 * self.fs) as usize;
        let denoise = if p.denoise { 1.0 } else { 0.0 };
        for i in 0..input.len().min(output.len()) {
            let v = self.hpf_in.process(input[i] * gin);
            stats.in_peak = stats.in_peak.max(v.abs());
            self.p_short += (v * v - self.p_short) * self.k_short;
            self.agc_ctr += 1;
            if self.agc_ctr >= LEVEL_STEP {
                self.agc_ctr = 0;
                self.update_level(p.auto_gain);
            }
            let sp = if self.voice_active { self.p_short.sqrt() } else { 0.0 };
            stats.speaking |= self.voice_active;
            let a = self.denoiser.process(v * self.agc_lin, self.voice_active, denoise);
            self.echo.push(a);
            // Decided on the undelayed level, so the gate opens a little ahead of the voice.
            if sp > 0.0 && sp > thr_abs {
                self.gate_open = true;
                self.gate_hold = hold_len;
            } else if self.gate_hold > 0 {
                self.gate_hold -= 1;
            } else {
                self.gate_open = false;
            }
            let g_target = if !gate_on || self.gate_open { 1.0 } else { 0.0 };
            let kg = if g_target > self.gate_gain { self.k_gain_open } else { self.k_gain_close };
            self.gate_gain += (g_target - self.gate_gain) * kg;
            let o = a * self.gate_gain;
            let o = if o.is_finite() { o.clamp(-1.0, 1.0) } else { 0.0 };
            output[i] = o;
            stats.out_peak = stats.out_peak.max(o.abs());
        }
        stats.gate_open = self.gate_open || !gate_on;
        stats.agc_db = if p.auto_gain { self.agc_db } else { 0.0 };
        stats.echo_rt60 = self.echo.estimate().map_or(0.0, |(t, _)| t);
        stats
    }

    /// Process a block of mono samples (any length).
    pub fn process(&mut self, input: &[f32], output: &mut [f32], p: &VoiceParams) -> BlockStats {
        let mut stats = BlockStats::default();
        let mut start = 0;
        while start < input.len() {
            let end = (start + MAX_BLOCK).min(input.len());
            let st = self.process_chunk(&input[start..end], &mut output[start..end], p);
            stats.in_peak = stats.in_peak.max(st.in_peak);
            stats.out_peak = stats.out_peak.max(st.out_peak);
            stats.gate_open = st.gate_open;
            stats.speaking |= st.speaking;
            start = end;
        }
        let (f0_in, f0_out, voiced) = if self.use_vocoder {
            (self.vocoder.cur_f0_in, self.vocoder.cur_f0_out, self.vocoder.cur_voiced)
        } else {
            (self.shifter.cur_f0_in, self.shifter.cur_f0_out, self.shifter.cur_voiced)
        };
        stats.f0_in = f0_in;
        stats.f0_out = f0_out;
        stats.voiced = voiced;
        stats.agc_db = if p.auto_gain { self.agc_db } else { 0.0 };
        stats.echo_rt60 = self.echo.estimate().map_or(0.0, |(t, _)| t);
        stats
    }

    fn process_chunk(&mut self, input: &[f32], output: &mut [f32], p: &VoiceParams) -> BlockStats {
        let n = input.len();
        let mut stats = BlockStats::default();
        self.update_tone(p);
        let gin = db_to_lin(p.input_gain_db);
        let gout = db_to_lin(p.output_gain_db);
        let gate_on = p.gate_db > -80.0;
        // Absolute floor of the gate, on the microphone's own level (before auto gain).
        let thr_abs = db_to_lin(p.gate_db);
        let hold_len = (0.15 * self.fs) as usize;
        // breath 0.25 -> noise about 16 dB under the voice in each band; 1.0 -> about 4 dB under.
        // The new engine makes its own breath and tone.
        let voc = p.vocoder;
        let breath_gain = if voc { 0.0 } else { p.breath.clamp(0.0, 1.0) * 0.6 };
        let lm_thr = 0.003f32 * 0.003;

        let mut a = std::mem::take(&mut self.buf_a);
        let mut y = std::mem::take(&mut self.buf_y);
        let mut ph = std::mem::take(&mut self.buf_ph);
        let mut sp = std::mem::take(&mut self.buf_speech);

        for i in 0..n {
            let v = self.hpf_in.process(input[i] * gin);
            stats.in_peak = stats.in_peak.max(v.abs());
            self.p_short += (v * v - self.p_short) * self.k_short;
            self.agc_ctr += 1;
            if self.agc_ctr >= LEVEL_STEP {
                self.agc_ctr = 0;
                self.update_level(p.auto_gain);
            }
            sp[i] = if self.voice_active { self.p_short.sqrt() } else { 0.0 };
            stats.speaking |= self.voice_active;
            let amp = v * self.agc_lin;
            a[i] = self.denoiser.process(amp, self.voice_active, if p.denoise { 1.0 } else { 0.0 });
            self.echo.push(a[i]);
        }

        let settings = p.shift_settings();
        self.use_vocoder = voc;
        if voc {
            let tone = VocoderTone {
                breath: p.breath,
                softness: p.softness,
                brightness_db: p.brightness_db,
                body_db: p.body_db,
                female_match: p.female_match,
            };
            self.vocoder.process(&a[..n], &mut y[..n], &mut ph[..n], &settings, &tone);
        } else {
            // Standard engine: PSOLA raises the pitch only (the real waveform of the voice is
            // kept), then the resonance filter moves the resonances. Old engine: PSOLA also
            // moves them by squeezing its grains, and the filter only delays.
            let mut yt = std::mem::take(&mut self.buf_yt);
            let mut pht = std::mem::take(&mut self.buf_pht);
            let mut s2 = settings;
            if p.env_warp {
                s2.formant_ratio = 1.0;
                s2.low_formant = low_formant_for(p.formant_ratio);
            }
            self.shifter.process(&a[..n], &mut yt[..n], &mut pht[..n], &s2);
            let (ratio, matching) = if p.env_warp { (p.formant_ratio, p.female_match) } else { (1.0, false) };
            self.warp.process(&yt[..n], &mut y[..n], ratio, p.band_lo, p.band_hi, matching);
            let len = self.ph_ring.len();
            for i in 0..n {
                ph[i] = self.ph_ring[self.ph_pos];
                self.ph_ring[self.ph_pos] = pht[i];
                self.ph_pos = (self.ph_pos + 1) % len;
            }
            self.buf_yt = yt;
            self.buf_pht = pht;
        }

        let target_mix = if p.active { 1.0 } else { 0.0 };
        for i in 0..n {
            // Original voice, delayed like the processed one.
            let d = self.dry[self.dry_pos];
            self.dry[self.dry_pos] = a[i];
            self.dry_pos += 1;
            if self.dry_pos >= self.dry.len() {
                self.dry_pos = 0;
            }

            // Noise gate decided on the undelayed input (a few ms of look-ahead): open while
            // the voice stands clearly above the room's background noise.
            if sp[i] > 0.0 && sp[i] > thr_abs {
                self.gate_open = true;
                self.gate_hold = hold_len;
            } else if self.gate_hold > 0 {
                self.gate_hold -= 1;
            } else {
                self.gate_open = false;
            }
            let g_target = if !gate_on || self.gate_open { 1.0 } else { 0.03 };
            let kg = if g_target > self.gate_gain { self.k_gain_open } else { self.k_gain_close };
            self.gate_gain += (g_target - self.gate_gain) * kg;
            // The gate value decided `gate_look` samples after the one being played.
            let len = self.gate_ring.len();
            self.gate_ring[self.gate_pos] = self.gate_gain;
            let read = (self.gate_pos + self.gate_look + 1) % len;
            let g_gate = self.gate_ring[read];
            self.gate_pos = (self.gate_pos + 1) % len;

            // Breath: noise shaped band by band like the voice, pulsing with each cycle.
            let mut s = y[i];
            // Follow the new pitch from the synthesis phase, for the "roundness" filter.
            if ph[i] >= 0.0 && self.prev_ph >= 0.0 {
                let mut d = ph[i] - self.prev_ph;
                if d < 0.0 {
                    d += 1.0;
                }
                let f = d * self.fs;
                if f > 60.0 && f < 800.0 {
                    self.f0_smooth += (f - self.f0_smooth) * self.k_f0;
                }
            }
            self.prev_ph = ph[i];
            if self.counter % 64 == 0 {
                self.update_round(p);
            }
            let voiced_now = if ph[i] >= 0.0 { 1.0 } else { 0.0 };
            self.voicing += (voiced_now - self.voicing) * self.k_voicing;
            if breath_gain > 0.0 {
                if self.counter % 8 == 0 {
                    for b in 0..BREATH_BANDS {
                        self.br_amp[b] = self.br_env[b].sqrt() * self.br_norm[b];
                    }
                }
                let nz = self.noise();
                let mut shaped = 0.0f32;
                for b in 0..BREATH_BANDS {
                    let v1 = self.br_voice[b][0].process(s);
                    let vb = self.br_voice[b][1].process(v1);
                    self.br_env[b] += (vb * vb - self.br_env[b]) * self.k_band_env;
                    let n1 = self.br_noise[b][0].process(nz);
                    shaped += self.br_noise[b][1].process(n1) * self.br_amp[b];
                }
                // Aspiration is strongest while the vocal folds are open, weakest at closure.
                let m = if ph[i] >= 0.0 { 0.35 + 0.65 * (0.5 - 0.5 * (TAU * ph[i]).cos()) } else { 0.5 };
                s += shaped * self.voicing * m * breath_gain;
            }

            // Tone.
            let s = if voc { s } else { self.body_peak.process(self.round_peak.process(s)) };
            // The softer source only concerns the voiced sounds: consonants such as "s"
            // and "ch" keep their crispness.
            let h = self.hpf_out.process(s);
            let soft = self.soft_shelf.process(h);
            let z = if voc { h } else { self.bright_shelf.process(h + (soft - h) * self.voicing) };

            // Keep the same loudness as the original voice.
            self.ms_in += (d * d - self.ms_in) * self.k_ms;
            self.ms_out += (z * z - self.ms_out) * self.k_ms;
            if self.ms_in > lm_thr && self.ms_out > 1e-10 {
                let target = (self.ms_in / self.ms_out).sqrt().clamp(0.5, 2.0);
                self.lm_gain += (target - self.lm_gain) * self.k_lm;
            }
            let wet = if p.match_loudness { z * self.lm_gain } else { z };

            // A/B crossfade.
            if self.wet_mix < target_mix {
                self.wet_mix = (self.wet_mix + self.mix_step).min(1.0);
            } else if self.wet_mix > target_mix {
                self.wet_mix = (self.wet_mix - self.mix_step).max(0.0);
            }
            let mut o = (wet * self.wet_mix + d * (1.0 - self.wet_mix)) * g_gate * gout;

            // Peak limiter + soft clip.
            let pk = o.abs();
            if pk > self.lim_env {
                self.lim_env = pk;
            } else {
                self.lim_env += (pk - self.lim_env) * self.k_lim_rel;
            }
            if self.lim_env > 0.89 {
                o *= 0.89 / self.lim_env;
            }
            if o.abs() > 0.95 {
                o = o.signum() * (0.95 + 0.05 * ((o.abs() - 0.95) / 0.05).tanh());
            }
            if !o.is_finite() {
                o = 0.0;
            }
            output[i] = o;
            self.counter = self.counter.wrapping_add(1);
            stats.out_peak = stats.out_peak.max(o.abs());
        }
        stats.gate_open = self.gate_open || !gate_on;

        self.buf_a = a;
        self.buf_y = y;
        self.buf_ph = ph;
        self.buf_speech = sp;
        stats
    }
}

/// Process a whole recording, removing the processing delay so the result lines up
/// with the original. `progress` receives values 0..1.
pub fn process_offline(signal: &[f32], fs: f32, p: &VoiceParams, mut progress: impl FnMut(f32) -> bool) -> Option<Vec<f32>> {
    let mut chain = VoiceChain::new(fs);
    let lat = chain.latency();
    let total = signal.len() + lat;
    let mut out = vec![0.0f32; total];
    let block = 1024;
    let mut inbuf = vec![0.0f32; block];
    let mut pos = 0;
    while pos < total {
        let n = block.min(total - pos);
        for i in 0..n {
            inbuf[i] = if pos + i < signal.len() { signal[pos + i] } else { 0.0 };
        }
        chain.process(&inbuf[..n], &mut out[pos..pos + n], p);
        pos += n;
        if pos % (block * 32) == 0 && !progress(pos as f32 / total as f32) {
            return None;
        }
    }
    progress(1.0);
    out.drain(..lat);
    Some(out)
}

/// How much the standard engine's shifter moves the first resonance for a "Timbre" value.
/// Real women's first resonance sits proportionally higher above a man's than their second
/// and third (measured on men and women saying the same sentences: F1 x1.33, F2 and F3
/// x1.14), so F1 moves more than the rest. (`PS_LOWK` overrides the factor for tests.)
pub fn low_formant_for(timbre: f32) -> f32 {
    static K: std::sync::OnceLock<f32> = std::sync::OnceLock::new();
    let k = *K.get_or_init(|| std::env::var("PS_LOWK").ok().and_then(|v| v.parse::<f32>().ok()).unwrap_or(LOW_FORMANT_K));
    1.0 + k * (timbre - 1.0)
}

/// F1 shift = 1 + LOW_FORMANT_K x (Timbre - 1).
const LOW_FORMANT_K: f32 = 1.8;
