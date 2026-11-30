//! Multi-endpoint real-time fan-out DSP pipeline (§4, §5.2).
//! Single timeline source -> Global Motion Surround -> Per-endpoint Matrix + Crossover + Delay + Limiter.

use crate::biquad::{CrossoverMode, LinkwitzRileyCrossover, LookaheadLimiter};
use crate::delay::{AdaptiveDriftResampler, FractionalDelayLine};
use crate::matrix::{ChannelMatrix, SmoothedMatrixProcessor};
use crate::motion::{MotionParams, MotionSurroundProcessor, MotionTelemetry};

pub struct EndpointProcessor {
    pub matrix: SmoothedMatrixProcessor,
    pub crossover: LinkwitzRileyCrossover,
    pub delay: FractionalDelayLine,
    pub resampler: AdaptiveDriftResampler,
    pub limiter: LookaheadLimiter,
    scratch: Vec<f32>,
}

impl EndpointProcessor {
    pub fn new(sample_rate: u32, max_block_frames: usize) -> Self {
        Self {
            matrix: SmoothedMatrixProcessor::new(sample_rate, ChannelMatrix::default()),
            crossover: LinkwitzRileyCrossover::new(sample_rate, 95.0, CrossoverMode::Bypass),
            delay: FractionalDelayLine::new(sample_rate, 2_000),
            resampler: AdaptiveDriftResampler::new(200.0),
            limiter: LookaheadLimiter::new(sample_rate, -0.3),
            scratch: vec![0.0; max_block_frames.max(256) * 2],
        }
    }

    pub fn set_crossover(&mut self, sample_rate: u32, cutoff_hz: f32, mode: CrossoverMode) {
        self.crossover = LinkwitzRileyCrossover::new(sample_rate, cutoff_hz, mode);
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

    /// Renders a single master stereo block into `outputs` (one mutable stereo slice per active endpoint).
    pub fn process_master_block(&mut self, master_stereo: &[f32], outputs: &mut [&mut [f32]]) {
        let samples = master_stereo
            .len()
            .min(self.max_block_frames * 2)
            .min(self.motion_scratch.len())
            & !1usize;
        if samples == 0 {
            return;
        }
        let global_buf = &mut self.motion_scratch[..samples];
        global_buf.copy_from_slice(&master_stereo[..samples]);
        self.motion.process_stereo_and_center(global_buf, None);

        for (idx, out_slice) in outputs.iter_mut().enumerate() {
            if let Some(ep) = self.endpoints.get_mut(idx) {
                ep.render_block(global_buf, out_slice);
            }
        }
        self.timeline_frames = self.timeline_frames.wrapping_add((samples / 2) as u64);
    }
}
