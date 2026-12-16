//! `--eval-classic <tts folder> <out folder>`: how close the classic voice gets to real
//! women saying the same sentences (Windows voices Paul -> Julie / Hortense, David ->
//! Zira). Everything is processed at 48 kHz like the live voice. Measures pitch, H1-H2,
//! resonance scaling, the third-octave spectrum gap, clicks, and how close the result is
//! to a real woman's voice as the WavLM network hears it (mean cosine similarity of each
//! moment to its 4 nearest moments of the SIWIS voice; needs the AI models).

use std::fmt::Write as _;
use std::path::Path;

use crate::ai;
use crate::audio_file::{load_audio, save_wav};
use crate::dsp::analysis;
use crate::dsp::voice::{process_offline, VoiceParams};

pub const FS: f32 = 48_000.0;

/// The "judge": WavLM and the SIWIS voice.
pub struct Judge {
    models: ai::Models,
    set: ai::MatchingSet,
    /// Sound quality model (when its file is there).
    dnsmos: Option<Dnsmos>,
}

impl Judge {
    pub fn load() -> Result<Judge, String> {
        let dir = ai::models_dir().ok_or("models not found")?;
        let models = ai::Models::load(&dir, true)?;
        let set = ai::MatchingSet::load(&dir.join("voices").join("siwis").join("voice.bin"))?;
        Ok(Judge { models, set, dnsmos: Dnsmos::load().ok() })
    }

    /// Mean similarity (0..1) of the speech moments of a recording to the woman's voice.
    pub fn score(&mut self, x: &[f32], fs: f32) -> Result<f32, String> {
        let x16 = ai::resample(x, fs, ai::SR);
        let feats = ai::long_features(&mut self.models, &x16)?;
        let sims = self.set.similarity(&feats);
        // Only the frames with speech in them.
        let hop = ai::HOP;
        let energy: Vec<f32> = (0..sims.len())
            .map(|k| {
                let a = (k * hop).min(x16.len());
                let b = (k * hop + 400).min(x16.len());
                x16[a..b].iter().map(|v| v * v).sum::<f32>() / (b - a).max(1) as f32
            })
            .collect();
        let max = energy.iter().fold(0.0f32, |m, &e| m.max(e));
        let (mut s, mut n) = (0.0f64, 0usize);
        for (k, &e) in energy.iter().enumerate() {
            if e > max * 1e-3 {
                s += sims[k] as f64;
                n += 1;
            }
        }
        Ok((s / n.max(1) as f64) as f32)
    }
}

/// Perceived sound quality, as the DNSMOS P.835 network predicts listeners would rate it
/// (Reddy et al., Microsoft DNS Challenge, CC BY 4.0; kept in `shots/dnsmos` for tests,
/// not shipped): speech signal quality (SIG), background (BAK) and overall (OVRL), 1..5.
pub struct Dnsmos {
    net: ai::CpuNet,
}

impl Dnsmos {
    pub fn load() -> Result<Dnsmos, String> {
        let mut candidates = vec![std::path::PathBuf::from("shots/dnsmos/sig_bak_ovr.onnx")];
        if let Ok(exe) = std::env::current_exe() {
            let mut dir = exe.parent().map(|p| p.to_path_buf());
            for _ in 0..4 {
                if let Some(d) = dir {
                    candidates.push(d.join("shots").join("dnsmos").join("sig_bak_ovr.onnx"));
                    dir = d.parent().map(|p| p.to_path_buf());
                }
            }
        }
        let path = candidates.into_iter().find(|p| p.exists()).ok_or("DNSMOS model not found")?;
        Ok(Dnsmos { net: ai::CpuNet::load(&path)? })
    }

    /// (SIG, BAK, OVRL) of a recording, speech level normalised to -26 dBFS first.
    pub fn score(&mut self, x: &[f32], fs: f32) -> Result<(f32, f32, f32), String> {
        let mut a = ai::resample(x, fs, 16_000.0);
        // Active level: RMS of the 20 ms blocks within 30 dB of the loudest.
        let blk = 320;
        let levels: Vec<f32> = a.chunks(blk).map(|c| c.iter().map(|v| v * v).sum::<f32>() / c.len().max(1) as f32).collect();
        let max = levels.iter().fold(0.0f32, |m, &v| m.max(v));
        let act: Vec<f32> = levels.iter().copied().filter(|&v| v > max * 1e-3).collect();
        let rms = (act.iter().sum::<f32>() / act.len().max(1) as f32).sqrt().max(1e-9);
        let g = 10f32.powf(-26.0 / 20.0) / rms;
        for v in a.iter_mut() {
            *v *= g;
        }
        let len = 144_160usize;
        if a.is_empty() {
            return Err("empty".into());
        }
        while a.len() < len {
            let c = a.clone();
            a.extend(c);
        }
        let secs = (a.len() as f32 / 16_000.0).floor();
        let hops = ((secs - 9.01).max(0.0) as usize) + 1;
        let (mut s, mut b, mut o) = (0.0f32, 0.0f32, 0.0f32);
        let mut n = 0;
        for i in 0..hops {
            let start = i * 16_000;
            if start + len > a.len() {
                break;
            }
            let out = self.net.run_row(&a[start..start + len])?;
            if out.len() < 3 {
                return Err("unexpected DNSMOS output".into());
            }
            let (sr, br, or) = (out[0], out[1], out[2]);
            s += -0.08397278 * sr * sr + 1.22083953 * sr + 0.0052439;
            b += -0.13166888 * br * br + 1.60915514 * br - 0.39604546;
            o += -0.06766283 * or * or + 1.11546468 * or + 0.04602535;
            n += 1;
        }
        let n = n.max(1) as f32;
        Ok((s / n, b / n, o / n))
    }
}

pub struct Metrics {
    pub pitch: f32,
    pub range_st: f32,
    pub h1h2: f32,
    pub gap_db: f32,
    pub scale: f32,
    pub to_go: f32,
    pub clicks: usize,
    pub judge: f32,
    /// DNSMOS speech quality and overall quality (1..5).
    pub sig: f32,
    pub ovrl: f32,
    pub bands: Vec<(f32, f32)>,
    /// Median F1, F2, F3 (Hz) over the voiced frames.
    pub formants: (f32, f32, f32),
}

pub fn ltas_distance(a: &[(f32, f32)], b: &[(f32, f32)]) -> (f32, Vec<(f32, f32)>) {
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

pub fn measure(x: &[f32], male: &[f32], female: &[f32], judge: Option<&mut Judge>) -> Result<Metrics, String> {
    let (med, p10, p90) = analysis::speech_pitch(x, FS);
    let env = analysis::speech_envelope(x, FS, 5000.0, 1000).unwrap_or_else(|| vec![0.0; 1000]);
    let env_m = analysis::speech_envelope(male, FS, 5000.0, 1000).unwrap_or_else(|| vec![0.0; 1000]);
    let env_f = analysis::speech_envelope(female, FS, 5000.0, 1000).unwrap_or_else(|| vec![0.0; 1000]);
    let (gap, bands) = ltas_distance(&analysis::speech_ltas(x, FS), &analysis::speech_ltas(female, FS));
    let (score, sig, ovrl) = match judge {
        Some(j) => {
            let s = j.score(x, FS)?;
            let (sg, _, ov) = match j.dnsmos.as_mut() {
                Some(d) => d.score(x, FS)?,
                None => (f32::NAN, f32::NAN, f32::NAN),
            };
            (s, sg, ov)
        }
        None => (f32::NAN, f32::NAN, f32::NAN),
    };
    Ok(Metrics {
        pitch: med,
        range_st: if p10 > 0.0 { 12.0 * (p90 / p10).log2() } else { 0.0 },
        h1h2: analysis::speech_h1h2(x, FS),
        gap_db: gap,
        scale: analysis::envelope_scale(&env_m, &env, 5000.0),
        to_go: analysis::envelope_scale(&env, &env_f, 5000.0),
        clicks: analysis::click_count(x, FS),
        judge: score,
        sig,
        ovrl,
        bands,
        formants: analysis::formant_medians(x, FS),
    })
}

fn line(r: &mut String, label: &str, m: &Metrics) {
    let _ = writeln!(
        r,
        "  {label:<30} pitch {:6.1} Hz ({:4.1} st) | H1-H2 {:+5.1} | resonances x{:.3} (x{:.3} to go) | F1-F3 {:4.0} {:4.0} {:4.0} | gap {:4.2} dB | clicks {:3} | like a woman (WavLM) {:.4} | quality SIG {:.2} OVRL {:.2}",
        m.pitch, m.range_st, m.h1h2, m.scale, m.to_go, m.formants.0, m.formants.1, m.formants.2, m.gap_db, m.clicks, m.judge, m.sig, m.ovrl
    );
}

pub type Variant<'a> = (&'a str, &'a dyn Fn(f32) -> VoiceParams);

/// Run every variant on every pair. `variants` give the settings from the male voice's
/// measured average pitch (like a calibration). Returns the report and, per variant, the
/// average gap and judge score.
pub fn run(tts: &Path, out_dir: &Path, variants: &[Variant], judge: &mut Option<Judge>) -> Result<(String, Vec<(f32, f32)>), String> {
    let pairs: Vec<(String, std::path::PathBuf, String, std::path::PathBuf)> = [("paul_male_fr", "julie_female_fr"), ("paul_male_fr", "hortense_female_fr"), ("david_male_en", "zira_female_en")]
        .iter()
        .map(|(m, f)| (m.to_string(), tts.join(format!("{m}.wav")), f.to_string(), tts.join(format!("{f}.wav"))))
        .collect();
    run_pairs(&pairs, out_dir, variants, judge)
}

/// A recording, or every wav of a folder end to end (0.25 s apart), at the evaluation rate.
pub fn load_speech(path: &Path) -> Result<Vec<f32>, String> {
    if path.is_dir() {
        let mut files: Vec<_> = std::fs::read_dir(path).map_err(|e| e.to_string())?.filter_map(|e| e.ok().map(|e| e.path())).filter(|p| p.extension().is_some_and(|x| x == "wav")).collect();
        files.sort();
        let mut all = Vec::new();
        for f in files {
            let (x, fs) = load_audio(&f)?;
            all.extend(ai::resample(&x, fs, FS));
            all.extend(std::iter::repeat_n(0.0f32, (0.25 * FS) as usize));
        }
        Ok(all)
    } else {
        let (x, fs) = load_audio(path)?;
        Ok(ai::resample(&x, fs, FS))
    }
}

/// Like `run`, on any (male name, male recording or folder, female name, female ...) pairs.
pub fn run_pairs(pairs: &[(String, std::path::PathBuf, String, std::path::PathBuf)], out_dir: &Path, variants: &[Variant], judge: &mut Option<Judge>) -> Result<(String, Vec<(f32, f32)>), String> {
    std::fs::create_dir_all(out_dir).map_err(|e| e.to_string())?;
    let mut r = String::new();
    let mut totals = vec![(0.0f32, 0.0f32); variants.len()];
    let mut quality = vec![0.0f32; variants.len()];
    // Per variant: H1-H2, scaling still to go, pitch spread, spectrum vs female per band.
    let mut more = vec![(0.0f32, 0.0f32, 0.0f32); variants.len()];
    let mut band_sum: Vec<Vec<(f32, f32)>> = vec![Vec::new(); variants.len()];
    let (mut fem_h1h2, mut fem_range) = (0.0f32, 0.0f32);
    // Mean log ratios of the formants: women over men (natural), output over women.
    let mut nat_ratio = [0.0f32; 3];
    let mut out_ratio = vec![[0.0f32; 3]; variants.len()];
    let lr = |a: f32, b: f32| if a > 0.0 && b > 0.0 { (a / b).ln() } else { 0.0 };
    for (male, mpath, female, fpath) in pairs {
        let (male, female) = (male.as_str(), female.as_str());
        let m = load_speech(mpath)?;
        let f = load_speech(fpath)?;
        let _ = writeln!(r, "{male} -> {female}");
        let mm = measure(&m, &m, &f, judge.as_mut())?;
        line(&mut r, "male (original)", &mm);
        let mf = measure(&f, &m, &f, judge.as_mut())?;
        line(&mut r, "female (target)", &mf);
        fem_h1h2 += mf.h1h2 / pairs.len() as f32;
        fem_range += mf.range_st / pairs.len() as f32;
        nat_ratio[0] += lr(mf.formants.0, mm.formants.0) / pairs.len() as f32;
        nat_ratio[1] += lr(mf.formants.1, mm.formants.1) / pairs.len() as f32;
        nat_ratio[2] += lr(mf.formants.2, mm.formants.2) / pairs.len() as f32;
        let user_hz = mm.pitch;
        for (vi, (name, make)) in variants.iter().enumerate() {
            let p = make(user_hz);
            let out = process_offline(&m, FS, &p, |_| true).ok_or("conversion failed")?;
            let mc = measure(&out, &m, &f, judge.as_mut())?;
            line(&mut r, name, &mc);
            let mut b = String::from("      spectrum vs female:");
            for (fc, d) in &mc.bands {
                let _ = write!(b, " {:.0}:{:+.1}", fc, d);
            }
            let _ = writeln!(r, "{b}");
            let n = pairs.len() as f32;
            totals[vi].0 += mc.gap_db / n;
            totals[vi].1 += mc.judge / n;
            quality[vi] += mc.ovrl / n;
            more[vi].0 += mc.h1h2 / n;
            more[vi].1 += mc.to_go / n;
            more[vi].2 += mc.range_st / n;
            out_ratio[vi][0] += lr(mc.formants.0, mf.formants.0) / n;
            out_ratio[vi][1] += lr(mc.formants.1, mf.formants.1) / n;
            out_ratio[vi][2] += lr(mc.formants.2, mf.formants.2) / n;
            if band_sum[vi].is_empty() {
                band_sum[vi] = mc.bands.iter().map(|(fc, _)| (*fc, 0.0)).collect();
            }
            for (k, (_, d)) in mc.bands.iter().enumerate() {
                if let Some(b) = band_sum[vi].get_mut(k) {
                    b.1 += d / n;
                }
            }
            let tag: String = name.chars().filter(|c| c.is_ascii_alphanumeric()).collect();
            save_wav(&out_dir.join(format!("{male}_to_{female}_{tag}.wav")), &out, FS)?;
            if female == "julie_female_fr" {
                analysis::spectrogram_png(&out, FS, 5000.0, &out_dir.join(format!("spec_{tag}.png")))?;
            }
        }
        r.push('\n');
    }
    let _ = writeln!(
        r,
        "averages over the {} pairs (women: H1-H2 {fem_h1h2:+.1} dB, melody {fem_range:.1} st; women's formants vs men's F1 x{:.3} F2 x{:.3} F3 x{:.3}):",
        pairs.len(),
        nat_ratio[0].exp(),
        nat_ratio[1].exp(),
        nat_ratio[2].exp()
    );
    for (vi, (name, _)) in variants.iter().enumerate() {
        let _ = writeln!(r, "  {name:<30} formants vs women: F1 x{:.3} F2 x{:.3} F3 x{:.3}", out_ratio[vi][0].exp(), out_ratio[vi][1].exp(), out_ratio[vi][2].exp());
    }
    for (vi, (name, _)) in variants.iter().enumerate() {
        let _ = writeln!(
            r,
            "  {name:<30} gap {:.2} dB | like a woman {:.4} | quality OVRL {:.2} | H1-H2 {:+.1} | resonances to go x{:.3} | melody {:.1} st",
            totals[vi].0, totals[vi].1, quality[vi], more[vi].0, more[vi].1, more[vi].2
        );
        let mut b = String::from("      mean spectrum vs women:");
        for (fc, d) in &band_sum[vi] {
            let _ = write!(b, " {:.0}:{:+.1}", fc, d);
        }
        let _ = writeln!(r, "{b}");
    }
    std::fs::write(out_dir.join("eval.txt"), &r).map_err(|e| e.to_string())?;
    Ok((r, totals))
}
