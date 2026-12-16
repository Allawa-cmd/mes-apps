//! The window: live voice changer, file transformer and help, in French.

use std::collections::VecDeque;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use egui::{vec2, Color32, CornerRadius, Margin, RichText, Stroke, Ui};

use crate::ai;
use crate::ai_live::{self, AiRuntime, AiSlot, VoiceEntry};
use crate::rvc::{self, RvcRuntime, RvcSlot};
use crate::audio::{self, AtomicF32, DeviceInfo, Engine, EngineConfig, Player, Recording, SharedParams};
use crate::audio_file;
use crate::dsp::analysis;
use crate::dsp::voice::{process_offline, VoiceParams};
use crate::presets::{self, PRESETS};
use crate::settings::{self, SavedParams, Settings};
use crate::theme::{self, *};

#[derive(PartialEq, Clone, Copy)]
enum Tab {
    Live,
    File,
    Help,
}

#[derive(PartialEq, Clone, Copy)]
enum PlayKind {
    /// The last "Test 5 s" take of the live voice.
    Take,
    Original,
    Transformed,
}

/// Voiced pitch frames (5 ms each) needed for a calibration: about 3 s of speech.
const CALIB_FRAMES: usize = 600;
const HISTORY_S: f32 = 7.0;
const SAMPLE_SENTENCE: &str = "« Bonjour, je teste ma nouvelle voix. Il fait beau aujourd'hui et j'ai très envie de discuter avec vous. »";
/// What to set once in Discord (French Discord menus).
const DISCORD_STEPS: [&str; 3] = [
    "1. ⚙ Paramètres utilisateur → Voix et vidéo → Périphérique d'entrée : « CABLE Output (VB-Audio Virtual Cable) ».",
    "2. Réduction de bruit : « Aucune » (Krisp abîme les voix modifiées et les rend robotiques), puis décochez « Suppression de l'écho » et « Contrôle automatique du gain ».",
    "3. Sensibilité d'entrée : si la voix est coupée, désactivez le réglage automatique et baissez le seuil.",
];

struct Calibration {
    values: Vec<f32>,
    started: Instant,
}

struct LoadedFile {
    path: PathBuf,
    name: String,
    samples: Arc<Vec<f32>>,
    fs: f32,
    track: Vec<(f32, f32)>,
}

type JobResult = Result<(Vec<f32>, Vec<(f32, f32)>), String>;

struct Job {
    progress: Arc<AtomicF32>,
    cancel: Arc<AtomicBool>,
    result: Arc<Mutex<Option<JobResult>>>,
    params: VoiceParams,
    /// "classic" or "ai:<voice>": what the file is transformed with.
    key: String,
}

/// Making a new AI voice from a recording.
struct VoiceJob {
    progress: Arc<AtomicF32>,
    result: Arc<Mutex<Option<Result<VoiceEntry, String>>>>,
    name: String,
}

/// The little form shown before a recording becomes a voice (name and consent).
struct NewVoiceForm {
    path: PathBuf,
    name: String,
    consent: bool,
}

/// The AI voice: what is loaded, what is loading, and the voices on offer.
struct AiState {
    models_dir: Option<PathBuf>,
    slot: AiSlot,
    /// Background loading: the voice id when done, or why it failed.
    loading: Option<Arc<Mutex<Option<Result<String, String>>>>>,
    loading_name: String,
    /// Voice currently loaded in `slot`.
    loaded_voice: Option<String>,
    /// Why the AI voice can't be used right now.
    error: Option<String>,
    /// Loading failed: don't retry until the person asks.
    failed: bool,
    voices: Vec<VoiceEntry>,
    /// Start the voice as soon as the AI is ready.
    start_when_ready: bool,
    form: Option<NewVoiceForm>,
    job: Option<VoiceJob>,
    msg: Option<(String, bool)>,
}

/// The neural voice (RVC): its networks, loaded in the background on the graphics card.
struct RvcState {
    dir: Option<PathBuf>,
    slot: RvcSlot,
    loading: Option<Arc<Mutex<Option<Result<(), String>>>>>,
    loaded: bool,
    error: Option<String>,
    /// Loading failed: don't retry until the person asks.
    failed: bool,
    /// Start the voice as soon as the networks are ready.
    start_when_ready: bool,
}

type LoadResult = Result<(Vec<f32>, f32, Vec<(f32, f32)>), String>;

struct LoadJob {
    path: PathBuf,
    result: Arc<Mutex<Option<LoadResult>>>,
}

pub struct ScreenshotJob {
    path: PathBuf,
    frames: u32,
    requested: bool,
    done: Arc<Mutex<Option<Result<(), String>>>>,
    /// Check run of the whole AI start on the silent virtual-cable loop (CABLE Output in,
    /// CABLE Input out): the picture is taken once the voice has run for a few seconds.
    pub cable_demo: bool,
    /// Show the classic voice (and its advanced settings) in the picture.
    pub classic: bool,
    pub advanced: bool,
    running_since: Option<u32>,
    /// Tab to show in the picture ("live", "file" or "help").
    pub tab: String,
}

impl ScreenshotJob {
    pub fn new(path: PathBuf) -> Self {
        Self { path, frames: 0, requested: false, done: Arc::new(Mutex::new(None)), cable_demo: false, classic: false, advanced: false, running_since: None, tab: "live".into() }
    }
}

pub struct VoixElleApp {
    settings: Settings,
    params: VoiceParams,
    shared: Arc<SharedParams>,
    engine: Option<Engine>,
    engine_error: Option<String>,
    inputs: Vec<DeviceInfo>,
    outputs: Vec<DeviceInfo>,
    tab: Tab,
    history: VecDeque<(f32, f32, f32)>,
    t_live: f32,
    in_meter: f32,
    out_meter: f32,
    shown_f0_in: f32,
    shown_f0_out: f32,
    calib: Option<Calibration>,
    calib_msg: Option<(String, bool)>,
    recording: Option<Recording>,
    record_msg: Option<String>,
    /// "Test 5 s": when the take started, and the last take (samples, rate) to replay.
    quick_test: Option<std::time::Instant>,
    last_take: Option<(Arc<Vec<f32>>, f32)>,
    file: Option<LoadedFile>,
    load_job: Option<LoadJob>,
    processed: Option<(Arc<Vec<f32>>, Vec<(f32, f32)>, VoiceParams)>,
    /// What `processed` was made with ("classic" or "ai:<voice>").
    processed_key: String,
    job: Option<Job>,
    ai: AiState,
    rvc: RvcState,
    params_changed_at: Instant,
    player: Option<(Player, PlayKind)>,
    file_msg: Option<(String, bool)>,
    show_advanced: bool,
    screenshot: Option<ScreenshotJob>,
    settings_dirty: bool,
    last_save: Instant,
    // microphone health
    engine_started_at: Option<Instant>,
    heard_voice: bool,
    agc_db: f32,
    /// Room echo the microphone picks up, as last measured (s; 0 = not yet).
    echo_rt60: f32,
    mic_search: Option<Arc<Mutex<Option<Vec<audio::LiveMic>>>>>,
    /// Working microphones found when the chosen one gives no sound (offered as buttons).
    mic_alternatives: Option<Vec<audio::LiveMic>>,
    /// The chosen microphone has given no sound at all since the voice was started.
    mic_silent: bool,
    /// Short audio glitches Windows reported since the voice was started.
    glitches: u64,
    // Discord cable test (peak level heard on "CABLE Output", -1 = could not listen)
    cable_test: Option<Arc<Mutex<Option<f32>>>>,
    /// Which programs record from which microphone (Windows audio sessions), refreshed
    /// every few seconds, to catch Discord or a game still listening to the real voice.
    mic_users: Arc<Mutex<Option<Vec<audio::CaptureUse>>>>,
    mic_users_busy: Arc<AtomicBool>,
    mic_users_at: Option<Instant>,
    cable_msg: Option<(String, bool)>,
    /// The saved voice, left as it came, got the new tuning at this start (said once).
    voice_upgraded: bool,
    /// The neural voice was switched on at this start, as the new method (said once).
    rvc_switched: bool,
}

impl VoixElleApp {
    pub fn new(cc: &eframe::CreationContext<'_>, screenshot: Option<ScreenshotJob>) -> Self {
        theme::apply(&cc.egui_ctx);
        let mut settings = if screenshot.is_some() { Settings::default() } else { Settings::load() };
        let mut params = settings.params.to_params(settings.user_hz);
        // Voices saved from an older tuning get the improved one (calibration kept).
        // Version 7: the standard engine (PSOLA + resonance filter) replaces the vocoder,
        // whose sound quality was poor.
        if settings.preset_version < 7 {
            params.vocoder = false;
            params.env_warp = true;
        }
        let mut upgraded = settings.preset_version < presets::PRESET_VERSION;
        let voice_upgraded = presets::upgrade(&settings.preset_id, &mut params, settings.user_hz, settings.preset_version);
        settings.preset_version = presets::PRESET_VERSION;
        // Round 18 ("les voix c'est nul, essaie une autre méthode"): the neural voice, the new
        // method, is switched on once for everyone who had not tried it (one click goes back).
        let rvc_switched = !settings.rvc_offered && screenshot.is_none() && rvc::models_dir().is_some();
        if rvc_switched {
            settings.engine_kind = 2;
            upgraded = true;
        }
        settings.rvc_offered = true;
        let shared = Arc::new(SharedParams::new(params));
        let models_dir = ai::models_dir();
        let voices = ai_live::list_voices(models_dir.as_deref());
        let ai_state = AiState {
            models_dir,
            slot: Arc::new(Mutex::new(None)),
            loading: None,
            loading_name: String::new(),
            loaded_voice: None,
            error: None,
            failed: false,
            voices,
            start_when_ready: false,
            form: None,
            job: None,
            msg: None,
        };
        let mut app = Self {
            inputs: audio::list_inputs(),
            outputs: audio::list_outputs(),
            settings,
            params,
            shared,
            engine: None,
            engine_error: None,
            tab: match screenshot.as_ref().map(|s| s.tab.as_str()) {
                Some("file") => Tab::File,
                Some("help") => Tab::Help,
                _ => Tab::Live,
            },
            history: VecDeque::with_capacity(2048),
            t_live: 0.0,
            in_meter: 0.0,
            out_meter: 0.0,
            shown_f0_in: 0.0,
            shown_f0_out: 0.0,
            calib: None,
            calib_msg: None,
            recording: None,
            record_msg: None,
            quick_test: None,
            last_take: None,
            file: None,
            load_job: None,
            processed: None,
            processed_key: String::new(),
            job: None,
            ai: ai_state,
            rvc: RvcState { dir: rvc::models_dir(), slot: Arc::new(Mutex::new(None)), loading: None, loaded: false, error: None, failed: false, start_when_ready: false },
            params_changed_at: Instant::now(),
            player: None,
            file_msg: None,
            show_advanced: false,
            screenshot,
            settings_dirty: upgraded,
            last_save: Instant::now(),
            engine_started_at: None,
            heard_voice: false,
            agc_db: 0.0,
            echo_rt60: 0.0,
            mic_search: None,
            mic_alternatives: None,
            mic_silent: false,
            glitches: 0,
            cable_test: None,
            mic_users: Arc::new(Mutex::new(None)),
            mic_users_busy: Arc::new(AtomicBool::new(false)),
            mic_users_at: None,
            cable_msg: None,
            voice_upgraded,
            rvc_switched,
        };
        // Get the AI voice ready in the background, so "Activer" starts at once.
        if app.screenshot.is_none() {
            app.ensure_ai();
            app.ensure_rvc();
        }
        if let Some(s) = &app.screenshot {
            if s.classic {
                app.settings.engine_kind = 0;
            }
            app.show_advanced = s.advanced;
            // Check pictures only: the "new tuning" note, and settings out of their zone.
            if std::env::var("VX_SHOT_UPGRADED").is_ok_and(|v| v == "1") {
                app.voice_upgraded = true;
                app.rvc_switched = true;
            }
            if std::env::var("VX_SHOT_OFFZONE").is_ok_and(|v| v == "1") {
                app.params.formant_ratio = 1.24;
                app.params.breath = 0.8;
            }
        }
        if app.screenshot.as_ref().map(|s| s.cable_demo).unwrap_or(false) {
            // Check run: the virtual cable loop only (silent, never the person's microphone).
            app.settings.input_id = app.inputs.iter().find(|d| d.name.to_lowercase().starts_with("cable output")).map(|d| d.id.clone());
            app.settings.output_id = app.outputs.iter().find(|d| d.name.to_lowercase().starts_with("cable input")).map(|d| d.id.clone());
            app.settings.monitor_enabled = false;
            if app.settings.input_id.is_some() && app.settings.output_id.is_some() {
                app.ensure_ai();
                app.ai.start_when_ready = true;
            }
        }
        app
    }

    // ------------------------------------------------------------------ engine

    fn engine_config(&self) -> EngineConfig {
        let ai_on = self.settings.ai_mode() && self.ai.loaded_voice.is_some();
        let rvc_on = self.settings.rvc_mode() && self.rvc.loaded;
        EngineConfig {
            input_id: self.settings.input_id.clone(),
            output_id: self.settings.output_id.clone(),
            monitor_id: self.settings.monitor_id.clone(),
            monitor_enabled: self.settings.monitor_enabled,
            buffer_ms: if ai_on || rvc_on { self.settings.ai_buffer_ms() } else { self.settings.buffer_ms() },
            // Start from the microphone gain learnt last time for this microphone.
            initial_gain_db: if self.settings.last_gain_input == self.settings.input_id { self.settings.last_gain_db } else { 0.0 },
            ai: if ai_on { Some((self.ai.slot.clone(), ai_live::shape_for(self.settings.latency_choice))) } else { None },
            rvc: if rvc_on {
                Some(audio::RvcLive {
                    slot: self.rvc.slot.clone(),
                    shape: rvc::shape_for(self.settings.latency_choice),
                    sid: self.settings.rvc_voice,
                    target_hz: self.settings.rvc_pitch_hz,
                    center_hz: self.settings.user_hz,
                })
            } else {
                None
            },
        }
    }

    fn start_engine(&mut self) {
        // The neural voice needs its networks first: start as soon as they are ready.
        if self.settings.rvc_mode() && !self.rvc.loaded {
            self.engine = None;
            if self.rvc.failed {
                self.engine_error = self.rvc.error.clone();
                return;
            }
            self.rvc.start_when_ready = true;
            self.ensure_rvc();
            return;
        }
        // The AI voice needs its networks first: start as soon as they are ready.
        if self.settings.ai_mode() && self.ai.loaded_voice.is_none() {
            self.engine = None;
            if self.ai.failed {
                self.engine_error = self.ai.error.clone();
                return;
            }
            self.ai.start_when_ready = true;
            self.ensure_ai();
            return;
        }
        self.engine = None;
        match Engine::start(&self.engine_config(), self.shared.clone()) {
            Ok(e) => {
                self.engine = Some(e);
                self.engine_error = None;
                self.history.clear();
                self.engine_started_at = Some(Instant::now());
                self.heard_voice = false;
                self.mic_search = None;
                self.mic_alternatives = None;
                self.mic_silent = false;
            }
            Err(msg) => self.engine_error = Some(msg),
        }
    }

    fn stop_engine(&mut self) {
        self.finish_recording();
        self.calib = None;
        self.ai.start_when_ready = false;
        self.rvc.start_when_ready = false;
        if let Some(e) = &self.engine {
            if self.heard_voice {
                self.settings.last_gain_db = e.telemetry.agc_db.load();
                self.settings.last_gain_input = self.settings.input_id.clone();
                self.settings_dirty = true;
            }
        }
        self.engine = None;
        self.engine_started_at = None;
        self.in_meter = 0.0;
        self.out_meter = 0.0;
    }

    /// Watch the microphone. The microphone the person chose is always kept: some devices
    /// (NVIDIA Broadcast with its noise removal) give pure digital silence whenever nobody
    /// talks, which is normal. If a microphone has given no sound at all since the voice
    /// was started, other working microphones are looked up and offered as buttons.
    fn check_microphone(&mut self) {
        let Some(engine) = &self.engine else { return };
        let t = &engine.telemetry;
        self.agc_db = t.agc_db.load();
        self.echo_rt60 = t.echo_rt60.load();
        if t.speaking.load(Ordering::Relaxed) {
            self.heard_voice = true;
        }
        let elapsed = self.engine_started_at.map(|s| s.elapsed()).unwrap_or_default();
        let never_sound = !t.ever_sound.load(Ordering::Relaxed);
        let no_callbacks = t.callbacks.load(Ordering::Relaxed) == 0;
        self.mic_silent = (never_sound && elapsed > Duration::from_secs(4)) || (no_callbacks && elapsed > Duration::from_secs(2));
        if self.mic_silent && self.mic_search.is_none() && self.mic_alternatives.is_none() {
            let slot = Arc::new(Mutex::new(None));
            let s2 = slot.clone();
            let exclude = engine.info.input_id.clone();
            std::thread::spawn(move || {
                let found = audio::find_live_mics(Some(&exclude));
                if let Ok(mut g) = s2.lock() {
                    *g = Some(found);
                }
            });
            self.mic_search = Some(slot);
        }
        let mut found = None;
        if let Some(slot) = &self.mic_search {
            if let Ok(mut g) = slot.try_lock() {
                found = g.take();
            }
        }
        if let Some(list) = found {
            self.mic_search = None;
            self.mic_alternatives = Some(list);
        }
    }

    /// Switch to another microphone (from the suggestions) and restart the voice.
    fn use_microphone(&mut self, id: String) {
        self.settings.input_id = Some(id);
        self.settings_dirty = true;
        self.mic_alternatives = None;
        self.restart_if_running();
    }

    fn restart_if_running(&mut self) {
        if self.engine.is_some() {
            self.stop_engine();
            self.start_engine();
        }
    }

    // ------------------------------------------------------------ neural voice

    /// Load the neural voice's networks (once) on the graphics card, in the background.
    fn ensure_rvc(&mut self) {
        if !self.settings.rvc_mode() || self.rvc.loaded || self.rvc.loading.is_some() || self.rvc.failed || self.screenshot.is_some() {
            return;
        }
        let Some(dir) = self.rvc.dir.clone() else {
            self.rvc.error = Some("Les fichiers de la voix neuronale sont introuvables (dossier « models/rvc » à côté du programme).".into());
            self.rvc.failed = true;
            return;
        };
        let slot = self.rvc.slot.clone();
        let result = Arc::new(Mutex::new(None));
        let r2 = result.clone();
        std::thread::spawn(move || {
            let res = (|| -> Result<(), String> {
                let m = rvc::load_live(&dir).map_err(|e| format!("la voix neuronale a besoin d'une carte graphique compatible DirectX 12 (NVIDIA, AMD ou Intel récente) : {e}"))?;
                let mut g = slot.lock().map_err(|_| "erreur interne".to_string())?;
                *g = Some(RvcRuntime { rvc: m });
                Ok(())
            })();
            if let Ok(mut g) = r2.lock() {
                *g = Some(res);
            }
        });
        self.rvc.loading = Some(result);
        self.rvc.error = None;
    }

    fn poll_rvc(&mut self) {
        let mut res = None;
        if let Some(l) = &self.rvc.loading {
            if let Ok(mut g) = l.try_lock() {
                res = g.take();
            }
        }
        if let Some(r) = res {
            self.rvc.loading = None;
            match r {
                Ok(()) => {
                    self.rvc.loaded = true;
                    self.rvc.error = None;
                    if self.rvc.start_when_ready {
                        self.rvc.start_when_ready = false;
                        self.start_engine();
                    }
                }
                Err(e) => {
                    self.rvc.error = Some(e);
                    self.rvc.failed = true;
                    if self.rvc.start_when_ready {
                        self.rvc.start_when_ready = false;
                        self.engine_error = self.rvc.error.clone();
                    }
                }
            }
        }
        if self.settings.rvc_mode() {
            self.ensure_rvc();
        }
    }

    /// Choose another neural voice (restarts the live voice to use it).
    fn select_rvc_voice(&mut self, sid: i64) {
        if self.settings.rvc_voice == sid {
            return;
        }
        self.settings.rvc_voice = sid;
        self.settings_dirty = true;
        self.restart_if_running();
    }

    // ---------------------------------------------------------------- AI voice

    /// The chosen AI voice (or the first one when it disappeared).
    fn current_voice(&self) -> Option<&VoiceEntry> {
        self.ai.voices.iter().find(|v| v.id == self.settings.ai_voice).or_else(|| self.ai.voices.first())
    }

    /// Load the networks (once) and the chosen voice in the background.
    fn ensure_ai(&mut self) {
        if !self.settings.ai_mode() || self.ai.loading.is_some() || self.ai.failed {
            return;
        }
        let Some(dir) = self.ai.models_dir.clone() else {
            self.ai.error = Some("Les fichiers de l'IA sont introuvables (le dossier « models » doit être à côté du programme).".into());
            self.ai.failed = true;
            return;
        };
        let Some(voice) = self.current_voice().cloned() else {
            self.ai.error = Some("Aucune voix IA n'est installée.".into());
            self.ai.failed = true;
            return;
        };
        if self.ai.loaded_voice.as_deref() == Some(voice.id.as_str()) {
            return;
        }
        let slot = self.ai.slot.clone();
        let result = Arc::new(Mutex::new(None));
        let r2 = result.clone();
        let id = voice.id.clone();
        std::thread::spawn(move || {
            let res = (|| -> Result<String, String> {
                let set = Arc::new(ai::MatchingSet::load(&voice.path).map_err(|e| format!("Voix « {} » illisible : {e}", voice.name))?);
                let need_models = slot.lock().map(|g| g.is_none()).unwrap_or(true);
                if need_models {
                    let models = ai_live::load_live_models(&dir).map_err(|e| {
                        format!("la voix IA a besoin d'une carte graphique compatible DirectX 12 (NVIDIA, AMD ou Intel récente) : {e}")
                    })?;
                    let mut g = slot.lock().map_err(|_| "erreur interne".to_string())?;
                    *g = Some(AiRuntime { models, set, voice_id: id.clone() });
                } else {
                    let mut g = slot.lock().map_err(|_| "erreur interne".to_string())?;
                    if let Some(rt) = g.as_mut() {
                        rt.set = set;
                        rt.voice_id = id.clone();
                    }
                }
                Ok(id)
            })();
            if let Ok(mut g) = r2.lock() {
                *g = Some(res);
            }
        });
        self.ai.loading_name = self.current_voice().map(|v| v.name.clone()).unwrap_or_default();
        self.ai.loading = Some(result);
        self.ai.error = None;
    }

    fn poll_ai(&mut self) {
        let mut res = None;
        if let Some(l) = &self.ai.loading {
            if let Ok(mut g) = l.try_lock() {
                res = g.take();
            }
        }
        if let Some(r) = res {
            self.ai.loading = None;
            match r {
                Ok(id) => {
                    self.ai.loaded_voice = Some(id);
                    self.ai.error = None;
                    if self.ai.start_when_ready {
                        self.ai.start_when_ready = false;
                        self.start_engine();
                    }
                }
                Err(e) => {
                    self.ai.error = Some(e);
                    self.ai.failed = true;
                    if self.ai.start_when_ready {
                        self.ai.start_when_ready = false;
                        self.engine_error = self.ai.error.clone();
                    }
                }
            }
        }
        // Making a voice from a recording.
        let mut made = None;
        if let Some(j) = &self.ai.job {
            if let Ok(mut g) = j.result.try_lock() {
                made = g.take();
            }
        }
        if let Some(r) = made {
            let name = self.ai.job.take().map(|j| j.name).unwrap_or_default();
            match r {
                Ok(v) => {
                    self.ai.voices = ai_live::list_voices(self.ai.models_dir.as_deref());
                    self.ai.msg = Some((format!("Voix « {name} » créée ({:.0} min de parole) et choisie.", v.minutes.max(0.5)).replace('.', ","), true));
                    self.select_ai_voice(v.id);
                }
                Err(e) => self.ai.msg = Some((e, false)),
            }
        }
        // The chosen voice changed (or the AI was just chosen): load it.
        if self.settings.ai_mode() && self.screenshot.is_none() {
            self.ensure_ai();
        }
    }

    /// Classic voice changer (0), AI voice (1) or neural voice (2).
    fn set_engine_kind(&mut self, kind: u8) {
        if self.settings.engine_kind == kind {
            return;
        }
        self.settings.engine_kind = kind;
        self.settings_dirty = true;
        self.ai.failed = false;
        self.rvc.failed = false;
        self.engine_error = None;
        if kind == 1 {
            self.ensure_ai();
        }
        if kind == 2 {
            self.ensure_rvc();
        }
        if self.engine.is_some() {
            self.stop_engine();
            self.start_engine();
        } else {
            self.ai.start_when_ready = false;
            self.rvc.start_when_ready = false;
        }
    }

    fn select_ai_voice(&mut self, id: String) {
        self.settings.ai_voice = id;
        self.settings_dirty = true;
        self.ai.failed = false;
        self.ai.error = None;
        self.ensure_ai();
    }

    fn pick_voice_file(&mut self) {
        let picked = rfd::FileDialog::new()
            .set_title("Choisir un enregistrement de la voix de femme (avec son accord)")
            .add_filter("Fichiers audio", &["wav", "mp3", "flac", "ogg", "oga", "m4a", "aac", "mp4"])
            .pick_file();
        if let Some(path) = picked {
            let name = path.file_stem().map(|s| s.to_string_lossy().to_string()).unwrap_or_else(|| "Ma voix".into());
            self.ai.form = Some(NewVoiceForm { path, name, consent: false });
            self.ai.msg = None;
        }
    }

    fn start_voice_job(&mut self) {
        let Some(form) = self.ai.form.take() else { return };
        let Some(dir) = self.ai.models_dir.clone() else { return };
        let progress = Arc::new(AtomicF32::new(0.0));
        let result = Arc::new(Mutex::new(None));
        let (p2, r2) = (progress.clone(), result.clone());
        let name = form.name.trim().to_string();
        let name = if name.is_empty() { "Ma voix".to_string() } else { name };
        let n2 = name.clone();
        std::thread::spawn(move || {
            let res = match ai_live::custom_voices_dir() {
                Some(dest) => ai_live::create_voice(&dir, &form.path, &n2, &dest, |f| p2.store(f)),
                None => Err("Dossier des voix introuvable.".to_string()),
            };
            if let Ok(mut g) = r2.lock() {
                *g = Some(res);
            }
        });
        self.ai.job = Some(VoiceJob { progress, result, name });
    }

    fn delete_current_voice(&mut self) {
        let Some(v) = self.current_voice().cloned() else { return };
        match ai_live::delete_voice(&v) {
            Ok(()) => {
                self.ai.voices = ai_live::list_voices(self.ai.models_dir.as_deref());
                self.ai.msg = Some((format!("Voix « {} » supprimée.", v.name), true));
                let first = self.ai.voices.first().map(|v| v.id.clone()).unwrap_or_default();
                self.select_ai_voice(first);
            }
            Err(e) => self.ai.msg = Some((e, false)),
        }
    }

    fn poll_engine(&mut self) {
        let mut failed = None;
        let mut restart = false;
        if let Some(engine) = &mut self.engine {
            let t = &engine.telemetry;
            if t.failed.load(Ordering::Relaxed) {
                failed = Some(t.error.lock().ok().and_then(|g| g.clone()).unwrap_or_else(|| "Le son s'est arrêté.".into()));
            }
            if t.needs_restart.swap(false, Ordering::Relaxed) {
                restart = true;
            }
            self.glitches = t.glitches.load(Ordering::Relaxed);
            let ip = t.in_peak.load();
            t.in_peak.store(0.0);
            let op = t.out_peak.load();
            t.out_peak.store(0.0);
            self.in_meter = ip.max(self.in_meter * 0.85);
            self.out_meter = op.max(self.out_meter * 0.85);
            while let Ok(fr) = engine.frames.pop() {
                self.t_live += 0.005;
                self.history.push_back((self.t_live, fr.f0_in, fr.f0_out));
                if fr.voiced && fr.f0_in > 0.0 {
                    self.shown_f0_in = fr.f0_in;
                    self.shown_f0_out = fr.f0_out;
                    if let Some(c) = &mut self.calib {
                        c.values.push(fr.f0_in);
                    }
                }
            }
            while let Some(&(t0, _, _)) = self.history.front() {
                if t0 < self.t_live - HISTORY_S - 0.5 {
                    self.history.pop_front();
                } else {
                    break;
                }
            }
        }
        if let Some(msg) = failed {
            self.stop_engine();
            if msg.contains("voix IA") {
                // The graphics card may have been reset: load the networks again next time.
                if let Ok(mut g) = self.ai.slot.lock() {
                    *g = None;
                }
                self.ai.loaded_voice = None;
            }
            self.engine_error = Some(msg);
        } else if restart {
            // The device changed its format: rebuild the streams and carry on.
            self.restart_if_running();
        }
        // Calibration progress.
        let mut finished = None;
        if let Some(c) = &self.calib {
            if c.values.len() >= CALIB_FRAMES {
                let mut v = c.values.clone();
                v.sort_by(|a, b| a.partial_cmp(b).unwrap());
                finished = Some(Ok(v[v.len() / 2]));
            } else if c.started.elapsed() > Duration::from_secs(30) {
                finished = Some(Err(()));
            }
        }
        if let Some(res) = finished {
            self.calib = None;
            match res {
                Ok(hz) => {
                    self.settings.user_hz = hz;
                    let preset = presets::find(&self.settings.preset_id).unwrap_or(&PRESETS[0]);
                    self.params = preset.apply(&self.params, hz);
                    let kind = if hz < 160.0 { "plutôt masculine" } else if hz < 190.0 { "plutôt neutre" } else { "déjà aiguë" };
                    self.calib_msg = Some((
                        format!(
                            "Votre voix : {:.0} Hz en moyenne ({kind}). Hauteur réglée à {:+.1} demi-tons pour viser {:.0} Hz.",
                            hz, self.params.pitch_semitones, preset.target_hz
                        )
                        .replace('.', ","),
                        true,
                    ));
                    self.mark_dirty();
                }
                Err(()) => {
                    self.calib_msg = Some((
                        "Je n'ai pas assez entendu votre voix. Vérifiez le micro (la barre « Entrée » doit bouger) et réessayez.".into(),
                        false,
                    ));
                }
            }
        }
    }

    fn mark_dirty(&mut self) {
        self.settings_dirty = true;
        self.params_changed_at = Instant::now();
    }

    fn save_settings(&mut self) {
        if self.screenshot.is_some() {
            return;
        }
        self.settings.params = SavedParams::from(&self.params);
        self.settings.save();
        self.settings_dirty = false;
        self.last_save = Instant::now();
    }

    // --------------------------------------------------------------- recording

    fn start_recording(&mut self) {
        let Some(engine) = &self.engine else { return };
        let dir = settings::recordings_dir();
        if let Err(e) = std::fs::create_dir_all(&dir) {
            self.record_msg = Some(format!("Impossible de créer le dossier d'enregistrement : {e}"));
            return;
        }
        let path = free_name(&dir, "ma-voix-feminine", "wav");
        match engine.start_recording(path) {
            Ok(r) => {
                self.recording = Some(r);
                self.record_msg = None;
            }
            Err(e) => self.record_msg = Some(e),
        }
    }

    fn finish_recording(&mut self) {
        if let Some(r) = self.recording.take() {
            match r.finish() {
                Ok(p) => {
                    self.record_msg = Some(format!(
                        "Enregistré : {}",
                        p.file_name().map(|n| n.to_string_lossy().to_string()).unwrap_or_default()
                    ))
                }
                Err(e) => self.record_msg = Some(e),
            }
        }
    }

    /// "Test 5 s": record five seconds of the transformed voice, then play them back. Live,
    /// you also hear your real voice inside your head (and the earphones add a delay), so the
    /// new voice can never sound like a woman to you; a take sounds as others hear it.
    fn start_quick_test(&mut self) {
        let Some(engine) = &self.engine else { return };
        self.player = None;
        let path = std::env::temp_dir().join(format!("voixelle-test-{}.wav", std::process::id()));
        match engine.start_recording(path) {
            Ok(r) => {
                self.recording = Some(r);
                self.quick_test = Some(Instant::now());
                self.record_msg = Some("Parlez normalement pendant 5 secondes…".into());
            }
            Err(e) => self.record_msg = Some(e),
        }
    }

    fn poll_quick_test(&mut self) {
        let Some(t0) = self.quick_test else { return };
        if t0.elapsed().as_secs_f32() < 5.0 && self.engine.is_some() {
            return;
        }
        self.quick_test = None;
        let Some(r) = self.recording.take() else { return };
        let res = r.finish().and_then(|p| {
            let loaded = audio_file::load_audio(&p);
            let _ = std::fs::remove_file(&p);
            loaded
        });
        match res {
            Ok((x, fs)) => {
                self.last_take = Some((Arc::new(x), fs));
                self.play_take();
            }
            Err(e) => self.record_msg = Some(e),
        }
    }

    fn play_take(&mut self) {
        let Some((buf, fs)) = self.last_take.clone() else { return };
        match Player::play(self.listen_device().as_deref(), buf, fs) {
            Ok(p) => {
                self.player = Some((p, PlayKind::Take));
                self.record_msg = Some("Écoute : c'est ta voix comme les autres l'entendent (ne parle pas pendant la lecture).".into());
            }
            Err(e) => self.record_msg = Some(e),
        }
    }

    /// Where the person hears playback: their "hear myself" device, or Windows' default
    /// output when the main output is a virtual cable going to Discord.
    fn listen_device(&self) -> Option<String> {
        let main_is_cable = self
            .settings
            .output_id
            .as_deref()
            .and_then(|id| self.outputs.iter().find(|d| d.id == id))
            .map(|d| audio::is_virtual_cable(&d.name))
            .unwrap_or(false);
        if self.settings.monitor_enabled && self.settings.monitor_id.is_some() {
            self.settings.monitor_id.clone()
        } else if main_is_cable {
            None
        } else {
            self.settings.output_id.clone()
        }
    }

    // ------------------------------------------------------------------- files

    fn open_file_dialog(&mut self) {
        let picked = rfd::FileDialog::new()
            .set_title("Choisir un enregistrement de votre voix")
            .add_filter("Fichiers audio", &["wav", "mp3", "flac", "ogg", "oga", "m4a", "aac", "mp4"])
            .pick_file();
        if let Some(path) = picked {
            self.load_file(path);
        }
    }

    fn load_file(&mut self, path: PathBuf) {
        self.player = None;
        self.processed = None;
        self.processed_key.clear();
        self.job = None;
        self.file = None;
        self.file_msg = None;
        let result = Arc::new(Mutex::new(None));
        let r2 = result.clone();
        let p2 = path.clone();
        std::thread::spawn(move || {
            let res = audio_file::load_audio(&p2).map(|(s, fs)| {
                let track = analysis::pitch_track(&s, fs);
                (s, fs, track)
            });
            if let Ok(mut g) = r2.lock() {
                *g = Some(res);
            }
        });
        self.load_job = Some(LoadJob { path, result });
    }

    fn poll_files(&mut self) {
        // Loading.
        let mut loaded = None;
        if let Some(lj) = &self.load_job {
            if let Ok(mut g) = lj.result.try_lock() {
                if let Some(res) = g.take() {
                    loaded = Some((lj.path.clone(), res));
                }
            }
        }
        if let Some((path, res)) = loaded {
            self.load_job = None;
            match res {
                Ok((samples, fs, track)) => {
                    let name = path.file_name().map(|n| n.to_string_lossy().to_string()).unwrap_or_default();
                    self.file = Some(LoadedFile { path, name, samples: Arc::new(samples), fs, track });
                    self.start_job();
                }
                Err(e) => self.file_msg = Some((e, false)),
            }
        }
        // Processing.
        let mut done = None;
        if let Some(job) = &self.job {
            if let Ok(mut g) = job.result.try_lock() {
                if let Some(res) = g.take() {
                    done = Some((res, job.params));
                }
            }
        }
        if let Some((res, p)) = done {
            let key = self.job.take().map(|j| j.key).unwrap_or_default();
            match res {
                Ok((out, track)) => {
                    self.processed = Some((Arc::new(out), track, p));
                    self.processed_key = key;
                }
                Err(e) => {
                    if !e.is_empty() {
                        self.file_msg = Some((e, false));
                    }
                    // Don't retry the same thing over and over.
                    self.processed_key = key;
                }
            }
        }
        // Re-process when the settings changed (after a short pause).
        if let Some(file) = &self.file {
            let _ = file;
            let key = self.job_key();
            let ai = self.settings.ai_mode() || self.settings.rvc_mode();
            let up_to_date = match (&self.processed, &self.job) {
                (_, Some(j)) => j.key == key && (ai || same_voice(&j.params, &self.params)),
                (Some((_, _, p)), None) => self.processed_key == key && (ai || same_voice(p, &self.params)),
                (None, None) => self.processed_key == key && ai,
            };
            if !up_to_date && self.params_changed_at.elapsed() > Duration::from_millis(500) {
                self.start_job();
            }
        }
        if let Some((pl, _)) = &self.player {
            if pl.finished() {
                self.player = None;
            }
        }
    }

    /// What the file would be transformed with right now.
    fn job_key(&self) -> String {
        if self.settings.rvc_mode() {
            format!("rvc:{}:{:.0}", self.settings.rvc_voice, self.settings.rvc_pitch_hz)
        } else if self.settings.ai_mode() {
            format!("ai:{}", self.current_voice().map(|v| v.id.as_str()).unwrap_or("?"))
        } else {
            "classic".into()
        }
    }

    fn start_job(&mut self) {
        if let Some(j) = &self.job {
            j.cancel.store(true, Ordering::Relaxed);
        }
        let Some(file) = &self.file else { return };
        let samples = file.samples.clone();
        let fs = file.fs;
        let mut params = self.params;
        params.active = true;
        let progress = Arc::new(AtomicF32::new(0.0));
        let cancel = Arc::new(AtomicBool::new(false));
        let result = Arc::new(Mutex::new(None));
        let (p2, c2, r2) = (progress.clone(), cancel.clone(), result.clone());
        let key = self.job_key();
        if self.settings.rvc_mode() {
            // Neural voice: the whole file, with its own copy of the networks (the live voice
            // may be using the loaded one).
            let dir = self.rvc.dir.clone();
            let (sid, target) = (self.settings.rvc_voice, self.settings.rvc_pitch_hz);
            std::thread::spawn(move || {
                let res = (|| -> Result<(Vec<f32>, Vec<(f32, f32)>), String> {
                    let dir = dir.ok_or("Les fichiers de la voix neuronale sont introuvables.")?;
                    p2.store(0.05);
                    let x48 = ai::resample(&samples, fs, rvc::SR_OUT);
                    let (med, _, _) = analysis::speech_pitch(&x48, rvc::SR_OUT);
                    p2.store(0.15);
                    if c2.load(Ordering::Relaxed) {
                        return Err(String::new());
                    }
                    let mut m = rvc::Rvc::load(&dir, rvc::LIVE_T, rvc::LIVE_R, true, None)?;
                    p2.store(0.4);
                    if c2.load(Ordering::Relaxed) {
                        return Err(String::new());
                    }
                    let y48 = m.convert(&x48, sid, target / med.max(60.0), 7)?;
                    p2.store(0.9);
                    let y = ai::resample(&y48, rvc::SR_OUT, fs);
                    let track = analysis::pitch_track(&y, fs);
                    p2.store(1.0);
                    Ok((y, track))
                })();
                if let Ok(mut g) = r2.lock() {
                    *g = Some(res);
                }
            });
            self.job = Some(Job { progress, cancel, result, params, key });
            return;
        }
        if self.settings.ai_mode() {
            // AI voice: the whole file at once (the networks see all of it: best quality).
            let dir = self.ai.models_dir.clone();
            let voice = self.current_voice().cloned();
            // Reuse the voice already loaded for the live voice when it is the same.
            let loaded = self
                .ai
                .slot
                .lock()
                .ok()
                .and_then(|g| g.as_ref().filter(|rt| Some(&rt.voice_id) == voice.as_ref().map(|v| &v.id)).map(|rt| rt.set.clone()));
            std::thread::spawn(move || {
                let res = (|| -> Result<(Vec<f32>, Vec<(f32, f32)>), String> {
                    let dir = dir.ok_or("Les fichiers de l'IA sont introuvables.")?;
                    let voice = voice.ok_or("Aucune voix IA n'est installée.")?;
                    p2.store(0.05);
                    let set = match loaded {
                        Some(s) => s,
                        None => Arc::new(ai::MatchingSet::load(&voice.path)?),
                    };
                    p2.store(0.15);
                    if c2.load(Ordering::Relaxed) {
                        return Err(String::new());
                    }
                    let mut models = ai::Models::load(&dir, true)?;
                    p2.store(0.35);
                    if c2.load(Ordering::Relaxed) {
                        return Err(String::new());
                    }
                    let y16 = ai::convert_offline(&mut models, &set, &samples, fs)?;
                    p2.store(0.9);
                    let y = ai::resample(&y16, ai::SR, fs);
                    let track = analysis::pitch_track(&y, fs);
                    p2.store(1.0);
                    Ok((y, track))
                })();
                if let Ok(mut g) = r2.lock() {
                    *g = Some(res);
                }
            });
            self.job = Some(Job { progress, cancel, result, params, key });
            return;
        }
        std::thread::spawn(move || {
            let res = process_offline(&samples, fs, &params, |f| {
                p2.store(f);
                !c2.load(Ordering::Relaxed)
            });
            let out = match res {
                Some(out) => {
                    let track = analysis::pitch_track(&out, fs);
                    Ok((out, track))
                }
                None => Err(String::new()),
            };
            if let Ok(mut g) = r2.lock() {
                *g = Some(out);
            }
        });
        self.job = Some(Job { progress, cancel, result, params, key });
    }

    fn play(&mut self, kind: PlayKind) {
        self.player = None;
        let Some(file) = &self.file else { return };
        let buf = match kind {
            PlayKind::Original => file.samples.clone(),
            PlayKind::Take => return,
            PlayKind::Transformed => match &self.processed {
                Some((b, _, _)) => b.clone(),
                None => return,
            },
        };
        // Play where the person can hear it.
        let device = self.listen_device();
        match Player::play(device.as_deref(), buf, file.fs) {
            Ok(p) => self.player = Some((p, kind)),
            Err(e) => self.file_msg = Some((e, false)),
        }
    }

    fn export(&mut self) {
        let (Some(file), Some((buf, _, _))) = (&self.file, &self.processed) else { return };
        let stem = file.path.file_stem().map(|s| s.to_string_lossy().to_string()).unwrap_or_else(|| "voix".into());
        let dir = settings::recordings_dir();
        let _ = std::fs::create_dir_all(&dir);
        let picked = rfd::FileDialog::new()
            .set_title("Enregistrer la voix transformée")
            .set_directory(&dir)
            .set_file_name(format!("{stem}-voix-feminine.wav"))
            .add_filter("Fichier WAV", &["wav"])
            .save_file();
        if let Some(mut path) = picked {
            if path.extension().is_none() {
                path.set_extension("wav");
            }
            match audio_file::save_wav(&path, buf, file.fs) {
                Ok(()) => self.file_msg = Some((format!("Enregistré : {}", path.display()), true)),
                Err(e) => self.file_msg = Some((e, false)),
            }
        }
    }

    // ----------------------------------------------------------------- drawing

    fn header(&mut self, ui: &mut Ui) {
        egui::Panel::top("header")
            .frame(egui::Frame::NONE.fill(PANEL).inner_margin(Margin::symmetric(18, 10)))
            .show_separator_line(false)
            .show(ui, |ui| {
                ui.horizontal(|ui| {
                    theme::logo(ui, 38.0);
                    ui.add_space(4.0);
                    ui.vertical(|ui| {
                        ui.add_space(1.0);
                        ui.label(RichText::new("VoixElle").size(21.0).strong().color(Color32::WHITE));
                        ui.label(theme::muted("Modificateur de voix féminine en temps réel"));
                    });
                    ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                        for (tab, label) in [(Tab::Help, "❓  Aide"), (Tab::File, "📁  Fichier audio"), (Tab::Live, "🎙  En direct")].into_iter() {
                            let selected = self.tab == tab;
                            let text = RichText::new(label).size(14.5).color(if selected { Color32::WHITE } else { MUTED });
                            let b = egui::Button::new(text)
                                .fill(if selected { PINK.gamma_multiply(0.9) } else { CARD })
                                .stroke(Stroke::new(1.0, if selected { PINK } else { STROKE }))
                                .corner_radius(CornerRadius::same(18))
                                .min_size(vec2(0.0, 34.0));
                            if ui.add(b).clicked() {
                                self.tab = tab;
                            }
                        }
                    });
                });
            });
    }

    fn status_bar(&mut self, ui: &mut Ui) {
        egui::Panel::bottom("status")
            .frame(egui::Frame::NONE.fill(PANEL).inner_margin(Margin::symmetric(18, 6)))
            .show_separator_line(false)
            .show(ui, |ui| {
                ui.horizontal(|ui| {
                    if let Some(e) = &self.engine {
                        ui.label(RichText::new("●").color(GREEN));
                        let mut s = format!("En marche — {} → {}", short(&e.info.input_name), short(&e.info.output_name));
                        if let Some(m) = &e.info.monitor_name {
                            s.push_str(&format!(" (+ retour : {})", short(m)));
                        }
                        ui.label(RichText::new(s).size(12.5));
                        ui.label(theme::muted(format!("• {} Hz • délai ≈ {:.0} ms", e.info.sample_rate, e.info.latency_ms)));
                    } else {
                        ui.label(RichText::new("●").color(MUTED));
                        ui.label(theme::muted("Arrêté — cliquez sur « Activer » pour transformer votre voix"));
                    }
                    if let Some(err) = &self.engine_error {
                        ui.label(RichText::new(format!("⚠ {err}")).color(RED).size(12.5));
                    }
                });
            });
    }

    /// What really decides how real the classic voice sounds, said plainly, with the way
    /// to the AI voice (the only one that replaces the voice itself).
    fn realism_card(&mut self, ui: &mut Ui) {
        theme::card(ui, "Pour une voix vraiment réaliste", |ui| {
            ui.label(theme::muted(
                "La voix classique transforme votre propre voix : elle garde votre façon de parler, et une oreille attentive peut encore la deviner. Ce qui compte le plus :",
            ));
            let echo = if self.echo_rt60 >= 0.22 {
                format!(" (votre micro : écho fort, {:.1} s)", self.echo_rt60)
            } else if self.echo_rt60 > 0.0 {
                " (votre micro : peu d'écho ✔)".to_string()
            } else {
                String::new()
            };
            ui.label(RichText::new(format!("1. Un micro proche : micro-casque, ou micro à 10-20 cm de la bouche. L'écho de la pièce rend la voix métallique{echo}.")).size(12.5));
            ui.label(RichText::new("2. La voix neuronale (nouvelle méthode) : votre voix est entièrement refaite avec la voix d'une vraie femme enregistrée, en haute qualité, même si votre micro résonne. C'est la façon la plus sûre qu'on n'entende pas la différence.").size(12.5));
            ui.label(RichText::new("3. Gardez les réglages dans leur zone naturelle (le trait vert sous chaque curseur), parlez léger, sans forcer dans les graves, et vérifiez avec « Test 5 s ».").size(12.5));
            if ui.button("Essayer la voix neuronale").clicked() {
                self.set_engine_kind(2);
            }
        });
    }

    fn voice_cards(&mut self, ui: &mut Ui) {
        let current = presets::find(&self.settings.preset_id).filter(|p| p.matches(&self.params));
        theme::card(ui, "Choisir une voix", |ui| {
            let spacing = 8.0;
            let avail = ui.available_width();
            let per_row = if avail >= 5.0 * 136.0 + 4.0 * spacing { 5 } else { 3 };
            let w = ((avail - (per_row as f32 - 1.0) * spacing) / per_row as f32).floor();
            let mut clicked = None;
            ui.spacing_mut().item_spacing = vec2(spacing, spacing);
            for row in PRESETS.chunks(per_row) {
                ui.horizontal_top(|ui| {
                    for p in row {
                        let sel = current.map(|c| c.id == p.id).unwrap_or(false);
                        if theme::voice_card(ui, p.name, p.description, sel, w).clicked() {
                            clicked = Some(p);
                        }
                    }
                });
            }
            if current.is_none() {
                ui.label(theme::muted("Voix personnalisée (vos réglages). Cliquez sur une carte pour revenir à une voix prête."));
            }
            if self.voice_upgraded {
                ui.label(
                    RichText::new("✔ Votre voix a reçu les nouveaux réglages naturels, mesurés sur de vraies voix d'hommes et de femmes : timbre ajusté sur les résonances de vraies femmes (+16 %), moins de souffle ajouté.")
                        .size(12.0)
                        .color(GREEN),
                );
            }
            if let Some(p) = clicked {
                self.settings.preset_id = p.id.to_string();
                self.params = p.apply(&self.params, self.settings.user_hz);
                self.voice_upgraded = false;
                self.mark_dirty();
            }
        });
    }

    /// AI voice or classic voice changer.
    fn engine_choice(&mut self, ui: &mut Ui) {
        theme::card(ui, "Type de voix", |ui| {
            let spacing = 8.0;
            let kind = self.settings.engine_kind;
            let mut pick = None;
            ui.spacing_mut().item_spacing = vec2(spacing, spacing);
            // The neural voice first and full width: the new method.
            let full = ui.available_width();
            if theme::choice_card(
                ui,
                "Voix neuronale (nouvelle méthode)",
                "Votre voix est entièrement refaite par un réseau de neurones avec la voix d'une vraie femme enregistrée : vos mots, votre accent et votre mélodie, son timbre à elle, en haute qualité. Le plus réaliste, même avec un micro qui résonne (carte graphique, environ 0,3 s de délai).",
                Some("Recommandé"),
                kind == 2,
                full,
            )
            .clicked()
            {
                pick = Some(2);
            }
            let w = ((full - spacing) / 2.0).floor();
            ui.horizontal_top(|ui| {
                if theme::choice_card(
                    ui,
                    "Voix IA (ancienne)",
                    "Une voix française enregistrée recolle vos sons un par un. Son plus étouffé que la voix neuronale (carte graphique, environ 0,3 s de délai).",
                    None,
                    kind == 1,
                    w,
                )
                .clicked()
                {
                    pick = Some(1);
                }
                if theme::choice_card(
                    ui,
                    "Voix classique",
                    "Votre propre voix transformée : instantané, sans carte graphique et très réglable, mais on entend encore que c'est votre voix.",
                    None,
                    kind == 0,
                    w,
                )
                .clicked()
                {
                    pick = Some(0);
                }
            });
            if let Some(k) = pick {
                self.set_engine_kind(k);
            }
        });
    }

    /// The neural voice: which recorded woman, at what pitch, and where it stands.
    fn rvc_voice_card(&mut self, ui: &mut Ui) {
        let running = self.engine.is_some() && self.settings.rvc_mode();
        theme::card(ui, "Choisir la voix neuronale", |ui| {
            if self.rvc_switched {
                ui.label(
                    RichText::new("✔ Nouvelle méthode activée pour vous : la voix neuronale. Pour revenir à l'ancienne, choisissez « Voix classique » juste au-dessus.")
                        .size(12.5)
                        .color(GREEN),
                );
            }
            let spacing = 8.0;
            let avail = ui.available_width();
            let per_row = if avail >= 4.0 * 136.0 + 3.0 * spacing { 4 } else { 2 };
            let w = ((avail - (per_row as f32 - 1.0) * spacing) / per_row as f32).floor();
            let mut clicked = None;
            ui.spacing_mut().item_spacing = vec2(spacing, spacing);
            for row in rvc::VOICES.chunks(per_row) {
                ui.horizontal_top(|ui| {
                    for v in row {
                        if theme::voice_card(ui, v.name, v.description, self.settings.rvc_voice == v.sid, w).clicked() {
                            clicked = Some(v.sid);
                        }
                    }
                });
            }
            if let Some(sid) = clicked {
                self.select_rvc_voice(sid);
            }
            ui.add_space(4.0);
            ui.horizontal(|ui| {
                ui.label(RichText::new("Hauteur").strong())
                    .on_hover_text("La hauteur moyenne de la voix. Une femme adulte parle vers 180-220 Hz. Votre mélodie (montées, descentes) est gardée autour de cette hauteur.");
                let mut hz = self.settings.rvc_pitch_hz;
                ui.spacing_mut().slider_width = 220.0;
                let resp = ui.add(egui::Slider::new(&mut hz, 170.0..=230.0).step_by(1.0).show_value(false));
                ui.label(RichText::new(format!("{hz:.0} Hz")).color(PINK_SOFT));
                if (hz - self.settings.rvc_pitch_hz).abs() > 0.1 {
                    self.settings.rvc_pitch_hz = hz;
                    self.settings_dirty = true;
                }
                // Apply when the slider is let go (the live voice restarts with it).
                if resp.drag_stopped() || (resp.changed() && !resp.dragged()) {
                    self.restart_if_running();
                }
            });
            if self.settings.user_hz <= 0.0 {
                ui.label(theme::muted("Astuce : « Calibrer ma voix » (à gauche) mesure votre hauteur pour que la voix tombe pile sur la hauteur choisie dès les premiers mots."));
            }
            // Where it stands.
            if self.rvc.loading.is_some() {
                ui.horizontal(|ui| {
                    ui.spinner();
                    ui.label(RichText::new("Chargement de la voix neuronale sur la carte graphique…").size(12.5).color(AMBER));
                });
            } else if let Some(err) = self.rvc.error.clone() {
                notice(ui, &format!("La voix neuronale ne peut pas démarrer : {err}"), AMBER);
                if ui.button("Réessayer").clicked() {
                    self.rvc.failed = false;
                    self.rvc.error = None;
                    self.engine_error = None;
                    self.ensure_rvc();
                }
            } else if running {
                let step = self.engine.as_ref().map(|e| e.telemetry.ai_step_ms.load()).unwrap_or(0.0);
                ui.label(RichText::new(format!("✔ Voix neuronale prête sur la carte graphique (calcul {step:.0} ms par pas de {} ms).", rvc::shape_for(self.settings.latency_choice).step * 10)).size(12.5).color(GREEN));
            } else if self.rvc.loaded {
                ui.label(RichText::new("✔ Voix neuronale prête : cliquez sur « Activer ma voix de femme ».").size(12.5).color(GREEN));
            }
            ui.label(theme::muted(
                "Voix de femmes enregistrées pour la base libre VCTK (CC BY 4.0, Université d'Édimbourg), réseau RVC (licence MIT). Aucune personne n'est imitée sans son accord.",
            ));
        });
    }

    /// Where the AI voice stands, in plain words.
    fn ai_status(&mut self, ui: &mut Ui) {
        let running_ai = self.engine.as_ref().map(|_| self.settings.ai_mode()).unwrap_or(false);
        if self.ai.loading.is_some() {
            ui.horizontal(|ui| {
                ui.spinner();
                ui.label(RichText::new(format!("Chargement de la voix « {} » sur la carte graphique…", self.ai.loading_name)).size(12.5).color(AMBER));
            });
        } else if let Some(err) = self.ai.error.clone() {
            notice(ui, &format!("La voix IA ne peut pas démarrer : {err}"), AMBER);
            ui.horizontal(|ui| {
                if ui.button("Réessayer").clicked() {
                    self.ai.failed = false;
                    self.ai.error = None;
                    self.engine_error = None;
                    self.ensure_ai();
                }
                if ui.button("Utiliser la voix classique").clicked() {
                    self.set_engine_kind(0);
                }
            });
        } else if running_ai {
            let step = self.engine.as_ref().map(|e| e.telemetry.ai_step_ms.load()).unwrap_or(0.0);
            let txt = if step > 0.0 {
                format!("✔ Voix IA active (calcul : {step:.0} ms par morceau de voix sur la carte graphique).")
            } else {
                "✔ Voix IA active.".to_string()
            };
            ui.label(RichText::new(txt).size(12.5).color(GREEN));
        } else if self.ai.loaded_voice.is_some() {
            ui.label(RichText::new("✔ Prête : cliquez sur « Activer ma voix de femme ».").size(12.5).color(GREEN));
        } else {
            ui.label(theme::muted("La voix IA se charge en quelques secondes quand vous l'activez."));
        }
    }

    /// The voices the AI can speak with, and adding one from a recording (with consent).
    fn ai_voice_card(&mut self, ui: &mut Ui) {
        theme::card(ui, "Voix de femme (IA)", |ui| {
            if self.ai.voices.is_empty() {
                notice(ui, "Aucune voix IA n'est installée (dossier « models/voices »).", AMBER);
            }
            let spacing = 8.0;
            let avail = ui.available_width();
            let per_row = if avail > 620.0 { 2 } else { 1 };
            let w = ((avail - (per_row as f32 - 1.0) * spacing) / per_row as f32).floor();
            let current = self.current_voice().map(|v| v.id.clone());
            let voices = self.ai.voices.clone();
            let mut clicked = None;
            ui.spacing_mut().item_spacing = vec2(spacing, spacing);
            for row in voices.chunks(per_row) {
                ui.horizontal_top(|ui| {
                    for v in row {
                        let sel = Some(&v.id) == current.as_ref();
                        let badge = if v.builtin { None } else { Some("ajoutée") };
                        let desc = if v.description.is_empty() { format!("{:.0} min de parole", v.minutes.max(0.5)) } else { v.description.clone() };
                        if theme::choice_card(ui, &v.name, &desc, badge, sel, w).clicked() {
                            clicked = Some(v.id.clone());
                        }
                    }
                });
            }
            if let Some(id) = clicked {
                self.select_ai_voice(id);
            }
            if let Some(c) = self.current_voice().and_then(|v| v.credit.clone()) {
                ui.label(theme::muted(c).size(11.0));
            }
            self.ai_status(ui);
            ui.add_space(2.0);

            // A new voice from a recording.
            if let Some(job) = &self.ai.job {
                ui.horizontal(|ui| {
                    ui.label(format!("Création de la voix « {} »…", job.name));
                    ui.add(egui::ProgressBar::new(job.progress.load()).fill(PINK).desired_width(220.0).show_percentage());
                });
            } else if let Some(form) = &mut self.ai.form {
                let mut create = false;
                let mut cancel = false;
                egui::Frame::NONE.fill(FIELD).corner_radius(CornerRadius::same(8)).inner_margin(Margin::same(10)).show(ui, |ui| {
                    ui.set_width(ui.available_width());
                    ui.label(RichText::new("Nouvelle voix à partir d'un enregistrement").strong());
                    ui.label(theme::muted(format!(
                        "Fichier : {}",
                        form.path.file_name().map(|n| n.to_string_lossy().to_string()).unwrap_or_default()
                    )));
                    ui.label(theme::muted("Il faut au moins 30 secondes de parole d'une seule femme, sans musique ni bruit ; 5 minutes ou plus donnent une voix bien plus naturelle."));
                    ui.horizontal(|ui| {
                        ui.label("Nom :");
                        ui.add(egui::TextEdit::singleline(&mut form.name).desired_width(220.0));
                    });
                    ui.checkbox(
                        &mut form.consent,
                        "C'est ma propre voix, ou la personne enregistrée est d'accord pour que j'utilise sa voix.",
                    );
                    ui.label(
                        RichText::new("Copier la voix de quelqu'un sans son accord (par exemple d'une vidéo YouTube) est interdit : n'utilisez que des voix autorisées.")
                            .size(11.5)
                            .color(AMBER),
                    );
                    ui.horizontal(|ui| {
                        let b = egui::Button::new(RichText::new("Créer la voix").strong().color(Color32::WHITE)).fill(PINK);
                        if ui.add_enabled(form.consent && !form.name.trim().is_empty(), b).clicked() {
                            create = true;
                        }
                        if ui.button("Annuler").clicked() {
                            cancel = true;
                        }
                    });
                });
                if create {
                    self.start_voice_job();
                }
                if cancel {
                    self.ai.form = None;
                }
            } else {
                let mut delete = false;
                let mut add = false;
                ui.horizontal(|ui| {
                    if ui
                        .button("+ Ajouter une voix depuis un enregistrement…")
                        .on_hover_text("Votre propre voix ou celle d'une personne d'accord : quelques minutes de parole claire suffisent.")
                        .clicked()
                    {
                        add = true;
                    }
                    if self.current_voice().map(|v| !v.builtin).unwrap_or(false) && ui.small_button("Supprimer cette voix").clicked() {
                        delete = true;
                    }
                });
                if add {
                    self.pick_voice_file();
                }
                if delete {
                    self.delete_current_voice();
                }
            }
            if let Some((m, ok)) = &self.ai.msg {
                ui.label(RichText::new(m).size(12.5).color(if *ok { GREEN } else { AMBER }));
            }
        });
    }

    /// The few settings that matter for the AI voice.
    fn ai_settings(&mut self, ui: &mut Ui) {
        let before = self.params;
        theme::card(ui, "Réglages", |ui| {
            ui.spacing_mut().slider_width = ((ui.available_width() - 2.0 * (92.0 + 118.0) - 5.0 * 12.0) / 2.0).clamp(110.0, 240.0);
            egui::Grid::new("ai_sliders").num_columns(6).spacing([12.0, 12.0]).show(ui, |ui| {
                let p = &mut self.params;
                slider_cell(ui, "Volume micro", "Augmentez si votre micro est trop faible.", &mut p.input_gain_db, -12.0..=24.0, 0.5, |v| {
                    format!("{v:+.1} dB")
                });
                slider_cell(ui, "Volume sortie", "Volume de la voix transformée.", &mut p.output_gain_db, -24.0..=12.0, 0.5, |v| {
                    format!("{v:+.1} dB")
                });
                ui.end_row();
                slider_cell(
                    ui,
                    "Anti-bruit",
                    "Coupe le son quand vous ne parlez pas (bruits de fond, clavier), pour que l'IA n'invente pas de souffle. Tout à gauche = désactivé.",
                    &mut p.gate_db,
                    -80.0..=-25.0,
                    1.0,
                    |v| if v <= -79.5 { "désactivé".into() } else { format!("seuil {v:.0} dB") },
                );
                ui.end_row();
            });
            ui.checkbox(&mut self.params.denoise, "Réduction du bruit de fond (recommandé)")
                .on_hover_text("Enlève le souffle, le ventilateur et les bruits continus avant la conversion : l'IA comprend mieux votre voix.");
            ui.checkbox(&mut self.params.auto_gain, "Volume du micro automatique (recommandé)");
            ui.checkbox(&mut self.params.match_loudness, "Garder le même volume que ma vraie voix");
            ui.horizontal(|ui| {
                ui.label("Délai audio :");
                let mut choice = self.settings.latency_choice;
                ui.selectable_value(&mut choice, 0, "Court");
                ui.selectable_value(&mut choice, 1, "Normal");
                ui.selectable_value(&mut choice, 2, "Sûr (si ça grésille)");
                if choice != self.settings.latency_choice {
                    self.settings.latency_choice = choice;
                    self.settings_dirty = true;
                    self.restart_if_running();
                }
            });
            ui.label(theme::muted("Conseil : parlez normalement, sans chuchoter ni forcer. L'IA garde vos mots, votre rythme et votre intonation, avec le timbre de la voix choisie."));
        });
        if self.params != before {
            self.mark_dirty();
        }
    }

    fn sliders(&mut self, ui: &mut Ui) {
        let before = self.params;
        theme::card(ui, "Régler la voix", |ui| {
            ui.spacing_mut().slider_width = ((ui.available_width() - 2.0 * (92.0 + 118.0) - 5.0 * 12.0) / 2.0).clamp(110.0, 240.0);
            let user_hz = self.settings.user_hz;
            egui::Grid::new("sliders").num_columns(6).spacing([12.0, 12.0]).show(ui, |ui| {
                let p = &mut self.params;
                slider_cell_zone(
                    ui,
                    "Hauteur",
                    "Monte la voix. Une femme adulte parle vers 175-215 Hz, en général 7 à 11 demi-tons plus haut qu'un homme.",
                    &mut p.pitch_semitones,
                    -4.0..=16.0,
                    0.5,
                    |v| format!("{v:+.1} demi-tons"),
                    Some(presets::pitch_zone(user_hz)),
                );
                slider_cell_zone(
                    ui,
                    "Timbre",
                    "Raccourcit la « gorge » virtuelle (formants). Une femme adulte : environ +15 %. Trop haut = voix d'enfant ou de garçon avant la mue ; trop bas = homme qui parle aigu.",
                    &mut p.formant_ratio,
                    0.90..=1.40,
                    0.01,
                    |v| format!("{:+.0} %", (v - 1.0) * 100.0),
                    Some(presets::ZONE_TIMBRE),
                );
                ui.end_row();
                slider_cell_zone(
                    ui,
                    "Souffle",
                    "Ajoute un léger souffle dans la voix, typique des voix féminines.",
                    &mut p.breath,
                    0.0..=1.0,
                    0.01,
                    |v| format!("{:.0} %", v * 100.0),
                    Some(presets::ZONE_BREATH),
                );
                slider_cell_zone(
                    ui,
                    "Expressivité",
                    "Agrandit (ou calme) les montées et descentes de votre intonation. 100 % = votre mélodie telle quelle.",
                    &mut p.expressiveness,
                    0.8..=1.6,
                    0.01,
                    |v| format!("{:.0} %", v * 100.0),
                    Some(presets::ZONE_EXPR),
                );
                ui.end_row();
                slider_cell_zone(
                    ui,
                    "Douceur",
                    "Adoucit les aigus durs et renforce la note grave de la voix : un son plus doux, plus féminin et moins « garçon ».",
                    &mut p.softness,
                    0.0..=1.0,
                    0.01,
                    |v| format!("{:.0} %", v * 100.0),
                    Some(presets::ZONE_SOFT),
                );
                slider_cell_zone(
                    ui,
                    "Clarté",
                    "Ajoute de « l'air » tout en haut du spectre pour une voix plus nette.",
                    &mut p.brightness_db,
                    -6.0..=8.0,
                    0.5,
                    |v| format!("{v:+.1} dB"),
                    Some(presets::ZONE_AIR),
                );
                ui.end_row();
                slider_cell_zone(
                    ui,
                    "Corps",
                    "Les médiums graves (vers 260 Hz). En dessous de 0 : voix plus légère ; au-dessus : plus de chaleur (si la voix fait « enfant »).",
                    &mut p.body_db,
                    -6.0..=6.0,
                    0.5,
                    |v| format!("{v:+.1} dB"),
                    Some(presets::ZONE_BODY),
                );
                ui.end_row();
            });
            // Each setting has a measured natural zone (green line under its slider). Out of
            // it, say what it does to the voice and offer to put back only those settings.
            // (A pitch far above a woman's range also roughly doubles the processing damage
            // in a real room: quality 2.9-3.1 at 241 Hz against 3.3 at 190 Hz.)
            let off = presets::outside_zones(&self.params, user_hz);
            if off.is_empty() {
                ui.label(RichText::new("✔ Tous les réglages sont dans la zone naturelle (le trait vert sous chaque curseur, mesuré sur de vraies voix).").size(12.0).color(GREEN));
            } else {
                let mut text = String::from("Hors de la zone naturelle, la voix sonne moins vraie :");
                for o in &off {
                    text += &format!("\n• {} {}", o.name, o.why);
                }
                notice(ui, &text, AMBER);
                let preset = presets::find(&self.settings.preset_id).unwrap_or(&PRESETS[0]);
                let label = if off.len() == 1 { "↺ Remettre ce réglage au naturel" } else { "↺ Remettre ces réglages au naturel" };
                if ui.button(label).on_hover_text(format!("Reprend les valeurs de « {} » pour ces réglages seulement.", preset.name)).clicked() {
                    presets::fix_outside(&mut self.params, preset, user_hz);
                }
            }
            ui.add_space(4.0);
            let label = if self.show_advanced { "▾ Réglages avancés" } else { "▸ Réglages avancés" };
            if ui.add(egui::Button::new(RichText::new(label).color(MUTED)).frame(false)).clicked() {
                self.show_advanced = !self.show_advanced;
            }
            if self.show_advanced {
                egui::Grid::new("advanced").num_columns(6).spacing([12.0, 12.0]).show(ui, |ui| {
                    let p = &mut self.params;
                    slider_cell(ui, "Volume micro", "Augmentez si votre micro est trop faible.", &mut p.input_gain_db, -12.0..=24.0, 0.5, |v| {
                        format!("{v:+.1} dB")
                    });
                    slider_cell(ui, "Volume sortie", "Volume de la voix transformée.", &mut p.output_gain_db, -24.0..=12.0, 0.5, |v| {
                        format!("{v:+.1} dB")
                    });
                    ui.end_row();
                    slider_cell(
                        ui,
                        "Anti-bruit",
                        "Coupe le son quand vous ne parlez pas (bruits de fond, clavier). Tout à gauche = désactivé.",
                        &mut p.gate_db,
                        -80.0..=-25.0,
                        1.0,
                        |v| if v <= -79.5 { "désactivé".into() } else { format!("seuil {v:.0} dB") },
                    );
                    ui.end_row();
                });
                ui.checkbox(&mut self.params.denoise, "Réduction du bruit de fond (recommandé)")
                    .on_hover_text("Enlève le souffle, le ventilateur et les bruits continus de la pièce avant de transformer la voix.");
                ui.checkbox(&mut self.params.auto_gain, "Volume du micro automatique (recommandé)")
                    .on_hover_text("Remonte un micro trop faible (ou baisse un micro trop fort) pour que la voix soit bien détectée et bien audible.");
                ui.checkbox(&mut self.params.match_loudness, "Garder le même volume que ma vraie voix");
                ui.horizontal(|ui| {
                    ui.label("Moteur :");
                    // 0 = standard (PSOLA + resonance filter), 1 = vocoder, 2 = old (grains).
                    let current = if self.params.vocoder { 1 } else if self.params.env_warp { 0 } else { 2 };
                    let mut choice = current;
                    ui.selectable_value(&mut choice, 0, "Standard (meilleur son)").on_hover_text(
                        "Monte la hauteur en gardant la vraie forme d'onde de votre voix (son propre), puis déplace les résonances avec un filtre doux.",
                    );
                    ui.selectable_value(&mut choice, 1, "Vocodeur").on_hover_text(
                        "Reconstruit la voix impulsion par impulsion : timbre très contrôlé, mais son moins propre.",
                    );
                    ui.selectable_value(&mut choice, 2, "Ancien").on_hover_text("Le premier moteur de VoixElle (découpe et compression de « grains » de voix).");
                    if choice != current {
                        self.params.vocoder = choice == 1;
                        self.params.env_warp = choice == 0;
                    }
                });
                if self.params.vocoder || self.params.env_warp {
                    ui.checkbox(&mut self.params.female_match, "S'ajuster sur le timbre de vraies voix de femme (recommandé)").on_hover_text(
                        "Compare en continu le spectre de votre voix transformée à celui de vraies voix de femme et corrige doucement l'équilibre grave / médium / aigu.",
                    );
                }
                ui.horizontal(|ui| {
                    ui.label("Délai audio :");
                    let mut choice = self.settings.latency_choice;
                    ui.selectable_value(&mut choice, 0, "Court");
                    ui.selectable_value(&mut choice, 1, "Normal");
                    ui.selectable_value(&mut choice, 2, "Sûr (si ça grésille)");
                    if choice != self.settings.latency_choice {
                        self.settings.latency_choice = choice;
                        self.settings_dirty = true;
                        self.restart_if_running();
                    }
                });
            }
        });
        if self.params != before {
            self.mark_dirty();
        }
    }

    fn live_graph(&mut self, ui: &mut Ui) {
        theme::card(ui, "Votre voix en direct", |ui| {
            ui.horizontal(|ui| {
                let running = self.engine.is_some();
                let fi = if running && self.shown_f0_in > 0.0 { format!("{:.0} Hz", self.shown_f0_in) } else { "—".into() };
                let fo = if running && self.shown_f0_out > 0.0 { format!("{:.0} Hz", self.shown_f0_out) } else { "—".into() };
                ui.label(RichText::new("■").color(BLUE));
                ui.label(RichText::new("Votre voix").color(MUTED));
                ui.label(RichText::new(fi).strong().size(17.0));
                if running && self.shown_f0_in > 0.0 {
                    ui.label(theme::muted(theme::note_name(self.shown_f0_in)));
                }
                ui.add_space(16.0);
                ui.label(RichText::new("■").color(PINK));
                ui.label(RichText::new("Voix transformée").color(MUTED));
                ui.label(RichText::new(fo).strong().size(17.0).color(PINK_SOFT));
                if running && self.shown_f0_out > 0.0 {
                    ui.label(theme::muted(theme::note_name(self.shown_f0_out)));
                }
            });
            let t1 = self.t_live.max(HISTORY_S);
            let t0 = t1 - HISTORY_S;
            let input: Vec<(f32, f32)> = self.history.iter().map(|&(t, a, _)| (t, a)).collect();
            let output: Vec<(f32, f32)> = self.history.iter().map(|&(t, _, b)| (t, b)).collect();
            let msg = if self.engine.is_some() { "Parlez : votre hauteur de voix s'affiche ici" } else { "Activez la voix et parlez : votre hauteur s'affichera ici" };
            theme::pitch_plot(ui, 158.0, t0, t1, &input, &output, msg);
            ui.add_space(4.0);
            let w = ((ui.available_width() - 2.0 * 120.0 - 24.0) / 2.0).max(60.0);
            ui.horizontal(|ui| {
                theme::level_meter(ui, "Entrée", self.in_meter, w);
                ui.add_space(16.0);
                theme::level_meter(ui, "Sortie", self.out_meter, w);
            });
        });
    }

    fn power_card(&mut self, ui: &mut Ui) {
        theme::card(ui, "", |ui| {
            let running = self.engine.is_some();
            let waiting = self.ai.start_when_ready;
            let (label, fill) = if running {
                ("Arrêter la voix", Color32::from_rgb(92, 52, 84))
            } else if waiting {
                ("Chargement de la voix IA…", VIOLET)
            } else {
                ("Activer ma voix de femme", PINK)
            };
            let b = egui::Button::new(RichText::new(label).size(17.0).strong().color(Color32::WHITE))
                .fill(fill)
                .corner_radius(CornerRadius::same(12));
            if ui.add_sized(vec2(ui.available_width(), 48.0), b).clicked() {
                if running || waiting {
                    self.stop_engine();
                } else {
                    self.start_engine();
                }
            }
            ui.add_space(4.0);
            let half = (ui.available_width() - 8.0) / 2.0;
            ui.horizontal(|ui| {
                let mut original = !self.params.active;
                let cmp = egui::Button::new(RichText::new(if original { "Voix d'origine" } else { "Comparer" }).size(13.5))
                    .selected(original)
                    .min_size(vec2(half, 30.0));
                if ui
                    .add_enabled(running, cmp)
                    .on_hover_text("Bascule instantanément entre la voix transformée et votre vraie voix.")
                    .clicked()
                {
                    original = !original;
                    self.params.active = !original;
                }
                if self.recording.is_some() {
                    let secs = self.recording.as_ref().map(|r| r.seconds()).unwrap_or(0.0);
                    let stop = egui::Button::new(RichText::new(format!("Stop  {:02}:{:02}", secs as u32 / 60, secs as u32 % 60)).color(Color32::WHITE))
                        .fill(Color32::from_rgb(170, 50, 70))
                        .min_size(vec2(half, 30.0));
                    if ui.add(stop).on_hover_text("Arrêter et sauvegarder l'enregistrement").clicked() {
                        if self.quick_test.is_some() {
                            // End the test take early and play it.
                            self.quick_test = Some(Instant::now().checked_sub(std::time::Duration::from_secs(6)).unwrap_or_else(Instant::now));
                        } else {
                            self.finish_recording();
                        }
                    }
                } else {
                    let rec = egui::Button::new(RichText::new("● Enregistrer").size(13.5)).min_size(vec2(half, 30.0));
                    if ui
                        .add_enabled(running, rec)
                        .on_hover_text("Enregistre votre voix transformée dans Documents\\VoixElle")
                        .clicked()
                    {
                        self.start_recording();
                    }
                }
            });
            // Judge the voice as others hear it: a short take played back.
            ui.horizontal(|ui| {
                let testing = self.quick_test.is_some();
                let label = if testing {
                    let left = 5.0 - self.quick_test.map(|t| t.elapsed().as_secs_f32()).unwrap_or(0.0);
                    format!("🎙 Parlez… {:.0} s", left.max(0.0).ceil())
                } else {
                    "🎧 Test 5 s : m'écouter".to_string()
                };
                let b = egui::Button::new(RichText::new(label).size(13.5).strong()).min_size(vec2(half, 30.0));
                if ui
                    .add_enabled(running && self.recording.is_none() && !testing, b)
                    .on_hover_text("Enregistre 5 secondes de votre voix transformée puis vous la fait réécouter. En direct, vous entendez aussi votre vraie voix dans votre tête : seul ce test vous fait entendre ce que les autres entendent.")
                    .clicked()
                {
                    self.start_quick_test();
                }
                let playing_take = matches!(self.player, Some((ref p, PlayKind::Take)) if !p.finished());
                let rb = egui::Button::new(RichText::new(if playing_take { "■ Arrêter" } else { "▶ Réécouter" }).size(13.5)).min_size(vec2(half, 30.0));
                if ui.add_enabled(self.last_take.is_some() && !testing, rb).clicked() {
                    if playing_take {
                        self.player = None;
                    } else {
                        self.play_take();
                    }
                }
            });
            if self.quick_test.is_some() {
                ui.ctx().request_repaint_after(std::time::Duration::from_millis(100));
            }
            // The most important check of all: does the chat app hear the new voice?
            self.real_voice_warnings(ui);
            // Then the microphone: room echo is what spoils the new voice most.
            self.echo_advice(ui);
            if let Some(m) = self.record_msg.clone() {
                ui.horizontal(|ui| {
                    let saved_file = m.starts_with("Enregistré");
                    ui.label(RichText::new(m).size(12.5).color(GREEN));
                    if saved_file && ui.small_button("Ouvrir le dossier").clicked() {
                        let dir = settings::recordings_dir();
                        let _ = std::fs::create_dir_all(&dir);
                        open_folder(&dir);
                    }
                });
            }
            // What is going on, in plain words (errors first).
            if let Some(err) = &self.engine_error {
                if !running {
                    notice(ui, &format!("Impossible de démarrer : {err}"), RED);
                }
            }
            if running {
                let elapsed = self.engine_started_at.map(|s| s.elapsed()).unwrap_or_default();
                if self.mic_silent {
                    // The chosen microphone gives no sound at all yet: explain, never switch by itself.
                    let name = self.engine.as_ref().map(|e| e.info.input_name.clone()).unwrap_or_default();
                    let advice = if name.to_lowercase().contains("nvidia broadcast") {
                        format!(
                            "« {} » ne donne encore aucun son. C'est normal tant que vous ne parlez pas : NVIDIA Broadcast coupe complètement le silence. Parlez ; si la barre « Entrée » ne bouge toujours pas, ouvrez NVIDIA Broadcast et choisissez-y votre vrai micro comme source.",
                            short(&name)
                        )
                    } else {
                        format!("« {} » ne donne encore aucun son. Parlez près du micro ; s'il reste muet, essayez un autre micro.", short(&name))
                    };
                    notice(ui, &advice, AMBER);
                    if self.mic_search.is_some() {
                        ui.horizontal(|ui| {
                            ui.spinner();
                            ui.label(theme::muted("Je cherche d'autres micros qui captent du son…"));
                        });
                    }
                    let mut pick = None;
                    if let Some(list) = &self.mic_alternatives {
                        for m in list.iter().take(2) {
                            if ui.button(format!("Essayer « {} »", short(&m.name))).clicked() {
                                pick = Some(m.id.clone());
                            }
                        }
                    }
                    if let Some(id) = pick {
                        self.use_microphone(id);
                    }
                } else if !self.heard_voice {
                    if elapsed > Duration::from_secs(5) {
                        notice(
                            ui,
                            "Je n'entends pas encore votre voix. Parlez normalement près du micro : la barre « Entrée » doit bouger. Sinon, choisissez un autre micro ci-dessous.",
                            AMBER,
                        );
                    } else {
                        ui.label(RichText::new("En marche : parlez maintenant…").size(13.0).color(GREEN));
                    }
                } else {
                    let msg = if self.settings.rvc_mode() {
                        format!("En marche : vous parlez avec la voix neuronale « {} » (elle suit vos mots avec un petit délai).", rvc::voice(self.settings.rvc_voice).name)
                    } else if self.settings.ai_mode() {
                        "En marche : vous parlez avec la voix IA (elle suit vos mots avec un petit délai).".to_string()
                    } else {
                        "En marche : votre voix est transformée.".to_string()
                    };
                    ui.label(RichText::new(msg).size(13.0).color(GREEN));
                    if self.params.auto_gain && self.agc_db >= 33.0 {
                        // At the top of the automatic range: the Windows level is too low.
                        let nvidia = self.engine.as_ref().is_some_and(|e| e.info.input_name.to_lowercase().contains("nvidia"));
                        let text = if nvidia {
                            // NVIDIA Broadcast only cleans what the real microphone gives it: a
                            // very quiet one comes out of its noise removal metallic, "robotic".
                            "Votre micro arrive très faible, même amplifié au maximum. Avec NVIDIA Broadcast, c'est le volume du VRAI micro qu'il faut monter (un micro trop faible ressort métallique, « robotique », de la suppression de bruit) : bouton ci-dessous → onglet « Enregistrement » → double-clic sur votre vrai micro (pas « NVIDIA Broadcast ») → « Niveaux » → mettez 100. Dans NVIDIA Broadcast, une suppression du bruit vers 50-70 % suffit."
                        } else {
                            "Votre micro est très faible, même amplifié au maximum (le bruit de la pièce monte avec lui). Pour une voix plus propre : bouton ci-dessous → onglet « Enregistrement » → double-clic sur votre micro → « Niveaux » → mettez 100 (et l'« Amplification du microphone » si elle existe)."
                        };
                        notice(ui, text, AMBER);
                        if ui.button("Ouvrir les réglages du micro de Windows").clicked() {
                            open_windows_mic_settings();
                        }
                    } else if self.params.auto_gain && self.agc_db > 3.0 {
                        ui.label(theme::muted(format!("Votre micro est faible : il est amplifié automatiquement de {:+.0} dB.", self.agc_db)));
                    }
                }
                // The graphics card can't keep up (a game using it...): suggest the safer delay.
                let late = self.engine.as_ref().map(|e| e.telemetry.ai_late.load(Ordering::Relaxed)).unwrap_or(0);
                if (self.settings.ai_mode() || self.settings.rvc_mode()) && late >= 5 && self.settings.latency_choice != 2 {
                    notice(
                        ui,
                        "La carte graphique n'arrive pas toujours à suivre (un jeu l'utilise peut-être) : la voix peut sauter. Choisissez « Délai audio : Sûr » dans les réglages.",
                        AMBER,
                    );
                }
                // Frequent little dropouts from Windows: suggest the safer audio delay.
                let secs = elapsed.as_secs_f32().max(1.0);
                if self.glitches >= 20 && self.glitches as f32 / secs > 0.5 && self.settings.latency_choice != 2 {
                    notice(
                        ui,
                        "Le micro a souvent de petites coupures. Si le son grésille, ouvrez « Réglages avancés » et choisissez « Délai audio : Sûr ».",
                        AMBER,
                    );
                }
            } else {
                ui.label(theme::muted("Conseil : portez un casque pour éviter l'écho."));
            }
        });
    }

    fn devices_card(&mut self, ui: &mut Ui) {
        theme::card(ui, "Micro et sortie", |ui| {
            let mut changed = false;
            let combo_w = ui.available_width();
            ui.label(theme::muted("Micro"));
            let in_name = device_label(&self.inputs, self.settings.input_id.as_deref(), "Micro par défaut de Windows");
            egui::ComboBox::from_id_salt("in_dev").width(combo_w).selected_text(in_name).show_ui(ui, |ui| {
                changed |= ui.selectable_value(&mut self.settings.input_id, None, "Micro par défaut de Windows").changed();
                for d in &self.inputs {
                    let label = if audio::is_virtual_cable(&d.name) { format!("{}  (câble virtuel)", d.name) } else { d.name.clone() };
                    changed |= ui.selectable_value(&mut self.settings.input_id, Some(d.id.clone()), label).changed();
                }
            });
            ui.add_space(2.0);
            ui.label(theme::muted("Sortie de la voix transformée"));
            let out_name = device_label(&self.outputs, self.settings.output_id.as_deref(), "Sortie par défaut de Windows");
            egui::ComboBox::from_id_salt("out_dev").width(combo_w).selected_text(out_name).show_ui(ui, |ui| {
                changed |= ui.selectable_value(&mut self.settings.output_id, None, "Sortie par défaut de Windows").changed();
                for d in &self.outputs {
                    let label = if audio::is_virtual_cable(&d.name) { format!("{}  (micro virtuel)", d.name) } else { d.name.clone() };
                    changed |= ui.selectable_value(&mut self.settings.output_id, Some(d.id.clone()), label).changed();
                }
            });
            let out_is_cable = self
                .settings
                .output_id
                .as_deref()
                .and_then(|id| self.outputs.iter().find(|d| d.id == id))
                .map(|d| audio::is_virtual_cable(&d.name))
                .unwrap_or(false);
            ui.add_space(2.0);
            changed |= ui.checkbox(&mut self.settings.monitor_enabled, "M'entendre aussi dans :").changed();
            if self.settings.monitor_enabled {
                let mon_name = device_label(&self.outputs, self.settings.monitor_id.as_deref(), "Choisir un casque…");
                egui::ComboBox::from_id_salt("mon_dev").width(combo_w).selected_text(mon_name).show_ui(ui, |ui| {
                    for d in &self.outputs {
                        changed |= ui.selectable_value(&mut self.settings.monitor_id, Some(d.id.clone()), &d.name).changed();
                    }
                });
            }
            let has_cable = self.cable_output_id().is_some();
            ui.add_space(4.0);
            let mut do_setup = false;
            let mut do_test = false;
            egui::Frame::NONE.fill(FIELD).corner_radius(CornerRadius::same(8)).inner_margin(Margin::same(8)).show(ui, |ui| {
                ui.set_width(ui.available_width());
                if out_is_cable {
                    ui.label(RichText::new("✔ La voix part vers Discord (CABLE Input)").color(GREEN).strong());
                    // What Discord itself listens to, checked live from Windows.
                    if self.discord_on_cable() {
                        ui.label(RichText::new("✔ Discord écoute bien « CABLE Output » : on y entend votre voix de femme.").color(GREEN).strong());
                    } else if self.real_voice_listeners().iter().any(|(a, _)| a == "Discord") {
                        ui.label(RichText::new("✖ Discord écoute encore votre vrai micro (voir l'alerte rouge ci-dessus).").color(RED).strong());
                    }
                    ui.label(RichText::new("Dans Discord, une seule fois :").size(12.5).strong());
                    for step in DISCORD_STEPS {
                        ui.label(theme::muted(step));
                    }
                    ui.add_space(2.0);
                    if self.cable_test.is_some() {
                        ui.horizontal(|ui| {
                            ui.spinner();
                            ui.label(RichText::new("Parlez maintenant… je vérifie ce qui arrive dans le câble.").size(12.5).color(AMBER));
                        });
                    } else if ui.button("Tester le câble").on_hover_text("Parlez pendant 3 secondes : je vérifie que votre voix transformée arrive bien jusqu'à Discord.").clicked() {
                        do_test = true;
                    }
                } else if has_cable {
                    ui.label(RichText::new("Pour Discord / jeux / appels").strong());
                    let b = egui::Button::new(RichText::new("Configurer pour Discord").strong().color(Color32::WHITE))
                        .fill(VIOLET);
                    if ui
                        .add_sized(vec2(ui.available_width(), 30.0), b)
                        .on_hover_text("Envoie la voix transformée dans « CABLE Input » (le micro virtuel de Discord) et vous laisse l'entendre dans votre casque.")
                        .clicked()
                    {
                        do_setup = true;
                    }
                    ui.label(theme::muted("Puis dans Discord : micro = « CABLE Output »."));
                } else {
                    ui.label(RichText::new("Pour Discord / jeux / appels").strong());
                    ui.label(theme::muted("Installez le câble audio virtuel gratuit VB-CABLE (vb-audio.com), redémarrez l'application, puis cliquez sur « Configurer pour Discord »."));
                }
                if let Some((msg, ok)) = &self.cable_msg {
                    ui.label(RichText::new(msg).size(12.5).color(if *ok { GREEN } else { AMBER }));
                }
            });
            if do_setup {
                self.setup_discord();
            }
            if do_test {
                self.start_cable_test();
            }
            if ui.small_button("↻ Actualiser la liste").clicked() {
                self.inputs = audio::list_inputs();
                self.outputs = audio::list_outputs();
            }
            if changed {
                self.settings_dirty = true;
                self.restart_if_running();
            }
        });
    }

    /// "CABLE Input" (where the voice goes) if VB-CABLE is installed.
    fn cable_output_id(&self) -> Option<String> {
        self.outputs
            .iter()
            .find(|d| d.name.to_lowercase().starts_with("cable input"))
            .or_else(|| self.outputs.iter().find(|d| audio::is_virtual_cable(&d.name)))
            .map(|d| d.id.clone())
    }

    /// One click: voice into the virtual cable for Discord, and still audible in the
    /// headset the person was using.
    fn setup_discord(&mut self) {
        let Some(cable) = self.cable_output_id() else { return };
        let prev = self.settings.output_id.clone();
        let prev_is_cable = prev
            .as_deref()
            .and_then(|id| self.outputs.iter().find(|d| d.id == id))
            .map(|d| audio::is_virtual_cable(&d.name))
            .unwrap_or(false);
        let headset = if prev.is_some() && !prev_is_cable {
            prev
        } else {
            self.outputs.iter().find(|d| d.is_default && !audio::is_virtual_cable(&d.name)).map(|d| d.id.clone())
        };
        self.settings.output_id = Some(cable);
        if headset.is_some() {
            self.settings.monitor_id = headset;
            self.settings.monitor_enabled = true;
        }
        self.settings_dirty = true;
        self.cable_msg = Some((
            "C'est réglé ! Faites maintenant les étapes ci-dessus dans Discord, puis « Tester le câble ».".into(),
            true,
        ));
        if self.engine.is_some() {
            self.restart_if_running();
        } else {
            self.start_engine();
        }
    }

    /// Listen to "CABLE Output" (what Discord hears) while the person talks.
    fn start_cable_test(&mut self) {
        if self.engine.is_none() {
            self.start_engine();
        }
        let Some(id) = self.inputs.iter().find(|d| d.name.to_lowercase().starts_with("cable output")).map(|d| d.id.clone()) else {
            self.cable_msg = Some(("Je ne trouve pas « CABLE Output » : réinstallez VB-CABLE puis redémarrez l'ordinateur.".into(), false));
            return;
        };
        let slot = Arc::new(Mutex::new(None));
        let s2 = slot.clone();
        std::thread::spawn(move || {
            std::thread::sleep(Duration::from_millis(300));
            let peak = audio::probe_input(Some(&id), 3.0).map(|p| p.peak).unwrap_or(-1.0);
            if let Ok(mut g) = s2.lock() {
                *g = Some(peak);
            }
        });
        self.cable_msg = None;
        self.cable_test = Some(slot);
    }

    /// Refresh, every 3 s in the background, which programs record from which microphone.
    fn poll_mic_users(&mut self) {
        let shot_ok = std::env::var("VX_SHOT_MICS").is_ok_and(|v| v == "1");
        if (self.screenshot.is_some() && !shot_ok) || self.mic_users_busy.load(Ordering::Relaxed) {
            return;
        }
        if self.mic_users_at.is_some_and(|t| t.elapsed() < Duration::from_secs(3)) {
            return;
        }
        self.mic_users_at = Some(Instant::now());
        self.mic_users_busy.store(true, Ordering::Relaxed);
        let (slot, busy) = (self.mic_users.clone(), self.mic_users_busy.clone());
        std::thread::spawn(move || {
            let r = audio::capture_uses().unwrap_or_default();
            if let Ok(mut g) = slot.lock() {
                *g = Some(r);
            }
            busy.store(false, Ordering::Relaxed);
        });
    }

    /// Programs (Discord, a game...) recording right now from a real microphone instead of
    /// "CABLE Output": the people listening there hear the real voice, not the new one.
    /// Returns (program shown, microphone name). VoixElle itself and NVIDIA Broadcast (which
    /// cleans the real microphone for others) are left out.
    fn real_voice_listeners(&self) -> Vec<(String, String)> {
        let Ok(g) = self.mic_users.lock() else { return Vec::new() };
        let Some(uses) = g.as_ref() else { return Vec::new() };
        let mut out: Vec<(String, String)> = Vec::new();
        for u in uses.iter().filter(|u| u.active) {
            let p = u.process.to_lowercase();
            let skip = ["voixelle", "nvidia broadcast", "nvcontainer", "audiodg", "svchost", "explorer", "searchhost", "shellexperiencehost"];
            if p.is_empty() || skip.iter().any(|s| p.contains(s)) {
                continue;
            }
            let mic = self.inputs.iter().find(|d| d.id == u.device_id).map(|d| d.name.clone()).unwrap_or_else(|| "un autre micro".into());
            if audio::is_virtual_cable(&mic) {
                continue;
            }
            let app = app_display_name(&u.process);
            if !out.iter().any(|(a, _)| *a == app) {
                out.push((app, mic));
            }
        }
        out
    }

    /// True when Discord is recording from the virtual cable right now (it hears the new voice).
    fn discord_on_cable(&self) -> bool {
        let Ok(g) = self.mic_users.lock() else { return false };
        let Some(uses) = g.as_ref() else { return false };
        uses.iter().filter(|u| u.active && u.process.to_lowercase().contains("discord")).any(|u| {
            self.inputs.iter().find(|d| d.id == u.device_id).is_some_and(|d| audio::is_virtual_cable(&d.name))
        })
    }

    /// What the live echo meter says about the microphone. A microphone that hears the room
    /// ring (a laptop's, an arm's length away) makes the new voice metallic: measured on real
    /// men with a 0.5 s room echo, the quality score falls from about 3.3 to 2.5-2.8 and only
    /// 60-75 % of the speech keeps a clear woman's pitch. No filter tried here undid it: the
    /// fix is a closer microphone. The AI voice is the other way to real realism.
    fn echo_advice(&mut self, ui: &mut Ui) {
        if self.engine.is_none() || self.echo_rt60 <= 0.0 {
            return;
        }
        if self.echo_rt60 >= 0.22 {
            notice(
                ui,
                &format!(
                    "Votre micro capte l'écho de la pièce (environ {:.1} s mesuré sur vos fins de mots). La voix de femme recopie cet écho et sonne métallique : c'est ce qui gâche le plus le réalisme. Prenez un micro-casque, ou approchez le micro à 10-20 cm de la bouche (rideaux, tapis et lit réduisent aussi l'écho).",
                    self.echo_rt60
                ),
                AMBER,
            );
            if self.settings.engine_kind == 0 && ui.button("Essayer la voix neuronale (elle ne recopie pas l'écho)").clicked() {
                self.set_engine_kind(2);
            }
        } else if self.echo_rt60 < 0.16 {
            ui.label(RichText::new("✔ Micro proche : peu d'écho de la pièce, bon pour une voix réaliste.").size(12.5).color(GREEN));
        }
    }

    /// The warnings for programs that still hear the real voice, with what to change in each.
    fn real_voice_warnings(&self, ui: &mut Ui) {
        for (app, mic) in self.real_voice_listeners() {
            let how = if app == "Discord" {
                "Dans Discord : ⚙ Paramètres utilisateur → Voix et vidéo → Périphérique d'entrée = « CABLE Output (VB-Audio Virtual Cable) »."
            } else if app == "VALORANT" {
                "Dans VALORANT : Paramètres → Audio → Chat vocal → Périphérique d'entrée = « CABLE Output (VB-Audio Virtual Cable) »."
            } else {
                "Dans ses réglages audio, choisissez « CABLE Output (VB-Audio Virtual Cable) » comme micro."
            };
            notice(
                ui,
                &format!("⚠ {app} écoute « {mic} » : là-bas, on entend votre VRAIE voix, pas la voix de femme ! {how} Laissez VoixElle allumé pendant que vous parlez."),
                RED,
            );
        }
    }

    fn poll_cable_test(&mut self) {
        let mut res = None;
        if let Some(slot) = &self.cable_test {
            if let Ok(mut g) = slot.try_lock() {
                res = g.take();
            }
        }
        if let Some(peak) = res {
            self.cable_test = None;
            self.cable_msg = Some(if peak < 0.0 {
                ("Impossible d'écouter « CABLE Output ». Redémarrez l'ordinateur après l'installation de VB-CABLE.".into(), false)
            } else if peak > 0.006 {
                (
                    format!(
                        "✔ Le câble reçoit bien votre voix transformée (niveau {:.0} dB). Si Discord ne vous entend pas, vérifiez son micro (« CABLE Output ») et sa réduction de bruit.",
                        20.0 * peak.log10()
                    ),
                    true,
                )
            } else {
                ("Rien n'est arrivé dans le câble : parlez pendant le test, et vérifiez que la barre « Entrée » bouge quand vous parlez.".into(), false)
            });
        }
    }

    fn calibration_card(&mut self, ui: &mut Ui) {
        theme::card(ui, "Adapter à votre voix", |ui| {
            if let Some(c) = &self.calib {
                let frac = c.values.len() as f32 / CALIB_FRAMES as f32;
                ui.label(RichText::new("Parlez normalement, par exemple :").strong());
                ui.label(theme::muted(SAMPLE_SENTENCE));
                ui.add(egui::ProgressBar::new(frac).fill(PINK).desired_height(10.0).corner_radius(CornerRadius::same(5)));
                if ui.button("Annuler").clicked() {
                    self.calib = None;
                }
            } else {
                if self.settings.user_hz > 0.0 {
                    ui.label(format!("Votre voix mesurée : {:.0} Hz", self.settings.user_hz));
                } else {
                    ui.label(theme::muted("Mesure votre hauteur naturelle pendant quelques secondes pour viser automatiquement une hauteur féminine crédible."));
                }
                ui.horizontal(|ui| {
                    let label = if self.settings.user_hz > 0.0 { "🎯  Recalibrer" } else { "🎯  Calibrer ma voix" };
                    if ui.add(egui::Button::new(RichText::new(label).strong()).min_size(vec2(0.0, 30.0))).clicked() {
                        if self.engine.is_none() {
                            self.start_engine();
                        }
                        if self.engine.is_some() {
                            self.calib = Some(Calibration { values: Vec::with_capacity(CALIB_FRAMES), started: Instant::now() });
                            self.calib_msg = None;
                        }
                    }
                    if self.settings.user_hz > 0.0 && ui.small_button("Oublier").clicked() {
                        self.settings.user_hz = 0.0;
                        self.params.center_hz = 0.0;
                        self.calib_msg = None;
                        self.mark_dirty();
                    }
                });
            }
            if let Some((msg, ok)) = &self.calib_msg {
                ui.label(RichText::new(msg).size(12.5).color(if *ok { GREEN } else { AMBER }));
            }
        });
    }

    fn live_tab(&mut self, ui: &mut Ui) {
        egui::Panel::left("left")
            .frame(egui::Frame::NONE.fill(BG).inner_margin(Margin { left: 16, right: 8, top: 12, bottom: 12 }))
            .resizable(false)
            .exact_size(352.0)
            .show_separator_line(false)
            .show(ui, |ui| {
                egui::ScrollArea::vertical().id_salt("left_scroll").auto_shrink([false, false]).show(ui, |ui| {
                    self.power_card(ui);
                    ui.add_space(10.0);
                    self.devices_card(ui);
                    if !self.settings.ai_mode() {
                        // The AI voice keeps the woman's own pitch: no calibration needed.
                        ui.add_space(10.0);
                        self.calibration_card(ui);
                    }
                });
            });
        egui::CentralPanel::default()
            .frame(egui::Frame::NONE.fill(BG).inner_margin(Margin { left: 8, right: 16, top: 12, bottom: 12 }))
            .show(ui, |ui| {
                let mut area = egui::ScrollArea::vertical().id_salt("main_scroll").auto_shrink([false, false]);
                if self.screenshot.as_ref().map(|s| s.advanced).unwrap_or(false) {
                    // Check picture of the settings: show the bottom of the page.
                    area = area.vertical_scroll_offset(640.0);
                }
                area.show(ui, |ui| {
                    self.engine_choice(ui);
                    ui.add_space(10.0);
                    if self.settings.rvc_mode() {
                        self.rvc_voice_card(ui);
                        ui.add_space(10.0);
                        self.live_graph(ui);
                        ui.add_space(10.0);
                        self.ai_settings(ui);
                    } else if self.settings.ai_mode() {
                        self.ai_voice_card(ui);
                        ui.add_space(10.0);
                        self.live_graph(ui);
                        ui.add_space(10.0);
                        self.ai_settings(ui);
                    } else {
                        self.voice_cards(ui);
                        ui.add_space(10.0);
                        self.realism_card(ui);
                        ui.add_space(10.0);
                        self.live_graph(ui);
                        ui.add_space(10.0);
                        self.sliders(ui);
                    }
                });
            });
    }

    fn file_tab(&mut self, ui: &mut Ui) {
        egui::CentralPanel::default().frame(egui::Frame::NONE.fill(BG)).show(ui, |ui| {
            egui::Frame::NONE.inner_margin(Margin::symmetric(16, 12)).show(ui, |ui| {
                egui::ScrollArea::vertical().id_salt("file_scroll").auto_shrink([false, false]).show(ui, |ui| {
                    theme::card(ui, "Transformer un enregistrement", |ui| {
                        ui.label(theme::muted("Ouvrez un fichier de votre voix (WAV, MP3, FLAC, OGG, M4A). Il est transformé avec la voix et les réglages choisis, puis vous pouvez l'écouter et l'enregistrer."));
                        ui.add_space(4.0);
                        ui.horizontal(|ui| {
                            if ui.add(egui::Button::new(RichText::new("📂  Ouvrir un fichier audio…").strong()).fill(PINK).min_size(vec2(0.0, 34.0))).clicked() {
                                self.open_file_dialog();
                            }
                            if let Some(lj) = &self.load_job {
                                ui.spinner();
                                ui.label(format!("Lecture de {}…", lj.path.file_name().map(|n| n.to_string_lossy().to_string()).unwrap_or_default()));
                            }
                            if let Some(f) = &self.file {
                                let secs = f.samples.len() as f32 / f.fs;
                                ui.label(RichText::new(&f.name).strong());
                                ui.label(theme::muted(format!("{} • {:.0} kHz", duration_text(secs), f.fs / 1000.0)));
                            }
                        });
                        if let Some(job) = &self.job {
                            ui.horizontal(|ui| {
                                ui.label("Transformation en cours…");
                                ui.add(egui::ProgressBar::new(job.progress.load()).fill(PINK).desired_width(260.0).show_percentage());
                            });
                        }
                        if let Some((m, ok)) = &self.file_msg {
                            ui.label(RichText::new(m).color(if *ok { GREEN } else { AMBER }));
                        }
                    });
                    ui.add_space(10.0);
                    self.engine_choice(ui);
                    ui.add_space(10.0);
                    if self.settings.rvc_mode() {
                        self.rvc_voice_card(ui);
                    } else if self.settings.ai_mode() {
                        self.ai_voice_card(ui);
                    } else {
                        self.voice_cards(ui);
                    }
                    ui.add_space(10.0);
                    let file_info = self.file.as_ref().map(|f| (f.samples.len() as f32 / f.fs, f.track.clone()));
                    theme::card(ui, "Écouter et comparer", |ui| {
                        let (dur, track_in) = file_info.clone().unwrap_or((10.0, Vec::new()));
                        let track_out = self.processed.as_ref().map(|p| p.1.clone()).unwrap_or_default();
                        theme::pitch_plot(ui, 170.0, 0.0, dur.max(0.5), &track_in, &track_out, "Ouvrez un fichier pour voir la hauteur de la voix avant / après");
                        ui.add_space(6.0);
                        ui.horizontal(|ui| {
                            let has_file = self.file.is_some();
                            let has_out = self.processed.is_some();
                            let playing = self.player.as_ref().map(|p| p.1);
                            if ui.add_enabled(has_file, egui::Button::new(if playing == Some(PlayKind::Original) { "Arrêter la lecture" } else { "Écouter l'original" })).clicked() {
                                if playing == Some(PlayKind::Original) {
                                    self.player = None;
                                } else {
                                    self.play(PlayKind::Original);
                                }
                            }
                            let tb = egui::Button::new(RichText::new(if playing == Some(PlayKind::Transformed) { "Arrêter la lecture" } else { "Écouter la voix transformée" }).strong())
                                .fill(if has_out { PINK.gamma_multiply(0.85) } else { CARD });
                            if ui.add_enabled(has_out, tb).clicked() {
                                if playing == Some(PlayKind::Transformed) {
                                    self.player = None;
                                } else {
                                    self.play(PlayKind::Transformed);
                                }
                            }
                            if ui.add_enabled(has_out, egui::Button::new("💾  Enregistrer en WAV…")).clicked() {
                                self.export();
                            }
                        });
                        if let Some((p, _)) = &self.player {
                            ui.add(egui::ProgressBar::new(p.progress()).fill(VIOLET).desired_height(6.0));
                        }
                    });
                    if !self.settings.ai_mode() && !self.settings.rvc_mode() {
                        ui.add_space(10.0);
                        self.sliders(ui);
                    }
                });
            });
        });
    }

    fn help_tab(&mut self, ui: &mut Ui) {
        egui::CentralPanel::default().frame(egui::Frame::NONE.fill(BG)).show(ui, |ui| {
            egui::Frame::NONE.inner_margin(Margin::symmetric(16, 12)).show(ui, |ui| {
                egui::ScrollArea::vertical().id_salt("help_scroll").auto_shrink([false, false]).show(ui, |ui| {
                    theme::card(ui, "La voix neuronale (nouvelle méthode)", |ui| {
                        for t in [
                            "Ce n'est plus votre voix qui est déformée : un réseau de neurones (RVC, la méthode des changeurs de voix réalistes) reconnaît ce que vous dites 50 fois par seconde, mesure votre mélodie, puis refabrique toute la voix avec le timbre d'une vraie femme, en haute qualité (48 kHz). Vos mots, votre accent, votre rythme et votre intonation sont gardés.",
                            "Votre micro ne s'entend plus dans le résultat : l'écho de la pièce et le bruit ne sont pas recopiés, la voix est reconstruite propre. Mesuré dans des conditions de micro d'ordinateur avec écho : qualité 3,3 / 5 contre 2,7 pour la voix classique.",
                            "Quatre voix sont proposées, choisies par mesure parmi les 109 du modèle : « Naturelle » est la plus proche d'une vraie femme. Réglez la hauteur (vers 200 Hz) et calibrez votre voix pour qu'elle tombe juste dès les premiers mots.",
                            "Les voix viennent de la base libre VCTK (Université d'Édimbourg, licence CC BY 4.0) : des personnes qui ont accepté que leurs enregistrements servent à cela. Le réseau RVC est sous licence MIT. Personne n'est imité sans son accord.",
                            "Elle calcule sur la carte graphique (environ 0,3 s de délai, normal). Si un jeu occupe la carte et que la voix saute, choisissez « Délai audio : Sûr ».",
                        ] {
                            ui.horizontal_wrapped(|ui| {
                                ui.label(RichText::new("•").color(PINK));
                                ui.label(t);
                            });
                        }
                    });
                    ui.add_space(10.0);
                    theme::card(ui, "La voix IA (ancienne)", |ui| {
                        for t in [
                            "Avec « Voix IA (ancienne) », ce n'est plus votre voix qui est modifiée : une intelligence artificielle reconnaît ce que vous dites, 50 fois par seconde, et le reprononce avec la voix enregistrée d'une vraie femme. Vos mots, votre rythme et votre intonation sont gardés.",
                            "La voix fournie vient d'une base d'enregistrements libre (SIWIS) : une locutrice française l'a enregistrée pour la synthèse vocale, et sa licence (CC BY 4.0) autorise cet usage.",
                            "Vous pouvez ajouter une autre voix (bouton « Ajouter une voix depuis un enregistrement ») : votre propre voix ou celle d'une personne d'accord, avec au moins 30 secondes et idéalement 5 minutes de parole claire, sans musique.",
                            "Copier la voix d'une vraie personne sans son accord (une youtubeuse, une streameuse, une actrice…) n'est pas permis : c'est son identité. VoixElle vous demande de confirmer cet accord.",
                            "La voix IA calcule sur la carte graphique (NVIDIA, AMD ou Intel récente) et arrive avec environ 0,3 s de délai : c'est normal. « Délai audio : Court » le réduit un peu ; « Sûr » évite les coupures si un jeu occupe la carte graphique.",
                            "Le plus naturel : parlez normalement, sans chuchoter ni forcer, avec un casque pour éviter l'écho.",
                        ] {
                            ui.horizontal_wrapped(|ui| {
                                ui.label(RichText::new("•").color(PINK));
                                ui.label(t);
                            });
                        }
                    });
                    ui.add_space(10.0);
                    theme::card(ui, "Démarrer en 3 étapes", |ui| {
                        for (n, t) in [
                            ("1", "Branchez un casque (sinon le haut-parleur renvoie le son dans le micro et crée de l'écho)."),
                            ("2", "Choisissez « Voix IA réaliste » (le plus naturel) ou « Voix classique », puis la voix qui vous plaît."),
                            ("3", "Cliquez sur « Activer ma voix de femme » et parlez. En voix classique, « Calibrer ma voix » adapte la hauteur à la vôtre."),
                        ] {
                            ui.horizontal(|ui| {
                                ui.label(RichText::new(n).strong().color(PINK).size(18.0));
                                ui.label(t);
                            });
                        }
                    });
                    ui.add_space(10.0);
                    theme::card(ui, "Voix classique : pour une voix vraiment crédible", |ui| {
                        for t in [
                            "La machine change la hauteur et le timbre, mais la façon de parler compte autant : parlez un peu plus doucement, sans forcer dans la poitrine.",
                            "Variez la mélodie de vos phrases (montées en fin de question, intonation plus chantante). Le réglage « Expressivité » l'amplifie.",
                            "Articulez avec la bouche un peu plus « souriante » et le son vers l'avant : le timbre devient plus clair.",
                            "Chaque curseur a une zone naturelle, le trait vert dessous (mesurée sur de vraies voix d'hommes et de femmes) : en dehors, la valeur passe en orange et la voix sonne moins vraie. « Remettre ces réglages au naturel » corrige seulement ceux qui en sortent.",
                            "Si la voix ne fait « pas assez femme » : montez un peu « Timbre » et « Douceur », sans sortir du trait vert. Si elle fait « enfant » ou « garçon avant la mue » : baissez « Timbre » et « Hauteur », montez un peu « Corps ».",
                            "Évitez de chuchoter ou de crier : la détection de hauteur marche mieux avec une voix parlée normale.",
                        ] {
                            ui.horizontal_wrapped(|ui| {
                                ui.label(RichText::new("•").color(PINK));
                                ui.label(t);
                            });
                        }
                    });
                    ui.add_space(10.0);
                    theme::card(ui, "Parler dans Discord, un jeu ou un appel", |ui| {
                        for t in [
                            "Installez le câble audio virtuel gratuit VB-CABLE (site vb-audio.com), puis redémarrez VoixElle.",
                            "Dans VoixElle (onglet En direct) : cliquez sur « Configurer pour Discord ». La voix part dans « CABLE Input » et vous l'entendez toujours dans votre casque.",
                            "Dans Discord : ⚙ Paramètres utilisateur → Voix et vidéo → Périphérique d'entrée = « CABLE Output ». Réduction de bruit = « Aucune » (Krisp abîme les voix modifiées et les rend robotiques), et décochez « Suppression de l'écho » et « Contrôle automatique du gain ».",
                            "Cliquez sur « Tester le câble » dans VoixElle en parlant : si c'est vert, la voix arrive bien jusqu'à Discord. Dans Discord, le bouton « Vérifions » vous fait entendre le résultat.",
                            "Même principe pour Zoom, Teams, OBS ou un jeu : choisissez « CABLE Output » comme micro.",
                        ] {
                            ui.horizontal_wrapped(|ui| {
                                ui.label(RichText::new("•").color(PINK));
                                ui.label(t);
                            });
                        }
                    });
                    ui.add_space(10.0);
                    theme::card(ui, "Si quelque chose ne va pas", |ui| {
                        for (q, a) in [
                            ("Le son grésille ou saute", "Réglages avancés → Délai audio → « Sûr »."),
                            ("Je ne m'entends pas", "Vérifiez la sortie choisie, ou cochez « M'entendre aussi dans » votre casque."),
                            ("La barre « Entrée » ne bouge pas", "Choisissez le bon micro, et autorisez l'accès au micro dans Windows (Paramètres → Confidentialité → Microphone)."),
                            ("La voix se coupe entre les mots", "Réglages avancés → Anti-bruit : baissez le seuil ou désactivez-le."),
                            ("Il y a un léger décalage", "C'est normal : l'analyse de la voix demande environ 40 ms, plus le délai de la carte son. Les écouteurs Bluetooth ajoutent souvent 0,1 à 0,2 s : un casque filaire est plus réactif pour vous écouter."),
                        ] {
                            ui.label(RichText::new(q).strong());
                            ui.label(theme::muted(a));
                            ui.add_space(2.0);
                        }
                    });
                    ui.add_space(10.0);
                    theme::card(ui, "Comment ça marche", |ui| {
                        ui.label(theme::muted("Voix IA : un réseau de neurones (WavLM) décrit chaque instant de votre voix par ce qui est prononcé ; VoixElle cherche les instants les plus proches dans les enregistrements de la voix choisie et un second réseau (HiFi-GAN) en refait un son (méthode « kNN-VC », Baas et al. 2023)."));
                        ui.label(theme::muted("Voix classique : VoixElle mesure la hauteur de votre voix 200 fois par seconde et recopie chaque vibration de vos cordes vocales plus rapprochée (voix plus aiguë) en gardant la vraie forme d'onde de votre voix, pour un son propre. Comme une voix aiguë a plus de vibrations, certaines servent deux fois : leur souffle est alors pris dans une vibration voisine, pour qu'il ne se répète jamais à l'identique (sinon la voix bourdonne comme un robot). Vos résonances (votre « gorge » et votre bouche) sont ensuite déplacées comme celles d'une femme adulte : la plus grave (F1) monte davantage, comme chez les vraies femmes (mesuré sur des hommes et des femmes lisant les mêmes phrases), puis un filtre doux s'occupe des autres, ajoute un léger souffle et ajuste en continu l'équilibre du son sur celui de femmes réellement enregistrées."));
                        ui.label(theme::muted("Tout se passe sur votre ordinateur : rien n'est envoyé sur Internet."));
                    });
                });
            });
        });
    }

    fn handle_screenshot(&mut self, ui: &mut Ui) {
        let ctx = ui.ctx().clone();
        let Some(job) = &mut self.screenshot else { return };
        ctx.request_repaint();
        job.frames += 1;
        let mut ready = job.frames >= 120;
        if job.cable_demo {
            // Wait for the AI to load and the voice to run about 3 s (at most ~60 s).
            if self.engine.is_some() && job.running_since.is_none() {
                job.running_since = Some(job.frames);
            }
            let ran = job.running_since.map(|s| job.frames - s >= 180).unwrap_or(false);
            ready = (ready && ran) || job.frames >= 3600 || (self.ai.failed && job.frames >= 120);
        }
        if ready && !job.requested {
            job.requested = true;
            let path = job.path.clone();
            let done = job.done.clone();
            ctx.request_screenshot(move |img: Arc<egui::ColorImage>| {
                let res = save_color_image(&img, &path);
                if let Ok(mut g) = done.lock() {
                    *g = Some(res);
                }
            });
        }
        let finished = job.done.lock().ok().and_then(|g| g.clone());
        if let Some(res) = finished {
            if let Err(e) = res {
                eprintln!("screenshot failed: {e}");
            }
            ctx.send_viewport_cmd(egui::ViewportCommand::Close);
        }
    }
}

impl eframe::App for VoixElleApp {
    fn raw_input_hook(&mut self, _ctx: &egui::Context, raw_input: &mut egui::RawInput) {
        if self.screenshot.is_some() {
            // A check picture must not show hover effects from wherever the mouse happens to be.
            raw_input.events.retain(|e| !matches!(e, egui::Event::PointerMoved(_) | egui::Event::PointerButton { .. } | egui::Event::MouseWheel { .. }));
            raw_input.events.push(egui::Event::PointerGone);
        }
    }

    fn logic(&mut self, ctx: &egui::Context, _frame: &mut eframe::Frame) {
        if self.screenshot.is_some() {
            // Keep drawing even when the window is covered or not focused.
            ctx.send_viewport_cmd(egui::ViewportCommand::RequestPaintWhileHidden);
            ctx.request_repaint();
        }
    }

    fn ui(&mut self, ui: &mut Ui, _frame: &mut eframe::Frame) {
        self.poll_engine();
        self.poll_ai();
        self.poll_rvc();
        self.check_microphone();
        self.poll_cable_test();
        self.poll_files();
        self.poll_quick_test();
        self.poll_mic_users();
        self.shared.set(self.params);

        self.header(ui);
        self.status_bar(ui);
        match self.tab {
            Tab::Live => self.live_tab(ui),
            Tab::File => self.file_tab(ui),
            Tab::Help => self.help_tab(ui),
        }

        if self.settings_dirty && self.last_save.elapsed() > Duration::from_secs(2) {
            self.save_settings();
        }
        self.handle_screenshot(ui);

        let busy = self.engine.is_some()
            || self.job.is_some()
            || self.load_job.is_some()
            || self.player.is_some()
            || self.ai.loading.is_some()
            || self.ai.job.is_some();
        if busy {
            ui.ctx().request_repaint_after(Duration::from_millis(16));
        } else {
            ui.ctx().request_repaint_after(Duration::from_millis(250));
        }
    }

    fn on_exit(&mut self) {
        self.finish_recording();
        self.engine = None;
        self.save_settings();
    }
}

// ---------------------------------------------------------------------- helpers

/// A coloured message box inside a card.
fn notice(ui: &mut Ui, text: &str, color: Color32) {
    egui::Frame::NONE
        .fill(color.gamma_multiply(0.12))
        .stroke(Stroke::new(1.0, color.gamma_multiply(0.6)))
        .corner_radius(CornerRadius::same(8))
        .inner_margin(Margin::same(8))
        .show(ui, |ui| {
            ui.set_width(ui.available_width());
            ui.label(RichText::new(text).size(12.5).color(color));
        });
}

/// Label, slider and value in three grid cells (the caller ends the row).
fn slider_cell(
    ui: &mut Ui,
    label: &str,
    help: &str,
    value: &mut f32,
    range: std::ops::RangeInclusive<f32>,
    step: f64,
    fmt: impl Fn(f32) -> String,
) {
    slider_cell_zone(ui, label, help, value, range, step, fmt, None);
}

/// Like `slider_cell`, with the range where the setting still sounds natural (measured on
/// real voices) drawn as a green line under the slider; outside it the value turns amber.
#[allow(clippy::too_many_arguments)]
fn slider_cell_zone(
    ui: &mut Ui,
    label: &str,
    help: &str,
    value: &mut f32,
    range: std::ops::RangeInclusive<f32>,
    step: f64,
    fmt: impl Fn(f32) -> String,
    zone: Option<(f32, f32)>,
) {
    let left = egui::Layout::left_to_right(egui::Align::Center);
    ui.allocate_ui_with_layout(vec2(92.0, 20.0), left, |ui| {
        ui.set_min_width(92.0);
        ui.label(RichText::new(label).strong()).on_hover_text(help);
    });
    let (min, max) = (*range.start(), *range.end());
    let resp = ui.add(egui::Slider::new(value, range).show_value(false).step_by(step)).on_hover_text(help);
    let inside = zone.map(|(lo, hi)| *value >= lo - 1e-4 && *value <= hi + 1e-4).unwrap_or(true);
    if let Some((lo, hi)) = zone {
        // Same geometry as egui's slider rail: the handle travels inside the rect, minus
        // its radius (height / 2.5) on each side.
        let rect = resp.rect;
        let r = rect.height() / 2.5;
        let (x0, x1) = (rect.left() + r, rect.right() - r);
        let at = |v: f32| x0 + (x1 - x0) * ((v - min) / (max - min).max(1e-6)).clamp(0.0, 1.0);
        let band = egui::Rect::from_min_max(egui::pos2(at(lo.max(min)), rect.bottom() + 1.0), egui::pos2(at(hi.min(max)), rect.bottom() + 4.0));
        ui.painter().rect_filled(band, CornerRadius::same(2), GREEN.gamma_multiply(if inside { 0.75 } else { 0.5 }));
    }
    ui.allocate_ui_with_layout(vec2(118.0, 20.0), left, |ui| {
        ui.set_min_width(118.0);
        let text = fmt(*value).replace('.', ",");
        if inside {
            ui.label(RichText::new(text).color(PINK_SOFT));
        } else if let Some((lo, hi)) = zone {
            ui.label(RichText::new(format!("⚠ {text}")).color(AMBER))
                .on_hover_text(format!("Hors de la zone naturelle ({} à {}) : la voix devient moins réaliste.", fmt(lo).replace('.', ","), fmt(hi).replace('.', ",")));
        }
    });
}

/// Two parameter sets give the same transformed file (volumes and A/B aside).
fn same_voice(a: &VoiceParams, b: &VoiceParams) -> bool {
    let mut a2 = *a;
    let mut b2 = *b;
    a2.active = true;
    b2.active = true;
    a2 == b2
}

fn device_label(list: &[DeviceInfo], id: Option<&str>, default: &str) -> String {
    match id {
        None => default.to_string(),
        Some(id) => list.iter().find(|d| d.id == id).map(|d| d.name.clone()).unwrap_or_else(|| "Périphérique débranché".to_string()),
    }
}

fn short(name: &str) -> String {
    let n: String = name.chars().take(38).collect();
    if name.chars().count() > 38 { format!("{n}…") } else { n }
}

fn duration_text(secs: f32) -> String {
    let s = secs.round() as u32;
    if s >= 60 { format!("{} min {:02} s", s / 60, s % 60) } else { format!("{:.1} s", secs) }
}

fn free_name(dir: &Path, stem: &str, ext: &str) -> PathBuf {
    for i in 1..10_000 {
        let p = dir.join(format!("{stem}-{i:03}.{ext}"));
        if !p.exists() {
            return p;
        }
    }
    dir.join(format!("{stem}.{ext}"))
}

fn open_folder(dir: &Path) {
    #[cfg(target_os = "windows")]
    let _ = std::process::Command::new("explorer").arg(dir).spawn();
    #[cfg(target_os = "macos")]
    let _ = std::process::Command::new("open").arg(dir).spawn();
    #[cfg(all(unix, not(target_os = "macos")))]
    let _ = std::process::Command::new("xdg-open").arg(dir).spawn();
}

/// Open the system's microphone level settings (Windows: Sound panel, Recording tab).
fn open_windows_mic_settings() {
    #[cfg(target_os = "windows")]
    let _ = std::process::Command::new("control").arg("mmsys.cpl,,1").spawn();
    #[cfg(target_os = "macos")]
    let _ = std::process::Command::new("open").arg("x-apple.systempreferences:com.apple.preference.sound").spawn();
    #[cfg(all(unix, not(target_os = "macos")))]
    let _ = std::process::Command::new("pavucontrol").spawn();
}

fn save_color_image(img: &egui::ColorImage, path: &Path) -> Result<(), String> {
    let [w, h] = img.size;
    let mut buf = image::RgbaImage::new(w as u32, h as u32);
    for (i, px) in img.pixels.iter().enumerate() {
        let x = (i % w) as u32;
        let y = (i / w) as u32;
        let [r, g, b, a] = px.to_srgba_unmultiplied();
        buf.put_pixel(x, y, image::Rgba([r, g, b, a]));
    }
    if let Some(dir) = path.parent() {
        if !dir.as_os_str().is_empty() {
            let _ = std::fs::create_dir_all(dir);
        }
    }
    buf.save(path).map_err(|e| e.to_string())
}

/// A program's name as people know it (`VALORANT-Win64-Shipping.exe` → `VALORANT`).
fn app_display_name(exe: &str) -> String {
    let base = exe.strip_suffix(".exe").or_else(|| exe.strip_suffix(".EXE")).unwrap_or(exe);
    let low = base.to_lowercase();
    if low.starts_with("discord") {
        "Discord".into()
    } else if low.starts_with("valorant") {
        "VALORANT".into()
    } else {
        base.split('-').next().unwrap_or(base).to_string()
    }
}
