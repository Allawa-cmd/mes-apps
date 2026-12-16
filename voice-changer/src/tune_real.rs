//! `--tune-natural <arctic folder> [--grid "breath=0,0.3;softness=0.3,0.6"] [--oat] [--set k=v,...]
//! [--secs 30] [--noisy] [--ref-default]`: which classic-voice settings sound the most natural,
//! measured on five real recorded men against two real women saying the same sentences (CMU
//! ARCTIC bdl, rms, jmk, awb, ksp and slt, clb; test material only, not shipped).
//!
//! Every man is converted with each candidate setting, calibrated to his own average pitch as
//! the app does, and the result is scored against the women:
//! - perceived sound quality (DNSMOS P.835: speech SIG, background BAK, overall OVRL),
//! - the long-term spectrum (third-octave gap in dB, mean removed),
//! - the first three resonances (median LPC formants, ratio to the women's),
//! - the first-harmonic dominance H1-H2 (a breathier, rounder female phonation),
//! - the melody (pitch spread in semitones),
//! - how alike consecutive vocal-fold cycles are in the upper bands (robotic when too alike).
//!
//! Each candidate is judged settled and as if it were the default voice: the man's sentences
//! run twice and only the second pass is scored (the spectrum matching has adapted), and the
//! matching aims at the women's spectrum minus this candidate's own tone stage (`--ref-default`
//! keeps the shipped default as the reference instead, as for a non-default preset).
//! `--noisy` adds the person's real condition: a quiet microphone with room noise (speech at
//! -45 dBFS, noise 18 dB under it), automatic gain and noise removal on; DNSMOS only.

use std::fmt::Write as _;
use std::path::Path;

use crate::dsp::analysis;
use crate::dsp::pitch::track_all;
use crate::dsp::voice::{VoiceChain, VoiceParams};
use crate::eval::{self, FS};
use crate::presets;
use crate::ai;
use std::sync::Mutex;

const MEN: [&str; 5] = ["bdl", "rms", "jmk", "awb", "ksp"];
const WOMEN: [&str; 2] = ["slt", "clb"];

/// One candidate: a label and the settings it changes from the base.
#[derive(Clone)]
pub struct Candidate {
    pub label: String,
    pub set: Vec<(String, f32)>,
}

#[derive(Clone, Copy, Default)]
struct Score {
    sig: f32,
    bak: f32,
    ovrl: f32,
    gap: f32,
    /// ln(output formant / women's formant) for F1, F2, F3.
    lnf: [f32; 3],
    h1h2: f32,
    pitch: f32,
    sd_st: f32,
    /// Cycle likeness in 1-2, 2-3.5 and 3.5-6 kHz.
    cyc: [f32; 3],
    noisy_ovrl: f32,
    /// Voice identity in the noisy condition.
    noisy_fem: f32,
    /// Voice identity on the axis from the men (0) to the women (1), WavLM speaker space.
    fem: f32,
    /// Cosine to the women's centroid minus cosine to the men's (falls again when overshooting).
    dcos: f32,
}

struct Women {
    ltas: Vec<(f32, f32)>,
    formants: [f32; 3],
    h1h2: f32,
    pitch: f32,
    sd_st: f32,
    sig: f32,
    ovrl: f32,
    cyc: [f32; 3],
    gap_between: f32,
}

/// Parse `k=v,k=v`.
pub fn parse_set(s: &str) -> Vec<(String, f32)> {
    s.split(',')
        .filter_map(|kv| {
            let (k, v) = kv.split_once('=')?;
            Some((k.trim().to_string(), v.trim().parse().ok()?))
        })
        .collect()
}

/// Candidates from `k=v1,v2;k2=w1,w2`: every combination, or (`one_at_a_time`) each value
/// alone around the base. The base itself always comes first.
pub fn candidates(grid: &str, one_at_a_time: bool) -> Vec<Candidate> {
    let axes: Vec<(String, Vec<f32>)> = grid
        .split(';')
        .filter_map(|a| {
            let (k, vs) = a.split_once('=')?;
            let vals: Vec<f32> = vs.split(',').filter_map(|v| v.trim().parse().ok()).collect();
            if vals.is_empty() { None } else { Some((k.trim().to_string(), vals)) }
        })
        .collect();
    let mut out = vec![Candidate { label: "base".into(), set: Vec::new() }];
    if one_at_a_time {
        for (k, vals) in &axes {
            for v in vals {
                out.push(Candidate { label: format!("{k}={v}"), set: vec![(k.clone(), *v)] });
            }
        }
    } else if !axes.is_empty() {
        let mut idx = vec![0usize; axes.len()];
        loop {
            let set: Vec<(String, f32)> = axes.iter().zip(&idx).map(|((k, vals), &i)| (k.clone(), vals[i])).collect();
            let label = set.iter().map(|(k, v)| format!("{k}={v}")).collect::<Vec<_>>().join(" ");
            out.push(Candidate { label, set });
            let mut d = 0;
            loop {
                idx[d] += 1;
                if idx[d] < axes[d].1.len() {
                    break;
                }
                idx[d] = 0;
                d += 1;
                if d == axes.len() {
                    return out;
                }
            }
        }
    }
    out
}

/// The shipped "Femme naturelle" for a speaker of `hz`, then `set` applied.
pub fn params_for(hz: f32, base: &[(String, f32)], set: &[(String, f32)]) -> VoiceParams {
    let preset = presets::find("naturelle").unwrap_or(&presets::PRESETS[0]);
    let mut p = preset.apply(&VoiceParams::default(), hz);
    p.auto_gain = false;
    for (k, v) in base.iter().chain(set.iter()) {
        let v = *v;
        match k.as_str() {
            "breath" => p.breath = v,
            "softness" | "soft" => p.softness = v,
            "formant" | "timbre" => p.formant_ratio = v,
            "target" => p.pitch_semitones = presets::semitones_for(hz, v),
            "semis" => p.pitch_semitones = v,
            "body" => p.body_db = v,
            "air" => p.brightness_db = v,
            "expr" => p.expressiveness = v,
            "lo" => p.band_lo = v,
            "hi" => p.band_hi = v,
            _ => {}
        }
    }
    p
}

/// Run the chain over a whole signal (its delay removed), matching as if `reference` were
/// the default voice.
fn convert(x: &[f32], p: &VoiceParams, reference: &VoiceParams) -> Vec<f32> {
    let mut chain = VoiceChain::new(FS);
    chain.set_tone_reference(reference);
    let lat = chain.latency();
    let total = x.len() + lat;
    let mut out = vec![0.0f32; total];
    let block = 1024;
    let mut inb = vec![0.0f32; block];
    let mut pos = 0;
    while pos < total {
        let n = block.min(total - pos);
        for i in 0..n {
            inb[i] = x.get(pos + i).copied().unwrap_or(0.0);
        }
        chain.process(&inb[..n], &mut out[pos..pos + n], p);
        pos += n;
    }
    out.drain(..lat);
    out
}

/// Median pitch (Hz) and spread (standard deviation, semitones) of the voiced frames.
fn melody(x: &[f32]) -> (f32, f32) {
    let mut st: Vec<f32> = track_all(x, FS).iter().filter(|f| f.voiced).map(|f| 12.0 * f.f0.log2()).collect();
    if st.len() < 20 {
        return (0.0, 0.0);
    }
    st.sort_by(|a, b| a.partial_cmp(b).unwrap());
    let mean = st.iter().sum::<f32>() / st.len() as f32;
    let sd = (st.iter().map(|v| (v - mean) * (v - mean)).sum::<f32>() / st.len() as f32).sqrt();
    (2f32.powf(st[st.len() / 2] / 12.0), sd)
}

fn cyc3(x: &[f32]) -> [f32; 3] {
    let b = analysis::cycle_similarity_bands(x, FS);
    [b.get(1).copied().unwrap_or(0.0), b.get(2).copied().unwrap_or(0.0), b.get(3).copied().unwrap_or(0.0)]
}

/// Mean of several long-term spectra, each with its own average level removed first.
fn mean_ltas(all: &[Vec<(f32, f32)>]) -> Vec<(f32, f32)> {
    let norm: Vec<Vec<(f32, f32)>> = all
        .iter()
        .map(|l| {
            let sel: Vec<f32> = l.iter().filter(|(f, _)| (200.0..=6300.0).contains(f)).map(|x| x.1).collect();
            let m = sel.iter().sum::<f32>() / sel.len().max(1) as f32;
            l.iter().map(|(f, v)| (*f, v - m)).collect()
        })
        .collect();
    let mut out = norm[0].clone();
    for (k, (f, v)) in out.iter_mut().enumerate() {
        let mut s = *v;
        let mut c = 1.0;
        for l in &norm[1..] {
            if let Some((_, w)) = l.iter().find(|(g, _)| (g / *f - 1.0).abs() < 0.02) {
                s += w;
                c += 1.0;
            }
        }
        let _ = k;
        *v = s / c;
    }
    out
}

/// A quiet laptop microphone with room noise: speech at -45 dBFS, pink-ish noise 18 dB under.
fn noisy(clean: &[f32]) -> Vec<f32> {
    let mut pw: Vec<f32> = clean.chunks(480).map(|c| c.iter().map(|v| v * v).sum::<f32>() / c.len() as f32).collect();
    pw.sort_by(|a, b| b.partial_cmp(a).unwrap());
    let act = (pw[..pw.len() / 3].iter().sum::<f32>() / (pw.len() / 3).max(1) as f32).sqrt().max(1e-9);
    let g = 10f32.powf(-45.0 / 20.0) / act;
    let na = 10f32.powf(-63.0 / 20.0) * 2.4;
    let mut seed = 777u32;
    let mut pink = 0.0f32;
    clean
        .iter()
        .map(|v| {
            seed = seed.wrapping_mul(1664525).wrapping_add(1013904223);
            let w = (seed >> 8) as f32 / (1u32 << 24) as f32 - 0.5;
            pink = 0.97 * pink + 0.03 * w * 6.0;
            v * g + na * (pink + 0.3 * w)
        })
        .collect()
}

/// A rough voice identity: the mean WavLM (layer 6) vector of the speech moments, unit
/// length. Every ARCTIC speaker says the same sentences, so what differs is mostly the voice.
fn embed(models: &Mutex<ai::Models>, x: &[f32]) -> Result<Vec<f32>, String> {
    let x16 = ai::resample(x, FS, ai::SR);
    let feats = {
        let mut m = models.lock().map_err(|_| "models lock".to_string())?;
        ai::long_features(&mut m, &x16)?
    };
    let n = feats.len() / ai::DIM;
    let energy: Vec<f32> = (0..n)
        .map(|k| {
            let a = (k * ai::HOP).min(x16.len());
            let b = (k * ai::HOP + 400).min(x16.len());
            x16[a..b].iter().map(|v| v * v).sum::<f32>() / (b - a).max(1) as f32
        })
        .collect();
    let max = energy.iter().fold(0.0f32, |m, &e| m.max(e));
    let mut v = vec![0.0f32; ai::DIM];
    for k in 0..n {
        if energy[k] > max * 1e-3 {
            for (o, f) in v.iter_mut().zip(&feats[k * ai::DIM..(k + 1) * ai::DIM]) {
                *o += f;
            }
        }
    }
    unit(&mut v);
    Ok(v)
}

fn dot(a: &[f32], b: &[f32]) -> f32 {
    a.iter().zip(b).map(|(x, y)| x * y).sum()
}

fn unit(v: &mut [f32]) {
    let norm = v.iter().map(|x| x * x).sum::<f32>().sqrt().max(1e-12);
    v.iter_mut().for_each(|x| *x /= norm);
}

fn centroid(all: &[Vec<f32>]) -> Vec<f32> {
    let mut c = vec![0.0f32; ai::DIM];
    for v in all {
        for (o, x) in c.iter_mut().zip(v) {
            *o += x;
        }
    }
    unit(&mut c);
    c
}

/// Where `v` sits on the line from the men's centroid (0) to the women's (1).
fn female_axis(v: &[f32], men: &[f32], women: &[f32]) -> f32 {
    let (mut num, mut den) = (0.0f32, 0.0f32);
    for i in 0..v.len().min(men.len()).min(women.len()) {
        let d = women[i] - men[i];
        num += (v[i] - men[i]) * d;
        den += d * d;
    }
    num / den.max(1e-12)
}

pub struct Options {
    pub secs: f32,
    pub noisy: bool,
    pub ref_default: bool,
    /// Also judge the voice identity (WavLM, graphics card when it works).
    pub identity: bool,
    pub base: Vec<(String, f32)>,
    /// The RVC voice, for candidates with `rvc=<speaker>` (and `rvc_target=<Hz>`).
    pub rvc: Option<Mutex<crate::rvc::Rvc>>,
    /// Average pitch the RVC voice aims for (Hz).
    pub rvc_target: f32,
    /// The noisy condition also has a laptop microphone's room echo (0.5 s, direct sound 3 dB over it).
    pub echo: bool,
}

/// The microphone clean-up of the live voice (automatic gain, noise removal, gate), its delay
/// removed: what the AI voices hear.
fn front(x: &[f32]) -> Vec<f32> {
    let mut chain = VoiceChain::new(FS);
    let p = VoiceParams::default();
    let lat = crate::dsp::denoise::Denoiser::latency();
    let mut out = vec![0.0f32; x.len() + lat];
    let mut inb = vec![0.0f32; 1024];
    let mut pos = 0;
    while pos < out.len() {
        let n = 1024.min(out.len() - pos);
        for i in 0..n {
            inb[i] = x.get(pos + i).copied().unwrap_or(0.0);
        }
        chain.process_front(&inb[..n], &mut out[pos..pos + n], &p);
        pos += n;
    }
    out.drain(..lat);
    out
}

pub fn run(dir: &Path, cands: &[Candidate], opt: &Options) -> Result<String, String> {
    let mut r = String::new();
    let cap = (opt.secs * FS) as usize;
    // The women: what the converted men are compared with.
    let mut dn = eval::Dnsmos::load()?;
    let models = if opt.identity {
        let dir = ai::models_dir().ok_or("AI models not found")?;
        Some(Mutex::new(ai::Models::load(&dir, true)?))
    } else {
        None
    };
    let mut women_emb = Vec::new();
    let mut ltas = Vec::new();
    let (mut lf, mut h1h2, mut pitch, mut sd, mut sig, mut ovrl, mut cyc) = ([0.0f32; 3], 0.0, 0.0, 0.0, 0.0, 0.0, [0.0f32; 3]);
    let nw = WOMEN.len() as f32;
    for w in WOMEN {
        let x = eval::load_speech(&dir.join(w))?;
        let x = &x[..x.len().min(2 * cap)];
        ltas.push(analysis::speech_ltas(x, FS));
        let f = analysis::formant_medians(x, FS);
        lf[0] += f.0.max(1.0).ln() / nw;
        lf[1] += f.1.max(1.0).ln() / nw;
        lf[2] += f.2.max(1.0).ln() / nw;
        h1h2 += analysis::speech_h1h2(x, FS) / nw;
        let (pm, s) = melody(x);
        pitch += pm / nw;
        sd += s / nw;
        let (s1, _, o1) = dn.score(&x[..x.len().min(cap)], FS)?;
        sig += s1 / nw;
        ovrl += o1 / nw;
        let c = cyc3(x);
        for k in 0..3 {
            cyc[k] += c[k] / nw;
        }
        if let Some(m) = models.as_ref() {
            women_emb.push(embed(m, &x[..x.len().min(cap)])?);
        }
    }
    let gap_between = eval::ltas_distance(&ltas[0], &ltas[1]).0;
    let women = Women { ltas: mean_ltas(&ltas), formants: [lf[0].exp(), lf[1].exp(), lf[2].exp()], h1h2, pitch, sd_st: sd, sig, ovrl, cyc, gap_between };
    let _ = writeln!(
        r,
        "women (slt, clb): pitch {:.0} Hz, melody sd {:.2} st, H1-H2 {:+.1} dB, F1-F3 {:.0} {:.0} {:.0} Hz, quality SIG {:.2} OVRL {:.2}, cycle likeness {:.3} {:.3} {:.3}, spectrum gap between the two women {:.2} dB",
        women.pitch, women.sd_st, women.h1h2, women.formants[0], women.formants[1], women.formants[2], women.sig, women.ovrl, women.cyc[0], women.cyc[1], women.cyc[2], women.gap_between
    );
    // One thread per man, each with its own quality model, over every candidate.
    let men: Vec<(String, Vec<f32>)> = MEN
        .iter()
        .map(|m| eval::load_speech(&dir.join(m)).map(|x| (m.to_string(), x[..x.len().min(cap)].to_vec())))
        .collect::<Result<_, _>>()?;
    // Voice identity axis: the men's centroid (their own recordings) to the women's.
    let axis = match models.as_ref() {
        Some(m) => {
            let men_emb: Vec<Vec<f32>> = men.iter().map(|(_, x)| embed(m, x)).collect::<Result<_, _>>()?;
            let (cm, cw) = (centroid(&men_emb), centroid(&women_emb));
            let ws: Vec<String> = women_emb.iter().map(|v| format!("{:.3}", female_axis(v, &cm, &cw))).collect();
            let _ = writeln!(r, "voice identity axis (WavLM): men 0, women 1; each woman on it: {}", ws.join(" "));
            Some((cm, cw))
        }
        None => None,
    };
    let axis_ref = &axis;
    let models_ref = &models;
    let women_ref = &women;
    let results: Vec<Result<(String, f32, Score, Vec<Score>), String>> = std::thread::scope(|sc| {
        let handles: Vec<_> = men
            .iter()
            .map(|(name, x)| {
                sc.spawn(move || -> Result<(String, f32, Score, Vec<Score>), String> {
                    let mut dn = eval::Dnsmos::load()?;
                    let (hz, _) = melody(x);
                    let score = |dn: &mut eval::Dnsmos, y: &[f32]| -> Result<Score, String> {
                        let (sig, bak, ovrl) = dn.score(&y[..y.len().min(cap)], FS)?;
                        let (gap, _) = eval::ltas_distance(&analysis::speech_ltas(y, FS), &women_ref.ltas);
                        let f = analysis::formant_medians(y, FS);
                        let lnf = [
                            (f.0.max(1.0) / women_ref.formants[0]).ln(),
                            (f.1.max(1.0) / women_ref.formants[1]).ln(),
                            (f.2.max(1.0) / women_ref.formants[2]).ln(),
                        ];
                        let (pitch, sd_st) = melody(y);
                        let (fem, dcos) = match (models_ref.as_ref(), axis_ref.as_ref()) {
                            (Some(m), Some((cm, cw))) => {
                                let e = embed(m, &y[..y.len().min(cap)])?;
                                (female_axis(&e, cm, cw), dot(&e, cw) - dot(&e, cm))
                            }
                            _ => (f32::NAN, f32::NAN),
                        };
                        Ok(Score { sig, bak, ovrl, gap, lnf, h1h2: analysis::speech_h1h2(y, FS), pitch, sd_st, cyc: cyc3(y), noisy_ovrl: f32::NAN, noisy_fem: f32::NAN, fem, dcos })
                    };
                    let input = score(&mut dn, x)?;
                    let twice: Vec<f32> = x.iter().chain(x.iter()).copied().collect();
                    let nx = if opt.noisy {
                        Some(if opt.echo { noisy(&crate::add_room_echo(&twice, FS, 0.5, 3.0)) } else { noisy(&twice) })
                    } else {
                        None
                    };
                    let mut out = Vec::new();
                    for c in cands {
                        // The RVC voice: rebuilt entirely, at the pitch aimed for.
                        if let Some(sid) = c.set.iter().find(|(k, _)| k == "rvc").map(|(_, v)| *v as i64) {
                            let target = c.set.iter().find(|(k, _)| k == "rvc_target").map(|(_, v)| *v).unwrap_or(opt.rvc_target);
                            let ratio = target / hz.max(50.0);
                            let m = opt.rvc.as_ref().ok_or("RVC voice not loaded")?;
                            let y = m.lock().map_err(|_| "rvc lock".to_string())?.convert(&front(x), sid, ratio, 7)?;
                            let mut s = score(&mut dn, &y)?;
                            if let Some(nx) = nx.as_ref() {
                                let f = front(nx);
                                let yn = m.lock().map_err(|_| "rvc lock".to_string())?.convert(&f[x.len()..], sid, ratio, 7)?;
                                let sn = score(&mut dn, &yn)?;
                                s.noisy_ovrl = sn.ovrl;
                                s.noisy_fem = sn.fem;
                            }
                            out.push(s);
                            continue;
                        }
                        let p = params_for(hz, &opt.base, &c.set);
                        let reference = if opt.ref_default { VoiceParams::default() } else { p };
                        let y = convert(&twice, &p, &reference);
                        let mut s = score(&mut dn, &y[x.len()..])?;
                        if let Some(nx) = nx.as_ref() {
                            let pn = VoiceParams { auto_gain: true, denoise: true, ..p };
                            let yn = convert(nx, &pn, &reference);
                            let sn = score(&mut dn, &yn[x.len()..])?;
                            s.noisy_ovrl = sn.ovrl;
                            s.noisy_fem = sn.fem;
                        }
                        out.push(s);
                    }
                    Ok((name.clone(), hz, input, out))
                })
            })
            .collect();
        handles.into_iter().map(|h| h.join().unwrap_or_else(|_| Err("thread panicked".into()))).collect()
    });
    let mut per_man = Vec::new();
    for res in results {
        per_man.push(res?);
    }
    for (name, hz, input, _) in &per_man {
        let _ = writeln!(
            r,
            "man {name}: {hz:.0} Hz, melody sd {:.2} st, H1-H2 {:+.1} dB, quality SIG {:.2} OVRL {:.2}, cycle likeness {:.3} {:.3} {:.3}, identity {:.3}",
            input.sd_st, input.h1h2, input.sig, input.ovrl, input.cyc[0], input.cyc[1], input.cyc[2], input.fem
        );
    }
    let _ = writeln!(r, "\naverages over the {} men (formants and spectrum against the women):", per_man.len());
    let _ = writeln!(
        r,
        "  {:<44} {:>5} {:>5} {:>5} {:>6} | {:>5} {:>5} {:>5} {:>5} | {:>6} {:>5} {:>5} | {:>5} {:>5} {:>5} | {:>5} {:>5} | {:>6}",
        "candidate", "OVRL", "SIG", "BAK", "noisy", "gap", "F1", "F2", "F3", "H1-H2", "Hz", "sd", "c1-2", "c2-3", "c3-6", "fem", "dcos", "score"
    );
    let n = per_man.len() as f32;
    let mut rows = Vec::new();
    for (ci, c) in cands.iter().enumerate() {
        let mut a = Score::default();
        for (_, _, _, sc) in &per_man {
            let s = sc[ci];
            a.sig += s.sig / n;
            a.bak += s.bak / n;
            a.ovrl += s.ovrl / n;
            a.noisy_ovrl += s.noisy_ovrl / n;
            a.noisy_fem += s.noisy_fem / n;
            a.gap += s.gap / n;
            for k in 0..3 {
                a.lnf[k] += s.lnf[k] / n;
                a.cyc[k] += s.cyc[k] / n;
            }
            a.h1h2 += s.h1h2 / n;
            a.pitch += s.pitch / n;
            a.sd_st += s.sd_st / n;
            a.fem += s.fem / n;
            a.dcos += s.dcos / n;
        }
        // One number to sort by: quality first, then likeness to the women. 0.1 of overall
        // quality weighs like 1 dB of spectrum gap, like 5 % of formant error on average,
        // like 2.5 dB of missing H1-H2, like 0.03 of extra cycle likeness above 1 kHz.
        let fe = (a.lnf[0].abs() + a.lnf[1].abs() + a.lnf[2].abs()) / 3.0;
        let h1 = (women.h1h2 - a.h1h2).max(0.0);
        let cy = ((a.cyc[0] - women.cyc[0]).max(0.0) + (a.cyc[1] - women.cyc[1]).max(0.0) + (a.cyc[2] - women.cyc[2]).max(0.0)) / 3.0;
        let mut score = a.ovrl - 0.1 * a.gap - 2.0 * fe - 0.04 * h1 - 3.3 * cy;
        if opt.noisy {
            score += 0.5 * (a.noisy_ovrl - a.ovrl);
        }
        // Voice identity: 0.1 along the men -> women axis weighs like 0.1 of quality.
        if opt.identity {
            score += a.fem;
        }
        rows.push((ci, a, score));
        let _ = writeln!(
            r,
            "  {:<44} {:5.2} {:5.2} {:5.2} {:6.2} | {:5.2} {:5.3} {:5.3} {:5.3} | {:+6.1} {:5.0} {:5.2} | {:5.3} {:5.3} {:5.3} | {:5.3} {:5.1} | {:6.3}",
            c.label,
            a.ovrl,
            a.sig,
            a.bak,
            a.noisy_ovrl,
            a.gap,
            a.lnf[0].exp(),
            a.lnf[1].exp(),
            a.lnf[2].exp(),
            a.h1h2,
            a.pitch,
            a.sd_st,
            a.cyc[0],
            a.cyc[1],
            a.cyc[2],
            a.fem,
            a.dcos * 1000.0,
            score
        );
    }
    rows.sort_by(|a, b| b.2.partial_cmp(&a.2).unwrap_or(std::cmp::Ordering::Equal));
    let _ = writeln!(r, "\nbest by score:");
    for (ci, a, s) in rows.iter().take(12) {
        let _ = writeln!(
            r,
            "  {s:6.3}  {:<44} OVRL {:.2} gap {:.2} F {:.3}/{:.3}/{:.3} H1-H2 {:+.1} identity {:.3} | noisy: OVRL {:.2} identity {:.3}",
            cands[*ci].label,
            a.ovrl,
            a.gap,
            a.lnf[0].exp(),
            a.lnf[1].exp(),
            a.lnf[2].exp(),
            a.h1h2,
            a.fem,
            a.noisy_ovrl,
            a.noisy_fem
        );
    }
    Ok(r)
}
