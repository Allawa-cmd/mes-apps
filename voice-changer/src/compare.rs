//! `--compare <male.wav> <female.wav> <folder>`: convert a male recording with the current
//! "Femme naturelle" voice and measure how close it gets to a real female recording of the
//! same text: pitch level and range, average resonance scaling, H1-H2, and the long-term
//! spectrum in third-octave bands. Also tries a grid of timbre / pitch targets.

use std::fmt::Write as _;
use std::path::Path;

use crate::audio_file::{load_audio, save_wav};
use crate::dsp::analysis;
use crate::dsp::voice::{process_offline, VoiceParams};
use crate::presets;

struct Profile {
    pitch: (f32, f32, f32),
    h1h2: f32,
    env: Vec<f64>,
    ltas: Vec<(f32, f32)>,
}

fn profile(x: &[f32], fs: f32) -> Profile {
    Profile {
        pitch: analysis::speech_pitch(x, fs),
        h1h2: analysis::speech_h1h2(x, fs),
        env: analysis::speech_envelope(x, fs, 5000.0, 1000).unwrap_or_else(|| vec![0.0; 1000]),
        ltas: analysis::speech_ltas(x, fs),
    }
}

/// RMS difference (dB) between two third-octave spectra over 200 Hz - 6.3 kHz, after
/// removing the overall level difference; also returns the per-band differences.
fn ltas_distance(a: &[(f32, f32)], b: &[(f32, f32)]) -> (f32, Vec<(f32, f32)>) {
    let mut d = Vec::new();
    for &(fa, la) in a {
        if !(200.0..=6300.0).contains(&fa) {
            continue;
        }
        if let Some(&(_, lb)) = b.iter().find(|(fb, _)| (fb / fa - 1.0).abs() < 0.02) {
            d.push((fa, la - lb));
        }
    }
    let mean = d.iter().map(|x| x.1).sum::<f32>() / d.len().max(1) as f32;
    let rms = (d.iter().map(|x| (x.1 - mean).powi(2)).sum::<f32>() / d.len().max(1) as f32).sqrt();
    (rms, d.into_iter().map(|(f, v)| (f, v - mean)).collect())
}

fn row(r: &mut String, label: &str, p: &Profile, male_env: &[f64], female: &Profile) {
    let (med, p10, p90) = p.pitch;
    let range = if p10 > 0.0 { 12.0 * (p90 / p10).log2() } else { 0.0 };
    let scale = analysis::envelope_scale(male_env, &p.env, 5000.0);
    let to_f = analysis::envelope_scale(&p.env, &female.env, 5000.0);
    let (dist, _) = ltas_distance(&p.ltas, &female.ltas);
    let _ = writeln!(
        r,
        "  {label:<26} pitch {med:6.1} Hz (range {range:4.1} st) | H1-H2 {:+5.1} dB | resonances x{scale:.3} vs male, x{to_f:.3} still to go | spectrum gap {dist:4.1} dB",
        p.h1h2
    );
}

pub fn run(male: &Path, female: &Path, out_dir: &Path) -> Result<String, String> {
    std::fs::create_dir_all(out_dir).map_err(|e| e.to_string())?;
    let (m, fs_m) = load_audio(male)?;
    let (f, fs_f) = load_audio(female)?;
    let pm = profile(&m, fs_m);
    let pf = profile(&f, fs_f);
    let mut r = String::new();
    let _ = writeln!(r, "male  : {} ({} Hz)", male.display(), fs_m);
    let _ = writeln!(r, "female: {} ({} Hz)\n", female.display(), fs_f);
    row(&mut r, "male (original)", &pm, &pm.env, &pf);
    row(&mut r, "female (target)", &pf, &pm.env, &pf);

    let preset = presets::find("naturelle").unwrap();
    let user_hz = pm.pitch.0;
    let p = preset.apply(&VoiceParams::default(), user_hz);
    let conv = process_offline(&m, fs_m, &p, |_| true).ok_or("conversion failed")?;
    let pc = profile(&conv, fs_m);
    row(&mut r, &format!("VoixElle now ({:+.1} st)", p.pitch_semitones), &pc, &pm.env, &pf);
    save_wav(&out_dir.join("converted_now.wav"), &conv, fs_m)?;
    analysis::spectrogram_png(&m, fs_m, 5000.0, &out_dir.join("spec_male.png"))?;
    analysis::spectrogram_png(&f, fs_f, 5000.0, &out_dir.join("spec_female.png"))?;
    analysis::spectrogram_png(&conv, fs_m, 5000.0, &out_dir.join("spec_converted.png"))?;
    let _ = writeln!(r, "  clicks: male {}, converted {}", analysis::click_count(&m, fs_m), analysis::click_count(&conv, fs_m));
    let (_, bands) = ltas_distance(&pc.ltas, &pf.ltas);
    let _ = writeln!(r, "\n  spectrum, converted minus female (dB, level-matched):");
    let mut line = String::from("   ");
    for (fc, d) in &bands {
        let _ = write!(line, " {:>5.0}:{:+4.1}", fc, d);
    }
    let _ = writeln!(r, "{line}");

    // Grid: timbre and pitch target, everything else as the preset.
    let _ = writeln!(r, "\n  grid (timbre, pitch target) -> spectrum gap / resonances still to go:");
    let mut results = Vec::new();
    for target in [190.0f32, 200.0, 210.0, 220.0] {
        let mut t = 1.10f32;
        while t <= 1.301 {
            let mut q = p;
            q.formant_ratio = t;
            q.pitch_semitones = presets::semitones_for(user_hz, target);
            let c = process_offline(&m, fs_m, &q, |_| true).ok_or("conversion failed")?;
            let pq = profile(&c, fs_m);
            let (dist, _) = ltas_distance(&pq.ltas, &pf.ltas);
            let to_f = analysis::envelope_scale(&pq.env, &pf.env, 5000.0);
            results.push((dist, to_f, t, target));
            t += 0.02;
        }
    }
    results.sort_by(|a, b| a.0.partial_cmp(&b.0).unwrap());
    for (dist, to_f, t, target) in results.iter().take(8) {
        let _ = writeln!(r, "    timbre x{t:.2}, target {target:.0} Hz -> gap {dist:4.1} dB, resonances x{to_f:.3} to go");
    }
    std::fs::write(out_dir.join("compare.txt"), &r).map_err(|e| e.to_string())?;
    Ok(r)
}

/// `--tune <folder with the TTS pairs> <out folder>`: search the internal tuning that brings
/// several male voices closest to their female counterparts (same text), in two stages.
pub fn tune(dir: &Path, out_dir: &Path) -> Result<String, String> {
    std::fs::create_dir_all(out_dir).map_err(|e| e.to_string())?;
    let pairs = [
        ("paul_male_fr.wav", "julie_female_fr.wav"),
        ("paul_male_fr.wav", "hortense_female_fr.wav"),
        ("david_male_en.wav", "zira_female_en.wav"),
    ];
    struct Pair {
        male: Vec<f32>,
        fs: f32,
        user_hz: f32,
        female: Profile,
    }
    let mut data = Vec::new();
    for (m, f) in pairs {
        let (male, fs) = load_audio(&dir.join(m))?;
        let (fem, fs_f) = load_audio(&dir.join(f))?;
        let user_hz = analysis::speech_pitch(&male, fs).0;
        data.push(Pair { male, fs, user_hz, female: profile(&fem, fs_f) });
    }
    let base = presets::find("naturelle").unwrap().apply(&VoiceParams::default(), 0.0);
    // Score: mean spectrum gap + 0.25 x mean |H1-H2 difference| (dB).
    let eval = |q: &VoiceParams, target: f32| -> (f32, f32, f32) {
        let mut gap = 0.0;
        let mut h = 0.0;
        let mut res = 0.0;
        for d in &data {
            let mut p = *q;
            p.center_hz = d.user_hz;
            p.pitch_semitones = presets::semitones_for(d.user_hz, target);
            let c = process_offline(&d.male, d.fs, &p, |_| true).unwrap_or_default();
            let pc = profile(&c, d.fs);
            gap += ltas_distance(&pc.ltas, &d.female.ltas).0;
            h += (pc.h1h2 - d.female.h1h2).abs();
            res += analysis::envelope_scale(&pc.env, &d.female.env, 5000.0).ln().abs();
        }
        let n = data.len() as f32;
        (gap / n + 0.25 * h / n, gap / n, (res / n).exp())
    };
    let mut r = String::new();
    let target = 197.0;
    let mut stage1 = Vec::new();
    for t in [1.14f32, 1.18, 1.22, 1.26] {
        for lo in [0.8f32, 1.0, 1.2] {
            for hi in [0.9f32, 1.15, 1.45] {
                let mut q = base;
                q.formant_ratio = t;
                q.band_lo = lo;
                q.band_hi = hi;
                q.body_db = 0.0;
                let (score, gap, res) = eval(&q, target);
                stage1.push((score, gap, res, t, lo, hi));
            }
        }
    }
    stage1.sort_by(|a, b| a.0.partial_cmp(&b.0).unwrap());
    let _ = writeln!(r, "stage 1 (timbre, low share, high share), body 0, softness {:.2}:", base.softness);
    for s in stage1.iter().take(8) {
        let _ = writeln!(r, "  score {:5.2} gap {:4.2} dB res-off x{:.3} | timbre {:.2} lo {:.2} hi {:.2}", s.0, s.1, s.2, s.3, s.4, s.5);
    }
    let (_, _, _, t, lo, hi) = stage1[0];
    let mut stage2 = Vec::new();
    for body in [-2.0f32, 0.0, 2.5] {
        for soft in [0.35f32, 0.55, 0.75] {
            for bright in [0.0f32, 2.0, 4.0] {
                for breath in [0.3f32, 0.5] {
                    let mut q = base;
                    q.formant_ratio = t;
                    q.band_lo = lo;
                    q.band_hi = hi;
                    q.body_db = body;
                    q.softness = soft;
                    q.brightness_db = bright;
                    q.breath = breath;
                    let (score, gap, res) = eval(&q, target);
                    stage2.push((score, gap, res, body, soft, bright, breath));
                }
            }
        }
    }
    stage2.sort_by(|a, b| a.0.partial_cmp(&b.0).unwrap());
    let _ = writeln!(r, "\nstage 2 with timbre {t:.2} lo {lo:.2} hi {hi:.2} (body, softness, air, breath):");
    for s in stage2.iter().take(8) {
        let _ = writeln!(r, "  score {:5.2} gap {:4.2} dB res-off x{:.3} | body {:+.1} soft {:.2} air {:+.1} breath {:.2}", s.0, s.1, s.2, s.3, s.4, s.5, s.6);
    }
    let cur = eval(&base, 190.0);
    let _ = writeln!(r, "\ncurrent 'Femme naturelle' (target 190 Hz): score {:5.2} gap {:4.2} dB res-off x{:.3}", cur.0, cur.1, cur.2);
    std::fs::write(out_dir.join("tune.txt"), &r).map_err(|e| e.to_string())?;
    Ok(r)
}
