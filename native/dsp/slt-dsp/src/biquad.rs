//! Linkwitz-Riley 4th-order crossover (80–120 Hz), biquad EQ, and transparent peak limiter (§7, §8.3, §11).

use crate::probe::db_to_linear;
use std::f32::consts::PI;

#[derive(Clone, Copy, Debug, Default)]
pub struct BiquadStereo {
    b0: f32,
    b1: f32,
    b2: f32,
    a1: f32,
    a2: f32,
    z1_l: f32,
    z2_l: f32,
    z1_r: f32,
    z2_r: f32,
}

impl BiquadStereo {
    pub fn butterworth_lowpass(sample_rate: u32, cutoff_hz: f32) -> Self {
        let sr = sample_rate.max(8_000) as f32;
        let fc = cutoff_hz.clamp(30.0, sr * 0.45);
        let w0 = 2.0 * PI * fc / sr;
        let cos_w0 = w0.cos();
        let sin_w0 = w0.sin();
        let q = std::f32::consts::FRAC_1_SQRT_2;
        let alpha = sin_w0 / (2.0 * q);
        let a0 = 1.0 + alpha;
        Self {
            b0: ((1.0 - cos_w0) * 0.5) / a0,
            b1: (1.0 - cos_w0) / a0,
            b2: ((1.0 - cos_w0) * 0.5) / a0,
            a1: (-2.0 * cos_w0) / a0,
            a2: (1.0 - alpha) / a0,
            ..Default::default()
        }
    }

    pub fn butterworth_highpass(sample_rate: u32, cutoff_hz: f32) -> Self {
        let sr = sample_rate.max(8_000) as f32;
        let fc = cutoff_hz.clamp(30.0, sr * 0.45);
        let w0 = 2.0 * PI * fc / sr;
        let cos_w0 = w0.cos();
        let sin_w0 = w0.sin();
        let q = std::f32::consts::FRAC_1_SQRT_2;
        let alpha = sin_w0 / (2.0 * q);
        let a0 = 1.0 + alpha;
        Self {
            b0: ((1.0 + cos_w0) * 0.5) / a0,
            b1: -(1.0 + cos_w0) / a0,
            b2: ((1.0 + cos_w0) * 0.5) / a0,
            a1: (-2.0 * cos_w0) / a0,
            a2: (1.0 - alpha) / a0,
            ..Default::default()
        }
    }

    #[inline]
    pub fn process_frame(&mut self, l: f32, r: f32) -> (f32, f32) {
        let out_l = self.b0 * l + self.z1_l;
        self.z1_l = self.b1 * l - self.a1 * out_l + self.z2_l;
        self.z2_l = self.b2 * l - self.a2 * out_l;

        let out_r = self.b0 * r + self.z1_r;
        self.z1_r = self.b1 * r - self.a1 * out_r + self.z2_r;
        self.z2_r = self.b2 * r - self.a2 * out_r;

        (out_l, out_r)
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum CrossoverMode {
    Bypass,
    MainHighPass,
    SubLowPass,
}

/// 24 dB/oct Linkwitz-Riley (LR4 = two cascaded Butterworth 2nd-order filters) for 2.1 Channel Studio (§7).
pub struct LinkwitzRileyCrossover {
    mode: CrossoverMode,
    stage1: BiquadStereo,
    stage2: BiquadStereo,
}

impl LinkwitzRileyCrossover {
    pub fn new(sample_rate: u32, cutoff_hz: f32, mode: CrossoverMode) -> Self {
        let clamped_hz = cutoff_hz.clamp(60.0, 200.0); // Default 80–120 Hz per §7
        let (stage1, stage2) = match mode {
            CrossoverMode::Bypass => (BiquadStereo::default(), BiquadStereo::default()),
            CrossoverMode::MainHighPass => (
                BiquadStereo::butterworth_highpass(sample_rate, clamped_hz),
                BiquadStereo::butterworth_highpass(sample_rate, clamped_hz),
            ),
            CrossoverMode::SubLowPass => (
                BiquadStereo::butterworth_lowpass(sample_rate, clamped_hz),
                BiquadStereo::butterworth_lowpass(sample_rate, clamped_hz),
            ),
        };
        Self {
            mode,
            stage1,
            stage2,
        }
    }

    pub fn process_interleaved(&mut self, stereo: &mut [f32]) {
        if self.mode == CrossoverMode::Bypass {
            return;
        }
        let frames = stereo.len() / 2;
        for f in 0..frames {
            let (l1, r1) = self.stage1.process_frame(stereo[2 * f], stereo[2 * f + 1]);
            let (l2, r2) = self.stage2.process_frame(l1, r1);
            stereo[2 * f] = l2;
            stereo[2 * f + 1] = r2;
        }
    }
}

/// Transparent stereo lookahead peak limiter keeping output strictly below `ceiling_dbfs` (< 0 dBFS, §8.3).
pub struct LookaheadLimiter {
    ceiling_linear: f32,
    envelope_gain: f32,
    attack_coeff: f32,
    release_coeff: f32,
    lookahead_l: Vec<f32>,
    lookahead_r: Vec<f32>,
    pos: usize,
    max_gain_reduction_db: f32,
}

impl LookaheadLimiter {
    pub fn new(sample_rate: u32, ceiling_dbfs: f32) -> Self {
        let sr = sample_rate.max(8_000) as f32;
        let safe_ceiling_db = ceiling_dbfs.clamp(-12.0, -0.1);
        let ceiling_linear = db_to_linear(safe_ceiling_db);
        let lookahead_frames = ((0.0015 * sr).round() as usize).max(4); // 1.5 ms lookahead
        let attack_coeff = (-1.0 / (0.001 * sr).max(1.0)).exp();
        let release_coeff = (-1.0 / (0.080 * sr).max(1.0)).exp();
        Self {
            ceiling_linear,
            envelope_gain: 1.0,
            attack_coeff,
            release_coeff,
            lookahead_l: vec![0.0; lookahead_frames],
            lookahead_r: vec![0.0; lookahead_frames],
            pos: 0,
            max_gain_reduction_db: 0.0,
        }
    }

    pub fn last_gain_reduction_db(&self) -> f32 {
        self.max_gain_reduction_db
    }

    pub fn process_interleaved(&mut self, stereo: &mut [f32]) {
        let frames = stereo.len() / 2;
        let la_len = self.lookahead_l.len();
        let mut min_gain_seen = 1.0f32;

        for f in 0..frames {
            let in_l = if stereo[2 * f].is_finite() {
                stereo[2 * f]
            } else {
                0.0
            };
            let in_r = if stereo[2 * f + 1].is_finite() {
                stereo[2 * f + 1]
            } else {
                0.0
            };

            let delayed_l = self.lookahead_l[self.pos];
            let delayed_r = self.lookahead_r[self.pos];
            self.lookahead_l[self.pos] = in_l;
            self.lookahead_r[self.pos] = in_r;
            self.pos = (self.pos + 1) % la_len;

            let peak = in_l
                .abs()
                .max(in_r.abs())
                .max(delayed_l.abs())
                .max(delayed_r.abs());
            let needed_gain = if peak > self.ceiling_linear {
                self.ceiling_linear / peak
            } else {
                1.0
            };

            if needed_gain < self.envelope_gain {
                self.envelope_gain = self.attack_coeff * self.envelope_gain
                    + (1.0 - self.attack_coeff) * needed_gain;
            } else {
                self.envelope_gain = self.release_coeff * self.envelope_gain
                    + (1.0 - self.release_coeff) * needed_gain;
            }

            let g = self.envelope_gain.min(needed_gain);
            min_gain_seen = min_gain_seen.min(g);

            let out_l = (delayed_l * g).clamp(-self.ceiling_linear, self.ceiling_linear);
            let out_r = (delayed_r * g).clamp(-self.ceiling_linear, self.ceiling_linear);
            stereo[2 * f] = out_l;
            stereo[2 * f + 1] = out_r;
        }

        self.max_gain_reduction_db = if min_gain_seen < 0.9999 {
            -20.0 * min_gain_seen.max(1e-5).log10()
        } else {
            0.0
        };
    }
}
