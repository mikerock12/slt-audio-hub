pub mod biquad;
pub mod delay;
pub mod fft;
pub mod matrix;
pub mod motion;
pub mod pipeline;
pub mod probe;
pub mod sync;

#[cfg(test)]
mod tests {
    use crate::biquad::{CrossoverMode, LinkwitzRileyCrossover, LookaheadLimiter, ThreeBandEq};
    use crate::delay::{AdaptiveDriftResampler, FractionalDelayLine};
    use crate::fft::{normalized_xcorr_direct, normalized_xcorr_fft};
    use crate::matrix::{ChannelMatrix, SmoothedMatrixProcessor, SpeakerRole};
    use crate::motion::{MotionMode, MotionParams, MotionPreset, MotionSurroundProcessor};
    use crate::pipeline::FanoutDspEngine;
    use crate::probe::{
        generate_band_soundcheck_loop, generate_log_chirp, generate_procedural_stereo_demo,
        SoundCheckMixMode, DEFAULT_SAFE_PROBE_DBFS,
    };
    use crate::sync::{
        build_delay_plan, estimate_probe, robust_estimate, validate_group, ProbeLimits,
        ProbeResult, SyncError, TimeMapping, ValidationOutcome,
    };

    #[test]
    fn fft_xcorr_matches_direct_xcorr_within_tolerance() {
        let chirp = generate_log_chirp(48_000, 20.0, 600.0, 5_000.0, -24.0);
        let delay_samples = 137usize;
        let mut capture = vec![0.0f32; chirp.len() + 300];
        for (i, &s) in chirp.iter().enumerate() {
            capture[delay_samples + i] += 0.65 * s;
        }

        let fft_corr = normalized_xcorr_fft(&chirp, &capture, 250);
        let dir_corr = normalized_xcorr_direct(&chirp, &capture, 250);
        assert_eq!(fft_corr.len(), dir_corr.len());
        for (a, b) in fft_corr.iter().zip(dir_corr.iter()) {
            assert!((a - b).abs() < 1e-3, "FFT vs direct mismatch: {a} vs {b}");
        }
    }

    #[test]
    fn estimate_probe_detects_direct_arrival_before_multipath_and_fractional_delay() {
        let sr = 48_000u32;
        let chirp = generate_log_chirp(sr, 80.0, 500.0, 6_000.0, DEFAULT_SAFE_PROBE_DBFS);

        // Simulate 125.4 ms direct path (6019.2 samples) + late room reflection at +14 ms
        let mut raw_stream = vec![0.0f32; 24_000];
        let mut frac_delay = FractionalDelayLine::new(sr, 500);
        frac_delay.set_delay_us(125_400, true);

        let mut stereo_in = vec![0.0f32; raw_stream.len() * 2];
        for (i, &s) in chirp.iter().enumerate() {
            stereo_in[2 * i] = s;
            stereo_in[2 * i + 1] = s;
        }
        frac_delay.process_interleaved(&mut stereo_in);
        for i in 0..raw_stream.len() {
            raw_stream[i] = stereo_in[2 * i];
        }

        // Add reflection 14 ms later (672 samples) with 0.85 amplitude + deterministic low noise
        let refl_offset = 672usize;
        for i in 0..(raw_stream.len() - refl_offset) {
            raw_stream[i + refl_offset] += 0.85 * stereo_in[2 * i];
        }
        for (i, sample) in raw_stream.iter_mut().enumerate() {
            let pseudo_noise = (((i * 1103515245 + 12345) & 0x7fff) as f32 / 32768.0 - 0.5) * 0.002;
            *sample += pseudo_noise;
        }

        let mapping = TimeMapping {
            sample_rate: sr,
            reference_start_monotonic_us: 1_000_000,
            capture_start_monotonic_us: 1_000_000,
            expected_route_generation: 7,
            observed_route_generation: 7,
        };
        let res = estimate_probe(&chirp, &raw_stream, mapping, ProbeLimits::default())
            .expect("probe estimation must succeed");
        assert!(res.valid, "probe must be valid: {res:?}");
        assert!(
            (res.latency_us - 125_400).abs() <= 150,
            "expected ~125400 us, got {} us",
            res.latency_us
        );
    }

    #[test]
    fn estimate_probe_rejects_clipped_and_route_changed_events() {
        let sr = 48_000u32;
        let chirp = generate_log_chirp(sr, 60.0, 500.0, 5_000.0, -12.0);
        let mut capture = vec![0.0f32; 12_000];
        for (i, &s) in chirp.iter().enumerate() {
            capture[1200 + i] = s;
        }
        capture[500] = 0.995; // Clipped spike

        let mapping = TimeMapping {
            sample_rate: sr,
            reference_start_monotonic_us: 0,
            capture_start_monotonic_us: 0,
            expected_route_generation: 1,
            observed_route_generation: 1,
        };
        let clipped_res =
            estimate_probe(&chirp, &capture, mapping, ProbeLimits::default()).unwrap();
        assert!(clipped_res.clipped);
        assert!(!clipped_res.valid);

        let route_changed_mapping = TimeMapping {
            observed_route_generation: 2,
            ..mapping
        };
        let route_res = estimate_probe(
            &chirp,
            &capture,
            route_changed_mapping,
            ProbeLimits::default(),
        )
        .unwrap();
        assert!(!route_res.valid);
    }

    #[test]
    fn robust_estimate_12_probes_rejects_outliers_and_computes_delay_plan() {
        // Spec §6.3 illustrative scenario: JBL ~125 ms, Sony ~210 ms, Philips ~340 ms
        let jbl_samples = [
            125_100, 124_900, 125_000, 125_200, 124_850, 125_050, 125_150, 124_950, 125_000,
            125_100, 124_900, 125_000, 198_000, // Multipath outlier -> rejected by MAD
        ];
        let jbl_probes: Vec<ProbeResult> = jbl_samples
            .iter()
            .map(|&lat| ProbeResult {
                latency_us: lat,
                confidence: 0.88,
                snr_db: 22.0,
                clipped: false,
                route_generation: 3,
                valid: true,
            })
            .collect();

        let jbl_stats = robust_estimate(&jbl_probes, true).expect("12 inliers must pass");
        assert_eq!(jbl_stats.accepted, 12);
        assert_eq!(jbl_stats.rejected, 1);
        assert!((jbl_stats.median_us - 125_000).abs() <= 100);

        let sony_stats = robust_estimate(
            &vec![
                ProbeResult {
                    latency_us: 210_000,
                    confidence: 0.90,
                    snr_db: 24.0,
                    clipped: false,
                    route_generation: 3,
                    valid: true,
                };
                12
            ],
            true,
        )
        .unwrap();

        let philips_stats = robust_estimate(
            &vec![
                ProbeResult {
                    latency_us: 340_000,
                    confidence: 0.85,
                    snr_db: 20.0,
                    clipped: false,
                    route_generation: 3,
                    valid: true,
                };
                12
            ],
            true,
        )
        .unwrap();

        let plan = build_delay_plan(&[jbl_stats, sony_stats, philips_stats], 0, 2_000_000).unwrap();
        assert_eq!(plan.target_arrival_us, 340_000);
        assert_eq!(plan.endpoints[0].delay_us, 215_000);
        assert_eq!(plan.endpoints[1].delay_us, 130_000);
        assert_eq!(plan.endpoints[2].delay_us, 0);

        // Verify DelayOutOfRange is reported rather than silently truncated (§6.4)
        let out_of_range = build_delay_plan(&[jbl_stats, philips_stats], 0, 100_000);
        assert!(matches!(
            out_of_range,
            Err(SyncError::DelayOutOfRange { .. })
        ));

        // Validate group before & after (§6.5)
        let report = validate_group(
            &[125_000, 210_000, 340_000],
            &[339_400, 340_100, 340_000],
            1_200,
        );
        assert!(report.reduced_spread);
        assert_eq!(report.outcome, ValidationOutcome::SyncVerified);
    }

    #[test]
    fn motion_cross_swap_satisfies_exact_mathematical_invariants_and_block_size_independence() {
        let sr = 48_000u32;
        let params = MotionParams {
            enabled: true,
            paused: true,
            mode: MotionMode::CrossSwap,
            period_sec: 12.0,
            depth: 1.0,
            manual_position: 0.0,
            wet_mix: 1.0,
            headroom_db: 0.0, // 0 dB headroom to check exact weights w=0, 0.5, 1.0
            reverse_direction: false,
        };

        // Check w = 0 (phi = 0.0 -> 100% L, 100% R), w = 0.5 (phi = 0.25), w = 1.0 (phi = 0.5 -> swapped)
        for &(phi, expected_l, expected_r) in &[
            (0.0, 0.8f32, -0.3f32),
            (0.25, 0.25f32, 0.25f32),
            (0.50, -0.3f32, 0.8f32),
            (0.75, 0.25f32, 0.25f32),
        ] {
            let mut proc = MotionSurroundProcessor::new(sr, params);
            proc.snap_parameters_for_test();
            proc.set_phase(phi);
            let mut frame = [0.8f32, -0.3f32];
            proc.process_stereo_and_center(&mut frame, None);
            assert!(
                (frame[0] - expected_l).abs() < 1e-5,
                "phi={phi} L={}",
                frame[0]
            );
            assert!(
                (frame[1] - expected_r).abs() < 1e-5,
                "phi={phi} R={}",
                frame[1]
            );
            // Sum preservation Y_L + Y_R == L + R
            assert!(((frame[0] + frame[1]) - (0.8 - 0.3)).abs() < 1e-5);
        }

        // Depth = 0 must act as identity bypass
        let mut zero_depth = MotionSurroundProcessor::new(
            sr,
            MotionParams {
                depth: 0.0,
                paused: false,
                ..params
            },
        );
        zero_depth.snap_parameters_for_test();
        let mut test_sig = [0.42f32, -0.19f32, 0.11f32, 0.73f32];
        let orig = test_sig;
        zero_depth.process_stereo_and_center(&mut test_sig, None);
        for (a, b) in test_sig.iter().zip(orig.iter()) {
            assert!((a - b).abs() < 1e-6);
        }

        // Block-size invariance: processing 1x1024 frames vs 16x64 frames must yield identical samples (§8.5)
        let running_params = MotionParams::from_preset(MotionPreset::FastPulse);
        let running_params = MotionParams {
            enabled: true,
            ..running_params
        };
        let demo = generate_procedural_stereo_demo(sr, 60, -12.0); // 2880 frames
        let mut buf_single = demo.clone();
        let mut buf_chunked = demo.clone();

        let mut p_single = MotionSurroundProcessor::new(sr, running_params);
        p_single.snap_parameters_for_test();
        let mut p_chunked = MotionSurroundProcessor::new(sr, running_params);
        p_chunked.snap_parameters_for_test();

        p_single.process_stereo_and_center(&mut buf_single, None);
        for chunk in buf_chunked.chunks_mut(128) {
            p_chunked.process_stereo_and_center(chunk, None);
        }
        for (a, b) in buf_single.iter().zip(buf_chunked.iter()) {
            assert!(
                (a - b).abs() < 1e-5,
                "block invariance mismatch: {a} vs {b}"
            );
        }
    }

    #[test]
    fn mono_source_triggers_mono_flag_in_cross_swap_while_pan_travel_moves_energy() {
        let sr = 48_000u32;
        let mut mono_buf = vec![0.0f32; 960 * 2];
        for f in 0..960 {
            let s = 0.4 * ((2.0 * std::f32::consts::PI * 440.0 * (f as f32)) / (sr as f32)).sin();
            mono_buf[2 * f] = s;
            mono_buf[2 * f + 1] = s;
        }

        let mut cross = MotionSurroundProcessor::new(
            sr,
            MotionParams {
                enabled: true,
                paused: true,
                mode: MotionMode::CrossSwap,
                depth: 1.0,
                headroom_db: 0.0,
                ..MotionParams::default()
            },
        );
        cross.snap_parameters_for_test();
        cross.set_phase(0.33);
        let mut cross_out = mono_buf.clone();
        cross.process_stereo_and_center(&mut cross_out, None);
        assert!(cross.telemetry().input_appears_mono);
        // Cross-Swap on L==R keeps L==R
        assert!((cross_out[20] - cross_out[21]).abs() < 1e-6);

        // Pan Travel on the exact same mono buffer produces distinct L and R gains!
        let mut travel = MotionSurroundProcessor::new(
            sr,
            MotionParams {
                enabled: true,
                paused: true,
                mode: MotionMode::PanTravel,
                depth: 1.0,
                wet_mix: 1.0,
                headroom_db: 0.0,
                ..MotionParams::default()
            },
        );
        travel.snap_parameters_for_test();
        travel.set_phase(0.10); // Asymmetric pan position
        let mut travel_out = mono_buf;
        travel.process_stereo_and_center(&mut travel_out, None);
        assert!((travel_out[20] - travel_out[21]).abs() > 0.02);
    }

    #[test]
    fn matrix_crossover_limiter_and_resampler_respect_safety_bounds() {
        let sr = 48_000u32;
        let mut matrix =
            SmoothedMatrixProcessor::new(sr, ChannelMatrix::from_role(SpeakerRole::Left, 0.0));
        matrix.set_target(ChannelMatrix::from_role(SpeakerRole::Right, 0.0), 30.0);

        let mut dst = vec![0.0f32; 2400 * 2];
        let mut full_src = Vec::with_capacity(2400 * 2);
        for _ in 0..2400 {
            full_src.push(0.9);
            full_src.push(-0.4);
        }
        matrix.process_from_source(&full_src, &mut dst);
        // After 30ms (1440 frames), Right channel (-0.4) must dominate both physical channels of the Right speaker
        assert!((dst[2399 * 2] - (-0.4)).abs() < 1e-3);
        assert!((dst[2399 * 2 + 1] - (-0.4)).abs() < 1e-3);

        // Crossover + Limiter ceiling check
        let mut sub_xover = LinkwitzRileyCrossover::new(sr, 90.0, CrossoverMode::SubLowPass);
        let mut limiter = LookaheadLimiter::new(sr, -0.5);
        let mut hot = vec![2.5f32; 1024]; // Overdriven input
        sub_xover.process_interleaved(&mut hot);
        limiter.process_interleaved(&mut hot);
        for &s in &hot {
            assert!(
                s.is_finite() && s.abs() <= 0.95,
                "limiter ceiling violated: {s}"
            );
        }

        // Resampler ±200 ppm bound check
        let mut resampler = AdaptiveDriftResampler::new(200.0);
        resampler.observe_timing_error(50_000, 1.0); // Huge spike -> must clamp at +200 ppm
        let mut out_rs = vec![0.0f32; 2200];
        let written = resampler.process(&full_src[..2000], &mut out_rs);
        assert!(written > 990 && written <= 1005);
        assert!(resampler.current_ppm().abs() <= 200.001);

        // Multi-endpoint FanoutDspEngine smoke check
        let mut engine = FanoutDspEngine::new(sr, 2, 512);
        engine.set_endpoint_delay_us(0, 10_000, true);
        let mut out_a = vec![0.0f32; 1024];
        let mut out_b = vec![0.0f32; 1024];
        {
            let mut slices: [&mut [f32]; 2] = [&mut out_a, &mut out_b];
            engine.process_master_block(&full_src[..1024], &mut slices);
        }
        assert_eq!(engine.timeline_frames(), 512);
    }

    #[test]
    fn estimate_probe_recovers_high_bluetooth_latency_with_strong_low_freq_room_rumble() {
        let sr = 48_000u32;
        let chirp = generate_log_chirp(sr, 80.0, 500.0, 6_000.0, DEFAULT_SAFE_PROBE_DBFS);

        // Simulate POCO X7 Pro + SP600 real scenario: 868.8 ms latency inside a 2.0 s window
        // plus strong 60 Hz & 120 Hz room HVAC rumble that is louder than the chirp itself.
        let mut capture = vec![0.0f32; (sr as usize) * 2];
        let delay_samples = ((0.8688 * sr as f64).round()) as usize;
        for (i, sample) in capture.iter_mut().enumerate() {
            let t = (i as f32) / (sr as f32);
            let hvac_rumble = 0.14 * (2.0 * std::f32::consts::PI * 60.0 * t).sin()
                + 0.08 * (2.0 * std::f32::consts::PI * 120.0 * t).sin();
            *sample = hvac_rumble;
        }
        for (i, &c) in chirp.iter().enumerate() {
            capture[delay_samples + i] += 0.35 * c; // Attenuated room pickup
        }

        let mapping = TimeMapping {
            sample_rate: sr,
            reference_start_monotonic_us: 5_000_000,
            capture_start_monotonic_us: 5_000_000,
            expected_route_generation: 2,
            observed_route_generation: 2,
        };
        let res = estimate_probe(&chirp, &capture, mapping, ProbeLimits::default())
            .expect("868.8 ms probe with rumble must succeed");
        assert!(
            res.valid,
            "probe with low-freq rumble must be valid: {res:?}"
        );
        assert!(
            (res.latency_us - 868_800).abs() <= 200,
            "expected ~868800 us, got {} us",
            res.latency_us
        );
    }

    #[test]
    fn three_band_eq_shapes_bass_mid_treble_and_engine_mutes_smoothly() {
        let sr = 48_000u32;
        let mut eq = ThreeBandEq::new(sr);

        // Unity 0 dB must pass signal unchanged
        let mut unity_buf = vec![0.25f32, -0.35f32, 0.15f32, 0.45f32];
        let orig = unity_buf.clone();
        eq.process_interleaved(&mut unity_buf);
        for (a, b) in unity_buf.iter().zip(orig.iter()) {
            assert!((a - b).abs() < 1e-6);
        }

        // Measure 80 Hz bass boost (+9 dB) vs flat
        let make_sine = |freq_hz: f32| -> Vec<f32> {
            let frames = 4800usize;
            let mut buf = Vec::with_capacity(frames * 2);
            for f in 0..frames {
                let s =
                    0.2 * (2.0 * std::f32::consts::PI * freq_hz * (f as f32) / (sr as f32)).sin();
                buf.push(s);
                buf.push(s);
            }
            buf
        };
        let rms = |buf: &[f32]| -> f32 {
            let skip = buf.len() / 2;
            let e: f64 = buf[skip..].iter().map(|&x| (x as f64) * (x as f64)).sum();
            (e / ((buf.len() - skip) as f64)).sqrt() as f32
        };

        let bass_in = make_sine(75.0);
        let mut bass_boosted = bass_in.clone();
        eq.set_gains_db(9.0, 0.0, 0.0);
        eq.process_interleaved(&mut bass_boosted);
        assert!(rms(&bass_boosted) > rms(&bass_in) * 1.8);

        let treble_in = make_sine(8_000.0);
        let mut treble_cut = treble_in.clone();
        eq.set_gains_db(0.0, 0.0, -9.0);
        eq.process_interleaved(&mut treble_cut);
        assert!(rms(&treble_cut) < rms(&treble_in) * 0.65);

        // Verify per-endpoint smooth mute + 3-band EQ inside FanoutDspEngine
        let mut engine = FanoutDspEngine::new(sr, 2, 512);
        engine.set_endpoint_eq_and_mute(0, true, 0.0, 0.0, 0.0, 0.0); // Muted speaker A
        engine.set_endpoint_eq_and_mute(1, false, 0.0, 6.0, 0.0, 3.0); // Active boosted speaker B
        let src = make_sine(440.0);
        let mut out_a = vec![0.0f32; 1024];
        let mut out_b = vec![0.0f32; 1024];
        for chunk in src.chunks(1024).take(4) {
            if chunk.len() == 1024 {
                engine.load_and_process_master(chunk);
                engine.render_endpoint_from_loaded(0, &mut out_a);
                engine.render_endpoint_from_loaded(1, &mut out_b);
            }
        }
        // After > 30 ms ramp, muted speaker A must be near silence while B plays cleanly
        assert!(
            rms(&out_a) < 1e-3,
            "muted speaker A should be silent: {}",
            rms(&out_a)
        );
        assert!(
            rms(&out_b) > 0.05,
            "active speaker B should play cleanly: {}",
            rms(&out_b)
        );
    }

    #[test]
    fn procedural_band_soundcheck_loop_has_stereo_width_and_stays_below_clipping() {
        let sr = 48_000u32;
        for mode in [
            SoundCheckMixMode::FullBand,
            SoundCheckMixMode::DrumsAndBass,
            SoundCheckMixMode::StereoGuitars,
            SoundCheckMixMode::LeftRightVerify,
        ] {
            let loop_buf = generate_band_soundcheck_loop(sr, 1, -12.0, mode);
            assert!(loop_buf.len() >= 100_000);
            let mut max_abs = 0.0f32;
            let mut diff_energy = 0.0f64;
            for f in 0..(loop_buf.len() / 2) {
                let l = loop_buf[2 * f];
                let r = loop_buf[2 * f + 1];
                assert!(l.is_finite() && r.is_finite());
                max_abs = max_abs.max(l.abs()).max(r.abs());
                let d = (l - r) as f64;
                diff_energy += d * d;
            }
            assert!(
                max_abs > 0.02 && max_abs <= 0.96,
                "mode={mode:?} max_abs={max_abs}"
            );
            assert!(
                diff_energy > 1e-3,
                "mode={mode:?} must contain real stereo separation"
            );
        }
    }
}
