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
    pub fn identity() -> Self {
        Self {
            b0: 1.0,
            ..Default::default()
        }
    }

    pub fn update_coeffs_preserving_state(&mut self, next: Self) {
        self.b0 = next.b0;
        self.b1 = next.b1;
        self.b2 = next.b2;
        self.a1 = next.a1;
        self.a2 = next.a2;
    }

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

    /// Robert Bristow-Johnson Audio EQ Cookbook low-shelf biquad (`-12..=+12 dB`).
    pub fn low_shelf(sample_rate: u32, cutoff_hz: f32, gain_db: f32) -> Self {
        let g = gain_db.clamp(-12.0, 12.0);
        if g.abs() < 1e-3 {
            return Self::identity();
        }
        let sr = sample_rate.max(8_000) as f32;
        let fc = cutoff_hz.clamp(30.0, sr * 0.40);
        let a = 10.0f32.powf(g / 40.0);
        let w0 = 2.0 * PI * fc / sr;
        let cos_w0 = w0.cos();
        let sin_w0 = w0.sin();
        let slope = std::f32::consts::FRAC_1_SQRT_2;
        let alpha = sin_w0 * 0.5 * (((a + 1.0 / a) * (1.0 / slope - 1.0) + 2.0).max(0.0)).sqrt();
        let two_sqrt_a_alpha = 2.0 * a.sqrt() * alpha;

        let b0 = a * ((a + 1.0) - (a - 1.0) * cos_w0 + two_sqrt_a_alpha);
        let b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cos_w0);
        let b2 = a * ((a + 1.0) - (a - 1.0) * cos_w0 - two_sqrt_a_alpha);
        let a0 = (a + 1.0) + (a - 1.0) * cos_w0 + two_sqrt_a_alpha;
        let a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cos_w0);
        let a2 = (a + 1.0) + (a - 1.0) * cos_w0 - two_sqrt_a_alpha;

        Self {
            b0: b0 / a0,
            b1: b1 / a0,
            b2: b2 / a0,
            a1: a1 / a0,
            a2: a2 / a0,
            ..Default::default()
        }
    }

    /// Robert Bristow-Johnson Audio EQ Cookbook peaking EQ biquad (`-12..=+12 dB`).
    pub fn peaking_eq(sample_rate: u32, center_hz: f32, q: f32, gain_db: f32) -> Self {
        let g = gain_db.clamp(-12.0, 12.0);
        if g.abs() < 1e-3 {
            return Self::identity();
        }
        let sr = sample_rate.max(8_000) as f32;
        let fc = center_hz.clamp(60.0, sr * 0.42);
        let q_clamped = q.clamp(0.3, 6.0);
        let a = 10.0f32.powf(g / 40.0);
        let w0 = 2.0 * PI * fc / sr;
        let cos_w0 = w0.cos();
        let sin_w0 = w0.sin();
        let alpha = sin_w0 / (2.0 * q_clamped);

        let b0 = 1.0 + alpha * a;
        let b1 = -2.0 * cos_w0;
        let b2 = 1.0 - alpha * a;
        let a0 = 1.0 + alpha / a;
        let a1 = -2.0 * cos_w0;
        let a2 = 1.0 - alpha / a;

        Self {
            b0: b0 / a0,
            b1: b1 / a0,
            b2: b2 / a0,
            a1: a1 / a0,
            a2: a2 / a0,
            ..Default::default()
        }
    }

    /// Robert Bristow-Johnson Audio EQ Cookbook high-shelf biquad (`-12..=+12 dB`).
    pub fn high_shelf(sample_rate: u32, cutoff_hz: f32, gain_db: f32) -> Self {
        let g = gain_db.clamp(-12.0, 12.0);
        if g.abs() < 1e-3 {
            return Self::identity();
        }
        let sr = sample_rate.max(8_000) as f32;
        let fc = cutoff_hz.clamp(800.0, sr * 0.45);
        let a = 10.0f32.powf(g / 40.0);
        let w0 = 2.0 * PI * fc / sr;
        let cos_w0 = w0.cos();
        let sin_w0 = w0.sin();
        let slope = std::f32::consts::FRAC_1_SQRT_2;
        let alpha = sin_w0 * 0.5 * (((a + 1.0 / a) * (1.0 / slope - 1.0) + 2.0).max(0.0)).sqrt();
        let two_sqrt_a_alpha = 2.0 * a.sqrt() * alpha;

        let b0 = a * ((a + 1.0) + (a - 1.0) * cos_w0 + two_sqrt_a_alpha);
        let b1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cos_w0);
        let b2 = a * ((a + 1.0) + (a - 1.0) * cos_w0 - two_sqrt_a_alpha);
        let a0 = (a + 1.0) - (a - 1.0) * cos_w0 + two_sqrt_a_alpha;
        let a1 = 2.0 * ((a - 1.0) - (a + 1.0) * cos_w0);
        let a2 = (a + 1.0) - (a - 1.0) * cos_w0 - two_sqrt_a_alpha;

        Self {
            b0: b0 / a0,
            b1: b1 / a0,
            b2: b2 / a0,
            a1: a1 / a0,
            a2: a2 / a0,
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

/// Real-time 3-band per-speaker stereo equalizer (Graves 110 Hz, Médios 1.1 kHz, Agudos 5.5 kHz).
/// Zero heap allocations in `process_interleaved` and click-free coefficient updates.
pub struct ThreeBandEq {
    sample_rate: u32,
    low: BiquadStereo,
    mid: BiquadStereo,
    high: BiquadStereo,
    bass_db: f32,
    mid_db: f32,
    treble_db: f32,
    active: bool,
}

impl ThreeBandEq {
    pub const BASS_HZ: f32 = 110.0;
    pub const MID_HZ: f32 = 1_100.0;
    pub const MID_Q: f32 = 0.90;
    pub const TREBLE_HZ: f32 = 5_500.0;

    pub fn new(sample_rate: u32) -> Self {
        Self {
            sample_rate: sample_rate.max(8_000),
            low: BiquadStereo::identity(),
            mid: BiquadStereo::identity(),
            high: BiquadStereo::identity(),
            bass_db: 0.0,
            mid_db: 0.0,
            treble_db: 0.0,
            active: false,
        }
    }

    pub fn set_gains_db(&mut self, bass_db: f32, mid_db: f32, treble_db: f32) {
        let b = bass_db.clamp(-12.0, 12.0);
        let m = mid_db.clamp(-12.0, 12.0);
        let t = treble_db.clamp(-12.0, 12.0);
        if (b - self.bass_db).abs() < 1e-3
            && (m - self.mid_db).abs() < 1e-3
            && (t - self.treble_db).abs() < 1e-3
        {
            return;
        }
        self.bass_db = b;
        self.mid_db = m;
        self.treble_db = t;
        self.active = b.abs() >= 1e-3 || m.abs() >= 1e-3 || t.abs() >= 1e-3;

        self.low
            .update_coeffs_preserving_state(BiquadStereo::low_shelf(
                self.sample_rate,
                Self::BASS_HZ,
                b,
            ));
        self.mid
            .update_coeffs_preserving_state(BiquadStereo::peaking_eq(
                self.sample_rate,
                Self::MID_HZ,
                Self::MID_Q,
                m,
            ));
        self.high
            .update_coeffs_preserving_state(BiquadStereo::high_shelf(
                self.sample_rate,
                Self::TREBLE_HZ,
                t,
            ));
    }

    pub fn gains_db(&self) -> (f32, f32, f32) {
        (self.bass_db, self.mid_db, self.treble_db)
    }

    pub fn process_interleaved(&mut self, stereo: &mut [f32]) {
        if !self.active {
            return;
        }
        let frames = stereo.len() / 2;
        for f in 0..frames {
            let (l1, r1) = self.low.process_frame(stereo[2 * f], stereo[2 * f + 1]);
            let (l2, r2) = self.mid.process_frame(l1, r1);
            let (l3, r3) = self.high.process_frame(l2, r2);
            stereo[2 * f] = l3;
            stereo[2 * f + 1] = r3;
        }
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
