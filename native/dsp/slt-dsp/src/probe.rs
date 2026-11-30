//! Safe acoustic calibration chirp, channel identification probes, and procedural test audio.

use std::f32::consts::PI;

/// Default conservative digital calibration gain (-24 dBFS).
pub const DEFAULT_SAFE_PROBE_DBFS: f32 = -24.0;

#[inline]
pub fn db_to_linear(db: f32) -> f32 {
    if db <= -120.0 {
        0.0
    } else {
        10.0f32.powf(db / 20.0)
    }
}

/// Generates a Hann-windowed logarithmic sine sweep (chirp) in mono `f32`.
/// Default calibration band per spec §6.2: `500 Hz` to `6000 Hz`, duration `80 ms`, `-24 dBFS`.
pub fn generate_log_chirp(
    sample_rate: u32,
    duration_ms: f32,
    f_start_hz: f32,
    f_end_hz: f32,
    gain_dbfs: f32,
) -> Vec<f32> {
    let sr = sample_rate.max(8_000) as f64;
    let total_samples = ((duration_ms.max(10.0) as f64 * sr) / 1000.0).round() as usize;
    if total_samples < 8 {
        return Vec::new();
    }

    // Clamp gain strictly below -3 dBFS for safety during calibration probes
    let safe_db = gain_dbfs.clamp(-60.0, -3.0);
    let amp = db_to_linear(safe_db) as f64;
    let f0 = f_start_hz.clamp(120.0, (sr as f32) * 0.45) as f64;
    let f1 = f_end_hz.clamp(f0 as f32 + 100.0, (sr as f32) * 0.48) as f64;
    let t_sec = (total_samples as f64) / sr;
    let ratio = f1 / f0;
    let ln_ratio = ratio.ln();

    let mut out = Vec::with_capacity(total_samples);
    let denom = (total_samples - 1) as f64;
    for n in 0..total_samples {
        let t = (n as f64) / sr;
        let phase =
            2.0 * std::f64::consts::PI * f0 * t_sec * ((ratio.powf(t / t_sec) - 1.0) / ln_ratio);
        let hann = 0.5 * (1.0 - (2.0 * std::f64::consts::PI * (n as f64) / denom).cos());
        out.push((amp * hann * phase.sin()) as f32);
    }
    out
}

/// Generates distinct sub-band chirps for simultaneous/interleaved multi-speaker validation (§6.5).
pub fn generate_orthogonal_probe(
    sample_rate: u32,
    speaker_index: usize,
    total_speakers: usize,
    gain_dbfs: f32,
) -> Vec<f32> {
    let slots = total_speakers.clamp(2, 6);
    let idx = speaker_index % slots;
    let min_hz = 550.0f32;
    let max_hz = 5800.0f32;
    let span = (max_hz - min_hz) / (slots as f32);
    let f0 = min_hz + (idx as f32) * span + 40.0;
    let f1 = (f0 + span - 80.0).max(f0 + 250.0);
    generate_log_chirp(sample_rate, 75.0, f0, f1, gain_dbfs)
}

/// Generates an interleaved stereo test loop (royalty-free procedural warm chord progression with distinct L/R shimmer)
/// so bench testing (`T0`–`T2`, `QA-01`, `QA-08`, `QA-09`) never requires bundling copyrighted commercial music.
pub fn generate_procedural_stereo_demo(
    sample_rate: u32,
    duration_ms: u32,
    gain_dbfs: f32,
) -> Vec<f32> {
    let sr = sample_rate.max(8_000) as f32;
    let frames = ((duration_ms as u64 * sample_rate.max(8_000) as u64) / 1000) as usize;
    let amp = db_to_linear(gain_dbfs.clamp(-48.0, -6.0));
    let mut stereo = Vec::with_capacity(frames * 2);

    // A minor9 -> F maj7 warm pad + gentle stereo arpeggio
    let left_freqs = [220.0f32, 329.63f32, 493.88f32];
    let right_freqs = [261.63f32, 392.00f32, 659.25f32];
    let fade_frames = ((0.030 * sr) as usize).max(1).min(frames / 2);

    for n in 0..frames {
        let t = (n as f32) / sr;
        let env = if n < fade_frames {
            (n as f32) / (fade_frames as f32)
        } else if n + fade_frames >= frames {
            ((frames - 1 - n) as f32) / (fade_frames as f32)
        } else {
            1.0
        };

        let pulse_l = 0.65 + 0.35 * (2.0 * PI * 1.5 * t).sin();
        let pulse_r = 0.65 + 0.35 * (2.0 * PI * 1.5 * t + PI * 0.7).sin();

        let mut l = 0.0f32;
        let mut r = 0.0f32;
        for (k, &fl) in left_freqs.iter().enumerate() {
            let weight = 1.0 / ((k + 1) as f32);
            l += weight * (2.0 * PI * fl * t).sin();
        }
        for (k, &fr) in right_freqs.iter().enumerate() {
            let weight = 1.0 / ((k + 1) as f32);
            r += weight * (2.0 * PI * fr * t).sin();
        }

        let norm = 0.42 * amp * env;
        stereo.push((l * pulse_l * norm).clamp(-0.95, 0.95));
        stereo.push((r * pulse_r * norm).clamp(-0.95, 0.95));
    }

    stereo
}
