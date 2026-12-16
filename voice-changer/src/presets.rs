//! Ready-made female voices.
//!
//! Version 8 (after "améliore les réglages de la voix classique pour un rendu naturel et
//! réaliste"): every setting measured on the current engine with five real recorded men
//! against two real women saying the same sentences (`--tune-natural`: sound quality,
//! spectrum, resonances, first-harmonic dominance, melody, and a WavLM voice-identity axis
//! from the men to the women). Sound quality is flat across the useful range; only the
//! Timbre moves the voice identity (x1.15 -> 0.58 of the way to the women, x1.17 -> 0.64),
//! and the resonances land on the women's at about x1.16 (F1 and F3), so x1.16 (identity
//! 0.60). The added breath can drop from 0.55 to 0.35 at no cost (less hiss; breath barely
//! moves the identity). Expressiveness stays as it was: 1.00 instead of 1.03 measured no
//! better. On the person's settings in their conditions (quiet mic, room noise, echo), the
//! quality is the same on average. Each setting now also has a measured natural zone
//! (`ZONE_*`), and "Femme posée" aims at 180 Hz with timbre x1.14 to stay inside them.
//! Version 7 (after "la qualité du son est nulle"): back to PSOLA for the pitch (it keeps
//! the real waveform; the source-filter vocoder of versions 5-6 scored 2.7/5 on DNSMOS
//! against 3.3 for PSOLA), the resonances moved by a smooth filter, a little less softness.
//! Version 6 (after "on dirait trop un garçon avant de muer"): an adult woman, not a child.
//! Women's resonances are about x1.15 those of men at every frequency, children's about
//! x1.32 (Peterson & Barney 1952); version 5 reached x1.30 overall because its upper band
//! moved more (F3 x1.28). Now the same x1.15 everywhere, a lower pitch (190 Hz), a calmer
//! melody, more breath and softness, more low-mid body and less "air".
//! Version 5 (after "améliore la voix classique, je veux une vraie voix de femme"): tuned
//! for the new engine (source-filter resynthesis) against real women saying the same
//! sentences, with a WavLM-based judge of how close the result is to a real woman's voice:
//! the new engine moves the resonances fully, so a smaller "Timbre" (x1.18) gives the same
//! female resonances; a source with less harsh noise, a little more breath and a medium
//! softness sounds most natural.
//! Version 4 (after "pas assez une femme"): tuned by measurement against real female voices
//! (Windows text-to-speech pairs saying the same sentence): more resonance scaling (x1.22),
//! less low-mid "body", more softness and air, target about 197 Hz.
//! Version 3: same voices with a livelier melody (the resonance scaling itself became
//! two-band in the shifter). Version 2 (after "it sounds a bit like a young boy"): an adult woman differs from a
//! child less by pitch than by voice quality: a breathier, softer source (stronger first
//! harmonic, weaker harsh upper harmonics, more aspiration noise) and a fuller low-mid
//! "body". So the voices aim a little lower (about 190 Hz), shift the resonances a little
//! less (an adult, not a small, vocal tract) and use more breath, softness and body.

use crate::dsp::voice::VoiceParams;

/// Bump when the voices change, so saved untouched voices get the new tuning.
pub const PRESET_VERSION: u32 = 8;

#[derive(Clone, Copy, Debug)]
pub struct Preset {
    pub id: &'static str,
    pub name: &'static str,
    pub description: &'static str,
    /// Average pitch this voice aims for once the speaker's own pitch is known (Hz).
    pub target_hz: f32,
    pub pitch_semitones: f32,
    pub formant_ratio: f32,
    pub breath: f32,
    pub expressiveness: f32,
    pub softness: f32,
    pub brightness_db: f32,
    pub body_db: f32,
}

pub const PRESETS: [Preset; 5] = [
    Preset {
        id: "naturelle",
        name: "Femme naturelle",
        description: "Pour tous les jours",
        target_hz: 190.0,
        pitch_semitones: 8.0,
        formant_ratio: 1.16,
        breath: 0.35,
        expressiveness: 1.03,
        softness: 0.45,
        brightness_db: 1.5,
        body_db: 1.0,
    },
    Preset {
        id: "jeune",
        name: "Jeune femme",
        description: "Plus aiguë et légère",
        target_hz: 205.0,
        pitch_semitones: 9.5,
        formant_ratio: 1.17,
        breath: 0.30,
        expressiveness: 1.08,
        softness: 0.40,
        brightness_db: 2.5,
        body_db: 0.0,
    },
    Preset {
        id: "posee",
        name: "Femme posée",
        description: "Grave, calme, assurée",
        target_hz: 180.0,
        pitch_semitones: 7.0,
        formant_ratio: 1.14,
        breath: 0.30,
        expressiveness: 1.00,
        softness: 0.45,
        brightness_db: 1.0,
        body_db: 2.0,
    },
    Preset {
        id: "douce",
        name: "Voix douce",
        description: "Feutrée et soufflée",
        target_hz: 188.0,
        pitch_semitones: 8.0,
        formant_ratio: 1.16,
        breath: 0.55,
        expressiveness: 1.03,
        softness: 0.65,
        brightness_db: 1.5,
        body_db: 1.0,
    },
    Preset {
        id: "claire",
        name: "Voix claire",
        description: "Nette, style radio",
        target_hz: 192.0,
        pitch_semitones: 8.0,
        formant_ratio: 1.16,
        breath: 0.20,
        expressiveness: 1.06,
        softness: 0.30,
        brightness_db: 3.0,
        body_db: 0.0,
    },
];

/// Earlier tunings of each voice (formants, breath, expressiveness, softness, air), to
/// recognise saved settings nobody changed by hand.
const OLD_CHARACTERS: [(&str, [f32; 5]); 35] = [
    // version 7
    ("naturelle", [1.15, 0.55, 1.03, 0.45, 1.5]),
    ("jeune", [1.17, 0.50, 1.08, 0.40, 2.5]),
    ("posee", [1.12, 0.45, 1.00, 0.45, 1.0]),
    ("douce", [1.15, 0.75, 1.03, 0.65, 1.5]),
    ("claire", [1.15, 0.35, 1.06, 0.30, 3.0]),
    // version 6
    ("naturelle", [1.15, 0.60, 1.03, 0.60, 1.5]),
    ("jeune", [1.17, 0.55, 1.08, 0.55, 2.5]),
    ("posee", [1.12, 0.50, 1.00, 0.60, 1.0]),
    ("douce", [1.15, 0.80, 1.03, 0.80, 1.5]),
    ("claire", [1.15, 0.40, 1.06, 0.40, 3.0]),
    // version 5
    ("naturelle", [1.18, 0.50, 1.08, 0.50, 2.5]),
    ("jeune", [1.21, 0.45, 1.15, 0.45, 3.0]),
    ("posee", [1.15, 0.40, 1.05, 0.50, 1.5]),
    ("douce", [1.18, 0.75, 1.08, 0.70, 2.5]),
    ("claire", [1.18, 0.35, 1.12, 0.35, 4.0]),
    // version 4
    ("naturelle", [1.22, 0.45, 1.08, 0.70, 2.5]),
    ("jeune", [1.25, 0.42, 1.15, 0.65, 3.0]),
    ("posee", [1.18, 0.35, 1.05, 0.60, 1.5]),
    ("douce", [1.22, 0.65, 1.08, 0.85, 2.5]),
    ("claire", [1.22, 0.30, 1.12, 0.50, 4.0]),
    // version 1
    ("naturelle", [1.17, 0.25, 1.15, 0.30, 2.0]),
    ("jeune", [1.21, 0.30, 1.25, 0.35, 3.0]),
    ("posee", [1.13, 0.15, 1.08, 0.25, 1.0]),
    ("douce", [1.18, 0.55, 1.10, 0.60, 3.5]),
    ("claire", [1.16, 0.12, 1.20, 0.15, 4.0]),
    // version 2
    ("naturelle", [1.14, 0.40, 1.18, 0.55, 1.0]),
    ("jeune", [1.17, 0.38, 1.25, 0.50, 1.5]),
    ("posee", [1.11, 0.28, 1.10, 0.45, 0.5]),
    ("douce", [1.14, 0.62, 1.12, 0.75, 1.5]),
    ("claire", [1.14, 0.22, 1.20, 0.35, 2.5]),
    // version 3
    ("naturelle", [1.14, 0.40, 1.22, 0.55, 1.0]),
    ("jeune", [1.17, 0.38, 1.28, 0.50, 1.5]),
    ("posee", [1.11, 0.28, 1.12, 0.45, 0.5]),
    ("douce", [1.14, 0.62, 1.15, 0.75, 1.5]),
    ("claire", [1.14, 0.22, 1.22, 0.35, 2.5]),
];

pub fn find(id: &str) -> Option<&'static Preset> {
    PRESETS.iter().find(|p| p.id == id)
}

/// Pitch range of an adult woman's speaking voice the zone allows (Hz): below it the voice
/// reads as a man speaking high, above it as a cartoon, and the processing damage grows.
pub const ZONE_PITCH_HZ: (f32, f32) = (175.0, 215.0);
/// Where the other settings still sound natural, measured on five real men against two real
/// women (round 17, shots/r17). Timbre: under x1.12 the first resonance stays under 0.90 of
/// the women's and the voice identity under half way; over x1.19 the resonances overshoot the
/// women's by 5-10 % (towards a child's).
pub const ZONE_TIMBRE: (f32, f32) = (1.12, 1.19);
/// Added breath: no effect on quality anywhere, but past about 0.65 it is an audible hiss and
/// the resonances read further from the women's.
pub const ZONE_BREATH: (f32, f32) = (0.0, 0.65);
/// Melody: at 0.85 the quality drops and the voice goes flat; past 1.15 the swings exceed real
/// women's (their spread: 2.2-2.3 semitones in ARCTIC, 3.4 for the French SIWIS speaker).
pub const ZONE_EXPR: (f32, f32) = (0.9, 1.15);
/// Softness: under 0.25 the first harmonic stays weak (H1-H2 under +6 dB, women +9.8); past
/// 0.7 the quality drops and the low end gets heavy (muffled).
pub const ZONE_SOFT: (f32, f32) = (0.25, 0.7);
/// Air and Body move the finished spectrum away from the women's by their distance from the
/// default voice (the spectrum matching aims at the women's for the default). Air changes
/// little from -1.5 to +4 dB (the spectrum gap grows from 1.6 to 1.8 dB, nothing else moves).
pub const ZONE_AIR: (f32, f32) = (-1.5, 4.0);
/// Body: at -1 dB the first resonance reads 6 % over the women's, at +3 dB 5 % under it with a
/// 2 dB spectrum gap and lower quality (3.30, default 3.32).
pub const ZONE_BODY: (f32, f32) = (-0.5, 2.5);

/// The "Hauteur" (semitones) that keeps a speaker of `user_hz` inside ZONE_PITCH_HZ.
pub fn pitch_zone(user_hz: f32) -> (f32, f32) {
    if user_hz <= 0.0 {
        return (7.0, 11.0);
    }
    (12.0 * (ZONE_PITCH_HZ.0 / user_hz).log2(), 12.0 * (ZONE_PITCH_HZ.1 / user_hz).log2())
}

/// A setting outside its natural zone: its name and what it does to the voice.
pub struct OffZone {
    pub name: &'static str,
    pub why: String,
}

/// The settings of `p` that are outside their natural zone.
pub fn outside_zones(p: &VoiceParams, user_hz: f32) -> Vec<OffZone> {
    let mut out = Vec::new();
    let pz = pitch_zone(user_hz);
    let aim = if user_hz > 0.0 { format!(" (environ {:.0} Hz)", user_hz * 2f32.powf(p.pitch_semitones / 12.0)) } else { String::new() };
    let checks: [(&'static str, f32, (f32, f32), String, String); 7] = [
        ("Hauteur", p.pitch_semitones, pz, format!("trop grave{aim} : un homme qui parle aigu"), format!("trop aiguë{aim} : voix « dessin animé », son abîmé")),
        ("Timbre", p.formant_ratio, ZONE_TIMBRE, "trop faible : la gorge reste celle d'un homme".into(), "trop fort : voix d'enfant".into()),
        ("Souffle", p.breath, ZONE_BREATH, "trop faible".into(), "trop fort : un souffle qui siffle par-dessus la voix".into()),
        ("Expressivité", p.expressiveness, ZONE_EXPR, "trop faible : voix monotone".into(), "trop forte : mélodie exagérée, artificielle".into()),
        ("Douceur", p.softness, ZONE_SOFT, "trop faible : son dur, « garçon »".into(), "trop forte : son étouffé".into()),
        ("Clarté", p.brightness_db, ZONE_AIR, "trop faible : son terne".into(), "trop forte : aigus qui sifflent".into()),
        ("Corps", p.body_db, ZONE_BODY, "trop faible : voix fine et métallique".into(), "trop fort : voix grosse, masculine".into()),
    ];
    for (name, v, (lo, hi), low, high) in checks {
        if v < lo - 1e-4 {
            out.push(OffZone { name, why: low });
        } else if v > hi + 1e-4 {
            out.push(OffZone { name, why: high });
        }
    }
    out
}

/// Put back only the settings that left their natural zone, from `preset` (calibration kept).
pub fn fix_outside(p: &mut VoiceParams, preset: &Preset, user_hz: f32) {
    let good = preset.apply(p, user_hz);
    for off in outside_zones(p, user_hz) {
        match off.name {
            "Hauteur" => p.pitch_semitones = good.pitch_semitones,
            "Timbre" => p.formant_ratio = good.formant_ratio,
            "Souffle" => p.breath = good.breath,
            "Expressivité" => p.expressiveness = good.expressiveness,
            "Douceur" => p.softness = good.softness,
            "Clarté" => p.brightness_db = good.brightness_db,
            "Corps" => p.body_db = good.body_db,
            _ => {}
        }
    }
}

/// Semitones needed to move a speaker's average pitch to a target pitch.
pub fn semitones_for(user_hz: f32, target_hz: f32) -> f32 {
    if user_hz <= 0.0 {
        return 9.0;
    }
    (12.0 * (target_hz / user_hz).log2()).clamp(0.0, 16.0)
}

/// Saved settings from an older tuning: if the voice was left as it came, give it the
/// new tuning (keeping the calibration). Returns true when something changed.
pub fn upgrade(preset_id: &str, params: &mut VoiceParams, user_hz: f32, saved_version: u32) -> bool {
    if saved_version >= PRESET_VERSION {
        return false;
    }
    let Some(p) = find(preset_id) else { return false };
    let untouched = OLD_CHARACTERS.iter().any(|(id, c)| {
        *id == preset_id
            && (params.formant_ratio - c[0]).abs() < 1e-3
            && (params.breath - c[1]).abs() < 1e-3
            && (params.expressiveness - c[2]).abs() < 1e-3
            && (params.softness - c[3]).abs() < 1e-3
            && (params.brightness_db - c[4]).abs() < 1e-3
    });
    if untouched {
        *params = p.apply(params, user_hz);
    }
    untouched
}

impl Preset {
    /// Apply this voice on top of `base` (keeps volumes, gate and calibration).
    pub fn apply(&self, base: &VoiceParams, user_hz: f32) -> VoiceParams {
        let mut p = *base;
        p.pitch_semitones = if user_hz > 0.0 {
            (semitones_for(user_hz, self.target_hz) * 2.0).round() / 2.0
        } else {
            self.pitch_semitones
        };
        p.formant_ratio = self.formant_ratio;
        p.breath = self.breath;
        p.expressiveness = self.expressiveness;
        p.softness = self.softness;
        p.brightness_db = self.brightness_db;
        p.body_db = self.body_db;
        p.center_hz = if user_hz > 0.0 { user_hz } else { 0.0 };
        p
    }

    /// True when `p` still has exactly this voice's character settings.
    pub fn matches(&self, p: &VoiceParams) -> bool {
        (p.formant_ratio - self.formant_ratio).abs() < 1e-3
            && (p.breath - self.breath).abs() < 1e-3
            && (p.expressiveness - self.expressiveness).abs() < 1e-3
            && (p.softness - self.softness).abs() < 1e-3
            && (p.brightness_db - self.brightness_db).abs() < 1e-3
            && (p.body_db - self.body_db).abs() < 1e-3
    }
}
