// Test de bout en bout : lance tone.exe (le "pote"), démarre MicDuo vers CABLE Input,
// et écoute CABLE Output (comme Discord) pour vérifier qu'on y retrouve le 440 Hz.
use std::sync::Arc;
use std::sync::atomic::Ordering;
use std::time::{Duration, Instant};
use micduo::audio::{self, Config, Engine, Shared};
use wasapi::*;

fn goertzel(x: &[f32], f: f64) -> f64 {
    let w = 2.0 * std::f64::consts::PI * f / 48000.0;
    let (mut s1, mut s2) = (0.0, 0.0);
    for &v in x { let s = v as f64 + 2.0 * w.cos() * s1 - s2; s2 = s1; s1 = s; }
    (s1 * s1 + s2 * s2 - 2.0 * w.cos() * s1 * s2).sqrt() / x.len() as f64 * 2.0
}

fn record_cable(secs: f64) -> Vec<f32> {
    initialize_mta().ok().unwrap();
    let en = DeviceEnumerator::new().unwrap();
    let dev = en.get_device_collection(Direction::Capture).unwrap().into_iter().flatten()
        .find(|d| d.get_friendlyname().unwrap_or_default().to_lowercase().starts_with("cable output")).unwrap();
    let fmt = WaveFormat::new(32, 32, SampleType::Float, 48000, 2, None);
    let mut c = dev.get_iaudioclient().unwrap();
    c.initialize_client(&fmt, Direction::Capture, StreamMode::EventsShared { autoconvert: true, buffer_duration_hns: 200_000 }, None).unwrap();
    let h = c.set_get_eventhandle().unwrap();
    let cap = c.get_audiocaptureclient().unwrap();
    c.start_stream().unwrap();
    let mut out = Vec::new();
    let t0 = Instant::now();
    let mut buf = vec![0u8; 48000 * 8];
    while t0.elapsed().as_secs_f64() < secs {
        let _ = h.wait_for_event(100);
        while let Some(n) = cap.get_next_packet_size().unwrap() { if n == 0 { break; }
            let (got, _) = cap.read_from_device(&mut buf).unwrap();
            for fr in buf[..got as usize * 8].chunks_exact(8) { out.push(f32::from_le_bytes([fr[0], fr[1], fr[2], fr[3]])); }
        }
    }
    out
}

fn main() {
    let sink = std::env::args().nth(1).unwrap_or("dummy output".into());
    let tone = std::env::current_exe().unwrap().with_file_name("tone.exe");
    let mut child = std::process::Command::new(&tone).args([&sink, "20"]).spawn().expect("tone.exe");
    std::thread::sleep(Duration::from_millis(800));

    let apps = micduo::procs::list_audio_apps();
    println!("Applis audio vues : {:?}", apps.iter().map(|a| format!("{}{}", a.exe, if a.active {"*"} else {""})).collect::<Vec<_>>());
    let (outs, _) = audio::list_devices(Direction::Render);
    let out = outs.iter().find(|d| d.name.to_lowercase().starts_with("cable input")).expect("CABLE Input").clone();

    let shared = Arc::new(Shared::default());
    shared.mic_mute.store(true, Ordering::Relaxed); // on mesure seulement le "pote"
    let engine = Engine::start(Config { mic_id: None, app_exe: Some("tone.exe".into()), out_id: out.id.clone() }, shared.clone());
    std::thread::sleep(Duration::from_millis(1500));
    let rec = std::thread::spawn(move || record_cable(std::env::args().nth(2).and_then(|s| s.parse().ok()).unwrap_or(3.0))).join().unwrap();
    for (n, s) in [("micro", &shared.mic_status), ("pote", &shared.pal_status), ("sortie", &shared.out_status)] {
        println!("statut {n}: {}", s.lock().unwrap());
    }
    // Micro seul : on coupe le pote, on rallume le micro, on regarde le niveau du micro
    shared.pal_mute.store(true, Ordering::Relaxed);
    shared.mic_mute.store(false, Ordering::Relaxed);
    shared.mic_level.set(0.0);
    std::thread::sleep(Duration::from_millis(1000));
    println!("crête micro (bruit ambiant) sur 1 s : {:.5}", shared.mic_level.get());
    drop(engine);
    let _ = child.kill();

    let peak = rec.iter().fold(0.0f32, |m, v| m.max(v.abs()));
    let a440 = goertzel(&rec, 440.0);
    let a1000 = goertzel(&rec, 1000.0);
    let a300 = goertzel(&rec, 300.0);
    // discontinuités : sauts anormaux d'un échantillon à l'autre (craquements)
    let max_step = 2.0 * std::f32::consts::PI * 440.0 / 48000.0 * 0.5;
    let clicks = rec.windows(2).filter(|w| (w[1] - w[0]).abs() > max_step * 2.5).count();
    let mut last = 0usize;
    for (i, w) in rec.windows(2).enumerate() {
        if (w[1] - w[0]).abs() > max_step * 2.5 { println!("  saut a {:.3}s : {:.3} -> {:.3} (ecart depuis precedent {} ech)", i as f64 / 48000.0, w[0], w[1], i - last); last = i; }
    }
    let zeros = rec.windows(32).filter(|w| w.iter().all(|v| *v == 0.0)).count();
    println!("  fenetres de 32 zeros : {zeros}");
    println!("CABLE Output : {} échantillons, crête {:.3}, 440Hz={:.3} 300Hz={:.4} 1000Hz={:.4}, sauts suspects={}", rec.len(), peak, a440, a300, a1000, clicks);
    println!("{}", if a440 > 0.2 && a440 > 20.0 * a1000.max(a300) { "RESULTAT: OK, le son de l'appli arrive dans CABLE Output" } else { "RESULTAT: ECHEC" });
}
