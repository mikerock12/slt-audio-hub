//! Multi-endpoint real-time fan-out DSP pipeline (§4, §5.2).
//! Single timeline source -> Global Motion Surround -> Per-endpoint Matrix (+Mute/Gain) + Crossover + 3-Band EQ + Delay + Limiter.

use crate::biquad::{CrossoverMode, LinkwitzRileyCrossover, LookaheadLimiter, ThreeBandEq};
use crate::delay::{AdaptiveDriftResampler, FractionalDelayLine};
use crate::matrix::{ChannelMatrix, SmoothedMatrixProcessor, SpeakerRole};
use crate::motion::{MotionParams, MotionSurroundProcessor, MotionTelemetry};

pub struct EndpointProcessor {
    pub matrix: SmoothedMatrixProcessor,
    pub crossover: LinkwitzRileyCrossover,
    pub eq: ThreeBandEq,
    pub delay: FractionalDelayLine,
    pub resampler: AdaptiveDriftResampler,
    pub limiter: LookaheadLimiter,
    role: SpeakerRole,
    gain_db: f32,
    muted: bool,
    scratch: Vec<f32>,
}

impl EndpointProcessor {
    pub fn new(sample_rate: u32, max_block_frames: usize) -> Self {
        Self {
            matrix: SmoothedMatrixProcessor::new(sample_rate, ChannelMatrix::default()),
            crossover: LinkwitzRileyCrossover::new(sample_rate, 95.0, CrossoverMode::Bypass),
            eq: ThreeBandEq::new(sample_rate),
            delay: FractionalDelayLine::new(sample_rate, 2_000),
            resampler: AdaptiveDriftResampler::new(200.0),
            limiter: LookaheadLimiter::new(sample_rate, -0.3),
            role: SpeakerRole::StereoMirror,
            gain_db: 0.0,
            muted: false,
            scratch: vec![0.0; max_block_frames.max(256) * 2],
        }
    }

    pub fn set_crossover(&mut self, sample_rate: u32, cutoff_hz: f32, mode: CrossoverMode) {
        self.crossover = LinkwitzRileyCrossover::new(sample_rate, cutoff_hz, mode);
    }

    pub fn set_role_gain_mute(
        &mut self,
        role: SpeakerRole,
        gain_db: f32,
        muted: bool,
        ramp_ms: f32,
    ) {
        self.role = role;
        self.gain_db = gain_db.clamp(-48.0, 6.0);
        self.muted = muted;
        self.apply_effective_matrix(ramp_ms);
    }

    pub fn set_gain_and_mute(&mut self, gain_db: f32, muted: bool, ramp_ms: f32) {
        self.gain_db = gain_db.clamp(-48.0, 6.0);
        self.muted = muted;
        self.apply_effective_matrix(ramp_ms);
    }

    pub fn set_eq_db(&mut self, bass_db: f32, mid_db: f32, treble_db: f32) {
        self.eq.set_gains_db(bass_db, mid_db, treble_db);
    }

    pub fn is_muted(&self) -> bool {
        self.muted
    }

    fn apply_effective_matrix(&mut self, ramp_ms: f32) {
        let target = if self.muted {
            ChannelMatrix {
                l_to_out_l: 0.0,
                r_to_out_l: 0.0,
                l_to_out_r: 0.0,
                r_to_out_r: 0.0,
                gain_db: -60.0,
            }
        } else {
            ChannelMatrix::from_role(self.role, self.gain_db)
        };
        self.matrix.set_target(target, ramp_ms);
    }

    /// Processes `frames` stereo frames from `global_stereo` into `endpoint_out` without heap allocation.
    pub fn render_block(&mut self, global_stereo: &[f32], endpoint_out: &mut [f32]) {
        let samples = global_stereo
            .len()
            .min(endpoint_out.len())
            .min(self.scratch.len());
        let aligned_samples = samples & !1usize;
        if aligned_samples == 0 {
            return;
        }
        let work = &mut self.scratch[..aligned_samples];
        self.matrix
            .process_from_source(&global_stereo[..aligned_samples], work);
        self.crossover.process_interleaved(work);
        self.eq.process_interleaved(work);
        self.delay.process_interleaved(work);
        self.limiter.process_interleaved(work);
        endpoint_out[..aligned_samples].copy_from_slice(work);
    }
}

pub struct FanoutDspEngine {
    sample_rate: u32,
    max_block_frames: usize,
    motion: MotionSurroundProcessor,
    motion_scratch: Vec<f32>,
    loaded_master_samples: usize,
    jni_in_scratch: Vec<f32>,
    jni_out_a_scratch: Vec<f32>,
    jni_out_b_scratch: Vec<f32>,
    endpoints: Vec<EndpointProcessor>,
    timeline_frames: u64,
}

impl FanoutDspEngine {
    pub fn new(sample_rate: u32, endpoint_count: usize, max_block_frames: usize) -> Self {
        let sr = sample_rate.max(8_000);
        let blk = max_block_frames.max(256);
        let count = endpoint_count.clamp(1, 8);
        let mut endpoints = Vec::with_capacity(count);
        for _ in 0..count {
            endpoints.push(EndpointProcessor::new(sr, blk));
        }
        Self {
            sample_rate: sr,
            max_block_frames: blk,
            motion: MotionSurroundProcessor::new(sr, MotionParams::default()),
            motion_scratch: vec![0.0; blk * 2],
            loaded_master_samples: 0,
            jni_in_scratch: vec![0.0; blk * 2],
            jni_out_a_scratch: vec![0.0; blk * 2],
            jni_out_b_scratch: vec![0.0; blk * 2],
            endpoints,
            timeline_frames: 0,
        }
    }

    pub fn sample_rate(&self) -> u32 {
        self.sample_rate
    }

    pub fn endpoint_count(&self) -> usize {
        self.endpoints.len()
    }

    pub fn max_block_samples(&self) -> usize {
        self.max_block_frames * 2
    }

    pub fn timeline_frames(&self) -> u64 {
        self.timeline_frames
    }

    pub fn set_motion_params(&mut self, params: MotionParams) {
        self.motion.update_params(params);
    }

    pub fn motion_telemetry(&self) -> MotionTelemetry {
        self.motion.telemetry()
    }

    pub fn set_endpoint_delay_us(
        &mut self,
        endpoint_idx: usize,
        delay_us: u64,
        immediate: bool,
    ) -> bool {
        if let Some(ep) = self.endpoints.get_mut(endpoint_idx) {
            ep.delay.set_delay_us(delay_us, immediate);
            true
        } else {
            false
        }
    }

    pub fn set_endpoint_matrix(
        &mut self,
        endpoint_idx: usize,
        matrix: ChannelMatrix,
        ramp_ms: f32,
    ) -> bool {
        if let Some(ep) = self.endpoints.get_mut(endpoint_idx) {
            ep.matrix.set_target(matrix, ramp_ms);
            true
        } else {
            false
        }
    }

    pub fn set_endpoint_role(
        &mut self,
        endpoint_idx: usize,
        role: SpeakerRole,
        gain_db: f32,
        ramp_ms: f32,
    ) -> bool {
        if let Some(ep) = self.endpoints.get_mut(endpoint_idx) {
            let muted = ep.is_muted();
            ep.set_role_gain_mute(role, gain_db, muted, ramp_ms);
            true
        } else {
            false
        }
    }

    pub fn set_endpoint_eq_and_mute(
        &mut self,
        endpoint_idx: usize,
        muted: bool,
        gain_db: f32,
        bass_db: f32,
        mid_db: f32,
        treble_db: f32,
    ) -> bool {
        if let Some(ep) = self.endpoints.get_mut(endpoint_idx) {
            ep.set_gain_and_mute(gain_db, muted, 30.0);
            ep.set_eq_db(bass_db, mid_db, treble_db);
            true
        } else {
            false
        }
    }

    pub fn set_endpoint_crossover(
        &mut self,
        endpoint_idx: usize,
        cutoff_hz: f32,
        mode: CrossoverMode,
    ) -> bool {
        if let Some(ep) = self.endpoints.get_mut(endpoint_idx) {
            ep.set_crossover(self.sample_rate, cutoff_hz, mode);
            true
        } else {
            false
        }
    }

    /// Loads `master_stereo` into the pre-allocated motion scratch buffer and runs Motion Surround once per block.
    pub fn load_and_process_master(&mut self, master_stereo: &[f32]) -> usize {
        let samples = master_stereo
            .len()
            .min(self.max_block_frames * 2)
            .min(self.motion_scratch.len())
            & !1usize;
        if samples == 0 {
            self.loaded_master_samples = 0;
            return 0;
        }
        let global_buf = &mut self.motion_scratch[..samples];
        global_buf.copy_from_slice(&master_stereo[..samples]);
        self.motion.process_stereo_and_center(global_buf, None);
        self.loaded_master_samples = samples;
        self.timeline_frames = self.timeline_frames.wrapping_add((samples / 2) as u64);
        samples
    }

    /// Renders endpoint `endpoint_idx` from the already-processed master block without heap allocation.
    pub fn render_endpoint_from_loaded(
        &mut self,
        endpoint_idx: usize,
        endpoint_out: &mut [f32],
    ) -> bool {
        let samples = self.loaded_master_samples.min(endpoint_out.len()) & !1usize;
        if samples == 0 {
            return false;
        }
        if let Some(ep) = self.endpoints.get_mut(endpoint_idx) {
            ep.render_block(
                &self.motion_scratch[..samples],
                &mut endpoint_out[..samples],
            );
            true
        } else {
            false
        }
    }

    /// Zero-allocation helper for JNI callers: provides mutable access to pre-allocated input scratch.
    pub fn jni_in_scratch_mut(&mut self, len: usize) -> &mut [f32] {
        let cap = len.min(self.jni_in_scratch.len()) & !1usize;
        &mut self.jni_in_scratch[..cap]
    }

    /// Processes the pre-loaded `jni_in_scratch[..samples]` via Motion Surround without allocating.
    pub fn load_from_jni_in_scratch(&mut self, samples: usize) -> usize {
        let aligned = samples
            .min(self.jni_in_scratch.len())
            .min(self.motion_scratch.len())
            & !1usize;
        if aligned == 0 {
            self.loaded_master_samples = 0;
            return 0;
        }
        self.motion_scratch[..aligned].copy_from_slice(&self.jni_in_scratch[..aligned]);
        self.motion
            .process_stereo_and_center(&mut self.motion_scratch[..aligned], None);
        self.loaded_master_samples = aligned;
        self.timeline_frames = self.timeline_frames.wrapping_add((aligned / 2) as u64);
        aligned
    }

    /// Renders endpoint `endpoint_idx` into `jni_out_a_scratch` and returns a slice for JNI copy-out.
    pub fn render_endpoint_to_jni_scratch(&mut self, endpoint_idx: usize) -> &[f32] {
        let samples = self.loaded_master_samples.min(self.jni_out_a_scratch.len()) & !1usize;
        if samples == 0 {
            return &[];
        }
        if let Some(ep) = self.endpoints.get_mut(endpoint_idx) {
            ep.render_block(
                &self.motion_scratch[..samples],
                &mut self.jni_out_a_scratch[..samples],
            );
            &self.jni_out_a_scratch[..samples]
        } else {
            &[]
        }
    }

    /// Renders endpoints 0 and 1 into pre-allocated JNI scratch buffers without allocating.
    pub fn render_two_endpoints_to_jni_scratch(&mut self) -> (&[f32], &[f32]) {
        let samples = self
            .loaded_master_samples
            .min(self.jni_out_a_scratch.len())
            .min(self.jni_out_b_scratch.len())
            & !1usize;
        if samples == 0 {
            return (&[], &[]);
        }
        if let Some(ep0) = self.endpoints.get_mut(0) {
            ep0.render_block(
                &self.motion_scratch[..samples],
                &mut self.jni_out_a_scratch[..samples],
            );
        }
        if let Some(ep1) = self.endpoints.get_mut(1) {
            ep1.render_block(
                &self.motion_scratch[..samples],
                &mut self.jni_out_b_scratch[..samples],
            );
        }
        (
            &self.jni_out_a_scratch[..samples],
            &self.jni_out_b_scratch[..samples],
        )
    }

    /// Renders a single master stereo block into `outputs` (one mutable stereo slice per active endpoint).
    pub fn process_master_block(&mut self, master_stereo: &[f32], outputs: &mut [&mut [f32]]) {
        let samples = self.load_and_process_master(master_stereo);
        if samples == 0 {
            return;
        }
        for (idx, out_slice) in outputs.iter_mut().enumerate() {
            if let Some(ep) = self.endpoints.get_mut(idx) {
                ep.render_block(&self.motion_scratch[..samples], out_slice);
            }
        }
    }
}
