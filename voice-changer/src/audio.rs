//! Live audio: microphone -> voice chain -> main output (speakers, headset or a
//! virtual cable for Discord) and an optional "hear yourself" output, plus WAV
//! recording and playback of processed files.
//!
//! The voice is processed in the microphone callback; each output pulls from its own
//! lock-free ring buffer through a small adaptive resampler, so devices running at
//! different rates or drifting clocks never crackle or build up delay.

use std::collections::VecDeque;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use cpal::traits::{DeviceTrait, HostTrait, StreamTrait};
use cpal::{FromSample, Sample, SampleFormat, SizedSample};
use rtrb::{Consumer, Producer, RingBuffer};

use crate::ai_live::{AiSlot, AiStream, LiveShape, StreamResampler};
use crate::rvc::{RvcShape, RvcSlot, RvcStream};
use crate::dsp::pitch::{PitchFrame, PitchTracker};
use crate::dsp::voice::{VoiceChain, VoiceParams};

/// f32 stored in an atomic.
#[derive(Default)]
pub struct AtomicF32(AtomicU32);

impl AtomicF32 {
    pub fn new(v: f32) -> Self {
        Self(AtomicU32::new(v.to_bits()))
    }
    pub fn load(&self) -> f32 {
        f32::from_bits(self.0.load(Ordering::Relaxed))
    }
    pub fn store(&self, v: f32) {
        self.0.store(v.to_bits(), Ordering::Relaxed)
    }
}

/// Settings shared with the audio thread (read without blocking).
pub struct SharedParams {
    params: Mutex<VoiceParams>,
    version: AtomicU64,
}

impl SharedParams {
    pub fn new(p: VoiceParams) -> Self {
        Self { params: Mutex::new(p), version: AtomicU64::new(1) }
    }
    pub fn set(&self, p: VoiceParams) {
        if let Ok(mut g) = self.params.lock() {
            if *g != p {
                *g = p;
                self.version.fetch_add(1, Ordering::Release);
            }
        }
    }
}

/// Live readings for the window.
#[derive(Default)]
pub struct Telemetry {
    pub in_peak: AtomicF32,
    pub out_peak: AtomicF32,
    pub f0_in: AtomicF32,
    pub f0_out: AtomicF32,
    pub voiced: AtomicBool,
    pub gate_open: AtomicBool,
    pub center_hz: AtomicF32,
    pub underruns: AtomicU64,
    pub overruns: AtomicU64,
    pub failed: AtomicBool,
    pub error: Mutex<Option<String>>,
    /// Gain the automatic microphone level applies (dB).
    pub agc_db: AtomicF32,
    /// Room echo the microphone picks up (s; 0 = not measured yet).
    pub echo_rt60: AtomicF32,
    /// The voice is clearly above the background noise right now.
    pub speaking: AtomicBool,
    /// The microphone has delivered nothing but exact digital silence for a while
    /// (a virtual microphone whose program is not running, a muted device...).
    pub input_dead: AtomicBool,
    /// Number of microphone callbacks received.
    pub callbacks: AtomicU64,
    /// The microphone has delivered at least one non-silent sample since the start.
    pub ever_sound: AtomicBool,
    /// Short glitches reported by Windows (a late or skipped audio packet). Harmless:
    /// the stream keeps running, so they are only counted.
    pub glitches: AtomicU64,
    /// The device asked for the stream to be rebuilt (its format changed...).
    pub needs_restart: AtomicBool,
    /// AI voice: computing time of the last step (ms) and pieces that came too late.
    pub ai_step_ms: AtomicF32,
    pub ai_late: AtomicU64,
}

/// One pitch measurement for the graph and the calibration.
#[derive(Clone, Copy, Debug, Default)]
pub struct UiFrame {
    pub f0_in: f32,
    pub f0_out: f32,
    pub voiced: bool,
    #[allow(dead_code)]
    pub rms: f32,
}

#[derive(Clone, Debug)]
pub struct DeviceInfo {
    pub id: String,
    pub name: String,
    pub is_default: bool,
}

fn device_name(d: &cpal::Device) -> String {
    match d.description() {
        Ok(desc) => desc.name().to_string(),
        Err(_) => "Périphérique inconnu".to_string(),
    }
}

fn device_id(d: &cpal::Device) -> String {
    d.id().map(|i| i.to_string()).unwrap_or_else(|_| device_name(d))
}

pub fn list_inputs() -> Vec<DeviceInfo> {
    let host = cpal::default_host();
    let default_id = host.default_input_device().map(|d| device_id(&d));
    let mut out = Vec::new();
    if let Ok(devs) = host.input_devices() {
        for d in devs {
            let id = device_id(&d);
            out.push(DeviceInfo { is_default: Some(&id) == default_id.as_ref(), name: device_name(&d), id });
        }
    }
    out
}

pub fn list_outputs() -> Vec<DeviceInfo> {
    let host = cpal::default_host();
    let default_id = host.default_output_device().map(|d| device_id(&d));
    let mut out = Vec::new();
    if let Ok(devs) = host.output_devices() {
        for d in devs {
            let id = device_id(&d);
            out.push(DeviceInfo { is_default: Some(&id) == default_id.as_ref(), name: device_name(&d), id });
        }
    }
    out
}

/// Does this output look like a virtual cable that other apps can use as a microphone?
pub fn is_virtual_cable(name: &str) -> bool {
    let n = name.to_lowercase();
    n.contains("cable") || n.contains("voicemeeter") || n.contains("virtual") || n.contains("vb-audio")
}

fn find_input(id: Option<&str>) -> Option<cpal::Device> {
    let host = cpal::default_host();
    if let Some(id) = id {
        if let Ok(devs) = host.input_devices() {
            for d in devs {
                if device_id(&d) == id {
                    return Some(d);
                }
            }
        }
    }
    // "Windows' default microphone" set to the virtual cable (to send the new voice to every
    // app) must not become VoixElle's own microphone: it would hear itself in a loop.
    let def = host.default_input_device()?;
    if is_virtual_cable(&device_name(&def)) {
        if let Ok(devs) = host.input_devices() {
            for d in devs {
                if !is_virtual_cable(&device_name(&d)) {
                    return Some(d);
                }
            }
        }
    }
    Some(def)
}

fn find_output(id: Option<&str>) -> Option<cpal::Device> {
    let host = cpal::default_host();
    if let Some(id) = id {
        if let Ok(devs) = host.output_devices() {
            for d in devs {
                if device_id(&d) == id {
                    return Some(d);
                }
            }
        }
    }
    host.default_output_device()
}

#[derive(Clone, Debug)]
pub struct EngineConfig {
    pub input_id: Option<String>,
    pub output_id: Option<String>,
    /// Second output so the person hears the voice while the main output goes to Discord.
    pub monitor_id: Option<String>,
    pub monitor_enabled: bool,
    /// Safety buffer for each output, in milliseconds.
    pub buffer_ms: f32,
    /// Automatic microphone gain to start from (learnt last time), in dB.
    pub initial_gain_db: f32,
    /// The AI voice (loaded networks and voice) and how to cut the sound, instead of the
    /// classic voice changer.
    pub ai: Option<(AiSlot, LiveShape)>,
    /// The neural voice (RVC), instead of the classic voice changer and the AI voice.
    pub rvc: Option<RvcLive>,
}

/// The neural voice (RVC) for the live engine: loaded networks, how to cut the sound, which
/// recorded voice and at what pitch.
#[derive(Clone, Debug)]
pub struct RvcLive {
    pub slot: RvcSlot,
    pub shape: RvcShape,
    pub sid: i64,
    pub target_hz: f32,
    /// The speaker's calibrated average pitch (0 = followed automatically).
    pub center_hz: f32,
}

#[derive(Clone, Debug, Default)]
pub struct EngineInfo {
    pub input_id: String,
    pub input_name: String,
    pub output_name: String,
    pub monitor_name: Option<String>,
    pub sample_rate: u32,
    /// Approximate total delay (processing + buffers), in ms.
    pub latency_ms: f32,
}

/// The recording tap: the mic callback pushes processed samples here when set.
pub type RecorderSlot = Arc<Mutex<Option<Producer<f32>>>>;

pub struct Engine {
    _input: cpal::Stream,
    _outputs: Vec<cpal::Stream>,
    pub info: EngineInfo,
    pub frames: Consumer<UiFrame>,
    pub telemetry: Arc<Telemetry>,
    recorder: RecorderSlot,
    /// Declared after the streams so the worker stops once nothing feeds it any more.
    _ai: Option<AiWorkerGuard>,
}

struct InputProcessor {
    chain: VoiceChain,
    params: VoiceParams,
    seen_version: u64,
    shared: Arc<SharedParams>,
    mono: Vec<f32>,
    out: Vec<f32>,
    outputs: Vec<Producer<f32>>,
    frames: Option<Producer<UiFrame>>,
    /// AI voice: the cleaned microphone sound goes to the AI worker instead of the outputs.
    ai_tx: Option<Producer<f32>>,
    telemetry: Arc<Telemetry>,
    recorder: RecorderSlot,
    /// Consecutive frames of exact digital silence, and how many make a "dead" microphone.
    zero_run: u64,
    dead_after: u64,
}

impl InputProcessor {
    fn handle<T>(&mut self, data: &[T], channels: usize)
    where
        T: Sample + Copy,
        f32: FromSample<T>,
    {
        self.telemetry.callbacks.fetch_add(1, Ordering::Relaxed);
        let frames = data.len() / channels.max(1);
        let mut start = 0;
        while start < frames {
            let n = (frames - start).min(self.mono.len());
            let mut all_zero = true;
            for f in 0..n {
                let base = (start + f) * channels;
                let mut s = 0.0f32;
                for c in 0..channels {
                    s += f32::from_sample_(data[base + c]);
                }
                all_zero &= s == 0.0;
                self.mono[f] = s / channels as f32;
            }
            // A real microphone always picks up a little noise; exact zeros for a while
            // mean the device delivers nothing (e.g. NVIDIA Broadcast not running).
            if all_zero {
                self.zero_run += n as u64;
            } else {
                self.zero_run = 0;
                self.telemetry.ever_sound.store(true, Ordering::Relaxed);
            }
            self.telemetry.input_dead.store(self.zero_run > self.dead_after, Ordering::Relaxed);
            self.process_mono(n);
            start += n;
        }
    }

    fn process_mono(&mut self, n: usize) {
        let v = self.shared.version.load(Ordering::Acquire);
        if v != self.seen_version {
            if let Ok(g) = self.shared.params.try_lock() {
                self.params = *g;
                self.seen_version = v;
            }
        }
        if let Some(tx) = self.ai_tx.as_mut() {
            // AI voice: clean the microphone sound (level, noise, gate) and hand it over.
            let stats = self.chain.process_front(&self.mono[..n], &mut self.out[..n], &self.params);
            let (_, rest) = tx.push_partial_slice(&self.out[..n]);
            if !rest.is_empty() {
                self.telemetry.overruns.fetch_add(1, Ordering::Relaxed);
            }
            let t = &self.telemetry;
            t.in_peak.store(t.in_peak.load().max(stats.in_peak));
            t.gate_open.store(stats.gate_open, Ordering::Relaxed);
            t.agc_db.store(stats.agc_db);
            t.echo_rt60.store(stats.echo_rt60);
            t.speaking.store(stats.speaking, Ordering::Relaxed);
            return;
        }
        let stats = self.chain.process(&self.mono[..n], &mut self.out[..n], &self.params);
        for prod in self.outputs.iter_mut() {
            let (_, rest) = prod.push_partial_slice(&self.out[..n]);
            if !rest.is_empty() {
                self.telemetry.overruns.fetch_add(1, Ordering::Relaxed);
            }
        }
        if let Ok(mut g) = self.recorder.try_lock() {
            if let Some(p) = g.as_mut() {
                let _ = p.push_partial_slice(&self.out[..n]);
            }
        }
        let t = &self.telemetry;
        t.in_peak.store(t.in_peak.load().max(stats.in_peak));
        t.out_peak.store(t.out_peak.load().max(stats.out_peak));
        t.f0_in.store(stats.f0_in);
        t.f0_out.store(stats.f0_out);
        t.voiced.store(stats.voiced, Ordering::Relaxed);
        t.gate_open.store(stats.gate_open, Ordering::Relaxed);
        t.agc_db.store(stats.agc_db);
        t.echo_rt60.store(stats.echo_rt60);
        t.speaking.store(stats.speaking, Ordering::Relaxed);
        t.center_hz.store(self.chain.tracked_center_hz());
        if let Some(frames) = self.frames.as_mut() {
            self.chain.drain_frames(&self.params, |fr, out| {
                let _ = frames.push(UiFrame { f0_in: if fr.voiced { fr.f0 } else { 0.0 }, f0_out: out, voiced: fr.voiced, rms: fr.rms });
            });
        }
    }
}

/// Stops the AI worker when the engine goes away.
struct AiWorkerGuard {
    stop: Arc<AtomicBool>,
    handle: Option<std::thread::JoinHandle<()>>,
}

impl Drop for AiWorkerGuard {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::Relaxed);
        if let Some(h) = self.handle.take() {
            let _ = h.join();
        }
    }
}

fn one_pole(fs: f32, tau_s: f32) -> f32 {
    1.0 - (-1.0 / (tau_s * fs)).exp()
}

/// Turns the cleaned microphone sound into the AI voice, away from the audio callbacks
/// (the networks run on the graphics card), and hands the result to the outputs at the
/// pace the microphone delivers, so they are fed as smoothly as with the classic voice.
struct AiWorker {
    rx: Consumer<f32>,
    outputs: Vec<Producer<f32>>,
    frames: Producer<UiFrame>,
    recorder: RecorderSlot,
    telemetry: Arc<Telemetry>,
    shared: Arc<SharedParams>,
    slot: AiSlot,
    shape: LiveShape,
    voc_hop: usize,
    stop: Arc<AtomicBool>,
    fs: f32,
}

impl AiWorker {
    /// Sound held back before the first output (device samples): the longest wait for a
    /// converted piece plus the resampling filters and one microphone packet.
    fn prefill(shape: LiveShape, voc_hop: usize, fs: f32) -> usize {
        let down = StreamResampler::new(fs, 16_000.0);
        let up = StreamResampler::new(16_000.0, fs);
        let ratio = fs as f64 / 16_000.0;
        ((shape.delay_samples(voc_hop) as f64 + down.delay()) * ratio + up.delay() + 0.012 * fs as f64) as usize
    }

    fn run(mut self) {
        let fs16 = 16_000.0f32;
        let mut stream = AiStream::new(self.shape, self.voc_hop);
        let mut down = StreamResampler::new(self.fs, fs16);
        let mut up = StreamResampler::new(fs16, self.fs);
        let prefill = Self::prefill(self.shape, self.voc_hop, self.fs);
        let excess = (2.0 * (self.shape.chunk * crate::ai::HOP) as f32 * self.fs / fs16) as usize + (0.05 * self.fs) as usize;
        let mut fifo: VecDeque<f32> = VecDeque::with_capacity(prefill + 4 * excess);
        fifo.extend(std::iter::repeat_n(0.0f32, prefill));
        let mut params = self.shared.params.lock().map(|g| *g).unwrap_or_default();
        let mut seen = 0u64;
        let mut pt_in = PitchTracker::new(fs16);
        let mut pt_out = PitchTracker::new(fs16);
        let mut f_in: VecDeque<PitchFrame> = VecDeque::new();
        let mut f_out: VecDeque<PitchFrame> = VecDeque::new();
        let (mut buf_in, mut x16, mut y16, mut mixed, mut ydev, mut release) =
            (Vec::new(), Vec::new(), Vec::new(), Vec::new(), Vec::new(), Vec::new());
        // Loudness match, gate, original/AI switch and limiter.
        let (k_ms, k_lm) = (one_pole(fs16, 0.3), one_pole(fs16, 0.6));
        let (mut ms_in, mut ms_out, mut lm) = (0.0f32, 0.0f32, 1.0f32);
        let env_decay = (-1.0 / (0.03 * fs16)).exp();
        let (k_open, k_close) = (one_pole(fs16, 0.004), one_pole(fs16, 0.06));
        let (mut env, mut gate) = (0.0f32, 0.0f32);
        let mut wet = if params.active { 1.0f32 } else { 0.0 };
        let mix_step = 1.0 / (0.03 * fs16);
        let k_rel = one_pole(self.fs, 0.08);
        let mut lim_env = 0.0f32;
        let (mut last_in, mut last_out, mut last_voiced) = (0.0f32, 0.0f32, false);

        while !self.stop.load(Ordering::Relaxed) {
            let avail = self.rx.slots();
            if avail == 0 {
                std::thread::sleep(Duration::from_millis(2));
                continue;
            }
            buf_in.clear();
            if let Ok(chunk) = self.rx.read_chunk(avail) {
                let (a, b) = chunk.as_slices();
                buf_in.extend_from_slice(a);
                buf_in.extend_from_slice(b);
                chunk.commit_all();
            }
            let v = self.shared.version.load(Ordering::Acquire);
            if v != seen {
                if let Ok(g) = self.shared.params.try_lock() {
                    params = *g;
                    seen = v;
                }
            }

            x16.clear();
            down.process(&buf_in, &mut x16);
            y16.clear();
            let res = match self.slot.lock() {
                Ok(mut g) => match g.as_mut() {
                    Some(rt) => {
                        let set = rt.set.clone();
                        stream.push(&mut rt.models, &set, &x16, &mut y16)
                    }
                    None => Err("la voix IA a été déchargée".to_string()),
                },
                Err(_) => Err("erreur interne".to_string()),
            };
            if let Err(e) = res {
                set_error(&self.telemetry, format!("La voix IA s'est arrêtée : {e}"));
                break;
            }
            if !y16.is_empty() {
                self.telemetry.ai_step_ms.store(stream.last_step_ms);
            }

            // At 16 kHz: loudness, gate and the original/AI switch.
            mixed.clear();
            let target_wet = if params.active { 1.0 } else { 0.0 };
            for (i, &y) in y16.iter().enumerate() {
                let d = stream.last_input.get(i).copied().unwrap_or(0.0);
                if let Some(fr) = pt_in.push(d) {
                    f_in.push_back(fr);
                }
                if let Some(fr) = pt_out.push(y) {
                    f_out.push_back(fr);
                }
                ms_in += (d * d - ms_in) * k_ms;
                ms_out += (y * y - ms_out) * k_ms;
                if params.match_loudness && ms_in > 1e-5 && ms_out > 1e-9 {
                    let t = (ms_in / ms_out).sqrt().clamp(0.25, 4.0);
                    lm += (t - lm) * k_lm;
                }
                // Silence between words stays silent (the microphone's gate already closed).
                env = d.abs().max(env * env_decay);
                let g_t = if env > 3e-4 { 1.0 } else { 0.0 };
                gate += (g_t - gate) * if g_t > gate { k_open } else { k_close };
                if wet < target_wet {
                    wet = (wet + mix_step).min(1.0);
                } else if wet > target_wet {
                    wet = (wet - mix_step).max(0.0);
                }
                let l = if params.match_loudness { lm } else { 1.0 };
                mixed.push(y * l * gate * wet + d * (1.0 - wet));
            }
            while let (Some(a), Some(b)) = (f_in.front().copied(), f_out.front().copied()) {
                let fi = if a.voiced { a.f0 } else { 0.0 };
                let fo = if b.voiced { b.f0 } else { 0.0 };
                let _ = self.frames.push(UiFrame { f0_in: fi, f0_out: fo, voiced: a.voiced, rms: a.rms });
                if a.voiced {
                    last_in = fi;
                }
                if b.voiced {
                    last_out = fo;
                }
                last_voiced = a.voiced || b.voiced;
                f_in.pop_front();
                f_out.pop_front();
            }

            // Back to the device rate, volume and limiter.
            ydev.clear();
            up.process(&mixed, &mut ydev);
            let gout = 10f32.powf(params.output_gain_db / 20.0);
            let mut peak = 0.0f32;
            for v in ydev.iter_mut() {
                let mut o = *v * gout;
                let pk = o.abs();
                if pk > lim_env {
                    lim_env = pk;
                } else {
                    lim_env += (pk - lim_env) * k_rel;
                }
                if lim_env > 0.89 {
                    o *= 0.89 / lim_env;
                }
                if o.abs() > 0.95 {
                    o = o.signum() * (0.95 + 0.05 * ((o.abs() - 0.95) / 0.05).tanh());
                }
                if !o.is_finite() {
                    o = 0.0;
                }
                peak = peak.max(o.abs());
                *v = o;
            }
            fifo.extend(ydev.iter().copied());

            // Hand over as much sound as came in.
            let n = buf_in.len();
            release.clear();
            if fifo.len() >= n {
                release.extend(fifo.drain(..n));
            } else {
                release.extend(fifo.drain(..));
                self.telemetry.ai_late.fetch_add(1, Ordering::Relaxed);
            }
            // After a long hiccup, drop what piled up so the delay stays short.
            if fifo.len() > prefill + excess {
                let extra = fifo.len() - prefill;
                fifo.drain(..extra);
            }
            for prod in self.outputs.iter_mut() {
                let (_, rest) = prod.push_partial_slice(&release);
                if !rest.is_empty() {
                    self.telemetry.overruns.fetch_add(1, Ordering::Relaxed);
                }
            }
            if let Ok(mut g) = self.recorder.try_lock() {
                if let Some(p) = g.as_mut() {
                    let _ = p.push_partial_slice(&release);
                }
            }
            let t = &self.telemetry;
            t.out_peak.store(t.out_peak.load().max(peak));
            t.f0_in.store(last_in);
            t.f0_out.store(last_out);
            t.voiced.store(last_voiced, Ordering::Relaxed);
        }
    }
}

/// The neural voice (RVC) in real time, like `AiWorker`, except that the networks give the
/// whole band at 48 kHz: it is mixed at 48 kHz and only then brought to the device's rate.
struct RvcWorker {
    rx: Consumer<f32>,
    outputs: Vec<Producer<f32>>,
    frames: Producer<UiFrame>,
    recorder: RecorderSlot,
    telemetry: Arc<Telemetry>,
    shared: Arc<SharedParams>,
    live: RvcLive,
    stop: Arc<AtomicBool>,
    fs: f32,
}

impl RvcWorker {
    /// Sound held back before the first output (device samples): the longest wait for a
    /// converted piece, the resampling filters and one microphone packet.
    fn prefill(shape: RvcShape, fs: f32) -> usize {
        let down = StreamResampler::new(fs, 16_000.0);
        let out_delay = if (fs - 48_000.0).abs() > 1.0 { StreamResampler::new(48_000.0, fs).delay() } else { 0.0 };
        let ratio = fs as f64 / 16_000.0;
        ((shape.delay_samples() as f64 + down.delay()) * ratio + out_delay + 0.012 * fs as f64) as usize
    }

    fn run(mut self) {
        let fs48 = 48_000.0f32;
        let live = self.live.clone();
        let mut stream = RvcStream::new(live.shape, live.sid, live.target_hz, (live.center_hz > 0.0).then_some(live.center_hz));
        let mut down = StreamResampler::new(self.fs, 16_000.0);
        let mut dry_up = StreamResampler::new(16_000.0, fs48);
        let mut out_rs = if (self.fs - fs48).abs() > 1.0 { Some(StreamResampler::new(fs48, self.fs)) } else { None };
        let prefill = Self::prefill(live.shape, self.fs);
        let excess = (2.0 * (live.shape.step * 160) as f32 * self.fs / 16_000.0) as usize + (0.05 * self.fs) as usize;
        let mut fifo: VecDeque<f32> = VecDeque::with_capacity(prefill + 4 * excess);
        fifo.extend(std::iter::repeat_n(0.0f32, prefill));
        let mut params = self.shared.params.lock().map(|g| *g).unwrap_or_default();
        let mut seen = 0u64;
        let mut pt_in = PitchTracker::new(16_000.0);
        let mut pt_out = PitchTracker::new(fs48);
        let mut f_in: VecDeque<PitchFrame> = VecDeque::new();
        let mut f_out: VecDeque<PitchFrame> = VecDeque::new();
        let mut dry48: VecDeque<f32> = VecDeque::new();
        let (mut buf_in, mut x16, mut y48, mut tmp, mut mixed, mut ydev, mut release) =
            (Vec::new(), Vec::new(), Vec::new(), Vec::new(), Vec::new(), Vec::new(), Vec::new());
        // Loudness match, gate, original/neural switch and limiter, at 48 kHz.
        let (k_ms, k_lm) = (one_pole(fs48, 0.3), one_pole(fs48, 0.6));
        let (mut ms_in, mut ms_out, mut lm) = (0.0f32, 0.0f32, 1.0f32);
        let env_decay = (-1.0 / (0.03 * fs48)).exp();
        let (k_open, k_close) = (one_pole(fs48, 0.004), one_pole(fs48, 0.06));
        let (mut env, mut gate) = (0.0f32, 0.0f32);
        let mut wet = if params.active { 1.0f32 } else { 0.0 };
        let mix_step = 1.0 / (0.03 * fs48);
        let k_rel = one_pole(self.fs, 0.08);
        let mut lim_env = 0.0f32;
        let (mut last_in, mut last_out, mut last_voiced) = (0.0f32, 0.0f32, false);

        while !self.stop.load(Ordering::Relaxed) {
            let avail = self.rx.slots();
            if avail == 0 {
                std::thread::sleep(Duration::from_millis(2));
                continue;
            }
            buf_in.clear();
            if let Ok(chunk) = self.rx.read_chunk(avail) {
                let (a, b) = chunk.as_slices();
                buf_in.extend_from_slice(a);
                buf_in.extend_from_slice(b);
                chunk.commit_all();
            }
            let v = self.shared.version.load(Ordering::Acquire);
            if v != seen {
                if let Ok(g) = self.shared.params.try_lock() {
                    params = *g;
                    seen = v;
                }
            }

            x16.clear();
            down.process(&buf_in, &mut x16);
            y48.clear();
            let res = match live.slot.lock() {
                Ok(mut g) => match g.as_mut() {
                    Some(rt) => stream.push(&mut rt.rvc, &x16, &mut y48),
                    None => Err("la voix neuronale a été déchargée".to_string()),
                },
                Err(_) => Err("erreur interne".to_string()),
            };
            if let Err(e) = res {
                set_error(&self.telemetry, format!("La voix neuronale s'est arrêtée : {e}"));
                break;
            }
            if !y48.is_empty() {
                self.telemetry.ai_step_ms.store(stream.last_step_ms);
            }
            // The original voice at the same moments, at 48 kHz.
            tmp.clear();
            dry_up.process(&stream.last_input, &mut tmp);
            dry48.extend(tmp.iter().copied());
            for &d in &stream.last_input {
                if let Some(fr) = pt_in.push(d) {
                    f_in.push_back(fr);
                }
            }

            mixed.clear();
            let target_wet = if params.active { 1.0 } else { 0.0 };
            for &y in y48.iter() {
                let d = dry48.pop_front().unwrap_or(0.0);
                if let Some(fr) = pt_out.push(y) {
                    f_out.push_back(fr);
                }
                ms_in += (d * d - ms_in) * k_ms;
                ms_out += (y * y - ms_out) * k_ms;
                if params.match_loudness && ms_in > 1e-5 && ms_out > 1e-9 {
                    let t = (ms_in / ms_out).sqrt().clamp(0.25, 4.0);
                    lm += (t - lm) * k_lm;
                }
                // Silence between words stays silent (the microphone's gate already closed).
                env = d.abs().max(env * env_decay);
                let g_t = if env > 3e-4 { 1.0 } else { 0.0 };
                gate += (g_t - gate) * if g_t > gate { k_open } else { k_close };
                if wet < target_wet {
                    wet = (wet + mix_step).min(1.0);
                } else if wet > target_wet {
                    wet = (wet - mix_step).max(0.0);
                }
                let l = if params.match_loudness { lm } else { 1.0 };
                mixed.push(y * l * gate * wet + d * (1.0 - wet));
            }
            while let (Some(a), Some(b)) = (f_in.front().copied(), f_out.front().copied()) {
                let fi = if a.voiced { a.f0 } else { 0.0 };
                let fo = if b.voiced { b.f0 } else { 0.0 };
                let _ = self.frames.push(UiFrame { f0_in: fi, f0_out: fo, voiced: a.voiced, rms: a.rms });
                if a.voiced {
                    last_in = fi;
                }
                if b.voiced {
                    last_out = fo;
                }
                last_voiced = a.voiced || b.voiced;
                f_in.pop_front();
                f_out.pop_front();
            }

            // The device's rate, volume and limiter.
            ydev.clear();
            match out_rs.as_mut() {
                Some(rs) => rs.process(&mixed, &mut ydev),
                None => ydev.extend_from_slice(&mixed),
            }
            let gout = 10f32.powf(params.output_gain_db / 20.0);
            let mut peak = 0.0f32;
            for v in ydev.iter_mut() {
                let mut o = *v * gout;
                let pk = o.abs();
                if pk > lim_env {
                    lim_env = pk;
                } else {
                    lim_env += (pk - lim_env) * k_rel;
                }
                if lim_env > 0.89 {
                    o *= 0.89 / lim_env;
                }
                if o.abs() > 0.95 {
                    o = o.signum() * (0.95 + 0.05 * ((o.abs() - 0.95) / 0.05).tanh());
                }
                if !o.is_finite() {
                    o = 0.0;
                }
                peak = peak.max(o.abs());
                *v = o;
            }
            fifo.extend(ydev.iter().copied());

            // Hand over as much sound as came in.
            let n = buf_in.len();
            release.clear();
            if fifo.len() >= n {
                release.extend(fifo.drain(..n));
            } else {
                release.extend(fifo.drain(..));
                self.telemetry.ai_late.fetch_add(1, Ordering::Relaxed);
            }
            if fifo.len() > prefill + excess {
                let extra = fifo.len() - prefill;
                fifo.drain(..extra);
            }
            for prod in self.outputs.iter_mut() {
                let (_, rest) = prod.push_partial_slice(&release);
                if !rest.is_empty() {
                    self.telemetry.overruns.fetch_add(1, Ordering::Relaxed);
                }
            }
            if let Ok(mut g) = self.recorder.try_lock() {
                if let Some(p) = g.as_mut() {
                    let _ = p.push_partial_slice(&release);
                }
            }
            let t = &self.telemetry;
            t.out_peak.store(t.out_peak.load().max(peak));
            t.f0_in.store(last_in);
            t.f0_out.store(last_out);
            t.voiced.store(last_voiced, Ordering::Relaxed);
        }
    }
}

/// Pulls processed samples for one output device, adapting its speed so the buffer
/// stays near its target even when the two devices' clocks differ.
struct OutputFeeder {
    cons: Consumer<f32>,
    base_ratio: f64,
    ratio: f64,
    frac: f64,
    hist: [f32; 4],
    target: usize,
    primed: bool,
    telemetry: Arc<Telemetry>,
}

impl OutputFeeder {
    fn next(&mut self) -> f32 {
        self.frac += self.ratio;
        while self.frac >= 1.0 {
            self.frac -= 1.0;
            let v = match self.cons.pop() {
                Ok(v) => v,
                Err(_) => {
                    self.primed = false;
                    0.0
                }
            };
            self.hist = [self.hist[1], self.hist[2], self.hist[3], v];
        }
        let t = self.frac as f32;
        let [x0, x1, x2, x3] = self.hist;
        let c1 = 0.5 * (x2 - x0);
        let c2 = x0 - 2.5 * x1 + 2.0 * x2 - 0.5 * x3;
        let c3 = 0.5 * (x3 - x0) + 1.5 * (x1 - x2);
        ((c3 * t + c2) * t + c1) * t + x1
    }

    fn fill<T>(&mut self, data: &mut [T], channels: usize)
    where
        T: Sample + FromSample<f32>,
    {
        let frames = data.len() / channels.max(1);
        let fill = self.cons.slots();
        if !self.primed {
            if fill >= self.target {
                self.primed = true;
            } else {
                for s in data.iter_mut() {
                    *s = T::from_sample(0.0f32);
                }
                return;
            }
        }
        // Far too much waiting (the output stalled): skip ahead to the target delay.
        if fill > self.target * 4 + 4096 {
            let skip = fill - self.target;
            for _ in 0..skip {
                let _ = self.cons.pop();
            }
        }
        let fill = self.cons.slots() as f64;
        let err = (fill - self.target as f64) / self.target.max(1) as f64;
        self.ratio = self.base_ratio * (1.0 + (0.003 * err).clamp(-0.006, 0.006));
        for f in 0..frames {
            let v = if self.primed { self.next() } else { 0.0 };
            let s = T::from_sample(v);
            for c in 0..channels {
                data[f * channels + c] = s;
            }
        }
        if !self.primed {
            self.telemetry.underruns.fetch_add(1, Ordering::Relaxed);
        }
    }
}

fn set_error(t: &Telemetry, msg: String) {
    if let Ok(mut g) = t.error.lock() {
        if g.is_none() {
            *g = Some(msg);
        }
    }
    t.failed.store(true, Ordering::Relaxed);
}

/// Sort a stream error: short glitches and automatic re-routing are harmless (the stream
/// keeps running), the rest stops the voice with a message in plain French.
fn on_stream_error(t: &Telemetry, e: cpal::Error, what: &str) {
    use cpal::ErrorKind as K;
    match e.kind() {
        // A late or skipped packet ("buffer underrun or overrun"): at most a tiny click.
        K::Xrun => {
            t.glitches.fetch_add(1, Ordering::Relaxed);
        }
        // Windows moved the stream to another device by itself, or refused real-time
        // priority: sound keeps flowing.
        K::DeviceChanged | K::RealtimeDenied => {}
        K::StreamInvalidated => t.needs_restart.store(true, Ordering::Relaxed),
        K::DeviceNotAvailable => set_error(t, format!("{what} n'est plus disponible : il a peut-être été débranché ou désactivé.")),
        K::PermissionDenied => set_error(
            t,
            format!("Windows refuse l'accès ({what}). Paramètres Windows → Confidentialité → Microphone : autorisez les applications de bureau."),
        ),
        K::DeviceBusy => set_error(t, format!("{what} est occupé par une autre application. Fermez-la puis réessayez.")),
        _ => set_error(t, format!("{what} s'est arrêté ({e}).")),
    }
}

fn build_input_typed<T>(
    device: &cpal::Device,
    config: &cpal::StreamConfig,
    mut proc_: InputProcessor,
    telemetry: Arc<Telemetry>,
) -> Result<cpal::Stream, cpal::Error>
where
    T: SizedSample + Send + 'static,
    f32: FromSample<T>,
{
    let channels = config.channels as usize;
    device.build_input_stream::<T, _, _>(
        *config,
        move |data: &[T], _: &cpal::InputCallbackInfo| proc_.handle(data, channels),
        move |e| on_stream_error(&telemetry, e, "Le micro"),
        Some(Duration::from_secs(5)),
    )
}

fn build_output_typed<T>(
    device: &cpal::Device,
    config: &cpal::StreamConfig,
    mut feeder: OutputFeeder,
    telemetry: Arc<Telemetry>,
) -> Result<cpal::Stream, cpal::Error>
where
    T: SizedSample + FromSample<f32> + Send + 'static,
{
    let channels = config.channels as usize;
    device.build_output_stream::<T, _, _>(
        *config,
        move |data: &mut [T], _: &cpal::OutputCallbackInfo| feeder.fill(data, channels),
        move |e| on_stream_error(&telemetry, e, "La sortie audio"),
        Some(Duration::from_secs(5)),
    )
}

macro_rules! dispatch_format {
    ($fmt:expr, $func:ident, $($arg:expr),*) => {
        match $fmt {
            SampleFormat::F32 => $func::<f32>($($arg),*),
            SampleFormat::F64 => $func::<f64>($($arg),*),
            SampleFormat::I16 => $func::<i16>($($arg),*),
            SampleFormat::I32 => $func::<i32>($($arg),*),
            SampleFormat::U16 => $func::<u16>($($arg),*),
            SampleFormat::I8 => $func::<i8>($($arg),*),
            SampleFormat::U8 => $func::<u8>($($arg),*),
            other => return Err(format!("Format audio non pris en charge ({other}).")),
        }
    };
}

fn friendly(e: cpal::Error, what: &str) -> String {
    format!("Impossible d'ouvrir {what} : {e}. Vérifiez qu'il est branché et qu'aucune autre application ne le bloque.")
}

impl Engine {
    pub fn start(cfg: &EngineConfig, shared: Arc<SharedParams>) -> Result<Engine, String> {
        let input = find_input(cfg.input_id.as_deref()).ok_or("Aucun micro trouvé sur cet ordinateur.")?;
        let in_cfg = input.default_input_config().map_err(|e| friendly(e, "le micro"))?;
        let in_rate = in_cfg.sample_rate();
        let in_format = in_cfg.sample_format();
        let in_stream_cfg: cpal::StreamConfig = in_cfg.config();
        let telemetry = Arc::new(Telemetry::default());

        // Outputs.
        let mut out_devices: Vec<(cpal::Device, bool)> = Vec::new();
        let mut main_out = find_output(cfg.output_id.as_deref()).ok_or("Aucune sortie audio trouvée.")?;
        // Bluetooth headsets: while their hands-free microphone is in use, Windows only
        // plays sound through their hands-free output, so use that one instead of "Stereo".
        if let Some(hf) = hands_free_partner(&input, &main_out) {
            main_out = hf;
        }
        let main_id = device_id(&main_out);
        out_devices.push((main_out, false));
        if cfg.monitor_enabled {
            if let Some(mid) = cfg.monitor_id.as_deref() {
                if let Some(m) = find_output(Some(mid)) {
                    if device_id(&m) == mid {
                        let m = hands_free_partner(&input, &m).unwrap_or(m);
                        if device_id(&m) != main_id {
                            out_devices.push((m, true));
                        }
                    }
                }
            }
        }

        // AI voice: the networks must be loaded (the caller gives its outputs a larger buffer,
        // as the converted sound arrives in steps while the graphics card computes).
        let ai = match &cfg.ai {
            Some((slot, shape)) => {
                let voc_hop = slot
                    .lock()
                    .ok()
                    .and_then(|g| g.as_ref().map(|rt| rt.models.voc_hop))
                    .ok_or("La voix IA n'est pas encore prête.")?;
                Some((slot.clone(), *shape, voc_hop))
            }
            None => None,
        };
        // Neural voice (RVC): the networks must be loaded as well.
        let rvc = match &cfg.rvc {
            Some(l) => {
                if l.slot.lock().ok().map(|g| g.is_some()) != Some(true) {
                    return Err("La voix neuronale n'est pas encore prête.".into());
                }
                Some(l.clone())
            }
            None => None,
        };
        let buffer_ms = cfg.buffer_ms;
        let target = ((buffer_ms.clamp(5.0, 250.0) / 1000.0) * in_rate as f32) as usize;
        let mut producers = Vec::new();
        let mut out_streams = Vec::new();
        let mut info = EngineInfo {
            input_id: device_id(&input),
            input_name: device_name(&input),
            sample_rate: in_rate,
            ..Default::default()
        };
        let mut max_out_buffer_ms = 0.0f32;
        for (dev, is_monitor) in out_devices.iter() {
            let oc = match dev.default_output_config() {
                Ok(c) => c,
                Err(e) => {
                    if *is_monitor {
                        continue;
                    }
                    return Err(friendly(e, "la sortie audio"));
                }
            };
            let out_rate = oc.sample_rate();
            let (prod, cons) = RingBuffer::<f32>::new((in_rate as usize).max(target * 8));
            let feeder = OutputFeeder {
                cons,
                base_ratio: in_rate as f64 / out_rate as f64,
                ratio: in_rate as f64 / out_rate as f64,
                frac: 0.0,
                hist: [0.0; 4],
                target: target.max(64),
                primed: false,
                telemetry: telemetry.clone(),
            };
            let stream_cfg: cpal::StreamConfig = oc.config();
            let tel = telemetry.clone();
            let stream = dispatch_format!(oc.sample_format(), build_output_typed, dev, &stream_cfg, feeder, tel);
            match stream {
                Ok(s) => {
                    producers.push(prod);
                    out_streams.push(s);
                    if *is_monitor {
                        info.monitor_name = Some(device_name(dev));
                    } else {
                        info.output_name = device_name(dev);
                    }
                    max_out_buffer_ms = max_out_buffer_ms.max(buffer_ms);
                }
                Err(e) => {
                    if !*is_monitor {
                        return Err(friendly(e, "la sortie audio"));
                    }
                }
            }
        }

        let (frames_prod, frames_cons) = RingBuffer::<UiFrame>::new(4096);
        let recorder: RecorderSlot = Arc::new(Mutex::new(None));
        let mut chain = VoiceChain::new(in_rate as f32);
        chain.set_initial_gain_db(cfg.initial_gain_db);
        let mut processing_ms = chain.latency() as f32 / in_rate as f32 * 1000.0;
        let params = shared.params.lock().map(|g| *g).unwrap_or_default();
        let (outputs, frames, ai_tx, ai_guard) = match (rvc, ai) {
            (Some(live), _) => {
                let (tx, rx) = RingBuffer::<f32>::new((in_rate as usize * 4).max(16_384));
                let stop = Arc::new(AtomicBool::new(false));
                let fs = in_rate as f32;
                // Noise reduction + the wait for each converted piece.
                processing_ms = crate::dsp::denoise::Denoiser::latency() as f32 / fs * 1000.0
                    + RvcWorker::prefill(live.shape, fs) as f32 / fs * 1000.0;
                let worker = RvcWorker {
                    rx,
                    outputs: producers,
                    frames: frames_prod,
                    recorder: recorder.clone(),
                    telemetry: telemetry.clone(),
                    shared: shared.clone(),
                    live,
                    stop: stop.clone(),
                    fs,
                };
                let handle = std::thread::Builder::new()
                    .name("voixelle-rvc".into())
                    .spawn(move || worker.run())
                    .map_err(|e| format!("Impossible de démarrer la voix neuronale : {e}"))?;
                (Vec::new(), None, Some(tx), Some(AiWorkerGuard { stop, handle: Some(handle) }))
            }
            (None, Some((slot, shape, voc_hop))) => {
                let (tx, rx) = RingBuffer::<f32>::new((in_rate as usize * 4).max(16_384));
                let stop = Arc::new(AtomicBool::new(false));
                let fs = in_rate as f32;
                // Noise reduction (about 11 ms) + the wait for each converted piece.
                processing_ms = crate::dsp::denoise::Denoiser::latency() as f32 / fs * 1000.0
                    + AiWorker::prefill(shape, voc_hop, fs) as f32 / fs * 1000.0;
                let worker = AiWorker {
                    rx,
                    outputs: producers,
                    frames: frames_prod,
                    recorder: recorder.clone(),
                    telemetry: telemetry.clone(),
                    shared: shared.clone(),
                    slot,
                    shape,
                    voc_hop,
                    stop: stop.clone(),
                    fs,
                };
                let handle = std::thread::Builder::new()
                    .name("voixelle-ia".into())
                    .spawn(move || worker.run())
                    .map_err(|e| format!("Impossible de démarrer la voix IA : {e}"))?;
                (Vec::new(), None, Some(tx), Some(AiWorkerGuard { stop, handle: Some(handle) }))
            }
            (None, None) => (producers, Some(frames_prod), None, None),
        };
        let proc_ = InputProcessor {
            chain,
            params,
            seen_version: 0,
            shared,
            mono: vec![0.0; 4096],
            out: vec![0.0; 4096],
            outputs,
            frames,
            ai_tx,
            telemetry: telemetry.clone(),
            recorder: recorder.clone(),
            zero_run: 0,
            dead_after: (1.2 * in_rate as f32) as u64,
        };
        let tel = telemetry.clone();
        let in_stream = dispatch_format!(in_format, build_input_typed, &input, &in_stream_cfg, proc_, tel)
            .map_err(|e| friendly(e, "le micro"))?;

        for s in &out_streams {
            s.play().map_err(|e| format!("Impossible de démarrer la sortie audio : {e}"))?;
        }
        in_stream.play().map_err(|e| format!("Impossible de démarrer le micro : {e}"))?;

        // Processing + safety buffer + typical device buffers (about 10 ms each way).
        info.latency_ms = processing_ms + max_out_buffer_ms + 20.0;
        Ok(Engine { _input: in_stream, _outputs: out_streams, info, frames: frames_cons, telemetry, recorder, _ai: ai_guard })
    }

    /// Start writing the processed voice to a WAV file.
    pub fn start_recording(&self, path: PathBuf) -> Result<Recording, String> {
        let fs = self.info.sample_rate;
        let (prod, mut cons) = RingBuffer::<f32>::new(fs as usize * 10);
        let spec = hound::WavSpec { channels: 1, sample_rate: fs, bits_per_sample: 16, sample_format: hound::SampleFormat::Int };
        let mut writer = hound::WavWriter::create(&path, spec).map_err(|e| format!("Impossible de créer le fichier : {e}"))?;
        let stop = Arc::new(AtomicBool::new(false));
        let written = Arc::new(AtomicU64::new(0));
        let stop2 = stop.clone();
        let written2 = written.clone();
        let handle = std::thread::spawn(move || -> Result<(), String> {
            loop {
                let mut any = false;
                while let Ok(v) = cons.pop() {
                    any = true;
                    writer.write_sample((v.clamp(-1.0, 1.0) * 32767.0).round() as i16).map_err(|e| e.to_string())?;
                    written2.fetch_add(1, Ordering::Relaxed);
                }
                if stop2.load(Ordering::Acquire) && cons.slots() == 0 {
                    break;
                }
                if !any {
                    std::thread::sleep(Duration::from_millis(20));
                }
            }
            writer.finalize().map_err(|e| e.to_string())
        });
        if let Ok(mut g) = self.recorder.lock() {
            *g = Some(prod);
        }
        Ok(Recording { path, stop, written, sample_rate: fs, handle: Some(handle), slot: self.recorder.clone() })
    }
}

pub struct Recording {
    pub path: PathBuf,
    stop: Arc<AtomicBool>,
    written: Arc<AtomicU64>,
    pub sample_rate: u32,
    handle: Option<std::thread::JoinHandle<Result<(), String>>>,
    slot: RecorderSlot,
}

impl Recording {
    pub fn seconds(&self) -> f32 {
        self.written.load(Ordering::Relaxed) as f32 / self.sample_rate.max(1) as f32
    }

    /// Stop and close the file. Returns the file path.
    pub fn finish(mut self) -> Result<PathBuf, String> {
        if let Ok(mut g) = self.slot.lock() {
            *g = None;
        }
        self.stop.store(true, Ordering::Release);
        if let Some(h) = self.handle.take() {
            h.join().map_err(|_| "L'enregistrement s'est mal terminé.".to_string())??;
        }
        Ok(self.path.clone())
    }
}

impl Drop for Recording {
    fn drop(&mut self) {
        if let Ok(mut g) = self.slot.lock() {
            *g = None;
        }
        self.stop.store(true, Ordering::Release);
        if let Some(h) = self.handle.take() {
            let _ = h.join();
        }
    }
}

/// Plays a buffer of mono samples on an output device.
pub struct Player {
    _stream: cpal::Stream,
    pos: Arc<AtomicU64>,
    len: u64,
    done: Arc<AtomicBool>,
}

struct PlayerFeeder {
    samples: Arc<Vec<f32>>,
    step: f64,
    pos: f64,
    pos_shared: Arc<AtomicU64>,
    done: Arc<AtomicBool>,
}

impl PlayerFeeder {
    fn fill<T: Sample + FromSample<f32>>(&mut self, data: &mut [T], channels: usize) {
        let frames = data.len() / channels.max(1);
        for f in 0..frames {
            let i = self.pos.floor() as usize;
            let t = (self.pos - i as f64) as f32;
            let v = if i + 1 < self.samples.len() {
                self.samples[i] * (1.0 - t) + self.samples[i + 1] * t
            } else {
                self.done.store(true, Ordering::Relaxed);
                0.0
            };
            self.pos += self.step;
            let s = T::from_sample(v);
            for c in 0..channels {
                data[f * channels + c] = s;
            }
        }
        self.pos_shared.store(self.pos as u64, Ordering::Relaxed);
    }
}

fn build_player_typed<T>(device: &cpal::Device, config: &cpal::StreamConfig, mut feeder: PlayerFeeder) -> Result<cpal::Stream, cpal::Error>
where
    T: SizedSample + FromSample<f32> + Send + 'static,
{
    let channels = config.channels as usize;
    device.build_output_stream::<T, _, _>(
        *config,
        move |data: &mut [T], _: &cpal::OutputCallbackInfo| feeder.fill(data, channels),
        |_| {},
        Some(Duration::from_secs(5)),
    )
}

impl Player {
    pub fn play(output_id: Option<&str>, samples: Arc<Vec<f32>>, fs: f32) -> Result<Player, String> {
        let dev = find_output(output_id).ok_or("Aucune sortie audio trouvée.")?;
        let oc = dev.default_output_config().map_err(|e| friendly(e, "la sortie audio"))?;
        let out_rate = oc.sample_rate() as f64;
        let pos = Arc::new(AtomicU64::new(0));
        let done = Arc::new(AtomicBool::new(false));
        let len = samples.len() as u64;
        let feeder = PlayerFeeder { samples, step: fs as f64 / out_rate, pos: 0.0, pos_shared: pos.clone(), done: done.clone() };
        let cfg: cpal::StreamConfig = oc.config();
        let stream = dispatch_format!(oc.sample_format(), build_player_typed, &dev, &cfg, feeder).map_err(|e| friendly(e, "la sortie audio"))?;
        stream.play().map_err(|e| format!("Lecture impossible : {e}"))?;
        Ok(Player { _stream: stream, pos, len, done })
    }

    pub fn progress(&self) -> f32 {
        (self.pos.load(Ordering::Relaxed) as f32 / self.len.max(1) as f32).clamp(0.0, 1.0)
    }

    pub fn finished(&self) -> bool {
        self.done.load(Ordering::Relaxed)
    }
}

/// Self-test helper: push `signal` (at `in_rate`) through the same output feeder the live
/// engine uses, as if two devices with different rates and block sizes were running.
/// Returns the output (at `out_rate`) and the number of underruns after start-up.
pub fn simulate_output(signal: &[f32], in_rate: u32, out_rate: u32, in_block: usize, out_block: usize) -> (Vec<f32>, u64) {
    let telemetry = Arc::new(Telemetry::default());
    let target = (0.022 * in_rate as f32) as usize;
    let (mut prod, cons) = RingBuffer::<f32>::new(in_rate as usize);
    let mut feeder = OutputFeeder {
        cons,
        base_ratio: in_rate as f64 / out_rate as f64,
        ratio: in_rate as f64 / out_rate as f64,
        frac: 0.0,
        hist: [0.0; 4],
        target,
        primed: false,
        telemetry: telemetry.clone(),
    };
    let mut out = Vec::new();
    let mut buf = vec![0.0f32; out_block];
    let (mut in_pos, mut t_in, mut t_out) = (0usize, 0.0f64, 0.0f64);
    // Slightly fast output clock (+0.05 %) to exercise the drift control.
    let out_period = out_block as f64 / (out_rate as f64 * 1.0005);
    loop {
        if in_pos < signal.len() && t_in <= t_out {
            let n = in_block.min(signal.len() - in_pos);
            let _ = prod.push_partial_slice(&signal[in_pos..in_pos + n]);
            in_pos += n;
            t_in += in_block as f64 / in_rate as f64;
        } else {
            feeder.fill(&mut buf, 1);
            out.extend_from_slice(&buf);
            t_out += out_period;
            if in_pos >= signal.len() && t_out > t_in + 0.1 {
                break;
            }
        }
    }
    (out, telemetry.underruns.load(Ordering::Relaxed))
}

/// What a simulated live AI session gave.
pub struct AiSimulation {
    pub output: Vec<f32>,
    /// Delay from microphone to output the engine works with (ms).
    pub delay_ms: f32,
    /// Pieces that were not ready in time.
    pub late: u64,
    /// Slowest step of the networks (ms).
    pub worst_step_ms: f32,
}

/// Run the live AI voice on a recording at real-time pace (microphone clean-up, AI worker,
/// hand-over to the outputs) without any audio device.
pub fn simulate_ai(signal: &[f32], fs: u32, slot: AiSlot, shape: LiveShape, params: VoiceParams) -> Result<AiSimulation, String> {
    let voc_hop = slot.lock().ok().and_then(|g| g.as_ref().map(|rt| rt.models.voc_hop)).ok_or("voix IA non chargée")?;
    let telemetry = Arc::new(Telemetry::default());
    let shared = Arc::new(SharedParams::new(params));
    let (mut tx, rx) = RingBuffer::<f32>::new(fs as usize * 4);
    let (out_prod, mut out_cons) = RingBuffer::<f32>::new(fs as usize * 8);
    let (frames_prod, _frames_cons) = RingBuffer::<UiFrame>::new(1 << 16);
    let stop = Arc::new(AtomicBool::new(false));
    let prefill = AiWorker::prefill(shape, voc_hop, fs as f32);
    let worker = AiWorker {
        rx,
        outputs: vec![out_prod],
        frames: frames_prod,
        recorder: Arc::new(Mutex::new(None)),
        telemetry: telemetry.clone(),
        shared,
        slot,
        shape,
        voc_hop,
        stop: stop.clone(),
        fs: fs as f32,
    };
    let handle = std::thread::spawn(move || worker.run());
    let mut chain = VoiceChain::new(fs as f32);
    let block = (fs / 100) as usize;
    let total = signal.len() + prefill + fs as usize / 2;
    let mut out = Vec::with_capacity(total);
    let mut cleaned = vec![0.0f32; block];
    let mut inp = vec![0.0f32; block];
    let t0 = std::time::Instant::now();
    let mut pos = 0usize;
    let mut worst = 0.0f32;
    while pos < total {
        let n = block.min(total - pos);
        for (i, v) in inp[..n].iter_mut().enumerate() {
            *v = signal.get(pos + i).copied().unwrap_or(0.0);
        }
        chain.process_front(&inp[..n], &mut cleaned[..n], &params);
        let _ = tx.push_partial_slice(&cleaned[..n]);
        pos += n;
        // Deliver at the pace of a real microphone.
        let due = Duration::from_secs_f64(pos as f64 / fs as f64);
        loop {
            while let Ok(v) = out_cons.pop() {
                out.push(v);
            }
            if t0.elapsed() >= due {
                break;
            }
            std::thread::sleep(Duration::from_millis(1));
        }
        if pos > fs as usize {
            worst = worst.max(telemetry.ai_step_ms.load());
        }
        if telemetry.failed.load(Ordering::Relaxed) {
            break;
        }
    }
    std::thread::sleep(Duration::from_millis(300));
    while let Ok(v) = out_cons.pop() {
        out.push(v);
    }
    stop.store(true, Ordering::Relaxed);
    let _ = handle.join();
    if let Some(e) = telemetry.error.lock().ok().and_then(|g| g.clone()) {
        return Err(e);
    }
    let delay = prefill + crate::dsp::denoise::Denoiser::latency();
    Ok(AiSimulation {
        output: out,
        delay_ms: delay as f32 / fs as f32 * 1000.0,
        late: telemetry.ai_late.load(Ordering::Relaxed),
        worst_step_ms: worst,
    })
}

/// Run the live neural voice (RVC) on a recording at real-time pace (microphone clean-up,
/// RVC worker, hand-over to the outputs) without any audio device.
pub fn simulate_rvc(signal: &[f32], fs: u32, live: RvcLive, params: VoiceParams) -> Result<AiSimulation, String> {
    let telemetry = Arc::new(Telemetry::default());
    let shared = Arc::new(SharedParams::new(params));
    let (mut tx, rx) = RingBuffer::<f32>::new(fs as usize * 4);
    let (out_prod, mut out_cons) = RingBuffer::<f32>::new(fs as usize * 8);
    let (frames_prod, _frames_cons) = RingBuffer::<UiFrame>::new(1 << 16);
    let stop = Arc::new(AtomicBool::new(false));
    let prefill = RvcWorker::prefill(live.shape, fs as f32);
    let worker = RvcWorker {
        rx,
        outputs: vec![out_prod],
        frames: frames_prod,
        recorder: Arc::new(Mutex::new(None)),
        telemetry: telemetry.clone(),
        shared,
        live,
        stop: stop.clone(),
        fs: fs as f32,
    };
    let handle = std::thread::spawn(move || worker.run());
    let mut chain = VoiceChain::new(fs as f32);
    let block = (fs / 100) as usize;
    let total = signal.len() + prefill + fs as usize / 2;
    let mut out = Vec::with_capacity(total);
    let mut cleaned = vec![0.0f32; block];
    let mut inp = vec![0.0f32; block];
    let t0 = std::time::Instant::now();
    let mut pos = 0usize;
    let mut worst = 0.0f32;
    while pos < total {
        let n = block.min(total - pos);
        for (i, v) in inp[..n].iter_mut().enumerate() {
            *v = signal.get(pos + i).copied().unwrap_or(0.0);
        }
        chain.process_front(&inp[..n], &mut cleaned[..n], &params);
        let _ = tx.push_partial_slice(&cleaned[..n]);
        pos += n;
        // Deliver at the pace of a real microphone.
        let due = Duration::from_secs_f64(pos as f64 / fs as f64);
        loop {
            while let Ok(v) = out_cons.pop() {
                out.push(v);
            }
            if t0.elapsed() >= due {
                break;
            }
            std::thread::sleep(Duration::from_millis(1));
        }
        if pos > fs as usize {
            worst = worst.max(telemetry.ai_step_ms.load());
        }
        if telemetry.failed.load(Ordering::Relaxed) {
            break;
        }
    }
    std::thread::sleep(Duration::from_millis(300));
    while let Ok(v) = out_cons.pop() {
        out.push(v);
    }
    stop.store(true, Ordering::Relaxed);
    let _ = handle.join();
    if let Some(e) = telemetry.error.lock().ok().and_then(|g| g.clone()) {
        return Err(e);
    }
    let delay = prefill + crate::dsp::denoise::Denoiser::latency();
    Ok(AiSimulation {
        output: out,
        delay_ms: delay as f32 / fs as f32 * 1000.0,
        late: telemetry.ai_late.load(Ordering::Relaxed),
        worst_step_ms: worst,
    })
}

/// What a microphone delivered during a short listen.
#[derive(Clone, Debug, Default)]
pub struct InputProbe {
    pub rate: u32,
    pub channels: u16,
    pub format: String,
    pub callbacks: u64,
    pub samples: u64,
    pub peak: f32,
    pub rms: f32,
    /// Share of samples that were exactly zero (a dead virtual device gives 1.0).
    pub zero_fraction: f32,
    /// RMS of the first two channels and their correlation (stereo devices only).
    pub ch_rms: [f32; 2],
    pub ch_corr: f32,
}

#[derive(Default)]
struct ProbeStats {
    callbacks: u64,
    samples: u64,
    peak: f32,
    sumsq: f64,
    zeros: u64,
    ch: [f64; 3],
}

fn build_probe_typed<T>(device: &cpal::Device, config: &cpal::StreamConfig, stats: Arc<Mutex<ProbeStats>>) -> Result<cpal::Stream, cpal::Error>
where
    T: SizedSample + Send + 'static,
    f32: FromSample<T>,
{
    let channels = config.channels as usize;
    device.build_input_stream::<T, _, _>(
        *config,
        move |data: &[T], _: &cpal::InputCallbackInfo| {
            if let Ok(mut s) = stats.try_lock() {
                s.callbacks += 1;
                for frame in data.chunks(channels.max(1)) {
                    let mut v = 0.0f32;
                    for &x in frame {
                        v += f32::from_sample_(x);
                    }
                    let v = v / channels.max(1) as f32;
                    if frame.len() >= 2 {
                        let a = f32::from_sample_(frame[0]) as f64;
                        let b = f32::from_sample_(frame[1]) as f64;
                        s.ch[0] += a * a;
                        s.ch[1] += b * b;
                        s.ch[2] += a * b;
                    }
                    s.samples += 1;
                    s.peak = s.peak.max(v.abs());
                    s.sumsq += (v as f64) * (v as f64);
                    if v == 0.0 {
                        s.zeros += 1;
                    }
                }
            }
        },
        |_| {},
        Some(Duration::from_secs(5)),
    )
}

/// Listen to a microphone for `secs` seconds and report its level (nothing is kept).
pub fn probe_input(id: Option<&str>, secs: f32) -> Result<InputProbe, String> {
    let dev = find_input(id).ok_or("Micro introuvable.")?;
    let cfg = dev.default_input_config().map_err(|e| friendly(e, "le micro"))?;
    let stats = Arc::new(Mutex::new(ProbeStats::default()));
    let stream_cfg: cpal::StreamConfig = cfg.config();
    let st = stats.clone();
    let stream = dispatch_format!(cfg.sample_format(), build_probe_typed, &dev, &stream_cfg, st).map_err(|e| friendly(e, "le micro"))?;
    stream.play().map_err(|e| format!("Impossible de démarrer le micro : {e}"))?;
    std::thread::sleep(Duration::from_secs_f32(secs.clamp(0.1, 10.0)));
    drop(stream);
    let s = stats.lock().map_err(|_| "Mesure impossible.".to_string())?;
    Ok(InputProbe {
        rate: cfg.sample_rate(),
        channels: cfg.channels(),
        format: format!("{}", cfg.sample_format()),
        callbacks: s.callbacks,
        samples: s.samples,
        peak: s.peak,
        rms: if s.samples > 0 { (s.sumsq / s.samples as f64).sqrt() as f32 } else { 0.0 },
        zero_fraction: if s.samples > 0 { s.zeros as f32 / s.samples as f32 } else { 1.0 },
        ch_rms: [
            (s.ch[0] / s.samples.max(1) as f64).sqrt() as f32,
            (s.ch[1] / s.samples.max(1) as f64).sqrt() as f32,
        ],
        ch_corr: (s.ch[2] / (s.ch[0] * s.ch[1]).sqrt().max(1e-30)) as f32,
    })
}

fn build_silence_typed<T>(device: &cpal::Device, config: &cpal::StreamConfig) -> Result<cpal::Stream, cpal::Error>
where
    T: SizedSample + FromSample<f32> + Send + 'static,
{
    device.build_output_stream::<T, _, _>(
        *config,
        move |data: &mut [T], _: &cpal::OutputCallbackInfo| {
            for s in data.iter_mut() {
                *s = T::from_sample(0.0f32);
            }
        },
        |_| {},
        Some(Duration::from_secs(5)),
    )
}

/// Check that an output device opens (plays silence briefly). Returns its name and format.
pub fn probe_output(id: Option<&str>) -> Result<String, String> {
    let dev = find_output(id).ok_or("Sortie introuvable.")?;
    let cfg = dev.default_output_config().map_err(|e| friendly(e, "la sortie audio"))?;
    let stream_cfg: cpal::StreamConfig = cfg.config();
    let stream = dispatch_format!(cfg.sample_format(), build_silence_typed, &dev, &stream_cfg).map_err(|e| friendly(e, "la sortie audio"))?;
    stream.play().map_err(|e| format!("Impossible de démarrer la sortie : {e}"))?;
    std::thread::sleep(Duration::from_millis(300));
    drop(stream);
    Ok(format!("{} ({} Hz, {} canaux, {})", device_name(&dev), cfg.sample_rate(), cfg.channels(), cfg.sample_format()))
}

/// The headset's name inside a device name, without "Stereo" / "Hands-Free AG Audio".
fn headset_key(name: &str) -> String {
    let n = name.to_lowercase();
    let inner = match (n.find('('), n.rfind(')')) {
        (Some(a), Some(b)) if b > a => n[a + 1..b].to_string(),
        _ => n.clone(),
    };
    inner.replace("hands-free ag audio", "").replace("hands-free", "").replace("stereo", "").trim().to_string()
}

/// If `input` is a Bluetooth headset's hands-free microphone and `output` is the same
/// headset's stereo output (silent while the microphone is in use), return the headset's
/// hands-free output instead.
fn hands_free_partner(input: &cpal::Device, output: &cpal::Device) -> Option<cpal::Device> {
    let in_name = device_name(input);
    if !in_name.to_lowercase().contains("hands-free") {
        return None;
    }
    let out_name = device_name(output);
    if out_name.to_lowercase().contains("hands-free") {
        return None;
    }
    let key = headset_key(&in_name);
    if key.is_empty() || headset_key(&out_name) != key {
        return None;
    }
    let host = cpal::default_host();
    host.output_devices().ok()?.find(|d| {
        let n = device_name(d);
        n.to_lowercase().contains("hands-free") && headset_key(&n) == key
    })
}

/// A microphone that answered a short listen, for suggestions in the window.
#[derive(Clone, Debug)]
pub struct LiveMic {
    pub id: String,
    pub name: String,
    pub rms: f32,
}

/// Listen briefly to the other microphones (skipping virtual ones and Bluetooth
/// hands-free microphones, which would switch the headset to call mode) and return
/// those that deliver real sound, loudest first.
pub fn find_live_mics(exclude_id: Option<&str>) -> Vec<LiveMic> {
    let mut out = Vec::new();
    for d in list_inputs() {
        if Some(d.id.as_str()) == exclude_id {
            continue;
        }
        let lname = d.name.to_lowercase();
        if is_virtual_cable(&d.name) || lname.contains("hands-free") {
            continue;
        }
        if let Ok(p) = probe_input(Some(&d.id), 0.7) {
            if p.callbacks > 0 && p.zero_fraction < 0.9 {
                out.push(LiveMic { id: d.id, name: d.name, rms: p.rms });
            }
        }
    }
    out.sort_by(|a, b| b.rms.partial_cmp(&a.rms).unwrap_or(std::cmp::Ordering::Equal));
    out
}

/// One app recording from one microphone right now (Windows audio sessions).
#[derive(Clone, Debug)]
pub struct CaptureUse {
    /// The microphone's id, as in our device list (`wasapi:` + the endpoint id).
    pub device_id: String,
    /// The program's file name, e.g. `Discord.exe`.
    pub process: String,
    /// The app is recording at this moment (not just holding the microphone open).
    pub active: bool,
}

/// Which programs use which microphone, from Windows' audio sessions (read-only; no sound is
/// captured). Used to check that Discord listens to "CABLE Output", the transformed voice,
/// and not the real microphone.
#[cfg(windows)]
pub fn capture_uses() -> Result<Vec<CaptureUse>, String> {
    use windows::Win32::Foundation::CloseHandle;
    use windows::Win32::Media::Audio::*;
    use windows::Win32::System::Com::*;
    use windows::Win32::System::Threading::*;
    use windows::core::{Interface, PWSTR};
    let mut out = Vec::new();
    unsafe {
        // The calling thread may already be in COM (any mode is fine for this).
        let _ = CoInitializeEx(None, COINIT_MULTITHREADED);
        let enumerator: IMMDeviceEnumerator = CoCreateInstance(&MMDeviceEnumerator, None, CLSCTX_ALL).map_err(|e| e.to_string())?;
        let coll = enumerator.EnumAudioEndpoints(eCapture, DEVICE_STATE_ACTIVE).map_err(|e| e.to_string())?;
        let n = coll.GetCount().map_err(|e| e.to_string())?;
        for i in 0..n {
            let Ok(dev) = coll.Item(i) else { continue };
            let Ok(pid) = dev.GetId() else { continue };
            let id = pid.to_string().unwrap_or_default();
            CoTaskMemFree(Some(pid.0 as *const core::ffi::c_void));
            let Ok(mgr) = dev.Activate::<IAudioSessionManager2>(CLSCTX_ALL, None) else { continue };
            let Ok(sessions) = mgr.GetSessionEnumerator() else { continue };
            let count = sessions.GetCount().unwrap_or(0);
            for k in 0..count {
                let Ok(ctl) = sessions.GetSession(k) else { continue };
                let Ok(ctl2) = ctl.cast::<IAudioSessionControl2>() else { continue };
                let active = ctl2.GetState().map(|s| s == AudioSessionStateActive).unwrap_or(false);
                let Ok(proc_id) = ctl2.GetProcessId() else { continue };
                if proc_id == 0 {
                    continue;
                }
                let mut name = String::new();
                if let Ok(h) = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, false, proc_id) {
                    let mut buf = [0u16; 520];
                    let mut len = buf.len() as u32;
                    if QueryFullProcessImageNameW(h, PROCESS_NAME_WIN32, PWSTR(buf.as_mut_ptr()), &mut len).is_ok() {
                        let full = String::from_utf16_lossy(&buf[..len as usize]);
                        name = full.rsplit(|c: char| c == '/' || c == char::from(92u8)).next().unwrap_or(&full).to_string();
                    }
                    let _ = CloseHandle(h);
                }
                out.push(CaptureUse { device_id: format!("wasapi:{id}"), process: name, active });
            }
        }
    }
    Ok(out)
}

#[cfg(not(windows))]
pub fn capture_uses() -> Result<Vec<CaptureUse>, String> {
    Ok(Vec::new())
}
