#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod ai;
mod ai_live;
mod app;
mod audio;
mod audio_file;
mod compare;
mod dsp;
mod eval;
mod presets;
mod selftest;
mod settings;
mod theme;
mod rvc;
mod tune_real;

use std::path::PathBuf;

/// Lets the command-line modes print into the terminal that started the program.
#[cfg(windows)]
fn attach_console() {
    unsafe extern "system" {
        fn AttachConsole(process_id: u32) -> i32;
    }
    // ATTACH_PARENT_PROCESS
    unsafe {
        AttachConsole(0xFFFF_FFFF);
    }
}

#[cfg(not(windows))]
fn attach_console() {}

/// Ask Windows for 1 ms timer precision: waits for the graphics card (and audio threads)
/// otherwise wake up only every 15.6 ms.
#[cfg(windows)]
fn fine_timer() {
    #[link(name = "winmm")]
    unsafe extern "system" {
        fn timeBeginPeriod(period: u32) -> u32;
    }
    unsafe {
        timeBeginPeriod(1);
    }
}

#[cfg(not(windows))]
fn fine_timer() {}

fn arg_value(args: &[String], name: &str) -> Option<String> {
    args.iter().position(|a| a == name).and_then(|i| args.get(i + 1).cloned())
}

/// A small procedural icon: the logo's sound wave on a pink-violet disc.
fn icon() -> egui::IconData {
    let n = 64usize;
    let mut rgba = vec![0u8; n * n * 4];
    let c = (n as f32 - 1.0) / 2.0;
    for y in 0..n {
        for x in 0..n {
            let dx = x as f32 - c;
            let dy = y as f32 - c;
            let d = (dx * dx + dy * dy).sqrt();
            let i = (y * n + x) * 4;
            if d <= c {
                let t = ((dx + dy) / (2.0 * c) + 0.5).clamp(0.0, 1.0);
                let (r, g, b) = (150.0 + 105.0 * t, 112.0 - 20.0 * t, 255.0 - 93.0 * t);
                rgba[i] = r as u8;
                rgba[i + 1] = g as u8;
                rgba[i + 2] = b as u8;
                rgba[i + 3] = if d > c - 1.0 { 160 } else { 255 };
                let bars = [0.25f32, 0.55, 0.85, 0.55, 0.3];
                for (k, h) in bars.iter().enumerate() {
                    let bx = c + (k as f32 - 2.0) * n as f32 * 0.12;
                    if (x as f32 - bx).abs() < n as f32 * 0.035 && dy.abs() < h * n as f32 * 0.28 {
                        rgba[i] = 255;
                        rgba[i + 1] = 255;
                        rgba[i + 2] = 255;
                    }
                }
            }
        }
    }
    egui::IconData { rgba, width: n as u32, height: n as u32 }
}

fn main() {
    fine_timer();
    let args: Vec<String> = std::env::args().collect();

    // AI voice: build a reference voice from a recording (`--ai-voice <ref.wav> <out.bin> [minutes]`)
    // and convert a recording with it (`--ai-convert <src.wav> <out.wav> <voice.bin>`).
    if let Some(src) = arg_value(&args, "--ai-voice") {
        attach_console();
        let i = args.iter().position(|a| a == "--ai-voice").unwrap();
        let out = args.get(i + 2).cloned().unwrap_or_else(|| "voice.bin".into());
        let minutes: f32 = args.get(i + 3).and_then(|m| m.parse().ok()).unwrap_or(6.0);
        let t0 = std::time::Instant::now();
        let res = (|| -> Result<String, String> {
            let dir = ai::models_dir().ok_or("models not found")?;
            let mut models = ai::Models::load(&dir, !args.iter().any(|a| a == "--cpu"))?;
            let (x, fs) = audio_file::load_audio(std::path::Path::new(&src))?;
            let x = &x[..x.len().min((minutes * 60.0 * fs) as usize)];
            let x16 = ai::resample(x, fs, ai::SR);
            let feats = ai::long_features(&mut models, &x16)?;
            let set = ai::MatchingSet::new(feats);
            set.save(std::path::Path::new(&out))?;
            Ok(format!("{} frames from {:.1} s of audio ({} Hz) in {:.1} s", set.frames, x.len() as f32 / fs, fs, t0.elapsed().as_secs_f32()))
        })();
        println!("{}", res.unwrap_or_else(|e| format!("ERROR {e}")));
        return;
    }
    if args.iter().any(|a| a == "--ai-probe") {
        attach_console();
        let dir = ai::models_dir().expect("models");
        let mut m = ai::Models::load(&dir, !args.iter().any(|a| a == "--cpu")).expect("load");
        for f in [10usize, 50, 100, 699] {
            println!("vocoder: {f} frames -> {:?} samples", ai::probe_vocoder(&mut m, f));
        }
        let x = vec![0.0f32; 16000];
        println!("wavlm: 16000 samples -> {} frames", m.features(&x).map(|v| v.len() / ai::DIM).unwrap_or(0));
        return;
    }
    // Timings of the AI voice's networks (`--ai-bench [voice.bin] [--cpu]`).
    if args.iter().any(|a| a == "--ai-bench") {
        attach_console();
        let res = (|| -> Result<String, String> {
            let dir = ai::models_dir().ok_or("models not found")?;
            let t0 = std::time::Instant::now();
            if let Some(w) = arg_value(&args, "--fixed") {
                let i = args.iter().position(|a| a == "--fixed").unwrap();
                let w: usize = w.parse().map_err(|_| "bad size")?;
                let f: usize = args.get(i + 2).and_then(|v| v.parse().ok()).ok_or("bad frames")?;
                let mut m = ai::Models::load_fixed(&dir, !args.iter().any(|a| a == "--cpu"), w, f)?;
                let load = t0.elapsed().as_secs_f32();
                return Ok(format!("loaded in {load:.1} s\n{}", ai::bench_fixed(&mut m, w, f)?));
            }
            let mut m = ai::Models::load(&dir, !args.iter().any(|a| a == "--cpu"))?;
            let mut rep = format!("loaded in {:.1} s\n{}", t0.elapsed().as_secs_f32(), m.describe());
            let set = match arg_value(&args, "--ai-bench").filter(|v| v.ends_with(".bin")) {
                Some(v) => Some(ai::MatchingSet::load(std::path::Path::new(&v))?),
                None => None,
            };
            rep += &ai::bench(&mut m, set.as_ref())?;
            Ok(rep)
        })();
        println!("{}", res.unwrap_or_else(|e| format!("ERROR {e}")));
        return;
    }
    // Live AI voice simulated on a recording, compared with the whole-file conversion:
    // `--ai-stream-test <src> <out.wav> <voice.bin> [chunk] [lookahead]`.
    if let Some(src) = arg_value(&args, "--ai-stream-test") {
        attach_console();
        let i = args.iter().position(|a| a == "--ai-stream-test").unwrap();
        let out = args.get(i + 2).cloned().unwrap_or_else(|| "stream.wav".into());
        let voice = args.get(i + 3).cloned().unwrap_or_else(|| "voice.bin".into());
        let chunk: usize = args.get(i + 4).and_then(|v| v.parse().ok()).unwrap_or(3);
        let look: usize = args.get(i + 5).and_then(|v| v.parse().ok()).unwrap_or(2);
        let win: usize = args.get(i + 6).and_then(|v| v.parse().ok()).unwrap_or(ai_live::LIVE_WIN_FRAMES);
        let res = (|| -> Result<String, String> {
            let dir = ai::models_dir().ok_or("models not found")?;
            let gpu = !args.iter().any(|a| a == "--cpu");
            let shape = ai_live::LiveShape { chunk, lookahead: look, win_frames: win };
            let mut live = ai::Models::load_fixed(&dir, gpu, shape.win(), ai_live::LIVE_VOC_FRAMES)?;
            let mut whole = ai::Models::load(&dir, gpu)?;
            let set = ai::MatchingSet::load(std::path::Path::new(&voice))?;
            let (x, fs) = audio_file::load_audio(std::path::Path::new(&src))?;
            let x16 = ai::resample(&x, fs, ai::SR);

            let t0 = std::time::Instant::now();
            let (y, raw, worst) = ai_live::convert_streaming(&mut live, &set, &x16, shape)?;
            let t_stream = t0.elapsed().as_secs_f32();
            let reference = whole.features(&x16)?;
            let y_ref = ai::convert_offline(&mut whole, &set, &x16, ai::SR)?;
            // Baselines: 10 s windows against one window; half the level against full level.
            let cos = |a: &[f32], b: &[f32]| -> f64 {
                let n = a.len().min(b.len()) / ai::DIM;
                let mut s = 0.0f64;
                for k in 0..n {
                    let (fa, fb) = (&a[k * ai::DIM..(k + 1) * ai::DIM], &b[k * ai::DIM..(k + 1) * ai::DIM]);
                    let dot: f32 = fa.iter().zip(fb).map(|(p, q)| p * q).sum();
                    let na: f32 = fa.iter().map(|v| v * v).sum::<f32>().sqrt();
                    let nb: f32 = fb.iter().map(|v| v * v).sum::<f32>().sqrt();
                    s += (dot / (na * nb).max(1e-9)) as f64;
                }
                s / n.max(1) as f64
            };
            let long = ai::long_features(&mut whole, &x16)?;
            let half: Vec<f32> = x16.iter().map(|v| v * 0.5).collect();
            let quiet = whole.features(&half)?;
            let seg = &x16[x16.len() / 3..x16.len() / 3 + 20480];
            let seg_alone = whole.features(seg)?;
            let off = (x16.len() / 3) / ai::HOP;
            println!(
                "baselines: 10 s windows vs one window {:.3} | half level {:.3} | 1.28 s window alone vs inside the file (middle frames) {:.3}",
                cos(&long, &reference),
                cos(&quiet, &reference),
                cos(&seg_alone[20 * ai::DIM..44 * ai::DIM], &reference[(off + 20) * ai::DIM..(off + 44) * ai::DIM])
            );
            // Features: live (short window, little future) against whole-file.
            let nref = reference.len() / ai::DIM;
            let (mut sim, mut same, mut n) = (0.0f64, 0usize, 0usize);
            let mut q_live = Vec::new();
            let mut q_ref = Vec::new();
            for (k, f) in &raw {
                if *k < 0 || *k as usize >= nref {
                    continue;
                }
                let r = &reference[*k as usize * ai::DIM..(*k as usize + 1) * ai::DIM];
                let dot: f32 = f.iter().zip(r).map(|(a, b)| a * b).sum();
                let na: f32 = f.iter().map(|v| v * v).sum::<f32>().sqrt();
                let nb: f32 = r.iter().map(|v| v * v).sum::<f32>().sqrt();
                if na > 1e-3 && nb > 1e-3 {
                    sim += (dot / (na * nb)) as f64;
                    n += 1;
                    q_live.extend_from_slice(f);
                    q_ref.extend_from_slice(r);
                }
            }
            let nl = set.nearest(&q_live);
            let nr = set.nearest(&q_ref);
            for (a, b) in nl.iter().zip(&nr) {
                if a[0] == b[0] {
                    same += 1;
                }
            }
            let piece = chunk * ai::HOP;
            let near: Vec<String> = dsp::analysis::click_positions(&y, ai::SR)
                .iter()
                .map(|&p| {
                    let m = (p % piece) as i64;
                    let d = if m > piece as i64 / 2 { m - piece as i64 } else { m };
                    format!("{d:+}")
                })
                .collect();
            println!("live clicks, offset from the nearest join (samples): {}", near.join(" "));
            audio_file::save_wav(std::path::Path::new(&out), &y, ai::SR)?;
            let ref_path = std::path::Path::new(&out).with_extension("whole.wav");
            audio_file::save_wav(&ref_path, &y_ref, ai::SR)?;
            let (pm, p10, p90) = dsp::analysis::speech_pitch(&y, ai::SR);
            Ok(format!(
                "chunk {chunk} lookahead {look}: delay {:.0} ms + computing; streamed {:.1} s in {t_stream:.1} s (slowest step {worst:.1} ms)\n\
                 features vs whole file: cosine {:.3}, same best match {:.0}% ({n} frames)\n\
                 sound vs whole file: {:.2} dB spectral distance | clicks live {} / whole {} | pitch live {pm:.0} Hz ({p10:.0}-{p90:.0})",
                shape.delay_samples(live.voc_hop) as f32 / 16.0,
                x16.len() as f32 / ai::SR,
                sim / n.max(1) as f64,
                same as f32 * 100.0 / n.max(1) as f32,
                ai_live::log_spectral_distance(&y, &y_ref),
                dsp::analysis::click_count(&y, ai::SR),
                dsp::analysis::click_count(&y_ref, ai::SR),
            ))
        })();
        println!("{}", res.unwrap_or_else(|e| format!("ERROR {e}")));
        return;
    }
    // The whole live AI path at real-time pace on a recording, without audio devices:
    // `--ai-live-sim <src> <out.wav> [delay choice 0|1|2]`.
    // A folder of wavs end to end into one file (48 kHz): `--concat <dir> <out.wav>`.
    if let Some(dir) = arg_value(&args, "--concat") {
        attach_console();
        let i = args.iter().position(|a| a == "--concat").unwrap();
        let out = args.get(i + 2).cloned().unwrap_or_else(|| "concat.wav".into());
        match eval::load_speech(std::path::Path::new(&dir)).and_then(|x| audio_file::save_wav(std::path::Path::new(&out), &x, 48_000.0).map(|_| x.len())) {
            Ok(n) => println!("{n} samples -> {out}"),
            Err(e) => println!("ERROR {e}"),
        }
        return;
    }
    if let Some(src) = arg_value(&args, "--ai-live-sim") {
        attach_console();
        let i = args.iter().position(|a| a == "--ai-live-sim").unwrap();
        let out = args.get(i + 2).cloned().unwrap_or_else(|| "live.wav".into());
        let choice: u8 = args.get(i + 3).and_then(|v| v.parse().ok()).unwrap_or(1);
        let res = (|| -> Result<String, String> {
            let dir = ai::models_dir().ok_or("models not found")?;
            let t0 = std::time::Instant::now();
            let models = ai_live::load_live_models(&dir)?;
            let set = ai::MatchingSet::load(&dir.join("voices").join("siwis").join("voice.bin"))?;
            let load = t0.elapsed().as_secs_f32();
            let slot: ai_live::AiSlot =
                std::sync::Arc::new(std::sync::Mutex::new(Some(ai_live::AiRuntime { models, set: std::sync::Arc::new(set), voice_id: "siwis".into() })));
            let (x, fs) = audio_file::load_audio(std::path::Path::new(&src))?;
            let x48 = ai::resample(&x, fs, 48_000.0);
            let shape = ai_live::shape_for(choice);
            let sim = audio::simulate_ai(&x48, 48_000, slot, shape, dsp::voice::VoiceParams::default())?;
            audio_file::save_wav(std::path::Path::new(&out), &sim.output, 48_000.0)?;
            // Line the output up with the input to measure it.
            let d = (sim.delay_ms / 1000.0 * 48_000.0) as usize;
            let aligned: Vec<f32> = sim.output.iter().skip(d).copied().take(x48.len()).collect();
            let (pm, p10, p90) = dsp::analysis::speech_pitch(&aligned, 48_000.0);
            Ok(format!(
                "loaded in {load:.1} s | delay {:.0} ms (+ output buffers) | late pieces {} | slowest step {:.1} ms\n\
                 output: pitch {pm:.0} Hz ({p10:.0}-{p90:.0}), H1-H2 {:+.1} dB, clicks {}, level {:.1} dBFS (input {:.1} dBFS)",
                sim.delay_ms,
                sim.late,
                sim.worst_step_ms,
                dsp::analysis::speech_h1h2(&aligned, 48_000.0),
                dsp::analysis::click_count(&aligned, 48_000.0),
                20.0 * (aligned.iter().map(|v| v * v).sum::<f32>() / aligned.len().max(1) as f32).sqrt().max(1e-9).log10(),
                20.0 * (x48.iter().map(|v| v * v).sum::<f32>() / x48.len().max(1) as f32).sqrt().max(1e-9).log10(),
            ))
        })();
        println!("{}", res.unwrap_or_else(|e| format!("ERROR {e}")));
        return;
    }
    // Long-term spectrum of real women's speech for the new engine's matching:
    // `--female-ltas <tts folder> <siwis.wav>` prints it per third-octave band.
    if let Some(tts) = arg_value(&args, "--female-ltas") {
        attach_console();
        let i = args.iter().position(|a| a == "--female-ltas").unwrap();
        let siwis = args.get(i + 2).cloned().unwrap_or_default();
        let res = (|| -> Result<String, String> {
            let fs = 48_000.0f32;
            let centers = dsp::vocoder::FM_CENTERS;
            let shape = |x: &[f32]| -> Vec<f32> {
                let l = dsp::analysis::speech_ltas(x, fs);
                let v: Vec<f32> =
                    centers.iter().map(|&c| l.iter().min_by(|a, b| (a.0 / c).ln().abs().partial_cmp(&(b.0 / c).ln().abs()).unwrap()).map(|p| p.1).unwrap_or(0.0)).collect();
                let sel: Vec<f32> = centers.iter().zip(&v).filter(|(c, _)| (315.0..=4000.0).contains(*c)).map(|(_, v)| *v).collect();
                let m = sel.iter().sum::<f32>() / sel.len() as f32;
                v.iter().map(|x| x - m).collect()
            };
            let mut rows = Vec::new();
            let mut r = String::new();
            let (s, sfs) = audio_file::load_audio(std::path::Path::new(&siwis))?;
            let s = ai::resample(&s[..s.len().min((180.0 * sfs) as usize)], sfs, fs);
            rows.push(("siwis", shape(&s)));
            for name in ["hortense_female_fr", "zira_female_en", "julie_female_fr", "paul_male_fr", "david_male_en"] {
                let (x, fsx) = audio_file::load_audio(&std::path::Path::new(&tts).join(format!("{name}.wav")))?;
                rows.push((name, shape(&ai::resample(&x, fsx, fs))));
            }
            // `--extra dir1,dir2`: more recordings (folders of wavs), e.g. real speakers.
            let extra: Vec<String> = arg_value(&args, "--extra").map(|s| s.split(',').map(|x| x.to_string()).collect()).unwrap_or_default();
            let mut extra_rows = Vec::new();
            for dir in &extra {
                let x = eval::load_speech(std::path::Path::new(dir))?;
                let label = std::path::Path::new(dir).file_name().map(|s| s.to_string_lossy().to_string()).unwrap_or_default();
                extra_rows.push((label, shape(&x)));
            }
            for (name, v) in &extra_rows {
                r += &format!("{name:<20}");
                for x in v {
                    r += &format!(" {x:+5.1}");
                }
                r.push('\n');
            }
            for (name, v) in &rows {
                r += &format!("{name:<20}");
                for x in v {
                    r += &format!(" {x:+5.1}");
                }
                r.push('\n');
            }
            // Target: SIWIS, Hortense and Zira (Julie is kept apart to judge fairly).
            let mut avg = vec![0.0f32; centers.len()];
            for (name, v) in &rows {
                if ["siwis", "hortense_female_fr", "zira_female_en"].contains(name) {
                    for (a, x) in avg.iter_mut().zip(v) {
                        *a += x / 3.0;
                    }
                }
            }
            r += "pub const FEMALE_LTAS: [f32; FM_BANDS] = [";
            r += &avg.iter().map(|v| format!("{v:.1}")).collect::<Vec<_>>().join(", ");
            r += "];\n";
            Ok(r)
        })();
        println!("{}", res.unwrap_or_else(|e| format!("ERROR {e}")));
        return;
    }
    // Where the new engine's female-spectrum matching settles on male voices (to start from
    // there): `--voc-learn <tts folder>`.
    if let Some(tts) = arg_value(&args, "--voc-learn") {
        attach_console();
        let res = (|| -> Result<String, String> {
            let fs = 48_000.0f32;
            let mut x = Vec::new();
            for name in ["paul_male_fr", "david_male_en"] {
                let (s, fsx) = audio_file::load_audio(&std::path::Path::new(&tts).join(format!("{name}.wav")))?;
                x.extend(ai::resample(&s, fsx, fs));
            }
            let preset = presets::find("naturelle").ok_or("preset")?;
            let mut r = String::new();
            // `--natural dir1,dir2`: real men instead, each calibrated to his own pitch; the
            // average of where the matching settles is the new starting point.
            if let Some(dirs) = arg_value(&args, "--natural") {
                let mut avg = [0.0f32; dsp::vocoder::FM_BANDS];
                let list: Vec<&str> = dirs.split(',').collect();
                for dir in &list {
                    let x = eval::load_speech(std::path::Path::new(dir))?;
                    let mut f0s: Vec<f32> = dsp::pitch::track_all(&x, fs).iter().filter(|f| f.voiced).map(|f| f.f0).collect();
                    f0s.sort_by(|a, b| a.partial_cmp(b).unwrap());
                    let med = f0s.get(f0s.len() / 2).copied().unwrap_or(120.0);
                    let mut p = preset.apply(&dsp::voice::VoiceParams::default(), med);
                    p.auto_gain = false;
                    if let Some(v) = std::env::var("RT_FORMANT").ok().and_then(|v| v.parse::<f32>().ok()) {
                        p.formant_ratio = v;
                    }
                    if let Some(v) = std::env::var("RT_BODY").ok().and_then(|v| v.parse::<f32>().ok()) {
                        p.body_db = v;
                    }
                    let mut chain = dsp::voice::VoiceChain::new(fs);
                    let mut out = vec![0.0f32; 1024];
                    for _round in 0..8 {
                        for c in x.chunks(1024) {
                            chain.process(c, &mut out[..c.len()], &p);
                        }
                    }
                    let corr = chain.female_correction();
                    r += &format!("{dir} ({med:.0} Hz): [{}]\n", corr.iter().map(|v| format!("{v:.1}")).collect::<Vec<_>>().join(", "));
                    for (a, c) in avg.iter_mut().zip(corr.iter()) {
                        *a += c / list.len() as f32;
                    }
                }
                r += &format!("average: [{}]\n", avg.iter().map(|v| format!("{v:.1}")).collect::<Vec<_>>().join(", "));
                return Ok(r);
            }
            for hz in [108.0f32] {
                let mut p = preset.apply(&dsp::voice::VoiceParams::default(), hz);
                p.auto_gain = false;
                let mut chain = dsp::voice::VoiceChain::new(fs);
                let mut out = vec![0.0f32; 1024];
                for round in 0..6 {
                    for c in x.chunks(1024) {
                        chain.process(c, &mut out[..c.len()], &p);
                    }
                    let corr = chain.female_correction();
                    r += &format!("round {round}: [{}]\n", corr.iter().map(|v| format!("{v:.1}")).collect::<Vec<_>>().join(", "));
                }
            }
            Ok(r)
        })();
        println!("{}", res.unwrap_or_else(|e| format!("ERROR {e}")));
        return;
    }
    // New classic engine, analysis + resynthesis with nothing changed: `--voc-test <tts folder>`.
    if let Some(tts) = arg_value(&args, "--voc-test") {
        attach_console();
        let res = (|| -> Result<String, String> {
            let fs = 48_000.0f32;
            let ident = dsp::voice::VoiceParams {
                pitch_semitones: 0.0,
                formant_ratio: 1.0,
                breath: 0.0,
                softness: 0.0,
                body_db: 0.0,
                brightness_db: 0.0,
                expressiveness: 1.0,
                female_match: false,
                denoise: false,
                auto_gain: false,
                match_loudness: false,
                gate_db: -80.0,
                ..dsp::voice::VoiceParams::default()
            };
            let rms = |x: &[f32]| (x.iter().map(|v| v * v).sum::<f32>() / x.len().max(1) as f32).sqrt();
            let mut r = String::new();
            let vowel = dsp::synth::steady_vowel(fs, 120.0, dsp::synth::MALE_A, 1.6);
            let out = dsp::voice::process_offline(&vowel, fs, &ident, |_| true).ok_or("failed")?;
            let (a, b) = ((0.4 * fs) as usize, (1.3 * fs) as usize);
            r += &format!("steady vowel 120 Hz: rms out/in {:.3}\n", rms(&out[a..b]) / rms(&vowel[a..b]));
            let mut seed = 7u32;
            let noise: Vec<f32> = (0..(1.6 * fs) as usize)
                .map(|_| {
                    seed = seed.wrapping_mul(1664525).wrapping_add(1013904223);
                    0.1 * ((seed >> 8) as f32 / (1u32 << 24) as f32 - 0.5)
                })
                .collect();
            let out = dsp::voice::process_offline(&noise, fs, &ident, |_| true).ok_or("failed")?;
            r += &format!("white noise: rms out/in {:.3}\n", rms(&out[a..b]) / rms(&noise[a..b]));
            let mut judge = eval::Judge::load().ok();
            for name in ["paul_male_fr", "julie_female_fr", "david_male_en"] {
                let (x, fsx) = audio_file::load_audio(&std::path::Path::new(&tts).join(format!("{name}.wav")))?;
                let x = ai::resample(&x, fsx, fs);
                let out = dsp::voice::process_offline(&x, fs, &ident, |_| true).ok_or("failed")?;
                let m = eval::measure(&out, &x, &x, judge.as_mut())?;
                let m0 = eval::measure(&x, &x, &x, judge.as_mut())?;
                r += &format!(
                    "{name}: rms out/in {:.3} | pitch {:.1} -> {:.1} Hz | H1-H2 {:+.1} -> {:+.1} | gap to original {:.2} dB | clicks {} -> {} | WavLM {:.4} -> {:.4}\n",
                    rms(&out) / rms(&x),
                    m0.pitch,
                    m.pitch,
                    m0.h1h2,
                    m.h1h2,
                    m.gap_db,
                    m0.clicks,
                    m.clicks,
                    m0.judge,
                    m.judge
                );
                audio_file::save_wav(&std::path::Path::new("shots").join(format!("voc_ident_{name}.wav")), &out, fs)?;
            }
            Ok(r)
        })();
        println!("{}", res.unwrap_or_else(|e| format!("ERROR {e}")));
        return;
    }
    // Sound quality through the whole chain with a quiet, noisy microphone (like a laptop
    // microphone): `--noisy-test <tts folder>`.
    if let Some(tts) = arg_value(&args, "--noisy-test") {
        attach_console();
        let res = (|| -> Result<String, String> {
            let fs = 48_000.0f32;
            let mut d = eval::Dnsmos::load()?;
            let preset = presets::find("naturelle").ok_or("preset")?;
            let mut r = String::new();
            for name in ["paul_male_fr", "david_male_en"] {
                let (x, fsx) = audio_file::load_audio(&std::path::Path::new(&tts).join(format!("{name}.wav")))?;
                let x = ai::resample(&x, fsx, fs);
                let mut seed = 12345u32;
                let mut pink = 0.0f32;
                let noisy: Vec<f32> = x
                    .iter()
                    .map(|v| {
                        seed = seed.wrapping_mul(1664525).wrapping_add(1013904223);
                        let w = (seed >> 8) as f32 / (1u32 << 24) as f32 - 0.5;
                        pink = 0.97 * pink + 0.03 * w * 6.0;
                        v * 0.06 + 0.0012 * (pink + 0.3 * w)
                    })
                    .collect();
                let (s0, b0, o0) = d.score(&noisy, fs)?;
                r += &format!("{name}: noisy input           SIG {s0:.2} BAK {b0:.2} OVRL {o0:.2}\n");
                for (label, denoise, gate) in [("denoise on, gate on ", true, -65.0f32), ("denoise off, gate on", false, -65.0), ("denoise on, gate off", true, -80.0)] {
                    let p = dsp::voice::VoiceParams { denoise, gate_db: gate, ..preset.apply(&dsp::voice::VoiceParams::default(), 0.0) };
                    let y = dsp::voice::process_offline(&noisy, fs, &p, |_| true).ok_or("failed")?;
                    let (s, b, o) = d.score(&y, fs)?;
                    r += &format!("{name}: {label}     SIG {s:.2} BAK {b:.2} OVRL {o:.2}\n");
                    audio_file::save_wav(&std::path::Path::new("shots").join(format!("noisy_{name}_{}.wav", label.replace([' ', ','], ""))), &y, fs)?;
                }
            }
            Ok(r)
        })();
        println!("{}", res.unwrap_or_else(|e| format!("ERROR {e}")));
        return;
    }
    // How "robotic" (too regular) each engine makes a voice: jitter and shimmer of the input
    // and of each engine's output: `--robot-test <tts folder>`.
    if let Some(tts) = arg_value(&args, "--robot-test") {
        attach_console();
        let res = (|| -> Result<String, String> {
            let fs = 48_000.0f32;
            let preset = presets::find("naturelle").ok_or("preset")?;
            let base = preset.apply(&dsp::voice::VoiceParams { auto_gain: false, ..dsp::voice::VoiceParams::default() }, 0.0);
            let env_f = |k: &str| std::env::var(k).ok().and_then(|v| v.parse::<f32>().ok());
            let mut base = base;
            if let Some(v) = env_f("RT_BREATH") {
                base.breath = v;
            }
            if let Some(v) = env_f("RT_SOFT") {
                base.softness = v;
            }
            let mut inputs: Vec<(String, Vec<f32>)> = vec![("synthetic male phrase (0.4 % jitter)".into(), dsp::synth::male_phrase(fs))];
            let only_natural = args.iter().any(|a| a == "--only-natural");
            if only_natural {
                inputs.clear();
            }
            for name in ["paul_male_fr", "david_male_en", "julie_female_fr"] {
                if only_natural {
                    break;
                }
                let (x, fsx) = audio_file::load_audio(&std::path::Path::new(&tts).join(format!("{name}.wav")))?;
                inputs.push((name.into(), ai::resample(&x, fsx, fs)));
            }
            // Real recorded men (`--natural dir1,dir2`): every wav of a folder, end to end.
            if let Some(dirs) = arg_value(&args, "--natural") {
                for dir in dirs.split(',') {
                    let mut files: Vec<_> = std::fs::read_dir(dir).map_err(|e| e.to_string())?.filter_map(|e| e.ok().map(|e| e.path())).filter(|p| p.extension().is_some_and(|x| x == "wav")).collect();
                    files.sort();
                    let mut all = Vec::new();
                    for f in files {
                        let (x, fsx) = audio_file::load_audio(&f)?;
                        all.extend(ai::resample(&x, fsx, fs));
                        all.extend(std::iter::repeat_n(0.0f32, (0.2 * fs) as usize));
                    }
                    let label = std::path::Path::new(dir).file_name().map(|s| s.to_string_lossy().to_string()).unwrap_or_default();
                    inputs.push((format!("natural man {label}"), all));
                }
            }
            let bands = |x: &[f32]| -> String {
                let b = dsp::analysis::cycle_similarity_bands(x, fs).iter().map(|v| format!("{v:.3}")).collect::<Vec<_>>().join(" ");
                let l = dsp::analysis::band_balance(x, fs).iter().skip(1).map(|v| format!("{v:+.1}")).collect::<Vec<_>>().join(" ");
                format!("{b}  levels {l} dB")
            };
            // `--quality`: also the DNSMOS sound quality and the WavLM "like a woman" judge.
            let mut judge = if args.iter().any(|a| a == "--quality") { Some((eval::Dnsmos::load()?, eval::Judge::load()?)) } else { None };
            let mut quality = |y: &[f32]| -> Result<String, String> {
                let Some((d, j)) = judge.as_mut() else { return Ok(String::new()) };
                let y = &y[..y.len().min((60.0 * fs) as usize)];
                let (s, _, o) = d.score(y, fs)?;
                Ok(format!("  SIG {s:.2} OVRL {o:.2}  woman {:.3}", j.score(y, fs)?))
            };
            let mut r = String::new();
            if let Some(siwis) = arg_value(&args, "--siwis") {
                let (x, fsx) = audio_file::load_audio(std::path::Path::new(&siwis))?;
                let x = ai::resample(&x[..x.len().min((30.0 * fsx) as usize)], fsx, fs);
                let (j, s, n) = dsp::analysis::jitter_shimmer(&x, fs);
                r += &format!(
                    "natural woman (SIWIS, 30 s): jitter {j:.2} %  shimmer {s:.2} %  ({n} cycles)  cycle likeness {:.3}  bands {}{}\n",
                    dsp::analysis::cycle_similarity(&x, fs),
                    bands(&x),
                    quality(&x)?
                );
            }
            for (name, x) in &inputs {
                if name.contains("julie") {
                    let (j, s, n) = dsp::analysis::jitter_shimmer(x, fs);
                    r += &format!("{name}: jitter {j:.2} %  shimmer {s:.2} %  ({n} cycles)\n");
                    continue;
                }
                let (j, s, n) = dsp::analysis::jitter_shimmer(x, fs);
                // Calibrated to this speaker, as the person's voice is.
                let mut f0s: Vec<f32> = dsp::pitch::track_all(x, fs).iter().filter(|f| f.voiced).map(|f| f.f0).collect();
                f0s.sort_by(|a, b| a.partial_cmp(b).unwrap());
                let med = f0s.get(f0s.len() / 2).copied().unwrap_or(120.0);
                let mut base = base;
                base.pitch_semitones = (presets::semitones_for(med, preset.target_hz) * 2.0).round() / 2.0;
                base.center_hz = med;
                r += &format!(
                    "{name} ({med:.0} Hz, +{:.1} st)\n    input            jitter {j:.2} %  shimmer {s:.2} %  ({n} cycles)  cycle likeness {:.3}  bands {}{}\n",
                    base.pitch_semitones,
                    dsp::analysis::cycle_similarity(x, fs),
                    bands(x),
                    quality(x)?
                );
                let only_std = args.iter().any(|a| a == "--only-standard");
                for (label, p) in [
                    ("standard", base),
                    ("old grains", dsp::voice::VoiceParams { env_warp: false, ..base }),
                    ("vocoder", dsp::voice::VoiceParams { vocoder: true, ..base }),
                ] {
                    if only_std && label != "standard" {
                        continue;
                    }
                    let y = dsp::voice::process_offline(x, fs, &p, |_| true).ok_or("failed")?;
                    let (j, s, n) = dsp::analysis::jitter_shimmer(&y, fs);
                    r += &format!(
                        "    {label:<16} jitter {j:.2} %  shimmer {s:.2} %  ({n} cycles)  cycle likeness {:.3}  bands {}{}\n",
                        dsp::analysis::cycle_similarity(&y, fs),
                        bands(&y),
                        quality(&y)?
                    );
                    if let Some(dir) = arg_value(&args, "--save") {
                        let _ = std::fs::create_dir_all(&dir);
                        let file = format!("{}_{}.wav", name.replace(' ', "_"), label.replace(' ', "_"));
                        audio_file::save_wav(&std::path::Path::new(&dir).join(file), &y, fs)?;
                    }
                }
            }
            Ok(r)
        })();
        println!("{}", res.unwrap_or_else(|e| format!("ERROR {e}")));
        return;
    }
    // Which programs are using which microphone right now (read-only): `--mic-users`.
    if args.iter().any(|a| a == "--mic-users") {
        attach_console();
        let names: Vec<(String, String)> = audio::list_inputs().into_iter().map(|d| (d.id, d.name)).collect();
        match audio::capture_uses() {
            Ok(uses) => {
                let mut r = format!("{} microphone sessions\n", uses.len());
                for u in uses {
                    let mic = names.iter().find(|(id, _)| *id == u.device_id).map(|(_, n)| n.clone()).unwrap_or(u.device_id.clone());
                    r += &format!("  {:<28} {:<8} {mic}\n", u.process, if u.active { "ACTIVE" } else { "idle" });
                }
                println!("{r}");
            }
            Err(e) => println!("ERROR {e}"),
        }
        return;
    }
    // Classic voice alone, the AI voice alone, and the classic voice fed to the AI voice
    // (the AI then matches a woman's frames at a woman's pitch): `--hybrid-test <dirs>`.
    if let Some(dirs) = arg_value(&args, "--hybrid-test") {
        attach_console();
        let res = (|| -> Result<String, String> {
            let fs = 48_000.0f32;
            let dir = ai::models_dir().ok_or("models not found")?;
            let mut models = ai::Models::load(&dir, true)?;
            let set = ai::MatchingSet::load(&dir.join("voices").join("siwis").join("voice.bin"))?;
            let mut dn = eval::Dnsmos::load()?;
            let preset = presets::find("naturelle").ok_or("preset")?;
            let mut r = String::new();
            let row = |label: &str, y: &[f32], yfs: f32, dn: &mut eval::Dnsmos| -> Result<String, String> {
                let (med, p10, p90) = dsp::analysis::speech_pitch(y, yfs);
                let h = dsp::analysis::speech_h1h2(y, yfs);
                let (f1, f2, f3) = dsp::analysis::formant_medians(y, yfs);
                let (s, _, o) = dn.score(&y[..y.len().min((60.0 * yfs) as usize)], yfs)?;
                Ok(format!("    {label:<22} pitch {med:5.0} Hz (p10 {p10:4.0}, p90 {p90:4.0}) | H1-H2 {h:+5.1} | F1-F3 {f1:4.0} {f2:4.0} {f3:4.0} | SIG {s:.2} OVRL {o:.2}\n"))
            };
            for d in dirs.split(',') {
                let x = eval::load_speech(std::path::Path::new(d))?;
                let label = std::path::Path::new(d).file_name().map(|s| s.to_string_lossy().to_string()).unwrap_or_default();
                let (med, _, _) = dsp::analysis::speech_pitch(&x, fs);
                r += &format!("{label} ({med:.0} Hz)\n");
                r += &row("original", &x, fs, &mut dn)?;
                if label == "slt" || label == "clb" || label.contains("siwis") {
                    continue;
                }
                let p = dsp::voice::VoiceParams { auto_gain: false, ..preset.apply(&dsp::voice::VoiceParams::default(), med) };
                let classic = dsp::voice::process_offline(&x, fs, &p, |_| true).ok_or("failed")?;
                r += &row("classic", &classic, fs, &mut dn)?;
                let ai_raw = ai::convert_offline(&mut models, &set, &x, fs)?;
                r += &row("AI alone", &ai_raw, ai::SR, &mut dn)?;
                let ai_hyb = ai::convert_offline(&mut models, &set, &classic, fs)?;
                r += &row("classic then AI", &ai_hyb, ai::SR, &mut dn)?;
                if let Some(sv) = arg_value(&args, "--save") {
                    let _ = std::fs::create_dir_all(&sv);
                    audio_file::save_wav(&std::path::Path::new(&sv).join(format!("{label}_classic.wav")), &classic, fs)?;
                    audio_file::save_wav(&std::path::Path::new(&sv).join(format!("{label}_ai.wav")), &ai_raw, ai::SR)?;
                    audio_file::save_wav(&std::path::Path::new(&sv).join(format!("{label}_hybrid.wav")), &ai_hyb, ai::SR)?;
                }
            }
            Ok(r)
        })();
        println!("{}", res.unwrap_or_else(|e| format!("ERROR {e}")));
        return;
    }
    // The live room-echo meter on real voices, close microphone and with room echo of
    // several lengths (quiet mic, room noise 18 dB under the voice): `--echo-test <dirs>`.
    if let Some(dirs) = arg_value(&args, "--echo-test") {
        attach_console();
        let fs = 48_000.0f32;
        let saved = settings::Settings::load();
        let person = saved.params.to_params(saved.user_hz);
        let mut r = String::new();
        for d in dirs.split(',') {
            let Ok(clean) = eval::load_speech(std::path::Path::new(d)) else { continue };
            let label = std::path::Path::new(d).file_name().map(|s| s.to_string_lossy().to_string()).unwrap_or_default();
            r += &format!("{label}:");
            for rt60 in [0.0f32, 0.3, 0.5, 0.8] {
                let src = if rt60 > 0.0 { add_room_echo(&clean, fs, rt60, 3.0) } else { clean.clone() };
                let mut seed = 99u32;
                let mut pink = 0.0f32;
                let x: Vec<f32> = src
                    .iter()
                    .map(|v| {
                        seed = seed.wrapping_mul(1664525).wrapping_add(1013904223);
                        let w = (seed >> 8) as f32 / (1u32 << 24) as f32 - 0.5;
                        pink = 0.97 * pink + 0.03 * w * 6.0;
                        v * 0.05 + 0.00125 * (pink + 0.3 * w)
                    })
                    .collect();
                let mut chain = dsp::voice::VoiceChain::new(fs);
                let mut out = vec![0.0f32; 480];
                let mut last = 0.0f32;
                for c in x.chunks(480) {
                    let st = chain.process(c, &mut out[..c.len()], &person);
                    last = st.echo_rt60;
                }
                r += &format!("  echo {rt60:.1} s -> measured {last:.2} s |");
            }
            r.push('\n');
        }
        println!("{r}");
        return;
    }
    // The live chain in the person's own conditions: their saved settings, a quiet
    // microphone with room noise, real men's voices; how much of the voiced speech comes out
    // at a woman's pitch, how much keeps the man's pitch (a "leak"), frame by frame:
    // `--person-test <dir1,dir2,...> [--save dir]`.
    if let Some(dirs) = arg_value(&args, "--person-test") {
        attach_console();
        let res = (|| -> Result<String, String> {
            let fs = 48_000.0f32;
            let saved = settings::Settings::load();
            let mut person = saved.params.to_params(saved.user_hz);
            // What the app uses at its next start: an untouched voice from an older tuning gets
            // the new one, as in VoixElleApp::new (`--as-saved` keeps the file's values).
            let upgraded = !args.iter().any(|a| a == "--as-saved") && presets::upgrade(&saved.preset_id, &mut person, saved.user_hz, saved.preset_version);
            let target_hz = saved.user_hz.max(60.0) * 2f32.powf(person.pitch_semitones / 12.0);
            let default_hz = presets::find("naturelle").map(|p| p.target_hz).unwrap_or(190.0);
            let mut r = format!(
                "person's settings{}: calibrated {:.1} Hz, pitch {:+.1} st -> about {:.0} Hz, timbre x{:.2}, breath {:.2}, expressiveness {:.2}, softness {:.2}, air {:+.1} dB, body {:+.1} dB, auto gain {}, denoise {}, gate {:.0} dB\n",
                if upgraded { " (untouched older voice, upgraded to the new tuning as the app does at start)" } else { "" },
                saved.user_hz,
                person.pitch_semitones,
                target_hz,
                person.formant_ratio,
                person.breath,
                person.expressiveness,
                person.softness,
                person.brightness_db,
                person.body_db,
                person.auto_gain,
                person.denoise,
                person.gate_db
            );
            let mut dn = eval::Dnsmos::load().ok();
            for dir in dirs.split(',') {
                let clean = eval::load_speech(std::path::Path::new(dir))?;
                let ref_frames = dsp::pitch::track_all(&clean, fs);
                let mut f0s: Vec<f32> = ref_frames.iter().filter(|f| f.voiced).map(|f| f.f0).collect();
                f0s.sort_by(|a, b| a.partial_cmp(b).unwrap());
                let med = f0s.get(f0s.len() / 2).copied().unwrap_or(120.0);
                // Speech level of a quiet laptop microphone and its room noise (pink-ish).
                let mut pw: Vec<f32> = clean.chunks(480).map(|c| c.iter().map(|v| v * v).sum::<f32>() / c.len() as f32).collect();
                pw.sort_by(|a, b| b.partial_cmp(a).unwrap());
                let act = (pw[..pw.len() / 3].iter().sum::<f32>() / (pw.len() / 3) as f32).sqrt().max(1e-9);
                let label = std::path::Path::new(dir).file_name().map(|s| s.to_string_lossy().to_string()).unwrap_or_default();
                r += &format!("{label} ({med:.0} Hz)\n");
                for (cond, speech_db, noise_db, rt60) in [("clean, normal level", -26.0f32, -200.0f32, 0.0f32), ("quiet mic, room noise (SNR 18 dB)", -45.0, -63.0, 0.0), ("quiet mic, noisy room (SNR 10 dB)", -45.0, -55.0, 0.0), ("laptop mic, room echo 0.5 s, SNR 18", -45.0, -63.0, 0.5)] {
                    let src: Vec<f32> = if rt60 > 0.0 { add_room_echo(&clean, fs, rt60, 3.0) } else { clean.clone() };
                    let g = 10f32.powf(speech_db / 20.0) / act;
                    let na = 10f32.powf(noise_db / 20.0) * 2.4;
                    let mut seed = 777u32;
                    let mut pink = 0.0f32;
                    let x: Vec<f32> = src
                        .iter()
                        .map(|v| {
                            seed = seed.wrapping_mul(1664525).wrapping_add(1013904223);
                            let w = (seed >> 8) as f32 / (1u32 << 24) as f32 - 0.5;
                            pink = 0.97 * pink + 0.03 * w * 6.0;
                            v * g + na * (pink + 0.3 * w)
                        })
                        .collect();
                    if let Some(d) = dn.as_mut() {
                        let (s, _, o) = d.score(&x[..x.len().min((60.0 * fs) as usize)], fs)?;
                        // The clean-up alone (auto gain, noise reduction, gate), nothing changed.
                        let keep = dsp::voice::VoiceParams {
                            pitch_semitones: 0.0,
                            formant_ratio: 1.0,
                            breath: 0.0,
                            softness: 0.0,
                            body_db: 0.0,
                            brightness_db: 0.0,
                            expressiveness: 1.0,
                            female_match: false,
                            ..person
                        };
                        let y = dsp::voice::process_offline(&x, fs, &keep, |_| true).ok_or("failed")?;
                        let (s2, _, o2) = d.score(&y[..y.len().min((60.0 * fs) as usize)], fs)?;
                        r += &format!("    {cond:<36} microphone as is: SIG {s:.2} OVRL {o:.2} | after the clean-up only: SIG {s2:.2} OVRL {o2:.2}\n");
                    }
                    let default_label = format!("default {default_hz:.0} Hz");
                    for (setting, semis) in [("your settings", (12.0 * (target_hz / med).log2() * 2.0).round() / 2.0), (default_label.as_str(), (12.0 * (default_hz / med).log2() * 2.0).round() / 2.0)] {
                        let p = dsp::voice::VoiceParams { pitch_semitones: semis, center_hz: med, ..person };
                        let mut chain = dsp::voice::VoiceChain::new(fs);
                        let lat = chain.latency();
                        let mut out = vec![0.0f32; x.len() + lat];
                        let block = 480;
                        let mut inb = vec![0.0f32; block];
                        let mut pos = 0;
                        while pos < out.len() {
                            let n = block.min(out.len() - pos);
                            for i in 0..n {
                                inb[i] = x.get(pos + i).copied().unwrap_or(0.0);
                            }
                            chain.process(&inb[..n], &mut out[pos..pos + n], &p);
                            pos += n;
                        }
                        out.drain(..lat);
                        // Frame by frame against the clean input's pitch.
                        let ratio = 2f32.powf(semis / 12.0);
                        let out_frames = dsp::pitch::track_all(&out, fs);
                        let (mut voiced, mut shifted, mut leaked, mut silent) = (0usize, 0usize, 0usize, 0usize);
                        for f in ref_frames.iter().filter(|f| f.voiced) {
                            voiced += 1;
                            let k = out_frames.partition_point(|o| o.time < f.time);
                            let Some(o) = out_frames.get(k.min(out_frames.len().saturating_sub(1))) else { continue };
                            if !o.voiced {
                                silent += 1;
                                continue;
                            }
                            let q = o.f0 / f.f0;
                            if (q / ratio - 1.0).abs() < 0.08 {
                                shifted += 1;
                            } else if (q - 1.0).abs() < 0.08 {
                                leaked += 1;
                            }
                        }
                        let pc = |a: usize| 100.0 * a as f32 / voiced.max(1) as f32;
                        let q = match dn.as_mut() {
                            Some(d) => {
                                let (s, _, o) = d.score(&out[..out.len().min((60.0 * fs) as usize)], fs)?;
                                format!("  SIG {s:.2} OVRL {o:.2}")
                            }
                            None => String::new(),
                        };
                        r += &format!(
                            "    {cond:<36} {setting:<15} woman's pitch {:5.1} %  man's pitch kept {:4.1} %  no pitch {:4.1} %  other {:4.1} %{q}\n",
                            pc(shifted),
                            pc(leaked),
                            pc(silent),
                            pc(voiced - shifted - leaked - silent)
                        );
                        if let Some(sv) = arg_value(&args, "--save") {
                            let _ = std::fs::create_dir_all(&sv);
                            let name = format!("{label}_{}_{}.wav", cond.split(',').next().unwrap_or("").replace(' ', "_"), setting.replace(' ', "_"));
                            audio_file::save_wav(&std::path::Path::new(&sv).join(name), &out, fs)?;
                        }
                    }
                }
            }
            Ok(r)
        })();
        println!("{}", res.unwrap_or_else(|e| format!("ERROR {e}")));
        return;
    }
    // The live chain fed like NVIDIA Broadcast feeds it (a voice cleaned to exact digital
    // silence between words), at several microphone levels, with the person's settings:
    // `--nvidia-test <folder of a real man's wavs> [--save dir]`.
    if let Some(dir) = arg_value(&args, "--nvidia-test") {
        attach_console();
        let res = (|| -> Result<String, String> {
            let fs = 48_000.0f32;
            let mut files: Vec<_> = std::fs::read_dir(&dir).map_err(|e| e.to_string())?.filter_map(|e| e.ok().map(|e| e.path())).filter(|p| p.extension().is_some_and(|x| x == "wav")).collect();
            files.sort();
            let mut voice = Vec::new();
            for f in files {
                let (x, fsx) = audio_file::load_audio(&f)?;
                voice.extend(ai::resample(&x, fsx, fs));
                voice.extend(std::iter::repeat_n(0.0f32, (0.6 * fs) as usize));
            }
            // Active speech level (mean power over the louder half of 10 ms windows).
            let win = (0.01 * fs) as usize;
            let mut pw: Vec<f32> = voice.chunks(win).map(|c| c.iter().map(|v| v * v).sum::<f32>() / c.len() as f32).collect();
            pw.sort_by(|a, b| b.partial_cmp(a).unwrap());
            let act = pw[..pw.len() / 3].iter().sum::<f32>() / (pw.len() / 3) as f32;
            let act_db = 10.0 * act.max(1e-12).log10();
            let mut f0s: Vec<f32> = dsp::pitch::track_all(&voice, fs).iter().filter(|f| f.voiced).map(|f| f.f0).collect();
            f0s.sort_by(|a, b| a.partial_cmp(b).unwrap());
            let med = f0s.get(f0s.len() / 2).copied().unwrap_or(120.0);
            let preset = presets::find("naturelle").ok_or("preset")?;
            let person = preset.apply(&dsp::voice::VoiceParams::default(), med);
            // NVIDIA-like cleaning: 5 ms envelope, everything 35 dB under the speech level
            // faded to exact zeros (as its virtual microphone delivers between words).
            let gate = |x: &[f32], level_db: f32| -> Vec<f32> {
                let g = 10f32.powf((level_db - act_db) / 20.0);
                let y: Vec<f32> = x.iter().map(|v| v * g).collect();
                let thr = 10f32.powf((level_db - 35.0) / 20.0);
                let k = dsp::biquad::one_pole_coef(fs, 0.005);
                let mut env = 0.0f32;
                let mut gg = 0.0f32;
                y.iter()
                    .map(|&v| {
                        env += (v * v - env) * k;
                        let e = env.sqrt();
                        let target = ((e / thr - 1.0) / 1.0).clamp(0.0, 1.0);
                        gg += (target - gg) * if target > gg { 0.2 } else { 0.002 };
                        if gg < 1e-3 { 0.0 } else { v * gg }
                    })
                    .collect()
            };
            let run = |x: &[f32], p: &dsp::voice::VoiceParams, init_db: f32| -> (Vec<f32>, Vec<f32>) {
                let mut chain = dsp::voice::VoiceChain::new(fs);
                chain.set_initial_gain_db(init_db);
                let lat = chain.latency();
                let mut out = vec![0.0f32; x.len() + lat];
                let mut agc = Vec::new();
                let block = 480;
                let mut pos = 0;
                let mut inb = vec![0.0f32; block];
                while pos < out.len() {
                    let n = block.min(out.len() - pos);
                    for i in 0..n {
                        inb[i] = x.get(pos + i).copied().unwrap_or(0.0);
                    }
                    let st = chain.process(&inb[..n], &mut out[pos..pos + n], p);
                    if st.speaking {
                        agc.push(st.agc_db);
                    }
                    pos += n;
                }
                out.drain(..lat);
                (out, agc)
            };
            let mut dn = eval::Dnsmos::load().ok();
            let mut r = format!("voice {dir}: {med:.0} Hz, +{:.1} st, original speech level {act_db:.1} dBFS\n", person.pitch_semitones);
            let stats = |y: &[f32]| -> (f32, f32, f32) {
                let peak_lim = y.iter().filter(|v| v.abs() > 0.89).count() as f32 / y.len() as f32 * 100.0;
                let mut pw: Vec<f32> = y.chunks(win).map(|c| c.iter().map(|v| v * v).sum::<f32>() / c.len() as f32).collect();
                pw.sort_by(|a, b| b.partial_cmp(a).unwrap());
                let act = pw[..pw.len() / 3].iter().sum::<f32>() / (pw.len() / 3) as f32;
                // Spread of the loud windows (dB): a squashed voice has almost none.
                let top: Vec<f32> = pw[..pw.len() / 3].iter().map(|p| 10.0 * p.max(1e-12).log10()).collect();
                let mean = top.iter().sum::<f32>() / top.len() as f32;
                let sd = (top.iter().map(|v| (v - mean) * (v - mean)).sum::<f32>() / top.len() as f32).sqrt();
                (10.0 * act.max(1e-12).log10(), sd, peak_lim)
            };
            let (_, sd_in, _) = stats(&voice);
            r += &format!("    original dynamics (spread of loud 10 ms windows) {sd_in:.1} dB\n");
            for (label, level, init, auto) in [
                ("ideal level, no auto gain", -23.0f32, 0.0f32, false),
                ("mic -30 dBFS, auto gain from 0", -30.0, 0.0, true),
                ("mic -30 dBFS, auto gain from +36", -30.0, 36.0, true),
                ("mic -45 dBFS, auto gain from +36", -45.0, 36.0, true),
                ("mic -55 dBFS, auto gain from +36", -55.0, 36.0, true),
            ] {
                let x = gate(&voice, level);
                let p = dsp::voice::VoiceParams { auto_gain: auto, ..person };
                let (y, agc) = run(&x, &p, init);
                let (lvl, sd, lim) = stats(&y);
                let (amin, amax, amean) = if agc.is_empty() {
                    (0.0, 0.0, 0.0)
                } else {
                    (agc.iter().fold(f32::MAX, |m, &v| m.min(v)), agc.iter().fold(f32::MIN, |m, &v| m.max(v)), agc.iter().sum::<f32>() / agc.len() as f32)
                };
                let q = match dn.as_mut() {
                    Some(d) => {
                        let (s, _, o) = d.score(&y[..y.len().min((60.0 * fs) as usize)], fs)?;
                        format!("  SIG {s:.2} OVRL {o:.2}")
                    }
                    None => String::new(),
                };
                r += &format!(
                    "    {label:<34} out level {lvl:6.1} dBFS  dynamics {sd:4.1} dB  limiter {lim:5.2} %  auto gain {amin:5.1}..{amax:5.1} (mean {amean:5.1}) dB  likeness {:.3}{q}\n",
                    dsp::analysis::cycle_similarity(&y, fs)
                );
                if let Some(sv) = arg_value(&args, "--save") {
                    let _ = std::fs::create_dir_all(&sv);
                    audio_file::save_wav(&std::path::Path::new(&sv).join(format!("{}.wav", label.replace([' ', ',', '+'], "_"))), &y, fs)?;
                }
            }
            Ok(r)
        })();
        println!("{}", res.unwrap_or_else(|e| format!("ERROR {e}")));
        return;
    }
    // Block-size independence of each engine on a low vowel: `--block-test`.
    if args.iter().any(|a| a == "--block-test") {
        attach_console();
        let fs = 48_000.0f32;
        let preset = presets::find("naturelle").unwrap();
        let base = preset.apply(&dsp::voice::VoiceParams { auto_gain: false, ..dsp::voice::VoiceParams::default() }, 0.0);
        let mut low = dsp::synth::steady_vowel(fs, 95.0, dsp::synth::MALE_E, 1.0);
        let tail = args.iter().position(|a| a == "--block-test").and_then(|i| args.get(i + 1)).and_then(|v| v.parse::<f32>().ok()).unwrap_or(0.0);
        low.extend(std::iter::repeat_n(0.0f32, (tail * fs) as usize));
        let run = |p: &dsp::voice::VoiceParams, block: usize| {
            let mut chain = dsp::voice::VoiceChain::new(fs);
            let mut out = vec![0.0f32; low.len()];
            let mut pos = 0;
            while pos < low.len() {
                let n = block.min(low.len() - pos);
                chain.process(&low[pos..pos + n], &mut out[pos..pos + n], p);
                pos += n;
            }
            out
        };
        for (name, p) in [
            ("standard", base),
            ("standard, no match", dsp::voice::VoiceParams { female_match: false, ..base }),
            ("standard, ratio 1", dsp::voice::VoiceParams { formant_ratio: 1.0, female_match: false, ..base }),
            ("grains", dsp::voice::VoiceParams { env_warp: false, ..base }),
            ("vocoder", dsp::voice::VoiceParams { vocoder: true, ..base }),
        ] {
            let a = run(&p, 480);
            let b = run(&p, 4096);
            let d = a.iter().zip(&b).fold(0.0f32, |m, (x, y)| m.max((x - y).abs()));
            let first = a.iter().zip(&b).position(|(x, y)| (x - y).abs() > 1e-6);
            println!("{name:<22} max difference {d:.2e}, first at sample {first:?}");
        }
        return;
    }
    // Perceived sound quality (DNSMOS) of recordings: `--dnsmos <file> [<file>...]`.
    // Median formants of recordings or folders: `--formants <files or folders>`.
    if args.iter().any(|a| a == "--formants") {
        attach_console();
        let i = args.iter().position(|a| a == "--formants").unwrap();
        let mut r = String::new();
        for f in &args[i + 1..] {
            let Ok(x) = eval::load_speech(std::path::Path::new(f)) else { continue };
            let (f1, f2, f3) = dsp::analysis::formant_medians(&x, 48_000.0);
            let (med, _, _) = dsp::analysis::speech_pitch(&x, 48_000.0);
            r += &format!("pitch {med:5.0} Hz  F1 {f1:5.0}  F2 {f2:5.0}  F3 {f3:5.0}   {f}\n");
        }
        println!("{r}");
        return;
    }
    // How lively the melody of each recording is: spread of its pitch in semitones
    // (standard deviation and 5-95 % range over the voiced frames): `--f0-range <files>`.
    if args.iter().any(|a| a == "--f0-range") {
        attach_console();
        let i = args.iter().position(|a| a == "--f0-range").unwrap();
        let mut r = String::new();
        for f in &args[i + 1..] {
            let Ok((x, fs)) = audio_file::load_audio(std::path::Path::new(f)) else { continue };
            let x = &x[..x.len().min((60.0 * fs) as usize)];
            let mut st: Vec<f32> = dsp::pitch::track_all(x, fs).iter().filter(|f| f.voiced).map(|f| 12.0 * f.f0.log2()).collect();
            if st.len() < 20 {
                continue;
            }
            st.sort_by(|a, b| a.partial_cmp(b).unwrap());
            let mean = st.iter().sum::<f32>() / st.len() as f32;
            let sd = (st.iter().map(|v| (v - mean) * (v - mean)).sum::<f32>() / st.len() as f32).sqrt();
            let p5 = st[st.len() / 20];
            let p95 = st[st.len() * 19 / 20];
            r += &format!("median {:5.0} Hz  sd {sd:4.2} st  range 5-95 % {:5.2} st   {f}\n", 2f32.powf(st[st.len() / 2] / 12.0), p95 - p5);
        }
        println!("{r}");
        return;
    }
    if args.iter().any(|a| a == "--dnsmos") {
        attach_console();
        let i = args.iter().position(|a| a == "--dnsmos").unwrap();
        let res = (|| -> Result<String, String> {
            let mut d = eval::Dnsmos::load()?;
            let mut r = String::new();
            for f in &args[i + 1..] {
                let (x, fs) = audio_file::load_audio(std::path::Path::new(f))?;
                let x = &x[..x.len().min((60.0 * fs) as usize)];
                let (s, b, o) = d.score(x, fs)?;
                r += &format!("SIG {s:.2}  BAK {b:.2}  OVRL {o:.2}   {f}\n");
            }
            Ok(r)
        })();
        println!("{}", res.unwrap_or_else(|e| format!("ERROR {e}")));
        return;
    }
    // Classic voice against real women saying the same sentences:
    // `--eval-classic <tts folder> <out folder> [--no-judge]`.
    if let Some(tts) = arg_value(&args, "--eval-classic") {
        attach_console();
        let i = args.iter().position(|a| a == "--eval-classic").unwrap();
        let out = args.get(i + 2).cloned().unwrap_or_else(|| "eval".into());
        let res = (|| -> Result<String, String> {
            let mut judge = if args.iter().any(|a| a == "--no-judge") { None } else { Some(eval::Judge::load()?) };
            let preset = presets::find("naturelle").ok_or("preset")?;
            // The preset as shipped (new engine), and the old engine with the same settings.
            // `--set breath=0.3,softness=0.5,formant=1.2,target=200,body=-1,air=2,expr=1.1`
            let overrides: Vec<(String, f32)> = arg_value(&args, "--set")
                .map(|s| {
                    s.split(',')
                        .filter_map(|kv| {
                            let (k, v) = kv.split_once('=')?;
                            Some((k.trim().to_string(), v.trim().parse().ok()?))
                        })
                        .collect()
                })
                .unwrap_or_default();
            let cur = |hz: f32| {
                let mut p = preset.apply(&dsp::voice::VoiceParams::default(), hz);
                p.auto_gain = false;
                for (k, v) in &overrides {
                    match k.as_str() {
                        "breath" => p.breath = *v,
                        "softness" => p.softness = *v,
                        "formant" => p.formant_ratio = *v,
                        "target" => p.pitch_semitones = presets::semitones_for(hz, *v),
                        "body" => p.body_db = *v,
                        "air" => p.brightness_db = *v,
                        "expr" => p.expressiveness = *v,
                        "lo" => p.band_lo = *v,
                        "hi" => p.band_hi = *v,
                        _ => {}
                    }
                }
                p
            };
            let v4 = |hz: f32| dsp::voice::VoiceParams { vocoder: false, formant_ratio: 1.22, breath: 0.45, softness: 0.70, ..cur(hz) };
            let voc = |hz: f32| dsp::voice::VoiceParams { vocoder: true, female_match: true, ..cur(hz) };
            let standard = |hz: f32| dsp::voice::VoiceParams { vocoder: false, env_warp: true, ..cur(hz) };
            let grains = |hz: f32| dsp::voice::VoiceParams { vocoder: false, env_warp: false, ..cur(hz) };
            let no_breath = |hz: f32| dsp::voice::VoiceParams { breath: 0.0, ..v4(hz) };
            let no_tone = |hz: f32| dsp::voice::VoiceParams { breath: 0.0, softness: 0.0, body_db: 0.0, brightness_db: 0.0, ..v4(hz) };
            let pitch_only = |hz: f32| dsp::voice::VoiceParams { formant_ratio: 1.0, ..no_tone(hz) };
            let formant_only = |hz: f32| dsp::voice::VoiceParams { pitch_semitones: 0.0, expressiveness: 1.0, ..no_tone(hz) };
            let nothing = |hz: f32| dsp::voice::VoiceParams { pitch_semitones: 0.0, expressiveness: 1.0, formant_ratio: 1.0, ..no_tone(hz) };
            let variants: Vec<eval::Variant> = if args.iter().any(|a| a == "--diag") {
                vec![
                    ("classique v4 (PSOLA)", &v4),
                    ("v4 sans souffle", &no_breath),
                    ("v4 sans souffle ni ton", &no_tone),
                    ("hauteur seule", &pitch_only),
                    ("timbre seul", &formant_only),
                    ("chaine sans changement", &nothing),
                ]
            } else {
                if args.iter().any(|a| a == "--only-new") {
                    vec![("standard", &standard)]
                } else {
                    vec![("standard (PSOLA + filtre)", &standard), ("vocodeur (v6)", &voc), ("ancien (grains)", &grains)]
                }
            };
            // `--pairs bdl:slt,rms:clb --pairs-dir shots/arctic`: real men and real women
            // saying the same sentences (folders or files under the pairs folder).
            let (r, _) = if let Some(spec) = arg_value(&args, "--pairs") {
                let dir = std::path::PathBuf::from(arg_value(&args, "--pairs-dir").unwrap_or_else(|| tts.clone()));
                let pairs: Vec<(String, std::path::PathBuf, String, std::path::PathBuf)> = spec
                    .split(',')
                    .filter_map(|p| p.split_once(':'))
                    .map(|(m, f)| (m.to_string(), dir.join(m), f.to_string(), dir.join(f)))
                    .collect();
                eval::run_pairs(&pairs, std::path::Path::new(&out), &variants, &mut judge)?
            } else {
                eval::run(std::path::Path::new(&tts), std::path::Path::new(&out), &variants, &mut judge)?
            };
            Ok(r)
        })();
        println!("{}", res.unwrap_or_else(|e| format!("ERROR {e}")));
        return;
    }
    // Make an AI voice from a recording into a folder: `--ai-create-voice <src> <name> <folder>`.
    if let Some(src) = arg_value(&args, "--ai-create-voice") {
        attach_console();
        let i = args.iter().position(|a| a == "--ai-create-voice").unwrap();
        let name = args.get(i + 2).cloned().unwrap_or_else(|| "Test".into());
        let dest = args.get(i + 3).cloned().unwrap_or_else(|| "voices".into());
        let t0 = std::time::Instant::now();
        let res = (|| -> Result<String, String> {
            let dir = ai::models_dir().ok_or("models not found")?;
            let mut last = 0.0f32;
            let v = ai_live::create_voice(&dir, std::path::Path::new(&src), &name, std::path::Path::new(&dest), |f| last = f)?;
            Ok(format!(
                "voice {:?} ({}) {:.1} min in {:.1} s, progress {last}; listed: {:?}",
                v.name,
                v.path.display(),
                v.minutes,
                t0.elapsed().as_secs_f32(),
                ai_live::list_voices(Some(&dir)).iter().map(|v| v.name.clone()).collect::<Vec<_>>()
            ))
        })();
        println!("{}", res.unwrap_or_else(|e| format!("ERROR {e}")));
        return;
    }
    // Measurements of one recording (pitch, H1-H2, spectrogram next to it).
    if let Some(src) = arg_value(&args, "--analyze") {
        attach_console();
        let res = (|| -> Result<String, String> {
            let p = std::path::Path::new(&src);
            let (x, fs) = audio_file::load_audio(p)?;
            let (med, p10, p90) = dsp::analysis::speech_pitch(&x, fs);
            let png = p.with_extension("png");
            dsp::analysis::spectrogram_png(&x, fs, 5000.0, &png)?;
            Ok(format!(
                "{}: {:.1} s at {} Hz | pitch median {med:.1} Hz (p10 {p10:.1}, p90 {p90:.1}) | H1-H2 {:+.1} dB | clicks {} | spectrogram {}",
                src,
                x.len() as f32 / fs,
                fs,
                dsp::analysis::speech_h1h2(&x, fs),
                dsp::analysis::click_count(&x, fs),
                png.display()
            ))
        })();
        println!("{}", res.unwrap_or_else(|e| format!("ERROR {e}")));
        return;
    }
    if let Some(src) = arg_value(&args, "--ai-convert") {
        attach_console();
        let i = args.iter().position(|a| a == "--ai-convert").unwrap();
        let out = args.get(i + 2).cloned().unwrap_or_else(|| "converted.wav".into());
        let voice = args.get(i + 3).cloned().unwrap_or_else(|| "voice.bin".into());
        let res = (|| -> Result<String, String> {
            let dir = ai::models_dir().ok_or("models not found")?;
            let t0 = std::time::Instant::now();
            let mut models = ai::Models::load(&dir, !args.iter().any(|a| a == "--cpu"))?;
            let set = ai::MatchingSet::load(std::path::Path::new(&voice))?;
            let t_load = t0.elapsed().as_secs_f32();
            let (x, fs) = audio_file::load_audio(std::path::Path::new(&src))?;
            let t1 = std::time::Instant::now();
            let y = ai::convert_offline(&mut models, &set, &x, fs)?;
            let t_conv = t1.elapsed().as_secs_f32();
            audio_file::save_wav(std::path::Path::new(&out), &y, ai::SR)?;
            Ok(format!(
                "loaded in {t_load:.1} s ({} reference frames); converted {:.1} s of audio in {t_conv:.2} s ({:.0}% of real time)",
                set.frames,
                x.len() as f32 / fs,
                t_conv / (x.len() as f32 / fs) * 100.0
            ))
        })();
        println!("{}", res.unwrap_or_else(|e| format!("ERROR {e}")));
        return;
    }

    // The live neural voice on a recording at real-time pace, without devices:
    // `--rvc-live-sim <in> <out.wav> <speaker> [target Hz] [delay choice 0/1/2] [calibrated Hz]`.
    if let Some(src) = arg_value(&args, "--rvc-live-sim") {
        attach_console();
        let i = args.iter().position(|a| a == "--rvc-live-sim").unwrap();
        let res = (|| -> Result<String, String> {
            let out = args.get(i + 2).ok_or("output path")?;
            let sid: i64 = args.get(i + 3).and_then(|v| v.parse().ok()).ok_or("speaker")?;
            let target: f32 = args.get(i + 4).and_then(|v| v.parse().ok()).unwrap_or(200.0);
            let choice: u8 = args.get(i + 5).and_then(|v| v.parse().ok()).unwrap_or(1);
            let center: f32 = args.get(i + 6).and_then(|v| v.parse().ok()).unwrap_or(0.0);
            let x = eval::load_speech(std::path::Path::new(&src))?;
            let dir = rvc::models_dir().ok_or("RVC models not found")?;
            let t0 = std::time::Instant::now();
            let m = rvc::load_live(&dir)?;
            let load_s = t0.elapsed().as_secs_f32();
            let slot: rvc::RvcSlot = std::sync::Arc::new(std::sync::Mutex::new(Some(rvc::RvcRuntime { rvc: m })));
            let shape = rvc::shape_for(choice);
            let live = audio::RvcLive { slot, shape, sid, target_hz: target, center_hz: center };
            let p = dsp::voice::VoiceParams { auto_gain: true, ..dsp::voice::VoiceParams::default() };
            let sim = audio::simulate_rvc(&x, eval::FS as u32, live, p)?;
            // Remove the engine's delay so the output lines up with the input.
            let d = (sim.delay_ms / 1000.0 * eval::FS) as usize;
            let y: Vec<f32> = sim.output.iter().skip(d).take(x.len()).copied().collect();
            audio_file::save_wav(std::path::Path::new(out), &y, eval::FS)?;
            let (om, p10, p90) = dsp::analysis::speech_pitch(&y, eval::FS);
            let q = match eval::Dnsmos::load() {
                Ok(mut dn) => {
                    let (s, b, o) = dn.score(&y[..y.len().min((30.0 * eval::FS) as usize)], eval::FS)?;
                    format!("SIG {s:.2} BAK {b:.2} OVRL {o:.2}")
                }
                Err(_) => String::new(),
            };
            Ok(format!(
                "live neural voice (step {} ms, look-ahead {} ms, crossfade {} ms): loaded in {load_s:.1} s; delay {:.0} ms + output buffers; late pieces {}; slowest step {:.1} ms; pitch {om:.0} Hz (p10 {p10:.0}, p90 {p90:.0}); clicks {}; {q}",
                shape.step * 10,
                shape.look * 10,
                shape.xfade * 10,
                sim.delay_ms,
                sim.late,
                sim.worst_step_ms,
                dsp::analysis::click_count(&y, eval::FS)
            ))
        })();
        println!("{}", res.unwrap_or_else(|e| format!("ERROR {e}")));
        return;
    }
    // One recording through the RVC voice: `--rvc-file <in> <out.wav> <speaker> [target Hz]`.
    if let Some(src) = arg_value(&args, "--rvc-file") {
        attach_console();
        let i = args.iter().position(|a| a == "--rvc-file").unwrap();
        let res = (|| -> Result<String, String> {
            let out = args.get(i + 2).ok_or("output path")?;
            let sid: i64 = args.get(i + 3).and_then(|v| v.parse().ok()).ok_or("speaker")?;
            let target: f32 = args.get(i + 4).and_then(|v| v.parse().ok()).unwrap_or(200.0);
            let x = eval::load_speech(std::path::Path::new(&src))?;
            let (med, _, _) = dsp::analysis::speech_pitch(&x, eval::FS);
            let dir = rvc::models_dir().ok_or("RVC models not found")?;
            let t0 = std::time::Instant::now();
            let mut m = rvc::Rvc::load(&dir, 600, 600, true, None)?;
            let t1 = std::time::Instant::now();
            let y = m.convert(&x, sid, target / med.max(50.0), 7)?;
            let t2 = std::time::Instant::now();
            audio_file::save_wav(std::path::Path::new(out), &y, eval::FS)?;
            let (om, p10, p90) = dsp::analysis::speech_pitch(&y, eval::FS);
            let f0 = rvc::f0_frames(&x, x.len() / rvc::HOP_OUT);
            let voiced = f0.iter().filter(|&&f| f > 0.0).count();
            let tracked = dsp::pitch::track_all(&x, eval::FS);
            if std::env::var("RVC_DEBUG").is_ok() {
                for f in tracked.iter().filter(|f| f.voiced).take(5) {
                    println!("tracked voiced frame: time {:.1} f0 {:.1}", f.time, f.f0);
                }
                println!("f0 frames 100..110: {:?}", &f0[100.min(f0.len())..110.min(f0.len())]);
            }
            Ok(format!(
                "input pitch frames: {voiced} of {} voiced at 100/s (tracker: {} of {} voiced, last at {:.2} s); {:?}: loaded in {:.1} s, converted {:.1} s of speech in {:.1} s; pitch {med:.0} -> {om:.0} Hz (p10 {p10:.0}, p90 {p90:.0})",
                f0.len(),
                tracked.iter().filter(|f| f.voiced).count(),
                tracked.len(),
                tracked.iter().filter(|f| f.voiced).last().map(|f| f.time / eval::FS as f64).unwrap_or(0.0),
                m.device,
                (t1 - t0).as_secs_f32(),
                x.len() as f32 / eval::FS,
                (t2 - t1).as_secs_f32()
            ))
        })();
        println!("{}", res.unwrap_or_else(|e| format!("ERROR {e}")));
        return;
    }
    // Which classic-voice settings sound the most natural, on real men against real women:
    // `--tune-natural shots/arctic [--grid "breath=0,0.3;softness=0.3,0.6"] [--oat]
    // [--set k=v,...] [--secs 30] [--noisy] [--ref-default] [--identity] [--out report.txt]`.
    if let Some(dir) = arg_value(&args, "--tune-natural") {
        attach_console();
        let grid = arg_value(&args, "--grid").unwrap_or_default();
        let cands = tune_real::candidates(&grid, args.iter().any(|a| a == "--oat"));
        let opt = tune_real::Options {
            secs: arg_value(&args, "--secs").and_then(|v| v.parse().ok()).unwrap_or(30.0),
            noisy: args.iter().any(|a| a == "--noisy"),
            ref_default: args.iter().any(|a| a == "--ref-default"),
            identity: args.iter().any(|a| a == "--identity"),
            rvc: if grid.contains("rvc") {
                let t = arg_value(&args, "--rvc-t").and_then(|v| v.parse().ok()).unwrap_or(600);
                let r = arg_value(&args, "--rvc-r").and_then(|v| v.parse().ok()).unwrap_or(t);
                match rvc::models_dir().ok_or("RVC models not found".to_string()).and_then(|d| rvc::Rvc::load(&d, t, r, true, None)) {
                    Ok(m) => Some(std::sync::Mutex::new(m)),
                    Err(e) => {
                        println!("ERROR RVC: {e}");
                        return;
                    }
                }
            } else {
                None
            },
            rvc_target: arg_value(&args, "--rvc-target").and_then(|v| v.parse().ok()).unwrap_or(200.0),
            echo: args.iter().any(|a| a == "--echo"),
            base: arg_value(&args, "--set").map(|s| tune_real::parse_set(&s)).unwrap_or_default(),
        };
        let r = tune_real::run(std::path::Path::new(&dir), &cands, &opt).unwrap_or_else(|e| format!("ERROR {e}"));
        if let Some(out) = arg_value(&args, "--out") {
            let _ = std::fs::write(out, &r);
        }
        println!("{r}");
        return;
    }

    if let Some(dir) = arg_value(&args, "--tune") {
        attach_console();
        let i = args.iter().position(|a| a == "--tune").unwrap();
        let out = args.get(i + 2).cloned().unwrap_or_else(|| "tune".into());
        match compare::tune(std::path::Path::new(&dir), std::path::Path::new(&out)) {
            Ok(r) => println!("{r}"),
            Err(e) => eprintln!("{e}"),
        }
        return;
    }

    if let Some(male) = arg_value(&args, "--compare") {
        attach_console();
        let i = args.iter().position(|a| a == "--compare").unwrap();
        let female = args.get(i + 2).cloned().unwrap_or_default();
        let out = args.get(i + 3).cloned().unwrap_or_else(|| "compare".into());
        match compare::run(std::path::Path::new(&male), std::path::Path::new(&female), std::path::Path::new(&out)) {
            Ok(r) => println!("{r}"),
            Err(e) => eprintln!("{e}"),
        }
        return;
    }

    if let Some(dir) = arg_value(&args, "--marksdebug") {
        attach_console();
        match selftest::marks_debug(std::path::Path::new(&dir)) {
            Ok(r) => println!("{r}"),
            Err(e) => eprintln!("{e}"),
        }
        return;
    }

    if let Some(dir) = arg_value(&args, "--pitchdebug") {
        attach_console();
        match selftest::pitch_debug(std::path::Path::new(&dir)) {
            Ok(r) => println!("{r}"),
            Err(e) => eprintln!("{e}"),
        }
        return;
    }

    if let Some(dir) = arg_value(&args, "--selftest") {
        attach_console();
        match selftest::run(std::path::Path::new(&dir)) {
            Ok(report) => println!("{report}"),
            Err(e) => {
                eprintln!("self-test failed: {e}");
                std::process::exit(1);
            }
        }
        return;
    }

    if args.iter().any(|a| a == "--list-devices") {
        attach_console();
        let mut text = String::from("Micros :\n");
        for d in audio::list_inputs() {
            text.push_str(&format!("  {}{}\n", d.name, if d.is_default { "  (par défaut)" } else { "" }));
        }
        text.push_str("Sorties :\n");
        for d in audio::list_outputs() {
            let tag = if audio::is_virtual_cable(&d.name) { "  [micro virtuel]" } else { "" };
            text.push_str(&format!("  {}{}{}\n", d.name, if d.is_default { "  (par défaut)" } else { "" }, tag));
        }
        println!("{text}");
        if let Some(out) = arg_value(&args, "--list-devices") {
            if !out.starts_with("--") {
                let _ = std::fs::write(out, &text);
            }
        }
        return;
    }

    // Checks the saved devices: lists them with their ids, listens to every microphone for
    // one second (levels only, nothing kept) and opens the chosen outputs with silence.
    if let Some(out) = arg_value(&args, "--diagnose") {
        attach_console();
        let s = settings::Settings::load();
        let mut text = String::new();
        text.push_str(&format!(
            "saved: input={:?}\n       output={:?}\n       monitor={:?} (enabled {})\n\n",
            s.input_id, s.output_id, s.monitor_id, s.monitor_enabled
        ));
        text.push_str("INPUTS (1 s each):\n");
        for d in audio::list_inputs() {
            let mark = if Some(&d.id) == s.input_id.as_ref() { " <== chosen" } else { "" };
            let skip = d.name.to_lowercase().contains("hands-free") && Some(&d.id) != s.input_id.as_ref();
            let r = if skip { Err("skipped (Bluetooth hands-free: opening it switches the earbuds to call mode)".to_string()) } else { audio::probe_input(Some(&d.id), 1.5) };
            let r = match r {
                Ok(p) => format!(
                    "{} Hz {}ch {} | callbacks {} samples {} | peak {:.1} dBFS rms {:.1} dBFS | zeros {:.0}% | ch rms {:.1} / {:.1} dBFS corr {:+.2}",
                    p.rate,
                    p.channels,
                    p.format,
                    p.callbacks,
                    p.samples,
                    20.0 * p.peak.max(1e-9).log10(),
                    20.0 * p.rms.max(1e-9).log10(),
                    p.zero_fraction * 100.0,
                    20.0 * p.ch_rms[0].max(1e-9).log10(),
                    20.0 * p.ch_rms[1].max(1e-9).log10(),
                    p.ch_corr
                ),
                Err(e) => format!("ERROR {e}"),
            };
            text.push_str(&format!("  [{}]{}{}\n     id {}\n     {}\n", d.name, if d.is_default { " (default)" } else { "" }, mark, d.id, r));
        }
        text.push_str("\nOUTPUTS:\n");
        for d in audio::list_outputs() {
            let mut marks = String::new();
            if Some(&d.id) == s.output_id.as_ref() || (s.output_id.is_none() && d.is_default) {
                marks.push_str(" <== main output");
            }
            if Some(&d.id) == s.monitor_id.as_ref() {
                marks.push_str(" <== monitor");
            }
            text.push_str(&format!("  [{}]{}{}\n     id {}\n", d.name, if d.is_default { " (default)" } else { "" }, marks, d.id));
        }
        text.push_str(&format!("\nopen main output: {:?}\n", audio::probe_output(s.output_id.as_deref())));
        if s.monitor_enabled {
            text.push_str(&format!("open monitor    : {:?}\n", audio::probe_output(s.monitor_id.as_deref())));
        }
        println!("{text}");
        let _ = std::fs::write(out, &text);
        return;
    }

    // Opens the real audio devices for a few seconds and reports what the live engine did
    // (e.g. `--live-test 4 --in "CABLE Output" --out "CABLE Input"` stays silent).
    if let Some(secs) = arg_value(&args, "--live-test") {
        attach_console();
        let secs: f32 = secs.parse().unwrap_or(4.0);
        let pick = |list: Vec<audio::DeviceInfo>, m: Option<String>| {
            m.and_then(|m| list.into_iter().find(|d| d.name.to_lowercase().contains(&m.to_lowercase())).map(|d| d.id))
        };
        // `--ai` runs the AI voice (networks on the graphics card) instead of the classic one.
        let ai = if args.iter().any(|a| a == "--ai") {
            let slot: ai_live::AiSlot = std::sync::Arc::new(std::sync::Mutex::new(None));
            let loaded = (|| -> Result<(), String> {
                let dir = ai::models_dir().ok_or("models not found")?;
                let models = ai_live::load_live_models(&dir)?;
                let set = ai::MatchingSet::load(&dir.join("voices").join("siwis").join("voice.bin"))?;
                *slot.lock().unwrap() = Some(ai_live::AiRuntime { models, set: std::sync::Arc::new(set), voice_id: "siwis".into() });
                Ok(())
            })();
            if let Err(e) = loaded {
                println!("ERREUR IA : {e}");
                return;
            }
            Some((slot, ai_live::shape_for(1)))
        } else {
            None
        };
        let cfg = audio::EngineConfig {
            input_id: pick(audio::list_inputs(), arg_value(&args, "--in")),
            output_id: pick(audio::list_outputs(), arg_value(&args, "--out")),
            monitor_id: None,
            monitor_enabled: false,
            buffer_ms: if ai.is_some() { 62.0 } else { 22.0 },
            initial_gain_db: 0.0,
            ai,
            rvc: None,
        };
        let shared = std::sync::Arc::new(audio::SharedParams::new(dsp::voice::VoiceParams::default()));
        let report = match audio::Engine::start(&cfg, shared) {
            Ok(mut e) => {
                let t0 = std::time::Instant::now();
                let (mut frames, mut voiced) = (0usize, 0usize);
                while t0.elapsed().as_secs_f32() < secs {
                    while let Ok(f) = e.frames.pop() {
                        frames += 1;
                        voiced += f.voiced as usize;
                    }
                    std::thread::sleep(std::time::Duration::from_millis(50));
                }
                let t = &e.telemetry;
                format!(
                    "input : {}\noutput: {}\nrate  : {} Hz, estimated delay {:.0} ms\npitch frames in {secs} s: {frames} ({voiced} voiced)\nunderruns: {}, overruns: {}\nmic callbacks: {}, silent microphone detected: {}, auto gain {:+.1} dB\nglitches reported by Windows: {}, voice stopped: {}, any sound from the mic: {}\nerror : {:?}\n",
                    e.info.input_name,
                    e.info.output_name,
                    e.info.sample_rate,
                    e.info.latency_ms,
                    t.underruns.load(std::sync::atomic::Ordering::Relaxed),
                    t.overruns.load(std::sync::atomic::Ordering::Relaxed),
                    t.callbacks.load(std::sync::atomic::Ordering::Relaxed),
                    t.input_dead.load(std::sync::atomic::Ordering::Relaxed),
                    t.agc_db.load(),
                    t.glitches.load(std::sync::atomic::Ordering::Relaxed),
                    t.failed.load(std::sync::atomic::Ordering::Relaxed),
                    t.ever_sound.load(std::sync::atomic::Ordering::Relaxed),
                    t.error.lock().ok().and_then(|g| g.clone())
                ) + &format!(
                    "AI step {:.1} ms, AI pieces late: {}\n",
                    t.ai_step_ms.load(),
                    t.ai_late.load(std::sync::atomic::Ordering::Relaxed)
                )
            }
            Err(msg) => format!("ERREUR : {msg}\n"),
        };
        println!("{report}");
        if let Some(out) = arg_value(&args, "--report") {
            let _ = std::fs::write(out, &report);
        }
        return;
    }

    // Plays a quiet one-second synthetic vowel into "CABLE Input" and listens on "CABLE Output"
    // (what Discord records), to check the virtual cable carries sound on this computer.
    if let Some(out) = arg_value(&args, "--cable-test") {
        attach_console();
        let outs = audio::list_outputs();
        let ins = audio::list_inputs();
        let cable_in = outs.iter().find(|d| d.name.to_lowercase().starts_with("cable input")).map(|d| d.id.clone());
        let cable_out = ins.iter().find(|d| d.name.to_lowercase().starts_with("cable output")).map(|d| d.id.clone());
        let text = match (cable_in, cable_out) {
            (Some(ci), Some(co)) => {
                let mut vowel = dsp::synth::steady_vowel(48_000.0, 200.0, dsp::synth::MALE_A, 1.0);
                for v in vowel.iter_mut() {
                    *v *= 0.06; // about -30 dBFS peak
                }
                let player = audio::Player::play(Some(&ci), std::sync::Arc::new(vowel), 48_000.0);
                let probe = audio::probe_input(Some(&co), 1.3);
                drop(player);
                match probe {
                    Ok(p) => format!(
                        "CABLE Input -> CABLE Output: peak {:.1} dBFS, rms {:.1} dBFS, {} Hz, callbacks {}\nresult: {}\n",
                        20.0 * p.peak.max(1e-9).log10(),
                        20.0 * p.rms.max(1e-9).log10(),
                        p.rate,
                        p.callbacks,
                        if p.peak > 0.006 { "the cable carries sound" } else { "nothing arrived" }
                    ),
                    Err(e) => format!("cannot listen to CABLE Output: {e}\n"),
                }
            }
            _ => "VB-CABLE not found\n".to_string(),
        };
        println!("{text}");
        let _ = std::fs::write(out, &text);
        return;
    }

    // Which microphones really pick up sound (what the window uses to replace a silent one).
    if let Some(out) = arg_value(&args, "--find-mics") {
        attach_console();
        let mut text = String::from("Live microphones (loudest first):\n");
        for m in audio::find_live_mics(None) {
            text.push_str(&format!("  {}  (rms {:.1} dBFS)\n", m.name, 20.0 * m.rms.max(1e-9).log10()));
        }
        println!("{text}");
        let _ = std::fs::write(out, &text);
        return;
    }

    if let Some(input) = arg_value(&args, "--process") {
        attach_console();
        let output = args.iter().position(|a| a == "--process").and_then(|i| args.get(i + 2).cloned()).unwrap_or_else(|| "voix-feminine.wav".into());
        let preset = arg_value(&args, "--preset").unwrap_or_else(|| "naturelle".into());
        let p = presets::find(&preset).unwrap_or(&presets::PRESETS[0]).apply(&dsp::voice::VoiceParams::default(), 0.0);
        match audio_file::load_audio(std::path::Path::new(&input)) {
            Ok((s, fs)) => {
                let out = dsp::voice::process_offline(&s, fs, &p, |_| true).unwrap_or_default();
                match audio_file::save_wav(std::path::Path::new(&output), &out, fs) {
                    Ok(()) => println!("OK: {output}"),
                    Err(e) => eprintln!("{e}"),
                }
            }
            Err(e) => eprintln!("{e}"),
        }
        return;
    }

    let screenshot = arg_value(&args, "--screenshot").map(PathBuf::from);

    // Safety net: a check run must never hang.
    if screenshot.is_some() {
        std::thread::spawn(|| {
            std::thread::sleep(std::time::Duration::from_secs(90));
            eprintln!("screenshot timed out");
            std::process::exit(2);
        });
    }

    let mut viewport = egui::ViewportBuilder::default()
        .with_title("VoixElle — modificateur de voix féminine")
        .with_inner_size([1180.0, 790.0])
        .with_min_inner_size([940.0, 640.0])
        .with_icon(icon());
    if screenshot.is_some() {
        viewport = viewport.with_active(false);
        #[cfg(target_os = "windows")]
        {
            viewport = viewport.with_window_level(egui::WindowLevel::AlwaysOnBottom);
        }
    }

    #[allow(unused_mut)]
    let mut options = eframe::NativeOptions { viewport, centered: true, ..Default::default() };

    #[cfg(target_os = "macos")]
    if screenshot.is_some() {
        options.event_loop_builder = Some(Box::new(|builder| {
            use winit::platform::macos::EventLoopBuilderExtMacOS;
            builder.with_activate_ignoring_other_apps(false);
        }));
    }

    let tab = arg_value(&args, "--tab").unwrap_or_else(|| "live".into());
    let job = screenshot.map(|p| {
        let mut j = app::ScreenshotJob::new(p);
        j.tab = tab;
        j.cable_demo = args.iter().any(|a| a == "--cable-demo");
        j.classic = args.iter().any(|a| a == "--classic");
        j.advanced = args.iter().any(|a| a == "--advanced");
        j
    });
    let result = eframe::run_native(
        "VoixElle",
        options,
        Box::new(move |cc| Ok(Box::new(app::VoixElleApp::new(cc, job)))),
    );
    if let Err(e) = result {
        eprintln!("VoixElle n'a pas pu démarrer : {e}");
        std::process::exit(1);
    }
}

/// A voice as a laptop microphone hears it across a room: the direct sound plus a diffuse
/// tail decaying by 60 dB in `rt60` seconds, `drr_db` dB under the direct sound (FFT
/// convolution; the level of the direct sound is kept).
pub(crate) fn add_room_echo(x: &[f32], fs: f32, rt60: f32, drr_db: f32) -> Vec<f32> {
    use rustfft::{num_complex::Complex32, FftPlanner};
    let len = (rt60 * 1.2 * fs) as usize;
    let mut h = vec![0.0f32; len];
    h[0] = 1.0;
    let mut seed = 4242u32;
    let start = (0.003 * fs) as usize;
    let mut tail = 0.0f64;
    for (n, v) in h.iter_mut().enumerate().skip(start) {
        seed = seed.wrapping_mul(1664525).wrapping_add(1013904223);
        let w = (seed >> 8) as f32 / (1u32 << 24) as f32 - 0.5;
        *v = w * (-6.908 * n as f32 / (rt60 * fs)).exp();
        tail += (*v as f64) * (*v as f64);
    }
    let gain = (10f64.powf(-drr_db as f64 / 10.0) / tail.max(1e-12)).sqrt() as f32;
    for v in h.iter_mut().skip(start) {
        *v *= gain;
    }
    let n = (x.len() + len).next_power_of_two();
    let mut planner = FftPlanner::<f32>::new();
    let fwd = planner.plan_fft_forward(n);
    let inv = planner.plan_fft_inverse(n);
    let mut a: Vec<Complex32> = (0..n).map(|i| Complex32::new(x.get(i).copied().unwrap_or(0.0), 0.0)).collect();
    let mut b: Vec<Complex32> = (0..n).map(|i| Complex32::new(h.get(i).copied().unwrap_or(0.0), 0.0)).collect();
    fwd.process(&mut a);
    fwd.process(&mut b);
    for (p, q) in a.iter_mut().zip(b.iter()) {
        *p *= *q;
    }
    inv.process(&mut a);
    a.iter().take(x.len()).map(|c| c.re / n as f32).collect()
}
