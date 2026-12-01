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

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SoundCheckMixMode {
    FullBand,
    DrumsAndBass,
    StereoGuitars,
    LeftRightVerify,
}

impl SoundCheckMixMode {
    pub fn from_ordinal(ordinal: i32) -> Self {
        match ordinal {
            1 => Self::DrumsAndBass,
            2 => Self::StereoGuitars,
            3 => Self::LeftRightVerify,
            _ => Self::FullBand,
        }
    }
}

/// Generates a royalty-free procedural studio sound-check groove (112 BPM, 4-bar cycle: Am7 -> Fmaj7 -> Cmaj7 -> G6)
/// featuring Bass Guitar (Graves), Drums (Kick, Snare, Stereo Hi-Hat for transients/sync & treble),
/// Left Overdrive Rhythm Guitar (Mids/L) and Right Clean Arpeggio Guitar (Mids-Treble/R).
pub fn generate_band_soundcheck_loop(
    sample_rate: u32,
    bars: u32,
    gain_dbfs: f32,
    mode: SoundCheckMixMode,
) -> Vec<f32> {
    let sr = sample_rate.max(8_000) as f32;
    let bpm = 112.0f32;
    let beats_per_bar = 4.0f32;
    let beat_sec = 60.0 / bpm;
    let bar_sec = beat_sec * beats_per_bar;
    let total_bars = bars.clamp(1, 8);
    let total_sec = bar_sec * (total_bars as f32);
    let total_frames = (total_sec * sr).round() as usize;
    let amp = db_to_linear(gain_dbfs.clamp(-42.0, -4.0));

    // Chord roots (Hz) for 4-bar rock/pop progression: Am7 -> Fmaj7 -> Cmaj7 -> G6
    let bass_roots = [55.00f32, 43.65f32, 65.41f32, 49.00f32]; // A1, F1, C2, G1
    let bass_fifths = [82.41f32, 65.41f32, 98.00f32, 73.42f32]; // E2, C2, G2, D2

    // Rhythm guitar triads on Left (warm crunch, mids)
    let rhythm_chords: [[f32; 3]; 4] = [
        [220.00, 261.63, 329.63], // Am (A3, C4, E4)
        [174.61, 220.00, 261.63], // F  (F3, A3, C4)
        [261.63, 329.63, 392.00], // C  (C4, E4, G4)
        [196.00, 246.94, 293.66], // G  (G3, B3, D4)
    ];

    // Lead guitar 8th-note arpeggio on Right (bright stereo shimmer)
    let lead_arps: [[f32; 4]; 4] = [
        [440.00, 523.25, 659.25, 783.99], // A4, C5, E5, G5
        [349.23, 440.00, 523.25, 659.25], // F4, A4, C5, E5
        [523.25, 659.25, 783.99, 987.77], // C5, E5, G5, B5
        [392.00, 493.88, 587.33, 783.99], // G4, B4, D5, G5
    ];

    let include_drums_bass = matches!(
        mode,
        SoundCheckMixMode::FullBand | SoundCheckMixMode::DrumsAndBass
    );
    let include_guitars = matches!(
        mode,
        SoundCheckMixMode::FullBand | SoundCheckMixMode::StereoGuitars
    );

    let mut out = Vec::with_capacity(total_frames * 2);
    let mut prng: u32 = 0x1357_9BDF;
    let mut prev_noise = 0.0f32;
    let mut snare_lp = 0.0f32;
    let fade_frames = ((0.012 * sr) as usize).max(1).min(total_frames / 4);

    let sixteenth_sec = beat_sec * 0.25;
    let eighth_sec = beat_sec * 0.5;

    for n in 0..total_frames {
        let t = (n as f32) / sr;
        let bar_idx = ((t / bar_sec).floor() as usize) % 4;
        let t_in_bar = t - (t / bar_sec).floor() * bar_sec;
        let beat_in_bar = t_in_bar / beat_sec;
        let step_16 = ((t_in_bar / sixteenth_sec).floor() as usize) % 16;
        let t_in_16 = t_in_bar - (step_16 as f32) * sixteenth_sec;
        let step_8 = ((t_in_bar / eighth_sec).floor() as usize) % 8;
        let t_in_8 = t_in_bar - (step_8 as f32) * eighth_sec;

        // Deterministic white noise via xorshift32 (zero external RNG deps)
        prng ^= prng << 13;
        prng ^= prng >> 17;
        prng ^= prng << 5;
        let white = ((prng as f32) / (u32::MAX as f32)) * 2.0 - 1.0;
        let hp_noise = white - prev_noise;
        prev_noise = white * 0.65 + prev_noise * 0.35;
        snare_lp += 0.22 * (white - snare_lp);

        let mut l = 0.0f32;
        let mut r = 0.0f32;

        if mode == SoundCheckMixMode::LeftRightVerify {
            // Alternating musical chord ping: 2 beats Left, 2 beats Right
            let is_left_turn = beat_in_bar < 2.0;
            let local_t = if is_left_turn {
                t_in_bar
            } else {
                t_in_bar - 2.0 * beat_sec
            };
            let env = (1.0 - (local_t / (2.0 * beat_sec)).clamp(0.0, 1.0)).powf(0.4)
                * (local_t * 40.0).min(1.0);
            let tone = 0.55 * (2.0 * PI * 329.63 * t).sin()
                + 0.30 * (2.0 * PI * 440.00 * t).sin()
                + 0.15 * (2.0 * PI * 659.25 * t).sin();
            if is_left_turn {
                l = tone * env * 0.85;
            } else {
                r = tone * env * 0.85;
            }
        } else {
            if include_drums_bass {
                // 1) Kick drum on steps 0, 6, 8, 10 (punchy sync transient + deep sub)
                let kick_trigger = matches!(step_16, 0 | 6 | 8 | 10);
                if kick_trigger {
                    let k_env = (-t_in_16 * 18.0).exp();
                    let k_pitch = 48.0 + 92.0 * (-t_in_16 * 34.0).exp();
                    let k_click = (-t_in_16 * 220.0).exp() * 0.35 * white;
                    let kick = (k_env * (2.0 * PI * k_pitch * t_in_16).sin() + k_click) * 0.62;
                    l += kick;
                    r += kick;
                }

                // 2) Snare drum on beats 2 & 4 (steps 4 and 12)
                if step_16 == 4 || step_16 == 12 {
                    let s_body_env = (-t_in_16 * 26.0).exp();
                    let s_wire_env = (-t_in_16 * 16.0).exp();
                    let body = s_body_env
                        * (0.7 * (2.0 * PI * 192.0 * t_in_16).sin()
                            + 0.3 * (2.0 * PI * 320.0 * t_in_16).sin());
                    let wire = s_wire_env * (snare_lp - white * 0.25) * 0.85;
                    let snare = (body + wire) * 0.44;
                    l += snare * 0.53;
                    r += snare * 0.47;
                }

                // 3) Crisp Stereo Hi-Hat on every 8th + ghost 16ths (tests treble clarity)
                let hh_accent = if (step_16 & 3) == 0 {
                    1.0
                } else if (step_16 & 1) == 0 {
                    0.68
                } else {
                    0.36
                };
                let hh_env = (-t_in_16 * 58.0).exp() * hh_accent;
                let metallic = 0.65 * hp_noise
                    + 0.20 * (2.0 * PI * 6_400.0 * t).sin()
                    + 0.15 * (2.0 * PI * 9_150.0 * t).sin();
                let hihat = hh_env * metallic * 0.24;
                l += hihat * 0.38;
                r += hihat * 0.62;

                // 4) Electric Bass groove (warm fundamental + 2nd/3rd harmonics)
                let bass_freq = match step_8 {
                    0 | 1 | 4 => bass_roots[bar_idx],
                    2 | 5 => bass_roots[bar_idx] * 2.0, // Octave bounce
                    3 | 6 => bass_fifths[bar_idx],
                    _ => bass_roots[(bar_idx + 1) % 4], // Approach note
                };
                let bass_env = (-t_in_8 * 5.8).exp() * (t_in_8 * 90.0).min(1.0);
                let bass_tone = 0.68 * (2.0 * PI * bass_freq * t).sin()
                    + 0.24 * (2.0 * PI * bass_freq * 2.0 * t).sin()
                    + 0.08 * (2.0 * PI * bass_freq * 3.0 * t).sin();
                let bass = (bass_tone * 1.35).tanh() * bass_env * 0.46;
                l += bass;
                r += bass;
            }

            if include_guitars {
                // 5) Left Electric Rhythm Guitar (warm overdrive crunch, strong mid presence)
                let strum_accent = match step_8 {
                    0 | 3 | 6 => 1.0,
                    2 | 4 => 0.65,
                    _ => 0.35,
                };
                let g_env = (-t_in_8 * 6.5).exp() * (t_in_8 * 120.0).min(1.0) * strum_accent;
                let chord = rhythm_chords[bar_idx];
                let mut g_raw = 0.0f32;
                for &f in &chord {
                    g_raw += 0.45 * (2.0 * PI * f * t).sin()
                        + 0.28 * (2.0 * PI * f * 2.0 * t).sin()
                        + 0.14 * (2.0 * PI * f * 3.0 * t).sin();
                }
                let g_crunch = (g_raw * 1.8).tanh() * g_env * 0.30;
                l += g_crunch * 0.86;
                r += g_crunch * 0.14;

                // 6) Right Electric Lead Guitar Arpeggio (bright stereo sparkle)
                let lead_note = lead_arps[bar_idx][step_8 % 4];
                let lead_env = (-t_in_8 * 8.2).exp() * (t_in_8 * 140.0).min(1.0);
                let shimmer = 1.0 + 0.004 * (2.0 * PI * 4.5 * t).sin();
                let lead_sig = (0.58 * (2.0 * PI * lead_note * shimmer * t).sin()
                    + 0.27 * (2.0 * PI * lead_note * 2.0 * t).sin()
                    + 0.15 * (2.0 * PI * lead_note * 3.0 * t).sin())
                    * lead_env
                    * 0.28;
                l += lead_sig * 0.16;
                r += lead_sig * 0.84;
            }
        }

        // Seamless edge fade for click-free looping
        let loop_env = if n < fade_frames {
            (n as f32) / (fade_frames as f32)
        } else if n + fade_frames >= total_frames {
            ((total_frames - 1 - n) as f32) / (fade_frames as f32)
        } else {
            1.0
        };

        let out_l = (l * amp * loop_env).tanh().clamp(-0.95, 0.95);
        let out_r = (r * amp * loop_env).tanh().clamp(-0.95, 0.95);
        out.push(out_l);
        out.push(out_r);
    }

    out
}
