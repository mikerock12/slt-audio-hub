//! SLT Motion Surround real-time spatial automation engine (§8.1–8.5).
//! Implements Cross-Swap, Pan Travel, Center Flow, Orbit, and Manual modes
//! with continuous phase, smooth parameter transitions, bypass ramp, and mono-content detection.

use crate::probe::db_to_linear;
use std::f32::consts::PI;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum MotionMode {
    CrossSwap,
    PanTravel,
    CenterFlow,
    Orbit,
    Manual,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum MotionPreset {
    SlowWave,    // 20 s, 60%
    StereoRiver, // 12 s, 100%
    FastPulse,   // 4 s, 70%
    WideDrift,   // 35 s, 50%
    Manual,
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct MotionParams {
    pub enabled: bool,
    pub paused: bool,
    pub mode: MotionMode,
    pub period_sec: f32,      // 2.0..=60.0 (default 12.0)
    pub depth: f32,           // 0.0..=1.0
    pub manual_position: f32, // 0.0..=1.0
    pub wet_mix: f32,         // 0.0..=1.0
    pub headroom_db: f32,     // -6.0..=0.0 (default -3.0 dB)
    pub reverse_direction: bool,
}

impl Default for MotionParams {
    fn default() -> Self {
        Self::from_preset(MotionPreset::StereoRiver)
    }
}

impl MotionParams {
    pub fn from_preset(preset: MotionPreset) -> Self {
        match preset {
            MotionPreset::SlowWave => Self {
                enabled: false,
                paused: false,
                mode: MotionMode::CrossSwap,
                period_sec: 20.0,
                depth: 0.60,
                manual_position: 0.0,
                wet_mix: 1.0,
                headroom_db: -3.0,
                reverse_direction: false,
            },
            MotionPreset::StereoRiver => Self {
                enabled: false,
                paused: false,
                mode: MotionMode::CrossSwap,
                period_sec: 12.0,
                depth: 1.00,
                manual_position: 0.0,
                wet_mix: 1.0,
                headroom_db: -3.0,
                reverse_direction: false,
            },
            MotionPreset::FastPulse => Self {
                enabled: false,
                paused: false,
                mode: MotionMode::CrossSwap,
                period_sec: 4.0,
                depth: 0.70,
                manual_position: 0.0,
                wet_mix: 1.0,
                headroom_db: -3.0,
                reverse_direction: false,
            },
            MotionPreset::WideDrift => Self {
                enabled: false,
                paused: false,
                mode: MotionMode::PanTravel,
                period_sec: 35.0,
                depth: 0.50,
                manual_position: 0.5,
                wet_mix: 0.85,
                headroom_db: -3.5,
                reverse_direction: false,
            },
            MotionPreset::Manual => Self {
                enabled: false,
                paused: true,
                mode: MotionMode::Manual,
                period_sec: 12.0,
                depth: 1.0,
                manual_position: 0.5,
                wet_mix: 1.0,
                headroom_db: -3.0,
                reverse_direction: false,
            },
        }
    }
}

#[derive(Clone, Copy, Debug, Default)]
pub struct MotionTelemetry {
    pub phase_0_to_1: f32,
    pub cross_weight_w: f32,
    pub left_group_energy: f32,
    pub center_group_energy: f32,
    pub right_group_energy: f32,
    pub input_appears_mono: bool,
    pub antiphasic_warning: bool,
}

pub struct MotionSurroundProcessor {
    sample_rate: u32,
    params: MotionParams,
    phase: f64,
    smoothed_depth: f32,
    smoothed_period_sec: f32,
    smoothed_manual_pos: f32,
    smoothed_enable_gate: f32,
    smoothed_wet: f32,
    smoothed_headroom_lin: f32,
    param_alpha: f32,
    last_telemetry: MotionTelemetry,
}

impl MotionSurroundProcessor {
    pub fn new(sample_rate: u32, params: MotionParams) -> Self {
        let sr = sample_rate.max(8_000);
        // ~30 ms smoothing constant for parameter and bypass transitions (§8.3, §8.5)
        let tau = (sr as f32) * 0.030;
        let alpha = 1.0 - (-1.0 / tau.max(1.0)).exp();
        let enable_init = if params.enabled { 1.0 } else { 0.0 };
        let headroom_lin = db_to_linear(params.headroom_db.clamp(-12.0, 0.0));
        Self {
            sample_rate: sr,
            params,
            phase: 0.0,
            smoothed_depth: params.depth.clamp(0.0, 1.0),
            smoothed_period_sec: params.period_sec.clamp(2.0, 60.0),
            smoothed_manual_pos: params.manual_position.clamp(0.0, 1.0),
            smoothed_enable_gate: enable_init,
            smoothed_wet: params.wet_mix.clamp(0.0, 1.0),
            smoothed_headroom_lin: headroom_lin,
            param_alpha: alpha,
            last_telemetry: MotionTelemetry::default(),
        }
    }

    pub fn set_sample_rate(&mut self, sample_rate: u32) {
        self.sample_rate = sample_rate.max(8_000);
        let tau = (self.sample_rate as f32) * 0.030;
        self.param_alpha = 1.0 - (-1.0 / tau.max(1.0)).exp();
    }

    /// Updates parameters smoothly without resetting continuous phase (§8.3).
    pub fn update_params(&mut self, next: MotionParams) {
        self.params = next;
    }

    /// Snap-sets smoothing states to target parameters (useful for deterministic unit tests at fixed `w`).
    pub fn snap_parameters_for_test(&mut self) {
        self.smoothed_depth = self.params.depth.clamp(0.0, 1.0);
        self.smoothed_period_sec = self.params.period_sec.clamp(2.0, 60.0);
        self.smoothed_manual_pos = self.params.manual_position.clamp(0.0, 1.0);
        self.smoothed_enable_gate = if self.params.enabled { 1.0 } else { 0.0 };
        self.smoothed_wet = self.params.wet_mix.clamp(0.0, 1.0);
        self.smoothed_headroom_lin = db_to_linear(self.params.headroom_db.clamp(-12.0, 0.0));
    }

    pub fn set_phase(&mut self, phase_0_to_1: f64) {
        self.phase = phase_0_to_1.rem_euclid(1.0);
    }

    pub fn phase(&self) -> f64 {
        self.phase
    }

    pub fn telemetry(&self) -> MotionTelemetry {
        self.last_telemetry
    }

    /// Processes interleaved stereo buffer `[L0, R0, L1, R1, ...]` in-place for 2-group output,
    /// while also optionally filling `center_out_mono` when `CenterFlow` or 3-group layout is active.
    pub fn process_stereo_and_center(
        &mut self,
        stereo_interleaved: &mut [f32],
        mut center_out_mono: Option<&mut [f32]>,
    ) {
        let frames = stereo_interleaved.len() / 2;
        if frames == 0 {
            return;
        }

        let target_depth = self.params.depth.clamp(0.0, 1.0);
        let target_period = self.params.period_sec.clamp(2.0, 60.0);
        let target_manual = self.params.manual_position.clamp(0.0, 1.0);
        let target_enable = if self.params.enabled { 1.0f32 } else { 0.0f32 };
        let target_wet = self.params.wet_mix.clamp(0.0, 1.0);
        let target_headroom = db_to_linear(self.params.headroom_db.clamp(-12.0, 0.0));

        let mut diff_energy = 0.0f64;
        let mut sum_energy = 0.0f64;
        let mut last_w = 0.0f32;
        let mut last_gl = 1.0f32;
        let mut last_gc = 0.0f32;
        let mut last_gr = 1.0f32;

        for f in 0..frames {
            self.smoothed_depth += self.param_alpha * (target_depth - self.smoothed_depth);
            self.smoothed_period_sec +=
                self.param_alpha * (target_period - self.smoothed_period_sec);
            self.smoothed_manual_pos +=
                self.param_alpha * (target_manual - self.smoothed_manual_pos);
            self.smoothed_enable_gate +=
                self.param_alpha * (target_enable - self.smoothed_enable_gate);
            self.smoothed_wet += self.param_alpha * (target_wet - self.smoothed_wet);
            self.smoothed_headroom_lin +=
                self.param_alpha * (target_headroom - self.smoothed_headroom_lin);

            let raw_l = if stereo_interleaved[2 * f].is_finite() {
                stereo_interleaved[2 * f]
            } else {
                0.0
            };
            let raw_r = if stereo_interleaved[2 * f + 1].is_finite() {
                stereo_interleaved[2 * f + 1]
            } else {
                0.0
            };

            let d_lr = (raw_l - raw_r) as f64;
            let s_lr = (raw_l + raw_r) as f64;
            diff_energy += d_lr * d_lr;
            sum_energy += s_lr * s_lr;

            let phi = self.phase as f32;
            let osc = 0.5 * (1.0 - (2.0 * PI * phi).cos()); // Smooth 0 -> 1 -> 0 over phi in 0..1

            let (wet_l, wet_r, wet_c, w_metric) = match self.params.mode {
                MotionMode::CrossSwap => {
                    // Exact spec §8.2 equation:
                    // w[n] = d * (1 - cos(2*pi*phi[n])) / 2
                    // Y_left  = (1 - w)*L + w*R
                    // Y_right = w*L + (1 - w)*R
                    let w = self.smoothed_depth * osc;
                    let yl = (1.0 - w) * raw_l + w * raw_r;
                    let yr = w * raw_l + (1.0 - w) * raw_r;
                    last_gl = 1.0 - w;
                    last_gr = 1.0 - w;
                    last_gc = w;
                    (yl, yr, 0.0, w)
                }
                MotionMode::PanTravel => {
                    // Spec §8.3: mono M=(L+R)/2, equal-power gL=cos(pi*p/2), gR=sin(pi*p/2)
                    let p = 0.5 + (osc - 0.5) * self.smoothed_depth;
                    let mono = 0.5 * (raw_l + raw_r);
                    let gl = (PI * 0.5 * p).cos();
                    let gr = (PI * 0.5 * p).sin();
                    last_gl = gl;
                    last_gr = gr;
                    last_gc = 0.0;
                    (gl * mono, gr * mono, 0.0, p)
                }
                MotionMode::CenterFlow => {
                    // Trajectory L -> C -> R -> C -> L across phi in 0..1
                    let pos = 0.5 + (osc - 0.5) * self.smoothed_depth;
                    let mono = 0.5 * (raw_l + raw_r);
                    let (gl, gc, gr) = if pos <= 0.5 {
                        let seg = pos * 2.0; // 0 (Left) -> 1 (Center)
                        ((PI * 0.5 * seg).cos(), (PI * 0.5 * seg).sin(), 0.0)
                    } else {
                        let seg = (pos - 0.5) * 2.0; // 0 (Center) -> 1 (Right)
                        (0.0, (PI * 0.5 * seg).cos(), (PI * 0.5 * seg).sin())
                    };
                    last_gl = gl;
                    last_gc = gc;
                    last_gr = gr;
                    (
                        gl * raw_l + 0.5 * gc * mono,
                        gr * raw_r + 0.5 * gc * mono,
                        gc * mono,
                        pos,
                    )
                }
                MotionMode::Orbit => {
                    // Circular azimuth panner around 2*pi*phi
                    let angle = 2.0 * PI * phi;
                    let pan = 0.5 + 0.5 * self.smoothed_depth * angle.sin();
                    let front_focus = 0.5 + 0.5 * self.smoothed_depth * angle.cos();
                    let mono = 0.5 * (raw_l + raw_r);
                    let gl = (PI * 0.5 * pan).cos();
                    let gr = (PI * 0.5 * pan).sin();
                    let gc = 0.35 * front_focus;
                    last_gl = gl;
                    last_gc = gc;
                    last_gr = gr;
                    (
                        gl * (0.6 * raw_l + 0.4 * mono),
                        gr * (0.6 * raw_r + 0.4 * mono),
                        gc * mono,
                        pan,
                    )
                }
                MotionMode::Manual => {
                    let p = self.smoothed_manual_pos;
                    let gl = (PI * 0.5 * p).cos();
                    let gr = (PI * 0.5 * p).sin();
                    let yl = (1.0 - p) * raw_l + p * raw_r;
                    let yr = p * raw_l + (1.0 - p) * raw_r;
                    last_gl = gl;
                    last_gr = gr;
                    last_gc = 0.0;
                    (yl, yr, 0.0, p)
                }
            };

            last_w = w_metric;

            let mixed_l = (1.0 - self.smoothed_wet) * raw_l + self.smoothed_wet * wet_l;
            let mixed_r = (1.0 - self.smoothed_wet) * raw_r + self.smoothed_wet * wet_r;

            let gate = self.smoothed_enable_gate;
            let scale = 1.0 - gate + gate * self.smoothed_headroom_lin;
            let out_l = ((1.0 - gate) * raw_l + gate * mixed_l) * scale;
            let out_r = ((1.0 - gate) * raw_r + gate * mixed_r) * scale;

            stereo_interleaved[2 * f] = out_l;
            stereo_interleaved[2 * f + 1] = out_r;

            if let Some(ref mut c_buf) = center_out_mono {
                if f < c_buf.len() {
                    c_buf[f] = gate * wet_c * self.smoothed_headroom_lin;
                }
            }

            if self.params.enabled && !self.params.paused && self.params.mode != MotionMode::Manual
            {
                let delta = 1.0 / ((self.smoothed_period_sec as f64) * (self.sample_rate as f64));
                if self.params.reverse_direction {
                    self.phase = (self.phase - delta).rem_euclid(1.0);
                } else {
                    self.phase = (self.phase + delta).rem_euclid(1.0);
                }
            }
        }

        let total_e = diff_energy + sum_energy;
        let appears_mono = total_e > 1e-7 && (diff_energy / total_e) < 0.002;
        let antiphasic = total_e > 1e-7 && (sum_energy / total_e) < 0.05;

        self.last_telemetry = MotionTelemetry {
            phase_0_to_1: self.phase as f32,
            cross_weight_w: last_w,
            left_group_energy: last_gl,
            center_group_energy: last_gc,
            right_group_energy: last_gr,
            input_appears_mono: appears_mono,
            antiphasic_warning: antiphasic,
        };
    }
}
