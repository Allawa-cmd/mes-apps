//! Measurements used by the self-test: pitch, formants (LPC), the overall formant
//! scaling between two signals, click detection and spectrogram pictures.

use std::path::Path;

use rustfft::{num_complex::Complex32, FftPlanner};

use super::biquad::Biquad;
use super::pitch::track_all;

/// Median pitch (Hz) and voiced fraction between t0 and t1 seconds.
pub fn pitch_stats(signal: &[f32], fs: f32, t0: f32, t1: f32) -> (f32, f32) {
    let frames = track_all(signal, fs);
    let mut vals: Vec<f32> = Vec::new();
    let mut count = 0usize;
    for f in &frames {
        let t = f.time as f32 / fs;
        if t >= t0 && t <= t1 {
            count += 1;
            if f.voiced {
                vals.push(f.f0);
            }
        }
    }
    if vals.is_empty() {
        return (0.0, 0.0);
    }
    vals.sort_by(|a, b| a.partial_cmp(b).unwrap());
    (vals[vals.len() / 2], vals.len() as f32 / count.max(1) as f32)
}

/// Pitch track (time s, f0 Hz or 0) for plotting.
pub fn pitch_track(signal: &[f32], fs: f32) -> Vec<(f32, f32)> {
    track_all(signal, fs)
        .into_iter()
        .map(|f| (f.time as f32 / fs, if f.voiced { f.f0 } else { 0.0 }))
        .collect()
}

/// Resample (band-limited enough for analysis) to about `target` Hz.
fn downsample(signal: &[f32], fs: f32, target: f32) -> (Vec<f32>, f32) {
    let dec = ((fs / target).round() as usize).max(1);
    let fs_d = fs / dec as f32;
    let mut lp1 = Biquad::lowpass(fs, 0.42 * fs_d, 0.5412);
    let mut lp2 = Biquad::lowpass(fs, 0.42 * fs_d, 1.3066);
    let mut out = Vec::with_capacity(signal.len() / dec + 1);
    for (i, &x) in signal.iter().enumerate() {
        let y = lp2.process(lp1.process(x));
        if i % dec == 0 {
            out.push(y);
        }
    }
    (out, fs_d)
}

/// LPC coefficients (a[0] = 1) by Levinson-Durbin on a windowed frame.
fn lpc(frame: &[f64], order: usize) -> Option<Vec<f64>> {
    let n = frame.len();
    let mut r = vec![0.0f64; order + 1];
    for lag in 0..=order {
        let mut s = 0.0;
        for i in lag..n {
            s += frame[i] * frame[i - lag];
        }
        r[lag] = s;
    }
    if r[0] <= 1e-12 {
        return None;
    }
    r[0] *= 1.0 + 1e-9;
    let mut a = vec![0.0f64; order + 1];
    a[0] = 1.0;
    let mut err = r[0];
    for i in 1..=order {
        let mut acc = r[i];
        for j in 1..i {
            acc += a[j] * r[i - j];
        }
        let k = -acc / err;
        let prev = a.clone();
        for j in 1..i {
            a[j] = prev[j] + k * prev[i - j];
        }
        a[i] = k;
        err *= 1.0 - k * k;
        if err <= 0.0 {
            return None;
        }
    }
    Some(a)
}

/// Log-magnitude LPC envelope on `bins` points from 0 to fmax.
fn lpc_envelope(a: &[f64], fs: f32, fmax: f32, bins: usize) -> Vec<f64> {
    (0..bins)
        .map(|b| {
            let f = fmax as f64 * b as f64 / (bins - 1) as f64;
            let w = 2.0 * std::f64::consts::PI * f / fs as f64;
            let (mut re, mut im) = (0.0, 0.0);
            for (k, &ak) in a.iter().enumerate() {
                re += ak * (w * k as f64).cos();
                im -= ak * (w * k as f64).sin();
            }
            -10.0 * (re * re + im * im).max(1e-20).log10()
        })
        .collect()
}

/// Average LPC envelopes (dB) over [t0, t1].
fn mean_envelope(signal: &[f32], fs: f32, t0: f32, t1: f32, fmax: f32, bins: usize) -> Option<Vec<f64>> {
    let (x, fs_d) = downsample(signal, fs, 11_025.0);
    let win = (0.040 * fs_d) as usize;
    let hop = (0.010 * fs_d) as usize;
    let s0 = (t0 * fs_d) as usize;
    let s1 = ((t1 * fs_d) as usize).min(x.len());
    let mut acc = vec![0.0f64; bins];
    let mut count = 0;
    let mut pos = s0;
    while pos + win <= s1 {
        let mut frame: Vec<f64> = Vec::with_capacity(win);
        let mut prev = 0.0f64;
        for i in 0..win {
            let v = x[pos + i] as f64;
            let pre = v - 0.97 * prev;
            prev = v;
            let w = 0.54 - 0.46 * (2.0 * std::f64::consts::PI * i as f64 / (win - 1) as f64).cos();
            frame.push(pre * w);
        }
        if let Some(a) = lpc(&frame, 12) {
            let env = lpc_envelope(&a, fs_d, fmax, bins);
            for (k, e) in env.iter().enumerate() {
                acc[k] += e;
            }
            count += 1;
        }
        pos += hop;
    }
    if count == 0 {
        return None;
    }
    for v in acc.iter_mut() {
        *v /= count as f64;
    }
    Some(acc)
}

/// First formant peaks (Hz) of the average LPC envelope over [t0, t1].
pub fn formants(signal: &[f32], fs: f32, t0: f32, t1: f32) -> Vec<f32> {
    let fmax = 5000.0;
    let bins = 2000;
    let Some(env) = mean_envelope(signal, fs, t0, t1, fmax, bins) else {
        return Vec::new();
    };
    let mut peaks = Vec::new();
    for k in 1..bins - 1 {
        if env[k] > env[k - 1] && env[k] >= env[k + 1] {
            let f = fmax * k as f32 / (bins - 1) as f32;
            if f > 180.0 {
                peaks.push(f);
            }
        }
    }
    peaks.truncate(4);
    peaks
}

/// The single frequency scaling that best maps the input's spectral envelope onto the
/// output's (1.17 = all resonances 17 % higher).
pub fn formant_scale(input: &[f32], out: &[f32], fs: f32, t0: f32, t1: f32) -> f32 {
    let fmax = 5000.0f32;
    let bins = 1000;
    let (Some(ei), Some(eo)) = (
        mean_envelope(input, fs, t0, t1, fmax, bins),
        mean_envelope(out, fs, t0, t1, fmax, bins),
    ) else {
        return 0.0;
    };
    let df = fmax / (bins - 1) as f32;
    let mut best = (f64::MAX, 1.0f32);
    let mut beta = 0.85f32;
    while beta <= 1.45 {
        // compare over 300..3800 Hz of the output
        let mut diffs = Vec::new();
        let mut f = 300.0f32;
        while f <= 3800.0 {
            let fi = f / beta;
            let ko = (f / df) as usize;
            let ki = fi / df;
            let k0 = ki.floor() as usize;
            if k0 + 1 < bins && ko < bins {
                let t = (ki - k0 as f32) as f64;
                let vi = ei[k0] * (1.0 - t) + ei[k0 + 1] * t;
                diffs.push(eo[ko] - vi);
            }
            f += 20.0;
        }
        let mean = diffs.iter().sum::<f64>() / diffs.len().max(1) as f64;
        let var = diffs.iter().map(|d| (d - mean) * (d - mean)).sum::<f64>() / diffs.len().max(1) as f64;
        if var < best.0 {
            best = (var, beta);
        }
        beta += 0.005;
    }
    best.1
}

/// Count sudden high-frequency bursts that would be heard as clicks.
pub fn click_count(signal: &[f32], fs: f32) -> usize {
    click_positions(signal, fs).len()
}

/// Sample positions of sudden high-frequency bursts that would be heard as clicks.
pub fn click_positions(signal: &[f32], fs: f32) -> Vec<usize> {
    let mut hp1 = Biquad::highpass(fs, 9000.0f32.min(fs * 0.4), 0.707);
    let mut hp2 = Biquad::highpass(fs, 9000.0f32.min(fs * 0.4), 0.707);
    let blk = (0.001 * fs) as usize;
    let mut energies = Vec::new();
    let mut e = 0.0f32;
    for (i, &x) in signal.iter().enumerate() {
        let y = hp2.process(hp1.process(x));
        e += y * y;
        if (i + 1) % blk == 0 {
            energies.push(e / blk as f32);
            e = 0.0;
        }
    }
    let total_peak = signal.iter().fold(0.0f32, |m, v| m.max(v.abs()));
    let floor = (total_peak * 0.002).powi(2);
    let mut clicks = Vec::new();
    for i in 0..energies.len() {
        let lo = i.saturating_sub(25);
        let hi = (i + 25).min(energies.len());
        let mut neigh: Vec<f32> = energies[lo..hi].to_vec();
        neigh.sort_by(|a, b| a.partial_cmp(b).unwrap());
        let med = neigh[neigh.len() / 2];
        if energies[i] > floor && energies[i] > 30.0 * med.max(1e-12) {
            clicks.push(i * blk);
        }
    }
    clicks
}

/// RMS above `lo_hz` (4th-order high-pass) over [t0, t1] seconds.
pub fn band_rms(signal: &[f32], fs: f32, t0: f32, t1: f32, lo_hz: f32) -> f32 {
    let mut h1 = Biquad::highpass(fs, lo_hz, 0.5412);
    let mut h2 = Biquad::highpass(fs, lo_hz, 1.3066);
    let filtered: Vec<f32> = signal.iter().map(|&x| h2.process(h1.process(x))).collect();
    rms(&filtered, fs, t0, t1)
}

/// RMS of [t0, t1] seconds.
pub fn rms(signal: &[f32], fs: f32, t0: f32, t1: f32) -> f32 {
    let a = ((t0 * fs) as usize).min(signal.len());
    let b = ((t1 * fs) as usize).min(signal.len());
    if b <= a {
        return 0.0;
    }
    (signal[a..b].iter().map(|v| v * v).sum::<f32>() / (b - a) as f32).sqrt()
}

/// Save a spectrogram (0..fmax Hz, 70 dB range) as a PNG.
pub fn spectrogram_png(signal: &[f32], fs: f32, fmax: f32, path: &Path) -> Result<(), String> {
    let n = 2048usize;
    let hop = (0.005 * fs) as usize;
    let height = 420u32;
    let frames = if signal.len() > n { (signal.len() - n) / hop + 1 } else { 1 };
    let width = frames as u32;
    let mut planner = FftPlanner::<f32>::new();
    let fft = planner.plan_fft_forward(n);
    let window: Vec<f32> = (0..n)
        .map(|i| 0.5 - 0.5 * (std::f32::consts::TAU * i as f32 / n as f32).cos())
        .collect();
    let mut mags: Vec<Vec<f32>> = Vec::with_capacity(frames);
    let mut buf = vec![Complex32::new(0.0, 0.0); n];
    let mut global_max = -200.0f32;
    for fidx in 0..frames {
        let start = fidx * hop;
        for i in 0..n {
            let v = signal.get(start + i).copied().unwrap_or(0.0);
            buf[i] = Complex32::new(v * window[i], 0.0);
        }
        fft.process(&mut buf);
        let col: Vec<f32> = buf[..n / 2].iter().map(|c| 10.0 * (c.norm_sqr() + 1e-12).log10()).collect();
        for &v in &col {
            global_max = global_max.max(v);
        }
        mags.push(col);
    }
    let mut img = image::RgbImage::new(width.max(1), height);
    let bin_hz = fs / n as f32;
    for (x, col) in mags.iter().enumerate() {
        for y in 0..height {
            let f = fmax * (height - 1 - y) as f32 / (height - 1) as f32;
            let kb = f / bin_hz;
            let k0 = kb.floor() as usize;
            let t = kb - k0 as f32;
            let v = if k0 + 1 < col.len() { col[k0] * (1.0 - t) + col[k0 + 1] * t } else { -200.0 };
            let norm = ((v - (global_max - 70.0)) / 70.0).clamp(0.0, 1.0);
            img.put_pixel(x as u32, y, image::Rgb(colormap(norm)));
        }
    }
    img.save(path).map_err(|e| e.to_string())
}

fn colormap(t: f32) -> [u8; 3] {
    // black -> violet -> pink -> orange -> pale yellow
    let stops: [(f32, [f32; 3]); 5] = [
        (0.0, [0.0, 0.0, 0.0]),
        (0.3, [70.0, 20.0, 110.0]),
        (0.55, [200.0, 50.0, 140.0]),
        (0.8, [250.0, 150.0, 60.0]),
        (1.0, [255.0, 250.0, 200.0]),
    ];
    for w in stops.windows(2) {
        let (t0, c0) = w[0];
        let (t1, c1) = w[1];
        if t <= t1 {
            let u = ((t - t0) / (t1 - t0)).clamp(0.0, 1.0);
            return [
                (c0[0] + (c1[0] - c0[0]) * u) as u8,
                (c0[1] + (c1[1] - c0[1]) * u) as u8,
                (c0[2] + (c1[2] - c0[2]) * u) as u8,
            ];
        }
    }
    [255, 250, 200]
}

/// Magnitude spectrum (dB) of [t0, t1] with a Hann window, zero-padded for fine bins.
fn long_spectrum(signal: &[f32], fs: f32, t0: f32, t1: f32) -> (Vec<f32>, f32) {
    let a = ((t0 * fs) as usize).min(signal.len());
    let b = ((t1 * fs) as usize).min(signal.len());
    let seg = &signal[a..b.max(a)];
    let n = seg.len().next_power_of_two().max(1024) * 2;
    let mut planner = FftPlanner::<f32>::new();
    let fft = planner.plan_fft_forward(n);
    let mut buf = vec![Complex32::new(0.0, 0.0); n];
    let len = seg.len().max(2);
    for (i, &v) in seg.iter().enumerate() {
        let w = 0.5 - 0.5 * (std::f32::consts::TAU * i as f32 / (len - 1) as f32).cos();
        buf[i] = Complex32::new(v * w, 0.0);
    }
    fft.process(&mut buf);
    let mags = buf[..n / 2].iter().map(|c| 10.0 * (c.norm_sqr() + 1e-20).log10()).collect();
    (mags, fs / n as f32)
}

/// H1-H2 in dB: level of the first harmonic minus the second (breathy, female-like
/// voices have a clearly stronger first harmonic; pressed voices do not).
pub fn h1_minus_h2(signal: &[f32], fs: f32, t0: f32, t1: f32, f0: f32) -> f32 {
    let (mags, df) = long_spectrum(signal, fs, t0, t1);
    let peak = |f: f32| {
        let lo = ((f * 0.95) / df) as usize;
        let hi = (((f * 1.05) / df) as usize).min(mags.len() - 1);
        mags[lo..=hi].iter().cloned().fold(f32::MIN, f32::max)
    };
    peak(f0) - peak(2.0 * f0)
}

/// Energy of 2-5 kHz relative to 100 Hz-1 kHz, in dB (lower = softer, less "pressed").
pub fn high_to_low_db(signal: &[f32], fs: f32, t0: f32, t1: f32) -> f32 {
    let (mags, df) = long_spectrum(signal, fs, t0, t1);
    let band = |lo: f32, hi: f32| {
        let a = (lo / df) as usize;
        let b = ((hi / df) as usize).min(mags.len() - 1);
        mags[a..=b].iter().map(|db| 10f32.powf(db / 10.0)).sum::<f32>()
    };
    10.0 * (band(2000.0, 5000.0) / band(100.0, 1000.0).max(1e-20)).log10()
}

// ---------------------------------------------------------------------------------
// Running-speech measurements (used to compare a converted voice with a real female voice)

/// Frames (start sample, length) of [signal] that carry speech: RMS within 25 dB of the
/// loudest frame.
fn speech_frames(signal: &[f32], fs: f32) -> Vec<(usize, usize)> {
    let win = (0.040 * fs) as usize;
    let hop = (0.020 * fs) as usize;
    let mut frames = Vec::new();
    let mut levels = Vec::new();
    let mut pos = 0;
    while pos + win <= signal.len() {
        let e = signal[pos..pos + win].iter().map(|v| v * v).sum::<f32>() / win as f32;
        levels.push((pos, e));
        pos += hop;
    }
    let max = levels.iter().fold(0.0f32, |m, &(_, e)| m.max(e));
    for (p, e) in levels {
        if e > max * 10f32.powf(-2.5) {
            frames.push((p, win));
        }
    }
    frames
}

/// Average LPC envelope (dB) over the speech frames of a whole recording.
pub fn speech_envelope(signal: &[f32], fs: f32, fmax: f32, bins: usize) -> Option<Vec<f64>> {
    let (x, fs_d) = downsample(signal, fs, 11_025.0);
    let ratio = fs / fs_d;
    let frames = speech_frames(signal, fs);
    let mut acc = vec![0.0f64; bins];
    let mut count = 0;
    for (p, w) in frames {
        let s = (p as f32 / ratio) as usize;
        let n = (w as f32 / ratio) as usize;
        if s + n > x.len() || n < 64 {
            continue;
        }
        let mut frame = Vec::with_capacity(n);
        let mut prev = 0.0f64;
        for i in 0..n {
            let v = x[s + i] as f64;
            let pre = v - 0.97 * prev;
            prev = v;
            let w = 0.54 - 0.46 * (2.0 * std::f64::consts::PI * i as f64 / (n - 1) as f64).cos();
            frame.push(pre * w);
        }
        if let Some(a) = lpc(&frame, 12) {
            for (k, e) in lpc_envelope(&a, fs_d, fmax, bins).iter().enumerate() {
                acc[k] += e;
            }
            count += 1;
        }
    }
    if count == 0 {
        return None;
    }
    for v in acc.iter_mut() {
        *v /= count as f64;
    }
    Some(acc)
}

/// Frequency scaling that best maps envelope `from` onto envelope `to` (both 0..fmax).
pub fn envelope_scale(from: &[f64], to: &[f64], fmax: f32) -> f32 {
    let bins = from.len().min(to.len());
    let df = fmax / (bins - 1) as f32;
    let mut best = (f64::MAX, 1.0f32);
    let mut beta = 0.80f32;
    while beta <= 1.50 {
        let mut diffs = Vec::new();
        let mut f = 300.0f32;
        while f <= 3800.0 {
            let ki = f / beta / df;
            let ko = (f / df) as usize;
            let k0 = ki.floor() as usize;
            if k0 + 1 < bins && ko < bins {
                let t = (ki - k0 as f32) as f64;
                diffs.push(to[ko] - (from[k0] * (1.0 - t) + from[k0 + 1] * t));
            }
            f += 20.0;
        }
        let mean = diffs.iter().sum::<f64>() / diffs.len().max(1) as f64;
        let var = diffs.iter().map(|d| (d - mean) * (d - mean)).sum::<f64>() / diffs.len().max(1) as f64;
        if var < best.0 {
            best = (var, beta);
        }
        beta += 0.005;
    }
    best.1
}

/// Long-term average spectrum of the speech frames in third-octave bands (125 Hz - 8 kHz),
/// in dB relative to the total. Returns (centre Hz, dB) pairs.
pub fn speech_ltas(signal: &[f32], fs: f32) -> Vec<(f32, f32)> {
    let n = 2048usize;
    let mut planner = FftPlanner::<f32>::new();
    let fft = planner.plan_fft_forward(n);
    let mut acc = vec![0.0f64; n / 2];
    let mut buf = vec![Complex32::new(0.0, 0.0); n];
    let frames = speech_frames(signal, fs);
    for (p, _) in frames {
        if p + n > signal.len() {
            continue;
        }
        for i in 0..n {
            let w = 0.5 - 0.5 * (std::f32::consts::TAU * i as f32 / n as f32).cos();
            buf[i] = Complex32::new(signal[p + i] * w, 0.0);
        }
        fft.process(&mut buf);
        for k in 0..n / 2 {
            acc[k] += buf[k].norm_sqr() as f64;
        }
    }
    let df = fs / n as f32;
    let total: f64 = acc.iter().sum::<f64>().max(1e-30);
    let mut out = Vec::new();
    let mut fc = 125.0f32;
    while fc <= 8000.0 && fc < fs * 0.45 {
        let lo = fc / 2f32.powf(1.0 / 6.0);
        let hi = fc * 2f32.powf(1.0 / 6.0);
        let a = (lo / df).ceil() as usize;
        let b = ((hi / df).floor() as usize).min(n / 2 - 1);
        let e: f64 = acc[a..=b.max(a)].iter().sum();
        out.push((fc, (10.0 * (e / total).max(1e-30).log10()) as f32));
        fc *= 2f32.powf(1.0 / 3.0);
    }
    out
}

/// Median H1-H2 (dB) over the voiced frames of running speech.
pub fn speech_h1h2(signal: &[f32], fs: f32) -> f32 {
    let frames = track_all(signal, fs);
    let n = 4096usize;
    let mut planner = FftPlanner::<f32>::new();
    let fft = planner.plan_fft_forward(n);
    let win = (0.040 * fs) as usize;
    let mut vals = Vec::new();
    let mut buf = vec![Complex32::new(0.0, 0.0); n];
    for f in frames.iter().step_by(4) {
        if !f.voiced {
            continue;
        }
        let c = f.time as isize;
        let start = c - win as isize / 2;
        if start < 0 || start as usize + win > signal.len() {
            continue;
        }
        for v in buf.iter_mut() {
            *v = Complex32::new(0.0, 0.0);
        }
        for i in 0..win {
            let w = 0.5 - 0.5 * (std::f32::consts::TAU * i as f32 / win as f32).cos();
            buf[i] = Complex32::new(signal[start as usize + i] * w, 0.0);
        }
        fft.process(&mut buf);
        let df = fs / n as f32;
        let peak = |hz: f32| {
            let lo = ((hz * 0.9) / df) as usize;
            let hi = (((hz * 1.1) / df) as usize).min(n / 2 - 1);
            buf[lo..=hi].iter().map(|c| c.norm_sqr()).fold(0.0f32, f32::max)
        };
        let h1 = peak(f.f0);
        let h2 = peak(2.0 * f.f0);
        if h1 > 0.0 && h2 > 0.0 {
            vals.push(10.0 * (h1 / h2).log10());
        }
    }
    if vals.is_empty() {
        return 0.0;
    }
    vals.sort_by(|a, b| a.partial_cmp(b).unwrap());
    vals[vals.len() / 2]
}

/// Pitch statistics of running speech: (median, 10th percentile, 90th percentile) in Hz.
pub fn speech_pitch(signal: &[f32], fs: f32) -> (f32, f32, f32) {
    let mut v: Vec<f32> = track_all(signal, fs).into_iter().filter(|f| f.voiced).map(|f| f.f0).collect();
    if v.is_empty() {
        return (0.0, 0.0, 0.0);
    }
    v.sort_by(|a, b| a.partial_cmp(b).unwrap());
    let q = |p: f32| v[((v.len() - 1) as f32 * p) as usize];
    (q(0.5), q(0.1), q(0.9))
}

/// Cycle-to-cycle irregularity of the voice, as in voice clinics: local jitter (mean change
/// of the period from one glottal cycle to the next, % of the period) and local shimmer
/// (same for the cycle peak amplitude, %), over the voiced stretches. A real voice has
/// about 0.3-1 % jitter and 2-5 % shimmer; a machine-perfect one much less (robotic).
/// Returns (jitter %, shimmer %, cycles used).
pub fn jitter_shimmer(signal: &[f32], fs: f32) -> (f32, f32, usize) {
    let frames = track_all(signal, fs);
    let mut f0s: Vec<f32> = frames.iter().filter(|f| f.voiced).map(|f| f.f0).collect();
    if f0s.len() < 10 {
        return (0.0, 0.0, 0);
    }
    f0s.sort_by(|a, b| a.partial_cmp(b).unwrap());
    let med = f0s[f0s.len() / 2];
    // Keep the fundamental only, then cut the cycles at the rising zero crossings.
    let fc = (1.5 * med).min(0.4 * fs);
    let mut lp1 = Biquad::lowpass(fs, fc, 0.5412);
    let mut lp2 = Biquad::lowpass(fs, fc, 1.3066);
    let y: Vec<f32> = signal.iter().map(|&x| lp2.process(lp1.process(x))).collect();
    let voiced_at = |t: f64| -> Option<f32> {
        let i = frames.partition_point(|f| f.time < t);
        let f = frames.get(i.min(frames.len().saturating_sub(1)))?;
        if f.voiced { Some(f.f0) } else { None }
    };
    let mut cross = Vec::new();
    for i in 1..y.len() {
        if y[i - 1] < 0.0 && y[i] >= 0.0 {
            let fr = y[i - 1] / (y[i - 1] - y[i]);
            cross.push((i - 1) as f64 + fr as f64);
        }
    }
    let (mut dj, mut sj, mut ds, mut ss, mut n) = (0.0f64, 0.0f64, 0.0f64, 0.0f64, 0usize);
    let mut prev: Option<(f64, f32)> = None;
    for w in cross.windows(2) {
        let (a, b) = (w[0], w[1]);
        let t = b - a;
        let Some(f0) = voiced_at(0.5 * (a + b)) else {
            prev = None;
            continue;
        };
        let expect = fs as f64 / f0 as f64;
        if t < 0.7 * expect || t > 1.4 * expect {
            prev = None;
            continue;
        }
        let amp = signal[a as usize..(b as usize).min(signal.len())].iter().fold(0.0f32, |m, v| m.max(v.abs()));
        if let Some((tp, ap)) = prev {
            if (t / tp - 1.0).abs() < 0.2 {
                dj += (t - tp).abs();
                sj += t;
                ds += (amp - ap).abs() as f64;
                ss += amp as f64;
                n += 1;
            }
        }
        prev = Some((t, amp));
    }
    if n == 0 {
        return (0.0, 0.0, 0);
    }
    ((100.0 * dj / sj) as f32, (100.0 * ds / ss) as f32, n)
}

/// How alike two consecutive glottal cycles are (mean normalised correlation of their full
/// waveforms, over the voiced stretches): a real voice changes a little from one cycle to
/// the next (about 0.85-0.95 in running speech); a voice that repeats the very same cycle
/// sounds like a vocoder or a robot (close to 1).
pub fn cycle_similarity(signal: &[f32], fs: f32) -> f32 {
    let frames = track_all(signal, fs);
    let mut f0s: Vec<f32> = frames.iter().filter(|f| f.voiced).map(|f| f.f0).collect();
    if f0s.len() < 10 {
        return 0.0;
    }
    f0s.sort_by(|a, b| a.partial_cmp(b).unwrap());
    let med = f0s[f0s.len() / 2];
    let fc = (1.5 * med).min(0.4 * fs);
    let mut lp1 = Biquad::lowpass(fs, fc, 0.5412);
    let mut lp2 = Biquad::lowpass(fs, fc, 1.3066);
    let y: Vec<f32> = signal.iter().map(|&x| lp2.process(lp1.process(x))).collect();
    let voiced_at = |t: f64| -> Option<f32> {
        let i = frames.partition_point(|f| f.time < t);
        let f = frames.get(i.min(frames.len().saturating_sub(1)))?;
        if f.voiced { Some(f.f0) } else { None }
    };
    let mut cross = Vec::new();
    for i in 1..y.len() {
        if y[i - 1] < 0.0 && y[i] >= 0.0 {
            cross.push(i);
        }
    }
    let (mut s, mut n) = (0.0f64, 0usize);
    for w in cross.windows(3) {
        let (a, b, c) = (w[0], w[1], w[2]);
        let (l1, l2) = (b - a, c - b);
        let Some(f0) = voiced_at(b as f64) else { continue };
        let expect = fs / f0;
        if (l1 as f32) < 0.7 * expect || (l1 as f32) > 1.4 * expect || (l2 as f32 / l1 as f32 - 1.0).abs() > 0.15 {
            continue;
        }
        let len = l1.min(l2);
        let (mut xy, mut xx, mut yy) = (0.0f64, 0.0f64, 0.0f64);
        for k in 0..len {
            let (p, q) = (signal[a + k] as f64, signal[b + k] as f64);
            xy += p * q;
            xx += p * p;
            yy += q * q;
        }
        if xx > 1e-12 && yy > 1e-12 {
            s += xy / (xx * yy).sqrt();
            n += 1;
        }
    }
    if n == 0 { 0.0 } else { (s / n as f64) as f32 }
}

/// Cycle likeness band by band: the same consecutive-cycle correlation as
/// `cycle_similarity`, on the voice filtered to each band. A real voice keeps its low
/// harmonics steady from one cycle to the next but not its upper ones (breath and
/// turbulence change every cycle); a pitch shifter that repeats cycles keeps them all.
pub const LIKENESS_BANDS: [(f32, f32); 5] = [(60.0, 1000.0), (1000.0, 2000.0), (2000.0, 3500.0), (3500.0, 6000.0), (6000.0, 10000.0)];

pub fn cycle_similarity_bands(signal: &[f32], fs: f32) -> Vec<f32> {
    let frames = track_all(signal, fs);
    let mut f0s: Vec<f32> = frames.iter().filter(|f| f.voiced).map(|f| f.f0).collect();
    if f0s.len() < 10 {
        return vec![0.0; LIKENESS_BANDS.len()];
    }
    f0s.sort_by(|a, b| a.partial_cmp(b).unwrap());
    let med = f0s[f0s.len() / 2];
    let fc = (1.5 * med).min(0.4 * fs);
    let mut lp1 = Biquad::lowpass(fs, fc, 0.5412);
    let mut lp2 = Biquad::lowpass(fs, fc, 1.3066);
    let y: Vec<f32> = signal.iter().map(|&x| lp2.process(lp1.process(x))).collect();
    let voiced_at = |t: f64| -> Option<f32> {
        let i = frames.partition_point(|f| f.time < t);
        let f = frames.get(i.min(frames.len().saturating_sub(1)))?;
        if f.voiced { Some(f.f0) } else { None }
    };
    let mut cross = Vec::new();
    for i in 1..y.len() {
        if y[i - 1] < 0.0 && y[i] >= 0.0 {
            cross.push(i);
        }
    }
    let mut cycles = Vec::new();
    for w in cross.windows(3) {
        let (a, b, c) = (w[0], w[1], w[2]);
        let (l1, l2) = (b - a, c - b);
        let Some(f0) = voiced_at(b as f64) else { continue };
        let expect = fs / f0;
        if (l1 as f32) < 0.7 * expect || (l1 as f32) > 1.4 * expect || (l2 as f32 / l1 as f32 - 1.0).abs() > 0.15 {
            continue;
        }
        cycles.push((a, b, l1.min(l2)));
    }
    LIKENESS_BANDS
        .iter()
        .map(|&(lo, hi)| {
            let hi = hi.min(0.45 * fs);
            let mut f = [
                Biquad::highpass(fs, lo, 0.5412),
                Biquad::highpass(fs, lo, 1.3066),
                Biquad::lowpass(fs, hi, 0.5412),
                Biquad::lowpass(fs, hi, 1.3066),
            ];
            let z: Vec<f32> = signal.iter().map(|&x| f.iter_mut().fold(x, |v, q| q.process(v))).collect();
            let (mut s, mut n) = (0.0f64, 0usize);
            for &(a, b, len) in &cycles {
                let (mut xy, mut xx, mut yy) = (0.0f64, 0.0f64, 0.0f64);
                for k in 0..len {
                    let (p, q) = (z[a + k] as f64, z[b + k] as f64);
                    xy += p * q;
                    xx += p * p;
                    yy += q * q;
                }
                if xx > 1e-14 && yy > 1e-14 {
                    s += xy / (xx * yy).sqrt();
                    n += 1;
                }
            }
            if n == 0 { 0.0 } else { (s / n as f64) as f32 }
        })
        .collect()
}

/// Level of each `LIKENESS_BANDS` band relative to the first one (dB), over the voiced
/// stretches: where the voice's energy sits.
pub fn band_balance(signal: &[f32], fs: f32) -> Vec<f32> {
    let frames = track_all(signal, fs);
    let voiced: Vec<bool> = {
        let mut v = vec![false; signal.len()];
        for w in frames.windows(2) {
            if w[0].voiced {
                let a = (w[0].time.max(0.0) as usize).min(v.len());
                let b = (w[1].time.max(0.0) as usize).min(v.len()).max(a);
                for x in &mut v[a..b] {
                    *x = true;
                }
            }
        }
        v
    };
    let mut levels = Vec::new();
    for &(lo, hi) in &LIKENESS_BANDS {
        let hi = hi.min(0.45 * fs);
        let mut f = [
            Biquad::highpass(fs, lo, 0.5412),
            Biquad::highpass(fs, lo, 1.3066),
            Biquad::lowpass(fs, hi, 0.5412),
            Biquad::lowpass(fs, hi, 1.3066),
        ];
        let mut e = 0.0f64;
        for (i, &x) in signal.iter().enumerate() {
            let z = f.iter_mut().fold(x, |v, q| q.process(v));
            if voiced[i] {
                e += (z * z) as f64;
            }
        }
        levels.push(10.0 * (e.max(1e-20)).log10() as f32);
    }
    let first = levels[0];
    levels.iter().map(|l| l - first).collect()
}

/// Median first three formants (Hz) over the voiced speech frames: peaks of a 12th-order
/// LPC envelope (11 kHz, 40 ms frames). Rough per frame, steady as a median.
pub fn formant_medians(signal: &[f32], fs: f32) -> (f32, f32, f32) {
    let (x, fs_d) = downsample(signal, fs, 11_025.0);
    let ratio = fs / fs_d;
    let pitch = track_all(signal, fs);
    let voiced_at = |t: f64| -> bool {
        let i = pitch.partition_point(|f| f.time < t);
        pitch.get(i.min(pitch.len().saturating_sub(1))).is_some_and(|f| f.voiced)
    };
    let (mut f1s, mut f2s, mut f3s) = (Vec::new(), Vec::new(), Vec::new());
    for (p, w) in speech_frames(signal, fs) {
        if !voiced_at((p + w / 2) as f64) {
            continue;
        }
        let s = (p as f32 / ratio) as usize;
        let n = (w as f32 / ratio) as usize;
        if s + n > x.len() || n < 64 {
            continue;
        }
        let mut frame = Vec::with_capacity(n);
        let mut prev = 0.0f64;
        for i in 0..n {
            let v = x[s + i] as f64;
            let pre = v - 0.97 * prev;
            prev = v;
            let wv = 0.54 - 0.46 * (2.0 * std::f64::consts::PI * i as f64 / (n - 1) as f64).cos();
            frame.push(pre * wv);
        }
        let Some(a) = lpc(&frame, 12) else { continue };
        let bins = 500;
        let env = lpc_envelope(&a, fs_d, 5000.0, bins);
        let df = 5000.0 / (bins - 1) as f32;
        let peaks: Vec<f32> = (1..bins - 1).filter(|&k| env[k] > env[k - 1] && env[k] >= env[k + 1]).map(|k| k as f32 * df).filter(|&f| f > 200.0).collect();
        let f1 = peaks.iter().copied().find(|&f| f < 1200.0);
        let Some(f1) = f1 else { continue };
        let f2 = peaks.iter().copied().find(|&f| f > f1 + 250.0 && f < 3000.0);
        let Some(f2) = f2 else { continue };
        let f3 = peaks.iter().copied().find(|&f| f > f2 + 250.0 && f < 4500.0);
        f1s.push(f1);
        f2s.push(f2);
        if let Some(f3) = f3 {
            f3s.push(f3);
        }
    }
    let med = |v: &mut Vec<f32>| -> f32 {
        if v.is_empty() {
            return 0.0;
        }
        v.sort_by(|a, b| a.partial_cmp(b).unwrap());
        v[v.len() / 2]
    };
    (med(&mut f1s), med(&mut f2s), med(&mut f3s))
}
