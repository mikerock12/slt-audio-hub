//! JNI bindings exposing `slt-dsp` to Kotlin (`br.com.smellsliketech.audiohub.audio.engine.RustDspNative`).
//! Real-time callbacks copy primitive `jfloat` arrays without allocating inside the DSP loop.

use jni::objects::{JClass, JFloatArray, JLongArray};
use jni::sys::{jboolean, jfloat, jint, jlong, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use slt_dsp::biquad::CrossoverMode;
use slt_dsp::matrix::SpeakerRole;
use slt_dsp::motion::{MotionMode, MotionParams};
use slt_dsp::pipeline::FanoutDspEngine;
use slt_dsp::probe::{
    generate_band_soundcheck_loop, generate_log_chirp, generate_procedural_stereo_demo,
    SoundCheckMixMode,
};
use slt_dsp::sync::{
    build_delay_plan, estimate_probe, robust_estimate, ProbeLimits, ProbeResult, TimeMapping,
};

#[no_mangle]
pub extern "system" fn Java_br_com_smellsliketech_audiohub_audio_engine_RustDspNative_nativeGenerateLogChirp<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    sample_rate: jint,
    duration_ms: jfloat,
    f_start_hz: jfloat,
    f_end_hz: jfloat,
    gain_dbfs: jfloat,
) -> JFloatArray<'local> {
    let chirp = generate_log_chirp(
        sample_rate.max(8_000) as u32,
        duration_ms,
        f_start_hz,
        f_end_hz,
        gain_dbfs,
    );
    let out = env
        .new_float_array(chirp.len() as i32)
        .expect("Failed to allocate JFloatArray for chirp");
    let _ = env.set_float_array_region(&out, 0, &chirp);
    out
}

#[no_mangle]
pub extern "system" fn Java_br_com_smellsliketech_audiohub_audio_engine_RustDspNative_nativeGenerateDemoStereo<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    sample_rate: jint,
    duration_ms: jint,
    gain_dbfs: jfloat,
) -> JFloatArray<'local> {
    let stereo = generate_procedural_stereo_demo(
        sample_rate.max(8_000) as u32,
        duration_ms.max(100) as u32,
        gain_dbfs,
    );
    let out = env
        .new_float_array(stereo.len() as i32)
        .expect("Failed to allocate JFloatArray for demo audio");
    let _ = env.set_float_array_region(&out, 0, &stereo);
    out
}

#[no_mangle]
pub extern "system" fn Java_br_com_smellsliketech_audiohub_audio_engine_RustDspNative_nativeGenerateBandSoundCheck<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    sample_rate: jint,
    bars: jint,
    gain_dbfs: jfloat,
    mix_mode_ordinal: jint,
) -> JFloatArray<'local> {
    let stereo = generate_band_soundcheck_loop(
        sample_rate.max(8_000) as u32,
        bars.clamp(1, 8) as u32,
        gain_dbfs,
        SoundCheckMixMode::from_ordinal(mix_mode_ordinal),
    );
    let out = env
        .new_float_array(stereo.len() as i32)
        .expect("Failed to allocate JFloatArray for band soundcheck");
    let _ = env.set_float_array_region(&out, 0, &stereo);
    out
}

/// Returns `[latency_us_f32_hi, latency_us_lo_or_direct, confidence, snr_db, clipped(1/0), valid(1/0)]`
/// packed into a 5-element `float[]`: `[latency_ms, confidence, snr_db, clipped, valid]`.
#[no_mangle]
pub extern "system" fn Java_br_com_smellsliketech_audiohub_audio_engine_RustDspNative_nativeEstimateProbe<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    reference: JFloatArray<'local>,
    capture: JFloatArray<'local>,
    sample_rate: jint,
    ref_start_us: jlong,
    cap_start_us: jlong,
    expected_route_gen: jlong,
    observed_route_gen: jlong,
) -> JFloatArray<'local> {
    let ref_len = env.get_array_length(&reference).unwrap_or(0).max(0) as usize;
    let cap_len = env.get_array_length(&capture).unwrap_or(0).max(0) as usize;
    let mut ref_buf = vec![0.0f32; ref_len];
    let mut cap_buf = vec![0.0f32; cap_len];
    let _ = env.get_float_array_region(&reference, 0, &mut ref_buf);
    let _ = env.get_float_array_region(&capture, 0, &mut cap_buf);

    let mapping = TimeMapping {
        sample_rate: sample_rate.max(8_000) as u32,
        reference_start_monotonic_us: ref_start_us,
        capture_start_monotonic_us: cap_start_us,
        expected_route_generation: expected_route_gen.max(0) as u64,
        observed_route_generation: observed_route_gen.max(0) as u64,
    };

    let packed: [f32; 5] = match estimate_probe(&ref_buf, &cap_buf, mapping, ProbeLimits::default())
    {
        Ok(r) => [
            (r.latency_us as f32) / 1000.0,
            r.confidence,
            r.snr_db,
            if r.clipped { 1.0 } else { 0.0 },
            if r.valid { 1.0 } else { 0.0 },
        ],
        Err(_) => [0.0, 0.0, -60.0, 0.0, 0.0],
    };

    let out = env
        .new_float_array(5)
        .expect("Failed to allocate probe result array");
    let _ = env.set_float_array_region(&out, 0, &packed);
    out
}

/// Computes robust median/MAD/jitter from valid probe latencies (in microseconds).
/// Returns `[median_us, mad_us, jitter_us, accepted_count, rejected_count, complete_twelve(1/0)]`.
#[no_mangle]
pub extern "system" fn Java_br_com_smellsliketech_audiohub_audio_engine_RustDspNative_nativeRobustEstimate<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    latencies_us: JLongArray<'local>,
    require_twelve: jboolean,
) -> JLongArray<'local> {
    let len = env.get_array_length(&latencies_us).unwrap_or(0).max(0) as usize;
    let mut raw = vec![0i64; len];
    let _ = env.get_long_array_region(&latencies_us, 0, &mut raw);

    let probes: Vec<ProbeResult> = raw
        .into_iter()
        .map(|lat| ProbeResult {
            latency_us: lat,
            confidence: 0.85,
            snr_db: 20.0,
            clipped: false,
            route_generation: 1,
            valid: lat >= 0,
        })
        .collect();

    let packed: [i64; 6] = match robust_estimate(&probes, require_twelve == JNI_TRUE) {
        Ok(s) => [
            s.median_us,
            s.mad_us as i64,
            s.jitter_us as i64,
            s.accepted as i64,
            s.rejected as i64,
            if s.complete_twelve { 1 } else { 0 },
        ],
        Err(_) => [-1, 0, 0, 0, len as i64, 0],
    };

    // Touch build_delay_plan symbol so linker retains complete sync planner validation
    let _ = build_delay_plan;

    let out = env
        .new_long_array(6)
        .expect("Failed to allocate robust stats array");
    let _ = env.set_long_array_region(&out, 0, &packed);
    out
}

#[no_mangle]
pub extern "system" fn Java_br_com_smellsliketech_audiohub_audio_engine_RustDspNative_nativeCreateEngine(
    _env: JNIEnv,
    _class: JClass,
    sample_rate: jint,
    endpoint_count: jint,
    max_block_frames: jint,
) -> jlong {
    let engine = Box::new(FanoutDspEngine::new(
        sample_rate.max(8_000) as u32,
        endpoint_count.clamp(1, 8) as usize,
        max_block_frames.max(256) as usize,
    ));
    Box::into_raw(engine) as jlong
}

/// # Safety
/// `handle` must be a valid pointer returned by `nativeCreateEngine` and not yet destroyed.
#[no_mangle]
pub unsafe extern "system" fn Java_br_com_smellsliketech_audiohub_audio_engine_RustDspNative_nativeDestroyEngine(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    if handle != 0 {
        let _ = Box::from_raw(handle as *mut FanoutDspEngine);
    }
}

/// # Safety
/// `handle` must be a valid `FanoutDspEngine` pointer.
#[no_mangle]
pub unsafe extern "system" fn Java_br_com_smellsliketech_audiohub_audio_engine_RustDspNative_nativeConfigureMotion(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    enabled: jboolean,
    paused: jboolean,
    mode_ordinal: jint,
    period_sec: jfloat,
    depth: jfloat,
    manual_pos: jfloat,
    wet_mix: jfloat,
    headroom_db: jfloat,
) {
    if handle == 0 {
        return;
    }
    let engine = &mut *(handle as *mut FanoutDspEngine);
    let mode = match mode_ordinal {
        0 => MotionMode::CrossSwap,
        1 => MotionMode::PanTravel,
        2 => MotionMode::CenterFlow,
        3 => MotionMode::Orbit,
        _ => MotionMode::Manual,
    };
    engine.set_motion_params(MotionParams {
        enabled: enabled == JNI_TRUE,
        paused: paused == JNI_TRUE,
        mode,
        period_sec,
        depth,
        manual_position: manual_pos,
        wet_mix,
        headroom_db,
        reverse_direction: false,
    });
}

/// # Safety
/// `handle` must be a valid `FanoutDspEngine` pointer.
#[no_mangle]
pub unsafe extern "system" fn Java_br_com_smellsliketech_audiohub_audio_engine_RustDspNative_nativeSetEndpointConfig(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    endpoint_index: jint,
    delay_us: jlong,
    role_ordinal: jint,
    gain_db: jfloat,
    crossover_mode: jint,
    crossover_hz: jfloat,
) -> jboolean {
    if handle == 0 || endpoint_index < 0 {
        return JNI_FALSE;
    }
    let engine = &mut *(handle as *mut FanoutDspEngine);
    let idx = endpoint_index as usize;
    let role = match role_ordinal {
        0 => SpeakerRole::StereoMirror,
        1 => SpeakerRole::Left,
        2 => SpeakerRole::Right,
        3 => SpeakerRole::Center,
        4 => SpeakerRole::Mono,
        5 => SpeakerRole::SubwooferLfe,
        6 => SpeakerRole::SurroundLeft,
        _ => SpeakerRole::SurroundRight,
    };
    let xmode = match crossover_mode {
        1 => CrossoverMode::MainHighPass,
        2 => CrossoverMode::SubLowPass,
        _ => CrossoverMode::Bypass,
    };
    let ok1 = engine.set_endpoint_delay_us(idx, delay_us.max(0) as u64, false);
    let ok2 = engine.set_endpoint_role(idx, role, gain_db, 40.0);
    let ok3 = engine.set_endpoint_crossover(idx, crossover_hz, xmode);
    if ok1 && ok2 && ok3 {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

/// Updates per-endpoint mute state (30 ms click-free ramp), trim gain, and 3-band EQ (Graves/Médios/Agudos).
/// # Safety
/// `handle` must be a valid `FanoutDspEngine` pointer.
#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub unsafe extern "system" fn Java_br_com_smellsliketech_audiohub_audio_engine_RustDspNative_nativeSetEndpointEqAndMute(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    endpoint_index: jint,
    muted: jboolean,
    gain_db: jfloat,
    bass_db: jfloat,
    mid_db: jfloat,
    treble_db: jfloat,
) -> jboolean {
    if handle == 0 || endpoint_index < 0 {
        return JNI_FALSE;
    }
    let engine = &mut *(handle as *mut FanoutDspEngine);
    let ok = engine.set_endpoint_eq_and_mute(
        endpoint_index as usize,
        muted == JNI_TRUE,
        gain_db,
        bass_db,
        mid_db,
        treble_db,
    );
    if ok {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

/// Loads and processes a master stereo block through Motion Surround once without heap allocation.
/// Returns telemetry `[phase, w, mono_warn]`.
/// # Safety
/// `handle` must be a valid `FanoutDspEngine` pointer.
#[no_mangle]
pub unsafe extern "system" fn Java_br_com_smellsliketech_audiohub_audio_engine_RustDspNative_nativeLoadMasterBlock<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    master_in: JFloatArray<'local>,
) -> JFloatArray<'local> {
    let telem_arr = env.new_float_array(3).expect("telemetry array");
    if handle == 0 {
        return telem_arr;
    }
    let engine = &mut *(handle as *mut FanoutDspEngine);
    let len = env.get_array_length(&master_in).unwrap_or(0).max(0) as usize;
    let copy_len = {
        let scratch = engine.jni_in_scratch_mut(len);
        let n = scratch.len();
        if n > 0 {
            let _ = env.get_float_array_region(&master_in, 0, scratch);
        }
        n
    };
    engine.load_from_jni_in_scratch(copy_len);

    let t = engine.motion_telemetry();
    let packed = [
        t.phase_0_to_1,
        t.cross_weight_w,
        if t.input_appears_mono { 1.0 } else { 0.0 },
    ];
    let _ = env.set_float_array_region(&telem_arr, 0, &packed);
    telem_arr
}

/// Renders one endpoint from the loaded master block into `endpoint_out` with zero heap allocation.
/// # Safety
/// `handle` must be a valid `FanoutDspEngine` pointer.
#[no_mangle]
pub unsafe extern "system" fn Java_br_com_smellsliketech_audiohub_audio_engine_RustDspNative_nativeRenderEndpointBlock<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    endpoint_index: jint,
    endpoint_out: JFloatArray<'local>,
) -> jboolean {
    if handle == 0 || endpoint_index < 0 {
        return JNI_FALSE;
    }
    let engine = &mut *(handle as *mut FanoutDspEngine);
    let rendered = engine.render_endpoint_to_jni_scratch(endpoint_index as usize);
    if rendered.is_empty() {
        return JNI_FALSE;
    }
    let out_len = env.get_array_length(&endpoint_out).unwrap_or(0).max(0) as usize;
    let copy_len = rendered.len().min(out_len);
    if copy_len > 0 {
        let _ = env.set_float_array_region(&endpoint_out, 0, &rendered[..copy_len]);
    }
    JNI_TRUE
}

/// Processes a single stereo block for up to 2 primary endpoint buffers via JNI without per-block heap allocation.
/// Returns telemetry `[phase, w, mono_warn]`.
/// # Safety
/// `handle` must be a valid `FanoutDspEngine` pointer.
#[no_mangle]
pub unsafe extern "system" fn Java_br_com_smellsliketech_audiohub_audio_engine_RustDspNative_nativeProcessTwoEndpoints<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    master_in: JFloatArray<'local>,
    out_a: JFloatArray<'local>,
    out_b: JFloatArray<'local>,
) -> JFloatArray<'local> {
    let telem_arr = env.new_float_array(3).expect("telemetry array");
    if handle == 0 {
        return telem_arr;
    }
    let engine = &mut *(handle as *mut FanoutDspEngine);
    let len = env.get_array_length(&master_in).unwrap_or(0).max(0) as usize;
    let copy_len = {
        let scratch = engine.jni_in_scratch_mut(len);
        let n = scratch.len();
        if n > 0 {
            let _ = env.get_float_array_region(&master_in, 0, scratch);
        }
        n
    };
    engine.load_from_jni_in_scratch(copy_len);
    let (a_buf, b_buf) = engine.render_two_endpoints_to_jni_scratch();
    if !a_buf.is_empty() {
        let _ = env.set_float_array_region(&out_a, 0, a_buf);
    }
    if !b_buf.is_empty() {
        let _ = env.set_float_array_region(&out_b, 0, b_buf);
    }

    let t = engine.motion_telemetry();
    let packed = [
        t.phase_0_to_1,
        t.cross_weight_w,
        if t.input_appears_mono { 1.0 } else { 0.0 },
    ];
    let _ = env.set_float_array_region(&telem_arr, 0, &packed);
    telem_arr
}
