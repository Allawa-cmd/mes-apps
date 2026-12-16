//! `--selftest <folder>`: synthesise a male test voice, run it through the voice chain
//! and measure what comes out (pitch, formants, loudness, clicks, streaming safety,
//! speed). Writes WAV files, spectrogram pictures and report.txt into the folder.

use std::fmt::Write as _;
use std::path::Path;
use std::time::Instant;

use crate::audio_file::save_wav;
use crate::dsp::analysis;
use crate::dsp::synth;
use crate::dsp::voice::{process_offline, VoiceChain, VoiceParams};
use crate::presets;

fn chain_with_blocks(signal: &[f32], fs: f32, p: &VoiceParams, block: usize) -> Vec<f32> {
    chain_with_blocks_late(signal, fs, p, block).0
}

/// Run the live chain with a given block size; also returns how many grain samples came late.
fn chain_with_blocks_late(signal: &[f32], fs: f32, p: &VoiceParams, block: usize) -> (Vec<f32>, u64) {
    let mut chain = VoiceChain::new(fs);
    let mut out = vec![0.0f32; signal.len()];
    let mut pos = 0;
    while pos < signal.len() {
        let n = block.min(signal.len() - pos);
        chain.process(&signal[pos..pos + n], &mut out[pos..pos + n], p);
        pos += n;
    }
    (out, chain.late_samples())
}

pub fn run(dir: &Path) -> Result<String, String> {
    std::fs::create_dir_all(dir).map_err(|e| e.to_string())?;
    let mut r = String::new();
    let fs = 48_000.0f32;
    let preset = presets::find("naturelle").unwrap();
    // The voice transformation itself is measured with the automatic mic gain off;
    // test [8] checks the gain on a quiet microphone.
    let mut p = preset.apply(&VoiceParams::default(), 0.0);
    p.auto_gain = false;
    let _ = writeln!(r, "VoixElle self-test  (fs = {fs} Hz)");
    let _ = writeln!(
        r,
        "Preset '{}': pitch {:+.1} st (x{:.3}), formants x{:.2}, breath {:.2}, expressiveness {:.2}",
        preset.name,
        p.pitch_semitones,
        2f32.powf(p.pitch_semitones / 12.0),
        p.formant_ratio,
        p.breath,
        p.expressiveness
    );

    // 1. Steady male /a/ at 115 Hz, expressiveness off for an exact pitch target.
    let mut ps = p;
    ps.expressiveness = 1.0;
    let f0_male = 115.0;
    let vin = synth::steady_vowel(fs, f0_male, synth::MALE_A, 1.6);
    let vout = process_offline(&vin, fs, &ps, |_| true).unwrap();
    let (f_in, v_in) = analysis::pitch_stats(&vin, fs, 0.4, 1.5);
    let (f_out, v_out) = analysis::pitch_stats(&vout, fs, 0.4, 1.5);
    let expected = f0_male * 2f32.powf(ps.pitch_semitones / 12.0);
    let _ = writeln!(r, "\n[1] Steady vowel /a/ (male, {f0_male} Hz)");
    let _ = writeln!(r, "  pitch in : {f_in:.1} Hz (voiced {:.0}%)", v_in * 100.0);
    let _ = writeln!(
        r,
        "  pitch out: {f_out:.1} Hz (voiced {:.0}%)  expected {expected:.1} Hz  error {:+.2}%",
        v_out * 100.0,
        (f_out / expected - 1.0) * 100.0
    );
    let fm_in = analysis::formants(&vin, fs, 0.4, 1.5);
    let fm_out = analysis::formants(&vout, fs, 0.4, 1.5);
    let _ = writeln!(r, "  formant peaks in : {:?}", fm_in.iter().map(|f| f.round() as i32).collect::<Vec<_>>());
    let _ = writeln!(r, "  formant peaks out: {:?}", fm_out.iter().map(|f| f.round() as i32).collect::<Vec<_>>());
    let scale = analysis::formant_scale(&vin, &vout, fs, 0.4, 1.5);
    let _ = writeln!(r, "  envelope scaling : x{scale:.3} (asked x{:.3})", ps.formant_ratio);
    let rin = analysis::rms(&vin, fs, 0.4, 1.5);
    let rout = analysis::rms(&vout, fs, 0.4, 1.5);
    let _ = writeln!(r, "  loudness out/in  : {:+.1} dB", 20.0 * (rout / rin.max(1e-9)).log10());
    let _ = writeln!(r, "  clicks in/out    : {} / {}", analysis::click_count(&vin, fs), analysis::click_count(&vout, fs));
    save_wav(&dir.join("vowel_in.wav"), &vin, fs)?;
    save_wav(&dir.join("vowel_out.wav"), &vout, fs)?;

    // 2. Formants alone (no pitch change) and pitch alone (no formant change).
    let mut pf = ps;
    pf.pitch_semitones = 0.0;
    pf.breath = 0.0;
    let out_f = process_offline(&vin, fs, &pf, |_| true).unwrap();
    let _ = writeln!(
        r,
        "\n[2] Formants only: pitch out {:.1} Hz, envelope scaling x{:.3}",
        analysis::pitch_stats(&out_f, fs, 0.4, 1.5).0,
        analysis::formant_scale(&vin, &out_f, fs, 0.4, 1.5)
    );
    let mut pp = ps;
    pp.formant_ratio = 1.0;
    pp.breath = 0.0;
    let out_p = process_offline(&vin, fs, &pp, |_| true).unwrap();
    let _ = writeln!(
        r,
        "    Pitch only   : pitch out {:.1} Hz, envelope scaling x{:.3} (should stay ~1)",
        analysis::pitch_stats(&out_p, fs, 0.4, 1.5).0,
        analysis::formant_scale(&vin, &out_p, fs, 0.4, 1.5)
    );
    let mut pboth = ps;
    pboth.breath = 0.0;
    pboth.softness = 0.0;
    pboth.brightness_db = 0.0;
    let out_b = process_offline(&vin, fs, &pboth, |_| true).unwrap();
    let _ = writeln!(
        r,
        "    Both, no tone shaping: pitch out {:.1} Hz, envelope scaling x{:.3}, peaks {:?}",
        analysis::pitch_stats(&out_b, fs, 0.4, 1.5).0,
        analysis::formant_scale(&vin, &out_b, fs, 0.4, 1.5),
        analysis::formants(&out_b, fs, 0.4, 1.5).iter().map(|f| f.round() as i32).collect::<Vec<_>>()
    );

    // 3. A phrase with pitch movement, a fricative and pauses (full preset).
    let pin = synth::male_phrase(fs);
    let pout = process_offline(&pin, fs, &p, |_| true).unwrap();
    let _ = writeln!(r, "\n[3] Phrase ({:.2} s)", pin.len() as f32 / fs);
    let tr_in = analysis::pitch_track(&pin, fs);
    let tr_out = analysis::pitch_track(&pout, fs);
    for t in [0.5f32, 0.75, 1.2, 1.45, 1.9, 2.3] {
        let pick = |tr: &[(f32, f32)]| tr.iter().min_by(|a, b| (a.0 - t).abs().partial_cmp(&(b.0 - t).abs()).unwrap()).map(|x| x.1).unwrap_or(0.0);
        let fi = pick(&tr_in);
        let fo = pick(&tr_out);
        let _ = writeln!(r, "  t={t:.2}s  in {fi:6.1} Hz -> out {fo:6.1} Hz  ratio {:.3}", if fi > 0.0 { fo / fi } else { 0.0 });
    }
    // Which processing stage changes the 2nd vowel (diagnostic for the octave check).
    for (dn, soft) in [(false, 0.0f32), (true, 0.0), (false, 0.3), (true, 0.3)] {
        let mut pv = p;
        pv.denoise = dn;
        pv.softness = soft;
        let o = process_offline(&pin, fs, &pv, |_| true).unwrap();
        let tr = analysis::pitch_track(&o, fs);
        let pick = |t: f32| tr.iter().min_by(|a, b| (a.0 - t).abs().partial_cmp(&(b.0 - t).abs()).unwrap()).map(|x| x.1).unwrap_or(0.0);
        let _ = writeln!(r, "    variant denoise={dn} softness={soft}: out at 1.20 s {:.1} Hz, at 1.45 s {:.1} Hz", pick(1.20), pick(1.45));
    }
    let _ = writeln!(r, "  clicks in/out: {} / {}", analysis::click_count(&pin, fs), analysis::click_count(&pout, fs));
    let fr_in = analysis::rms(&pin, fs, 0.87, 0.95);
    let fr_out = analysis::rms(&pout, fs, 0.87, 0.95);
    let hf_in = analysis::band_rms(&pin, fs, 0.87, 0.95, 3000.0);
    let hf_out = analysis::band_rms(&pout, fs, 0.87, 0.95, 3000.0);
    let _ = writeln!(
        r,
        "  fricative 's': level out/in {:+.1} dB (above 3 kHz {:+.1} dB)",
        20.0 * (fr_out / fr_in.max(1e-9)).log10(),
        20.0 * (hf_out / hf_in.max(1e-9)).log10()
    );
    let v_in = analysis::band_rms(&pin, fs, 0.35, 0.8, 2000.0) / analysis::rms(&pin, fs, 0.35, 0.8).max(1e-9);
    let v_out = analysis::band_rms(&pout, fs, 0.35, 0.8, 2000.0) / analysis::rms(&pout, fs, 0.35, 0.8).max(1e-9);
    let _ = writeln!(
        r,
        "  vowel energy above 2 kHz (relative): in {:.1} dB, out {:.1} dB",
        20.0 * v_in.max(1e-9).log10(),
        20.0 * v_out.max(1e-9).log10()
    );
    let _ = writeln!(
        r,
        "  loudness out/in (whole phrase): {:+.1} dB",
        20.0 * (analysis::rms(&pout, fs, 0.0, 10.0) / analysis::rms(&pin, fs, 0.0, 10.0).max(1e-9)).log10()
    );
    save_wav(&dir.join("phrase_in.wav"), &pin, fs)?;
    save_wav(&dir.join("phrase_out.wav"), &pout, fs)?;
    analysis::spectrogram_png(&pin, fs, 5000.0, &dir.join("spectrogram_in.png"))?;
    analysis::spectrogram_png(&pout, fs, 5000.0, &dir.join("spectrogram_out.png"))?;

    // 4. Live streaming safety: any block size must give the same result.
    let (ref_out, late_ref) = chain_with_blocks_late(&pin, fs, &p, 480);
    let mut worst = 0.0f32;
    let mut late = late_ref;
    for b in [64usize, 127, 1024, 4096] {
        let (o, l) = chain_with_blocks_late(&pin, fs, &p, b);
        let d = o.iter().zip(&ref_out).fold(0.0f32, |m, (a, b)| m.max((a - b).abs()));
        worst = worst.max(d);
        late += l;
    }
    let _ = writeln!(r, "\n[4] Block-size independence (64..4096): max difference {worst:.2e}, late grain samples {late}");
    for (f0, vowel) in [(75.0f32, synth::MALE_O), (70.0, synth::MALE_U), (95.0, synth::MALE_E)] {
        let low = synth::steady_vowel(fs, f0, vowel, 1.0);
        let (lo_ref, l1) = chain_with_blocks_late(&low, fs, &p, 480);
        let (lo_b, l2) = chain_with_blocks_late(&low, fs, &p, 4096);
        let dlow = lo_b.iter().zip(&lo_ref).fold(0.0f32, |m, (a, b)| m.max((a - b).abs()));
        let _ = writeln!(
            r,
            "    Low voice ({f0} Hz): max difference {dlow:.2e}, late {}, pitch out {:.1} Hz",
            l1 + l2,
            analysis::pitch_stats(&lo_ref, fs, 0.4, 1.0).0
        );
    }

    // 5. A/B: with the effect off the original comes back (delayed).
    let mut pb = p;
    pb.active = false;
    let byp = process_offline(&pin, fs, &pb, |_| true).unwrap();
    let mut num = 0.0f64;
    let mut den_a = 0.0f64;
    let mut den_b = 0.0f64;
    for i in (fs as usize / 2)..pin.len() {
        num += pin[i] as f64 * byp[i] as f64;
        den_a += (pin[i] as f64).powi(2);
        den_b += (byp[i] as f64).powi(2);
    }
    let _ = writeln!(r, "\n[5] Original-voice switch: correlation with input {:.4}", num / (den_a * den_b).sqrt().max(1e-12));

    // 6. Speed.
    let long: Vec<f32> = pin.iter().cycle().take((fs * 20.0) as usize).copied().collect();
    let t0 = Instant::now();
    let _ = chain_with_blocks(&long, fs, &p, 480);
    let el = t0.elapsed().as_secs_f32();
    let _ = writeln!(r, "\n[6] Speed: 20 s of voice processed in {:.3} s ({:.1}% of one CPU core)", el, el / 20.0 * 100.0);
    let _ = writeln!(r, "    Processing delay: {:.1} ms", VoiceChain::new(fs).latency() as f32 / fs * 1000.0);

    // 7. Output path: the live resampler between devices with different rates / block sizes.
    let _ = writeln!(r, "\n[7] Output path (device rate conversion + drift control)");
    for (out_rate, in_block, out_block) in [(44_100u32, 480usize, 441usize), (48_000, 480, 512), (16_000, 480, 160)] {
        let (o, under) = crate::audio::simulate_output(&pout, fs as u32, out_rate, in_block, out_block);
        let ofs = out_rate as f32;
        let (f_a, _) = analysis::pitch_stats(&pout, fs, 0.4, 0.8);
        // the output is delayed by the buffer (~22 ms), negligible for these windows
        let (f_b, _) = analysis::pitch_stats(&o, ofs, 0.4, 0.8);
        let _ = writeln!(
            r,
            "  48 kHz -> {} Hz: pitch {:.1} -> {:.1} Hz, clicks {}, underruns after start {}",
            out_rate,
            f_a,
            f_b,
            analysis::click_count(&o[(0.05 * ofs) as usize..], ofs),
            under
        );
    }

    // 8. A quiet laptop microphone: the same phrase 40 dB lower, over a -66 dBFS hiss
    //    (like the Realtek microphone measured on this PC), with the default settings.
    let _ = writeln!(r, "\n[8] Quiet microphone (phrase -40 dB over -66 dBFS background noise)");
    let mut seed = 0x2545_f491u32;
    let mut hiss = || {
        seed ^= seed << 13;
        seed ^= seed >> 17;
        seed ^= seed << 5;
        (seed as f32 / u32::MAX as f32 * 2.0 - 1.0) * 0.00087
    };
    // 3 s of room noise first (the person clicks "Activer", then starts talking), then the phrase twice.
    let mut quiet: Vec<f32> = (0..(fs * 3.0) as usize).map(|_| hiss()).collect();
    for _ in 0..2 {
        quiet.extend(pin.iter().map(|v| v * 0.01 + hiss()));
    }
    let start2 = 3.0 + pin.len() as f32 / fs; // second repetition, gain settled
    let lat = VoiceChain::new(fs).latency() as f32 / fs;
    for (label, auto) in [("before this fix (no auto gain)", false), ("with auto gain (default)", true)] {
        let mut pq = preset.apply(&VoiceParams::default(), 0.0);
        pq.auto_gain = auto;
        pq.gate_db = if auto { -65.0 } else { -55.0 };
        let (o, _) = chain_with_blocks_late(&quiet, fs, &pq, 480);
        let t_a = start2 + 0.35 + lat;
        let t_b = start2 + 0.80 + lat;
        let (f_in, _) = analysis::pitch_stats(&quiet, fs, t_a - lat, t_b - lat);
        let (f_out, voiced) = analysis::pitch_stats(&o, fs, t_a, t_b);
        let rms_in = analysis::rms(&quiet, fs, t_a - lat, t_b - lat);
        let rms_out = analysis::rms(&o, fs, t_a, t_b);
        let noise_out = analysis::rms(&o, fs, 1.0, 2.8);
        let _ = writeln!(
            r,
            "  {label}: voice in {:.1} dBFS -> out {:.1} dBFS, pitch {:.1} -> {:.1} Hz (voiced {:.0}%), output during silence {:.1} dBFS",
            20.0 * rms_in.max(1e-9).log10(),
            20.0 * rms_out.max(1e-9).log10(),
            f_in,
            f_out,
            voiced * 100.0,
            20.0 * noise_out.max(1e-9).log10()
        );
    }
    let mut pq = preset.apply(&VoiceParams::default(), 0.0);
    pq.auto_gain = true;
    let (q_ref, _) = chain_with_blocks_late(&quiet, fs, &pq, 480);
    let (q_b, _) = chain_with_blocks_late(&quiet, fs, &pq, 1024);
    let dq = q_b.iter().zip(&q_ref).fold(0.0f32, |m, (a, b)| m.max((a - b).abs()));
    let _ = writeln!(r, "  block-size independence with auto gain: max difference {dq:.2e}");
    save_wav(&dir.join("quiet_in.wav"), &quiet, fs)?;
    save_wav(&dir.join("quiet_out.wav"), &q_ref, fs)?;

    // 9. Background noise reduction: the phrase over a steady hiss (gate off, so the
    //    noise between words stays audible and can be measured).
    let _ = writeln!(r, "\n[9] Background noise reduction (phrase + steady hiss at -42 dBFS, gate off)");
    let mut seed2 = 0x1357_9bdfu32;
    let noisy: Vec<f32> = pin
        .iter()
        .map(|v| {
            seed2 ^= seed2 << 13;
            seed2 ^= seed2 >> 17;
            seed2 ^= seed2 << 5;
            v + (seed2 as f32 / u32::MAX as f32 * 2.0 - 1.0) * 0.0137
        })
        .collect();
    let mut levels = Vec::new();
    for dn in [false, true] {
        let mut pn = p;
        pn.denoise = dn;
        pn.gate_db = -80.0;
        let o = process_offline(&noisy, fs, &pn, |_| true).unwrap();
        let noise = analysis::rms(&o, fs, 1.55, 1.68); // the pause between the 2nd and 3rd vowels
        let voice = analysis::rms(&o, fs, 0.35, 0.8);
        let (f, _) = analysis::pitch_stats(&o, fs, 0.35, 0.8);
        levels.push((noise, voice));
        let _ = writeln!(
            r,
            "  noise reduction {}: noise in pauses {:.1} dBFS, voice {:.1} dBFS, pitch {:.1} Hz, clicks {}",
            if dn { "on " } else { "off" },
            20.0 * noise.max(1e-9).log10(),
            20.0 * voice.max(1e-9).log10(),
            f,
            analysis::click_count(&o, fs)
        );
        if dn {
            save_wav(&dir.join("noisy_out_denoised.wav"), &o, fs)?;
        }
    }
    let _ = writeln!(
        r,
        "  -> noise {:+.1} dB, voice {:+.1} dB",
        20.0 * (levels[1].0 / levels[0].0.max(1e-9)).log10(),
        20.0 * (levels[1].1 / levels[0].1.max(1e-9)).log10()
    );
    save_wav(&dir.join("noisy_in.wav"), &noisy, fs)?;
    analysis::spectrogram_png(&noisy, fs, 8000.0, &dir.join("spectrogram_noisy_in.png"))?;
    if let Ok((den, _)) = crate::audio_file::load_audio(&dir.join("noisy_out_denoised.wav")) {
        analysis::spectrogram_png(&den, fs, 8000.0, &dir.join("spectrogram_noisy_out.png"))?;
    }

    // 10. The person's own settings: a deep 93 Hz voice, calibrated, "Femme naturelle".
    let user_hz = 93.0f32;
    let mut pu = preset.apply(&VoiceParams::default(), user_hz);
    let deep = synth::steady_vowel(fs, user_hz, synth::MALE_O, 1.4);
    let o = process_offline(&deep, fs, &pu, |_| true).unwrap();
    let expected = user_hz * 2f32.powf(pu.pitch_semitones / 12.0);
    let (fo, v) = analysis::pitch_stats(&o, fs, 0.4, 1.3);
    let _ = writeln!(
        r,
        "\n[10] Deep voice like the person's (93 Hz, calibrated): pitch {:+.1} st -> out {:.1} Hz (expected {:.1}, voiced {:.0}%), clicks {}, envelope x{:.3}",
        pu.pitch_semitones,
        fo,
        expected,
        v * 100.0,
        analysis::click_count(&o, fs),
        {
            pu.breath = 0.0;
            pu.softness = 0.0;
            pu.brightness_db = 0.0;
            pu.body_db = 0.0;
            let o2 = process_offline(&deep, fs, &pu, |_| true).unwrap();
            analysis::formant_scale(&deep, &o2, fs, 0.4, 1.3)
        }
    );

    // 11. Voice quality, first tuning vs this one, on the person's own voice pitch (95.7 Hz).
    //     Adult women: H1-H2 around +4..+8 dB (breathy); pressed voices (men, boys): about 0..+3.
    let _ = writeln!(r, "\n[11] Voice quality on a 95.7 Hz voice (vowel /a/), calibrated 'Femme naturelle'");
    let uhz = 95.7f32;
    let deep_a = synth::steady_vowel(fs, uhz, synth::MALE_A, 1.4);
    let mut v1 = VoiceParams { pitch_semitones: 13.0, formant_ratio: 1.17, breath: 0.25, expressiveness: 1.15, softness: 0.30, brightness_db: 2.0, body_db: 0.0, center_hz: uhz, ..VoiceParams::default() };
    v1.denoise = true;
    let v2 = preset.apply(&VoiceParams::default(), uhz);
    let row = |label: &str, sig: &[f32]| -> String {
        let (f0, _) = analysis::pitch_stats(sig, fs, 0.4, 1.3);
        format!(
            "  {label:<28} pitch {:6.1} Hz | H1-H2 {:+5.1} dB | 2-5 kHz vs 0.1-1 kHz {:+6.1} dB\n",
            f0,
            analysis::h1_minus_h2(sig, fs, 0.45, 1.3, f0),
            analysis::high_to_low_db(sig, fs, 0.45, 1.3)
        )
    };
    r.push_str(&row("input (male)", &deep_a));
    let o1 = process_offline(&deep_a, fs, &v1, |_| true).unwrap();
    r.push_str(&row(&format!("first tuning ({:+.1} st)", v1.pitch_semitones), &o1));
    let o2 = process_offline(&deep_a, fs, &v2, |_| true).unwrap();
    r.push_str(&row(&format!("new tuning ({:+.1} st)", v2.pitch_semitones), &o2));
    save_wav(&dir.join("deep_in.wav"), &deep_a, fs)?;
    save_wav(&dir.join("deep_out_first_tuning.wav"), &o1, fs)?;
    save_wav(&dir.join("deep_out_new_tuning.wav"), &o2, fs)?;
    for (soft, body, breath) in [(0.0f32, 0.0f32, 0.0f32), (0.55, 0.0, 0.0), (0.0, 2.5, 0.0), (0.0, 0.0, 0.4)] {
        let mut pv = v2;
        pv.softness = soft;
        pv.body_db = body;
        pv.breath = breath;
        let o = process_offline(&deep_a, fs, &pv, |_| true).unwrap();
        r.push_str(&row(&format!("  softness {soft} body {body} breath {breath}"), &o));
    }
    let mut up_old = VoiceParams { formant_ratio: 1.17, breath: 0.25, expressiveness: 1.15, softness: 0.30, brightness_db: 2.0, ..v1 };
    let changed = presets::upgrade("naturelle", &mut up_old, uhz, 0);
    let _ = writeln!(
        r,
        "  saved first-tuning voice upgraded at start: {changed} -> pitch {:+.1} st, timbre x{:.2}, breath {:.2}, softness {:.2}, body {:+.1} dB",
        up_old.pitch_semitones, up_old.formant_ratio, up_old.breath, up_old.softness, up_old.body_db
    );
    // Every ready-made voice must sit inside every natural zone, whatever the speaker's pitch.
    let mut outside = Vec::new();
    for hz in [85.0f32, 95.7, 110.6, 125.0, 140.0] {
        for pr in presets::PRESETS.iter() {
            let pv = pr.apply(&VoiceParams::default(), hz);
            for o in presets::outside_zones(&pv, hz) {
                outside.push(format!("{} at {hz} Hz: {} {}", pr.name, o.name, o.why));
            }
        }
    }
    let defaults_off = presets::outside_zones(&VoiceParams::default(), 0.0).len();
    let _ = writeln!(
        r,
        "  ready-made voices inside the natural zones (speakers at 85-140 Hz): {}{}; default settings outside: {defaults_off}",
        if outside.is_empty() { "all" } else { "NO" },
        if outside.is_empty() { String::new() } else { format!(" ({})", outside.join("; ")) }
    );
    let saved_v7 = VoiceParams { pitch_semitones: 9.5, formant_ratio: 1.15, breath: 0.55, expressiveness: 1.03, softness: 0.45, brightness_db: 1.5, body_db: 1.0, center_hz: 110.6, ..VoiceParams::default() };
    let mut up7 = saved_v7;
    let changed7 = presets::upgrade("naturelle", &mut up7, 110.6, 7);
    let _ = writeln!(
        r,
        "  saved untouched version-7 voice (110.6 Hz) upgraded at start: {changed7} -> pitch {:+.1} st, timbre x{:.2}, breath {:.2}, expressiveness {:.2}, softness {:.2}, air {:+.1} dB, body {:+.1} dB",
        up7.pitch_semitones, up7.formant_ratio, up7.breath, up7.expressiveness, up7.softness, up7.brightness_db, up7.body_db
    );

    // 12. AI voice: a male phrase through the live path at real-time pace (graphics card).
    let _ = writeln!(r, "\n[12] AI voice (kNN-VC, built-in voice), male phrase through the live path at real-time pace");
    match ai_check(dir, fs) {
        Ok(text) => r.push_str(&text),
        Err(e) => {
            let _ = writeln!(r, "  skipped: {e}");
        }
    }

    // 13. Neural voice (RVC): a male phrase through the live path at real-time pace.
    let _ = writeln!(r, "\n[13] Neural voice (RVC, voice '{}'), male phrase through the live path at real-time pace", crate::rvc::VOICES[0].name);
    // An older settings file (no neural-voice fields, classic voice) switches once.
    let old: Result<crate::settings::Settings, _> = serde_json::from_str(r#"{"preset_id":"naturelle","engine_kind":0,"preset_version":8,"user_hz":110.6}"#);
    match old {
        Ok(s) => {
            let _ = writeln!(
                r,
                "  older settings file: engine {} -> offered before: {} (switches once: {}), voice {}, pitch {:.0} Hz",
                s.engine_kind,
                s.rvc_offered,
                !s.rvc_offered,
                s.rvc_voice,
                s.rvc_pitch_hz
            );
        }
        Err(e) => {
            let _ = writeln!(r, "  older settings file unreadable: {e}");
        }
    }
    match rvc_check(dir, fs) {
        Ok(text) => r.push_str(&text),
        Err(e) => {
            let _ = writeln!(r, "  skipped: {e}");
        }
    }

    std::fs::write(dir.join("report.txt"), &r).map_err(|e| e.to_string())?;
    Ok(r)
}

fn rvc_check(dir: &Path, fs: f32) -> Result<String, String> {
    use std::sync::{Arc, Mutex};
    let models_dir = crate::rvc::models_dir().ok_or("RVC models not found")?;
    let t0 = Instant::now();
    let m = crate::rvc::load_live(&models_dir)?;
    let load_s = t0.elapsed().as_secs_f32();
    let slot: crate::rvc::RvcSlot = Arc::new(Mutex::new(Some(crate::rvc::RvcRuntime { rvc: m })));
    let pin = synth::male_phrase(fs);
    let shape = crate::rvc::shape_for(1);
    let live = crate::audio::RvcLive { slot, shape, sid: crate::rvc::VOICES[0].sid, target_hz: crate::rvc::DEFAULT_PITCH_HZ, center_hz: 0.0 };
    let sim = crate::audio::simulate_rvc(&pin, fs as u32, live, VoiceParams::default())?;
    let d = (sim.delay_ms / 1000.0 * fs) as usize;
    let out: Vec<f32> = sim.output.iter().skip(d).copied().take(pin.len()).collect();
    save_wav(&dir.join("rvc_live_out.wav"), &out, fs)?;
    let (pi, _, _) = analysis::speech_pitch(&pin, fs);
    let (po, p10, p90) = analysis::speech_pitch(&out, fs);
    let mut s = String::new();
    let _ = writeln!(s, "  networks loaded on the graphics card in {load_s:.1} s (step {} ms, look-ahead {} ms, crossfade {} ms)", shape.step * 10, shape.look * 10, shape.xfade * 10);
    let _ = writeln!(s, "  live: delay {:.0} ms + output buffers, late pieces {}, slowest step {:.1} ms", sim.delay_ms, sim.late, sim.worst_step_ms);
    let _ = writeln!(
        s,
        "  pitch in {pi:.0} Hz -> out {po:.0} Hz (p10 {p10:.0}, p90 {p90:.0}) | out H1-H2 {:+.1} dB | loudness out/in {:+.1} dB",
        analysis::speech_h1h2(&out, fs),
        {
            let e = |x: &[f32]| (x.iter().map(|v| v * v).sum::<f32>() / x.len().max(1) as f32).max(1e-12);
            10.0 * (e(&out) / e(&pin)).log10()
        }
    );
    let ok = sim.late == 0 && po > 170.0 && po < 240.0;
    let _ = writeln!(s, "  {}", if ok { "OK: female pitch, nothing late" } else { "CHECK: see the numbers above" });
    Ok(s)
}

fn ai_check(dir: &Path, fs: f32) -> Result<String, String> {
    use std::sync::{Arc, Mutex};
    let models_dir = crate::ai::models_dir().ok_or("models not found")?;
    let voice = crate::ai_live::list_voices(Some(&models_dir)).into_iter().find(|v| v.builtin).ok_or("no built-in voice")?;
    let t0 = Instant::now();
    let models = crate::ai_live::load_live_models(&models_dir)?;
    let set = Arc::new(crate::ai::MatchingSet::load(&voice.path)?);
    let load_s = t0.elapsed().as_secs_f32();
    let slot: crate::ai_live::AiSlot = Arc::new(Mutex::new(Some(crate::ai_live::AiRuntime { models, set: set.clone(), voice_id: voice.id.clone() })));
    let pin = synth::male_phrase(fs);
    let sim = crate::audio::simulate_ai(&pin, fs as u32, slot, crate::ai_live::shape_for(1), VoiceParams::default())?;
    let d = (sim.delay_ms / 1000.0 * fs) as usize;
    let out: Vec<f32> = sim.output.iter().skip(d).copied().take(pin.len()).collect();
    save_wav(&dir.join("ai_in.wav"), &pin, fs)?;
    save_wav(&dir.join("ai_live_out.wav"), &out, fs)?;
    let (pi, _, _) = analysis::speech_pitch(&pin, fs);
    let (po, p10, p90) = analysis::speech_pitch(&out, fs);
    let mut s = String::new();
    let _ = writeln!(s, "  voice '{}' ({:.1} min of reference), networks loaded in {load_s:.1} s", voice.name, voice.minutes);
    let _ = writeln!(
        s,
        "  live: delay {:.0} ms + output buffers, late pieces {}, slowest step {:.1} ms",
        sim.delay_ms, sim.late, sim.worst_step_ms
    );
    let _ = writeln!(
        s,
        "  pitch in {pi:.0} Hz -> out {po:.0} Hz (p10 {p10:.0}, p90 {p90:.0}) | out H1-H2 {:+.1} dB | clicks {}",
        analysis::speech_h1h2(&out, fs),
        analysis::click_count(&out, fs)
    );
    let ok = sim.late == 0 && po > 160.0 && po < 260.0;
    let _ = writeln!(s, "  {}", if ok { "OK: female pitch, nothing late" } else { "CHECK: see the numbers above" });
    Ok(s)
}

/// `--pitchdebug <dir>`: the shifter's own pitch frames on the test phrase, with and without
/// the noise reduction's delay, around the second vowel.
pub fn pitch_debug(dir: &Path) -> Result<String, String> {
    std::fs::create_dir_all(dir).map_err(|e| e.to_string())?;
    let fs = 48_000.0f32;
    let pin = synth::male_phrase(fs);
    let mut r = String::new();
    for delay in [0usize, 511] {
        let mut sig = vec![0.0f32; delay];
        sig.extend_from_slice(&pin);
        let frames = crate::dsp::pitch::track_all(&sig, fs);
        let _ = writeln!(r, "delay {delay}:");
        for f in frames.iter() {
            let t = (f.time as f32 - delay as f32) / fs;
            if (0.95..=1.30).contains(&t) {
                let _ = writeln!(r, "  t={t:.3} f0={:.1} voiced={} aper={:.3}", f.f0, f.voiced, f.aperiodicity);
            }
        }
    }
    std::fs::write(dir.join("pitchdebug.txt"), &r).map_err(|e| e.to_string())?;
    Ok(r)
}

/// `--marksdebug <dir>`: analysis marks of the shifter on the test phrase's 2nd vowel,
/// with and without the noise reduction's delay.
pub fn marks_debug(dir: &Path) -> Result<String, String> {
    use crate::dsp::psola::{Shifter, DEFAULT_LATENCY_S};
    std::fs::create_dir_all(dir).map_err(|e| e.to_string())?;
    let fs = 48_000.0f32;
    let pin = synth::male_phrase(fs);
    let p = presets::find("naturelle").unwrap().apply(&VoiceParams::default(), 0.0);
    let s = p.shift_settings();
    let mut r = String::new();
    for delay in [0usize, 511] {
        let mut sig = vec![0.0f32; delay];
        sig.extend_from_slice(&pin);
        let mut sh = Shifter::with_latency(fs, DEFAULT_LATENCY_S);
        sh.log_marks = true;
        let mut out = vec![0.0f32; 480];
        let mut ph = vec![0.0f32; 480];
        for chunk in sig.chunks(480) {
            let n = chunk.len();
            sh.process(chunk, &mut out[..n], &mut ph[..n], &s);
        }
        let _ = writeln!(r, "delay {delay}:");
        let mut prev: Option<i64> = None;
        for &(m, kind) in &sh.mark_log {
            let t = (m as f32 - delay as f32) / fs;
            if (0.96..=1.10).contains(&t) {
                let gap = prev.map(|p| (m - p) as f32 / fs * 1000.0).unwrap_or(0.0);
                let _ = writeln!(r, "  t={t:.4} {} gap {gap:.2} ms", if kind == 1 { "NEW" } else { "   " });
            }
            prev = Some(m);
        }
    }
    std::fs::write(dir.join("marksdebug.txt"), &r).map_err(|e| e.to_string())?;
    Ok(r)
}
