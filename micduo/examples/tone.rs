// Joue une sinusoïde 440 Hz sur un périphérique dont le nom contient argv[1], pendant argv[2] secondes.
use wasapi::*;
fn main() {
    let args: Vec<String> = std::env::args().collect();
    let want = args.get(1).cloned().unwrap_or_default().to_lowercase();
    let secs: f64 = args.get(2).and_then(|s| s.parse().ok()).unwrap_or(6.0);
    initialize_mta().ok().unwrap();
    let en = DeviceEnumerator::new().unwrap();
    let dev = en.get_device_collection(Direction::Render).unwrap().into_iter().flatten()
        .find(|d| d.get_friendlyname().unwrap_or_default().to_lowercase().contains(&want)).expect("device");
    let fmt = WaveFormat::new(32, 32, SampleType::Float, 48000, 2, None);
    let mut c = dev.get_iaudioclient().unwrap();
    c.initialize_client(&fmt, Direction::Render, StreamMode::EventsShared { autoconvert: true, buffer_duration_hns: 200_000 }, None).unwrap();
    let h = c.set_get_eventhandle().unwrap();
    let r = c.get_audiorenderclient().unwrap();
    c.start_stream().unwrap();
    let mut n: u64 = 0;
    let t0 = std::time::Instant::now();
    while t0.elapsed().as_secs_f64() < secs {
        let _ = h.wait_for_event(100);
        let f = c.get_available_space_in_frames().unwrap() as usize;
        let mut b = Vec::with_capacity(f * 8);
        for _ in 0..f {
            let v = 0.5 * (2.0 * std::f64::consts::PI * 440.0 * n as f64 / 48000.0).sin() as f32;
            n += 1;
            b.extend_from_slice(&v.to_le_bytes());
            b.extend_from_slice(&v.to_le_bytes());
        }
        r.write_to_device(&b, None).unwrap();
    }
}
