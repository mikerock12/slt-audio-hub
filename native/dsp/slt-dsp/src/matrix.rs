//! SLT Channel Studio 2x2 mixing matrix with 20–100 ms click-free ramps and role presets (§7).

use crate::probe::db_to_linear;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SpeakerRole {
    StereoMirror,  // Festa / espelhado: L -> L, R -> R
    Left,  // L duplicated to both physical channels of the speaker so one side isn't silent (§7)
    Right, // R duplicated to both physical channels
    Center, // 0.5*(L+R) duplicated
    Mono,  // 0.5*(L+R) duplicated
    SubwooferLfe, // 0.5*(L+R) conservative headroom (-3 dB default, never boosted by default per §7)
    SurroundLeft, // Explicit labeled upmix (0.7*L - 0.3*R)
    SurroundRight, // Explicit labeled upmix (0.7*R - 0.3*L)
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct ChannelMatrix {
    pub l_to_out_l: f32,
    pub r_to_out_l: f32,
    pub l_to_out_r: f32,
    pub r_to_out_r: f32,
    pub gain_db: f32,
}

impl Default for ChannelMatrix {
    fn default() -> Self {
        Self::from_role(SpeakerRole::StereoMirror, 0.0)
    }
}

impl ChannelMatrix {
    pub fn from_role(role: SpeakerRole, trim_gain_db: f32) -> Self {
        let clamped_trim = trim_gain_db.clamp(-48.0, 6.0);
        match role {
            SpeakerRole::StereoMirror => Self {
                l_to_out_l: 1.0,
                r_to_out_l: 0.0,
                l_to_out_r: 0.0,
                r_to_out_r: 1.0,
                gain_db: clamped_trim,
            },
            SpeakerRole::Left => Self {
                l_to_out_l: 1.0,
                r_to_out_l: 0.0,
                l_to_out_r: 1.0,
                r_to_out_r: 0.0,
                gain_db: clamped_trim,
            },
            SpeakerRole::Right => Self {
                l_to_out_l: 0.0,
                r_to_out_l: 1.0,
                l_to_out_r: 0.0,
                r_to_out_r: 1.0,
                gain_db: clamped_trim,
            },
            SpeakerRole::Center | SpeakerRole::Mono => Self {
                l_to_out_l: 0.5,
                r_to_out_l: 0.5,
                l_to_out_r: 0.5,
                r_to_out_r: 0.5,
                gain_db: clamped_trim,
            },
            SpeakerRole::SubwooferLfe => Self {
                l_to_out_l: 0.5,
                r_to_out_l: 0.5,
                l_to_out_r: 0.5,
                r_to_out_r: 0.5,
                // Never boost LFE by default (§7): apply conservative -3 dB unless trimmed lower
                gain_db: clamped_trim.min(0.0) - 3.0,
            },
            SpeakerRole::SurroundLeft => Self {
                l_to_out_l: 0.7,
                r_to_out_l: -0.3,
                l_to_out_r: 0.7,
                r_to_out_r: -0.3,
                gain_db: clamped_trim - 1.5,
            },
            SpeakerRole::SurroundRight => Self {
                l_to_out_l: -0.3,
                r_to_out_l: 0.7,
                l_to_out_r: -0.3,
                r_to_out_r: 0.7,
                gain_db: clamped_trim - 1.5,
            },
        }
    }
}

/// Real-time smoothed 2x2 stereo matrix processor with configurable 20–100 ms ramp (§7).
pub struct SmoothedMatrixProcessor {
    sample_rate: u32,
    cur: [f32; 4],
    tgt: [f32; 4],
    step: [f32; 4],
    ramp_samples_remaining: usize,
}

impl SmoothedMatrixProcessor {
    pub fn new(sample_rate: u32, initial: ChannelMatrix) -> Self {
        let coeffs = Self::effective_coeffs(initial);
        Self {
            sample_rate: sample_rate.max(8_000),
            cur: coeffs,
            tgt: coeffs,
            step: [0.0; 4],
            ramp_samples_remaining: 0,
        }
    }

    #[inline]
    fn effective_coeffs(m: ChannelMatrix) -> [f32; 4] {
        let g = db_to_linear(m.gain_db.clamp(-60.0, 6.0));
        [
            m.l_to_out_l * g,
            m.r_to_out_l * g,
            m.l_to_out_r * g,
            m.r_to_out_r * g,
        ]
    }

    pub fn set_target(&mut self, target: ChannelMatrix, ramp_ms: f32) {
        let clamped_ms = ramp_ms.clamp(20.0, 100.0);
        let frames = (((self.sample_rate as f32) * clamped_ms) / 1000.0).round() as usize;
        let next = Self::effective_coeffs(target);
        if frames == 0 {
            self.cur = next;
            self.tgt = next;
            self.ramp_samples_remaining = 0;
            return;
        }
        self.tgt = next;
        let inv = 1.0 / (frames as f32);
        for i in 0..4 {
            self.step[i] = (self.tgt[i] - self.cur[i]) * inv;
        }
        self.ramp_samples_remaining = frames;
    }

    pub fn process_from_source(&mut self, src_interleaved: &[f32], dst_interleaved: &mut [f32]) {
        let frames = (src_interleaved.len() / 2).min(dst_interleaved.len() / 2);
        for f in 0..frames {
            if self.ramp_samples_remaining > 0 {
                for i in 0..4 {
                    self.cur[i] += self.step[i];
                }
                self.ramp_samples_remaining -= 1;
                if self.ramp_samples_remaining == 0 {
                    self.cur = self.tgt;
                }
            }

            let l = src_interleaved[2 * f];
            let r = src_interleaved[2 * f + 1];
            dst_interleaved[2 * f] = self.cur[0] * l + self.cur[1] * r;
            dst_interleaved[2 * f + 1] = self.cur[2] * l + self.cur[3] * r;
        }
    }
}
