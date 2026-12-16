//! Remembers the person's choices between sessions (a small JSON file).

use std::path::PathBuf;

use serde::{Deserialize, Serialize};

use crate::dsp::voice::VoiceParams;

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(default)]
pub struct SavedParams {
    pub pitch_semitones: f32,
    pub formant_ratio: f32,
    pub breath: f32,
    pub expressiveness: f32,
    pub softness: f32,
    pub brightness_db: f32,
    pub body_db: f32,
    pub input_gain_db: f32,
    pub output_gain_db: f32,
    pub gate_db: f32,
    pub match_loudness: bool,
    pub auto_gain: bool,
    pub denoise: bool,
    pub vocoder: bool,
    pub female_match: bool,
    pub env_warp: bool,
}

impl Default for SavedParams {
    fn default() -> Self {
        Self::from(&VoiceParams::default())
    }
}

impl From<&VoiceParams> for SavedParams {
    fn from(p: &VoiceParams) -> Self {
        Self {
            pitch_semitones: p.pitch_semitones,
            formant_ratio: p.formant_ratio,
            breath: p.breath,
            expressiveness: p.expressiveness,
            softness: p.softness,
            brightness_db: p.brightness_db,
            body_db: p.body_db,
            input_gain_db: p.input_gain_db,
            output_gain_db: p.output_gain_db,
            gate_db: p.gate_db,
            match_loudness: p.match_loudness,
            auto_gain: p.auto_gain,
            denoise: p.denoise,
            vocoder: p.vocoder,
            female_match: p.female_match,
            env_warp: p.env_warp,
        }
    }
}

impl SavedParams {
    pub fn to_params(&self, user_hz: f32) -> VoiceParams {
        VoiceParams {
            active: true,
            pitch_semitones: self.pitch_semitones.clamp(-6.0, 16.0),
            formant_ratio: self.formant_ratio.clamp(0.85, 1.45),
            breath: self.breath.clamp(0.0, 1.0),
            expressiveness: self.expressiveness.clamp(0.7, 1.7),
            softness: self.softness.clamp(0.0, 1.0),
            brightness_db: self.brightness_db.clamp(-6.0, 8.0),
            body_db: self.body_db.clamp(-6.0, 8.0),
            input_gain_db: self.input_gain_db.clamp(-12.0, 24.0),
            output_gain_db: self.output_gain_db.clamp(-24.0, 12.0),
            // -55 dB was the old default, too strict for quiet microphones.
            gate_db: if (self.gate_db + 55.0).abs() < 0.01 { -65.0 } else { self.gate_db.clamp(-80.0, -20.0) },
            center_hz: if user_hz > 0.0 { user_hz } else { 0.0 },
            match_loudness: self.match_loudness,
            auto_gain: self.auto_gain,
            denoise: self.denoise,
            vocoder: self.vocoder,
            female_match: self.female_match,
            env_warp: self.env_warp,
            band_lo: VoiceParams::default().band_lo,
            band_hi: VoiceParams::default().band_hi,
        }
    }
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(default)]
pub struct Settings {
    pub preset_id: String,
    pub params: SavedParams,
    /// The person's measured average speaking pitch (Hz); 0 = not calibrated yet.
    pub user_hz: f32,
    pub input_id: Option<String>,
    pub output_id: Option<String>,
    pub monitor_id: Option<String>,
    pub monitor_enabled: bool,
    /// Automatic microphone gain learnt last time, and for which microphone.
    pub last_gain_db: f32,
    pub last_gain_input: Option<String>,
    /// Tuning of the ready-made voices the saved settings come from (0 = first version).
    #[serde(default = "first_version")]
    pub preset_version: u32,
    /// 0 = classic voice changer, 1 = AI voice (a real woman's recorded voice, kNN-VC),
    /// 2 = neural voice (RVC: the voice rebuilt by a neural generator).
    pub engine_kind: u8,
    /// Voice the AI speaks with ("siwis", or "perso:<name>" for the person's own).
    pub ai_voice: String,
    /// 0 = low delay, 1 = normal, 2 = safe.
    pub latency_choice: u8,
    /// Speaker of the neural voice (a VCTK speaker number).
    #[serde(default = "default_rvc_voice")]
    pub rvc_voice: i64,
    /// Average pitch the neural voice speaks at (Hz).
    #[serde(default = "default_rvc_pitch")]
    pub rvc_pitch_hz: f32,
    /// The neural voice was already offered (the switch to it happens once). Missing in older
    /// settings files, it reads as false there (not the new default), so they switch once.
    #[serde(default)]
    pub rvc_offered: bool,
}

fn default_rvc_voice() -> i64 {
    crate::rvc::VOICES[0].sid
}

fn default_rvc_pitch() -> f32 {
    crate::rvc::DEFAULT_PITCH_HZ
}

impl Default for Settings {
    fn default() -> Self {
        Self {
            preset_id: "naturelle".to_string(),
            params: SavedParams::default(),
            user_hz: 0.0,
            input_id: None,
            output_id: None,
            monitor_id: None,
            monitor_enabled: false,
            latency_choice: 1,
            engine_kind: 2,
            ai_voice: "siwis".to_string(),
            last_gain_db: 0.0,
            last_gain_input: None,
            preset_version: crate::presets::PRESET_VERSION,
            rvc_voice: default_rvc_voice(),
            rvc_pitch_hz: default_rvc_pitch(),
            rvc_offered: true,
        }
    }
}

fn first_version() -> u32 {
    0
}

fn settings_path() -> Option<PathBuf> {
    dirs::config_dir().map(|d| d.join("VoixElle").join("settings.json"))
}

/// Folder where recordings and exports go by default.
pub fn recordings_dir() -> PathBuf {
    dirs::document_dir()
        .or_else(dirs::home_dir)
        .unwrap_or_else(|| PathBuf::from("."))
        .join("VoixElle")
}

impl Settings {
    pub fn load() -> Settings {
        settings_path()
            .and_then(|p| std::fs::read_to_string(p).ok())
            .and_then(|s| serde_json::from_str(&s).ok())
            .unwrap_or_default()
    }

    pub fn save(&self) {
        if let Some(p) = settings_path() {
            if let Some(dir) = p.parent() {
                let _ = std::fs::create_dir_all(dir);
            }
            if let Ok(s) = serde_json::to_string_pretty(self) {
                let _ = std::fs::write(p, s);
            }
        }
    }

    pub fn buffer_ms(&self) -> f32 {
        match self.latency_choice {
            0 => 10.0,
            2 => 45.0,
            _ => 22.0,
        }
    }

    /// Output safety buffer with the AI voice: the converted sound arrives in steps while
    /// the graphics card computes (about 30 ms each), so the outputs keep a little more.
    pub fn ai_buffer_ms(&self) -> f32 {
        self.buffer_ms()
            + match self.latency_choice {
                0 => 30.0,
                2 => 60.0,
                _ => 40.0,
            }
    }

    pub fn ai_mode(&self) -> bool {
        self.engine_kind == 1
    }

    /// The neural voice (RVC).
    pub fn rvc_mode(&self) -> bool {
        self.engine_kind == 2
    }
}
