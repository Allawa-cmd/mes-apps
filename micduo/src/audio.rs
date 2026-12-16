//! Moteur audio : capture du micro + capture d'une appli (le pote), mixage,
//! envoi vers un périphérique de sortie (le câble virtuel que Discord écoute).
//!
//! Tout tourne en 48 kHz stéréo float 32 bits ; Windows convertit au besoin
//! (mode partagé avec conversion automatique).

use std::collections::VecDeque;
use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};
use std::sync::{Arc, Mutex};
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

use wasapi::{
    AudioCaptureClient, AudioClient, DeviceEnumerator, Direction, Handle, SampleType, StreamMode,
    WaveFormat, initialize_mta,
};

use crate::procs;

pub const RATE: usize = 48_000;
const CH: usize = 2;
/// Tampon visé par source avant de la lire (absorbe les à-coups) : 20 ms
const TARGET: usize = RATE / 50 * CH;
/// Au-delà, on jette le plus vieux pour ne pas accumuler de retard : 80 ms
const MAX_FILL: usize = TARGET * 4;
/// Durée des tampons Windows : 20 ms (en unités de 100 ns)
const BUF_HNS: i64 = 200_000;

type Res<T> = Result<T, Box<dyn std::error::Error>>;

/// Un f32 partageable entre threads.
#[derive(Default)]
pub struct AtomicF32(AtomicU32);
impl AtomicF32 {
    pub fn new(v: f32) -> Self {
        Self(AtomicU32::new(v.to_bits()))
    }
    pub fn get(&self) -> f32 {
        f32::from_bits(self.0.load(Ordering::Relaxed))
    }
    pub fn set(&self, v: f32) {
        self.0.store(v.to_bits(), Ordering::Relaxed)
    }
}

/// État partagé entre l'interface et les threads audio.
pub struct Shared {
    pub mic_gain: AtomicF32,
    pub pal_gain: AtomicF32,
    pub mic_mute: AtomicBool,
    pub pal_mute: AtomicBool,
    pub mic_level: AtomicF32,
    pub pal_level: AtomicF32,
    pub out_level: AtomicF32,
    pub mic_status: Mutex<String>,
    pub pal_status: Mutex<String>,
    pub out_status: Mutex<String>,
}

impl Default for Shared {
    fn default() -> Self {
        Self {
            mic_gain: AtomicF32::new(1.0),
            pal_gain: AtomicF32::new(1.0),
            mic_mute: AtomicBool::new(false),
            pal_mute: AtomicBool::new(false),
            mic_level: AtomicF32::default(),
            pal_level: AtomicF32::default(),
            out_level: AtomicF32::default(),
            mic_status: Mutex::new(String::new()),
            pal_status: Mutex::new(String::new()),
            out_status: Mutex::new(String::new()),
        }
    }
}

fn set_status(slot: &Mutex<String>, msg: impl Into<String>) {
    if let Ok(mut s) = slot.lock() {
        *s = msg.into();
    }
}

#[derive(Clone, Debug, PartialEq)]
pub struct DeviceInfo {
    pub id: String,
    pub name: String,
}

/// Liste les périphériques actifs (Capture = micros, Render = sorties).
pub fn list_devices(direction: Direction) -> (Vec<DeviceInfo>, Option<String>) {
    std::thread::spawn(move || {
        let mut list = Vec::new();
        let mut default = None;
        if initialize_mta().is_err() {
            return (list, default);
        }
        let Ok(enumerator) = DeviceEnumerator::new() else { return (list, default) };
        if let Ok(dev) = enumerator.get_default_device(direction) {
            default = dev.get_id().ok();
        }
        if let Ok(coll) = enumerator.get_device_collection(direction) {
            for dev in coll.into_iter().flatten() {
                if let (Ok(id), Ok(name)) = (dev.get_id(), dev.get_friendlyname()) {
                    list.push(DeviceInfo { id, name });
                }
            }
        }
        (list, default)
    })
    .join()
    .unwrap_or_default()
}

fn format() -> WaveFormat {
    WaveFormat::new(32, 32, SampleType::Float, RATE, CH, None)
}

fn shared_mode() -> StreamMode {
    StreamMode::EventsShared { autoconvert: true, buffer_duration_hns: BUF_HNS }
}

/// File d'attente d'échantillons entre un thread de capture et le mixeur.
#[derive(Default)]
struct Queue {
    samples: VecDeque<f32>,
    primed: bool,
    /// position fractionnaire de lecture (en trames) pour le ré-échantillonnage
    pos: f64,
    /// remplissage moyen (en trames), pour suivre la dérive d'horloge
    fill_avg: f64,
}

type SharedQueue = Arc<Mutex<Queue>>;

fn push(queue: &SharedQueue, data: &[f32]) {
    let Ok(mut q) = queue.lock() else { return };
    q.samples.extend(data.iter().copied());
    if q.samples.len() > MAX_FILL {
        // Trop de retard (horloges qui dérivent) : on revient à la cible.
        let excess = q.samples.len() - TARGET;
        let excess = excess - excess % CH;
        q.samples.drain(..excess);
    }
}

/// Ajoute `gain * source` dans `out`.
///
/// Chaque périphérique a sa propre horloge : le micro (ou l'appli) peut tourner
/// 0,5 % plus vite ou plus lentement que le câble. Au lieu de couper quand la file
/// se vide (ou de jeter quand elle déborde), on lit un poil plus vite ou plus
/// lentement (interpolation linéaire) pour garder la file autour de 20 ms.
fn mix_from(queue: &SharedQueue, out: &mut [f32], gain: f32) -> f32 {
    const TARGET_FRAMES: f64 = (TARGET / CH) as f64;
    let Ok(mut q) = queue.lock() else { return 0.0 };
    let q = &mut *q;
    let avail = q.samples.len() / CH;
    if !q.primed {
        if avail * CH < TARGET {
            return 0.0; // pas encore assez d'avance : silence
        }
        q.primed = true;
        q.pos = 0.0;
        q.fill_avg = avail as f64;
    }
    q.fill_avg += 0.05 * (avail as f64 - q.fill_avg);
    let err = (q.fill_avg - TARGET_FRAMES) / TARGET_FRAMES;
    let ratio = 1.0 + (err * 0.02).clamp(-0.02, 0.02);

    let frames_out = out.len() / CH;
    let end = q.pos + frames_out as f64 * ratio;
    if avail < end.floor() as usize + 2 {
        q.primed = false; // à sec (appli muette, coupure) : on reprend le pré-remplissage
        return 0.0;
    }
    let s = q.samples.make_contiguous();
    let mut peak = 0.0f32;
    for i in 0..frames_out {
        let p = q.pos + i as f64 * ratio;
        let i0 = p.floor() as usize;
        let frac = (p - i0 as f64) as f32;
        for c in 0..CH {
            let a = s[i0 * CH + c];
            let b = s[(i0 + 1) * CH + c];
            let v = (a + (b - a) * frac) * gain;
            peak = peak.max(v.abs());
            out[i * CH + c] += v;
        }
    }
    let consumed = end.floor() as usize;
    q.samples.drain(..consumed * CH);
    q.pos = end - consumed as f64;
    peak
}

/// Limiteur doux : rien ne change sous 0.8, au-dessus on arrondit au lieu de saturer.
fn soft_clip(x: f32) -> f32 {
    let a = x.abs();
    if a <= 0.8 { x } else { x.signum() * (0.8 + 0.2 * ((a - 0.8) / 0.2).tanh()) }
}

fn bytes_to_f32(bytes: &[u8], out: &mut Vec<f32>) {
    out.clear();
    out.extend(bytes.chunks_exact(4).map(|b| f32::from_le_bytes([b[0], b[1], b[2], b[3]])));
}

fn peak(samples: &[f32]) -> f32 {
    samples.iter().fold(0.0f32, |m, s| m.max(s.abs()))
}

/// Vide tout ce que le client de capture a en attente vers la file.
fn drain_capture(
    capture: &AudioCaptureClient,
    queue: &SharedQueue,
    level: &AtomicF32,
    bytes: &mut Vec<u8>,
    floats: &mut Vec<f32>,
) -> Res<()> {
    let block = CH * 4;
    while let Some(frames) = capture.get_next_packet_size()? {
        if frames == 0 {
            break;
        }
        bytes.resize(frames as usize * block, 0);
        let (got, _info) = capture.read_from_device(bytes)?;
        bytes_to_f32(&bytes[..got as usize * block], floats);
        level.set(level.get().max(peak(floats)));
        push(queue, floats);
    }
    Ok(())
}

pub struct Config {
    pub mic_id: Option<String>,
    pub app_exe: Option<String>,
    pub out_id: String,
}

/// Le mixeur qui tourne. S'arrête quand on le drop.
pub struct Engine {
    stop: Arc<AtomicBool>,
    threads: Vec<JoinHandle<()>>,
}

impl Engine {
    pub fn start(cfg: Config, shared: Arc<Shared>) -> Self {
        let stop = Arc::new(AtomicBool::new(false));
        let mic_q: SharedQueue = Default::default();
        let pal_q: SharedQueue = Default::default();
        let mut threads = Vec::new();

        set_status(&shared.mic_status, "Démarrage…");
        set_status(&shared.out_status, "Démarrage…");
        set_status(
            &shared.pal_status,
            if cfg.app_exe.is_some() { "Démarrage…" } else { "Aucune appli choisie" },
        );

        {
            let (stop, q, sh, id) = (stop.clone(), mic_q.clone(), shared.clone(), cfg.mic_id.clone());
            threads.push(std::thread::spawn(move || {
                if let Err(e) = mic_thread(id, &q, &sh, &stop) {
                    set_status(&sh.mic_status, format!("Erreur : {e}"));
                }
            }));
        }
        if let Some(exe) = cfg.app_exe.clone() {
            let (stop, q, sh) = (stop.clone(), pal_q.clone(), shared.clone());
            threads.push(std::thread::spawn(move || {
                if let Err(e) = app_thread(&exe, &q, &sh, &stop) {
                    set_status(&sh.pal_status, format!("Erreur : {e}"));
                }
            }));
        }
        {
            let (stop, sh, id) = (stop.clone(), shared.clone(), cfg.out_id.clone());
            threads.push(std::thread::spawn(move || {
                if let Err(e) = out_thread(&id, &mic_q, &pal_q, &sh, &stop) {
                    set_status(&sh.out_status, format!("Erreur : {e}"));
                }
            }));
        }
        Self { stop, threads }
    }
}

impl Drop for Engine {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::Relaxed);
        for t in self.threads.drain(..) {
            let _ = t.join();
        }
    }
}

fn wait(h: &Handle) {
    // Pas d'événement = pas de son (normal pour une appli muette) : on boucle.
    let _ = h.wait_for_event(100);
}

fn mic_thread(id: Option<String>, q: &SharedQueue, sh: &Shared, stop: &AtomicBool) -> Res<()> {
    initialize_mta().ok()?;
    let enumerator = DeviceEnumerator::new()?;
    let device = match &id {
        Some(id) => enumerator.get_device(id)?,
        None => enumerator.get_default_device(Direction::Capture)?,
    };
    let name = device.get_friendlyname().unwrap_or_default();
    let mut client = device.get_iaudioclient()?;
    client.initialize_client(&format(), Direction::Capture, shared_mode(), None)?;
    let h = client.set_get_eventhandle()?;
    let capture = client.get_audiocaptureclient()?;
    client.start_stream()?;
    set_status(&sh.mic_status, format!("OK — {name}"));

    let (mut bytes, mut floats) = (Vec::new(), Vec::new());
    while !stop.load(Ordering::Relaxed) {
        wait(&h);
        drain_capture(&capture, q, &sh.mic_level, &mut bytes, &mut floats)?;
    }
    client.stop_stream()?;
    Ok(())
}

fn app_thread(exe: &str, q: &SharedQueue, sh: &Shared, stop: &AtomicBool) -> Res<()> {
    initialize_mta().ok()?;
    let (mut bytes, mut floats) = (Vec::new(), Vec::new());
    // Boucle de reconnexion : si l'appli est fermée puis relancée, on la retrouve.
    while !stop.load(Ordering::Relaxed) {
        let Some(pid) = procs::resolve_pid(exe) else {
            set_status(&sh.pal_status, format!("En attente de {exe} (pas lancée)…"));
            std::thread::sleep(Duration::from_millis(1000));
            continue;
        };
        let mut client = AudioClient::new_application_loopback_client(pid, true)?;
        client.initialize_client(&format(), Direction::Capture, shared_mode(), None)?;
        let h = client.set_get_eventhandle()?;
        let capture = client.get_audiocaptureclient()?;
        client.start_stream()?;
        set_status(&sh.pal_status, format!("OK — on capte {exe}"));

        let mut last_check = Instant::now();
        while !stop.load(Ordering::Relaxed) {
            wait(&h);
            drain_capture(&capture, q, &sh.pal_level, &mut bytes, &mut floats)?;
            if last_check.elapsed() > Duration::from_secs(2) {
                last_check = Instant::now();
                if !procs::is_alive(pid) {
                    break;
                }
            }
        }
        let _ = client.stop_stream();
    }
    Ok(())
}

fn out_thread(
    id: &str,
    mic_q: &SharedQueue,
    pal_q: &SharedQueue,
    sh: &Shared,
    stop: &AtomicBool,
) -> Res<()> {
    initialize_mta().ok()?;
    let enumerator = DeviceEnumerator::new()?;
    let device = enumerator.get_device(id)?;
    let name = device.get_friendlyname().unwrap_or_default();
    let mut client = device.get_iaudioclient()?;
    client.initialize_client(&format(), Direction::Render, shared_mode(), None)?;
    let h = client.set_get_eventhandle()?;
    let render = client.get_audiorenderclient()?;

    // On remplit de silence avant de démarrer, comme le veut Windows.
    let frames = client.get_available_space_in_frames()? as usize;
    render.write_to_device(&vec![0u8; frames * CH * 4], None)?;
    client.start_stream()?;
    set_status(&sh.out_status, format!("OK — envoi vers {name}"));

    let mut mix: Vec<f32> = Vec::new();
    let mut bytes: Vec<u8> = Vec::new();
    while !stop.load(Ordering::Relaxed) {
        wait(&h);
        let frames = client.get_available_space_in_frames()? as usize;
        if frames == 0 {
            continue;
        }
        mix.clear();
        mix.resize(frames * CH, 0.0);

        let mic_gain = if sh.mic_mute.load(Ordering::Relaxed) { 0.0 } else { sh.mic_gain.get() };
        let pal_gain = if sh.pal_mute.load(Ordering::Relaxed) { 0.0 } else { sh.pal_gain.get() };
        mix_from(mic_q, &mut mix, mic_gain);
        mix_from(pal_q, &mut mix, pal_gain);

        let mut out_peak = 0.0f32;
        bytes.clear();
        for s in mix.iter_mut() {
            *s = soft_clip(*s);
            out_peak = out_peak.max(s.abs());
            bytes.extend_from_slice(&s.to_le_bytes());
        }
        sh.out_level.set(sh.out_level.get().max(out_peak));
        render.write_to_device(&bytes, None)?;
    }
    client.stop_stream()?;
    Ok(())
}
