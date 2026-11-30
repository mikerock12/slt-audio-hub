//! Pre-allocated fractional Lagrange stereo delay line and ±200 ppm adaptive resampler (§6.3, §6.6).

/// 4-point 3rd-order Lagrange fractional delay line for stereo audio.
/// Pre-allocates ring buffer once so the real-time audio callback never allocates memory.
pub struct FractionalDelayLine {
    sample_rate: u32,
    max_frames: usize,
    buf_l: Vec<f32>,
    buf_r: Vec<f32>,
    write_pos: usize,
    current_delay_samples: f64,
    target_delay_samples: f64,
    smoothing_coeff: f64,
}

impl FractionalDelayLine {
    pub fn new(sample_rate: u32, max_delay_ms: u32) -> Self {
        let sr = sample_rate.max(8_000);
        // Extra 8 guard frames for 4-tap Lagrange interpolation
        let max_frames = (((sr as u64) * (max_delay_ms.min(2_000) as u64)) / 1000) as usize + 16;
        let ring_len = max_frames.next_power_of_two();
        // ~50 ms time constant for smooth click-free delay changes
        let tau_samples = (sr as f64) * 0.050;
        let smoothing_coeff = 1.0 - (-1.0 / tau_samples.max(1.0)).exp();
        Self {
            sample_rate: sr,
            max_frames: ring_len - 8,
            buf_l: vec![0.0; ring_len],
            buf_r: vec![0.0; ring_len],
            write_pos: 0,
            current_delay_samples: 0.0,
            target_delay_samples: 0.0,
            smoothing_coeff,
        }
    }

    pub fn set_delay_us(&mut self, delay_us: u64, immediate: bool) {
        let samples = ((delay_us as f64) * (self.sample_rate as f64)) / 1_000_000.0;
        let clamped = samples.clamp(0.0, (self.max_frames - 4) as f64);
        self.target_delay_samples = clamped;
        if immediate {
            self.current_delay_samples = clamped;
        }
    }

    pub fn current_delay_us(&self) -> u64 {
        ((self.current_delay_samples * 1_000_000.0) / (self.sample_rate as f64)).round() as u64
    }

    pub fn reset(&mut self) {
        self.buf_l.fill(0.0);
        self.buf_r.fill(0.0);
        self.write_pos = 0;
        self.current_delay_samples = self.target_delay_samples;
    }

    #[inline]
    fn read_lagrange(ring: &[f32], mask: usize, write_pos: usize, delay: f64) -> f32 {
        if delay <= 1e-6 {
            return ring[write_pos & mask];
        }
        // Center 4-point stencil around `d_int`
        let d_int = delay.floor() as usize;
        let frac = (delay - (d_int as f64)) as f32;

        if d_int == 0 {
            let s0 = ring[write_pos & mask];
            let s1 = ring[write_pos.wrapping_sub(1) & mask];
            return s0 + frac * (s1 - s0);
        }

        let xm1 = ring[write_pos.wrapping_sub(d_int - 1) & mask];
        let x0 = ring[write_pos.wrapping_sub(d_int) & mask];
        let x1 = ring[write_pos.wrapping_sub(d_int + 1) & mask];
        let x2 = ring[write_pos.wrapping_sub(d_int + 2) & mask];

        let c0 = x0;
        let c1 = x1 - (1.0 / 3.0) * xm1 - 0.5 * x0 - (1.0 / 6.0) * x2;
        let c2 = 0.5 * (xm1 + x1) - x0;
        let c3 = (1.0 / 6.0) * (x2 - xm1) + 0.5 * (x0 - x1);

        ((c3 * frac + c2) * frac + c1) * frac + c0
    }

    /// Processes interleaved stereo samples `[L0, R0, L1, R1, ...]` in-place.
    pub fn process_interleaved(&mut self, interleaved_stereo: &mut [f32]) {
        let mask = self.buf_l.len() - 1;
        let frames = interleaved_stereo.len() / 2;
        for f in 0..frames {
            let in_l = interleaved_stereo[2 * f];
            let in_r = interleaved_stereo[2 * f + 1];

            self.buf_l[self.write_pos & mask] = if in_l.is_finite() { in_l } else { 0.0 };
            self.buf_r[self.write_pos & mask] = if in_r.is_finite() { in_r } else { 0.0 };

            self.current_delay_samples +=
                self.smoothing_coeff * (self.target_delay_samples - self.current_delay_samples);

            interleaved_stereo[2 * f] = Self::read_lagrange(
                &self.buf_l,
                mask,
                self.write_pos,
                self.current_delay_samples,
            );
            interleaved_stereo[2 * f + 1] = Self::read_lagrange(
                &self.buf_r,
                mask,
                self.write_pos,
                self.current_delay_samples,
            );

            self.write_pos = self.write_pos.wrapping_add(1);
        }
    }
}

/// Slow drift estimator & fractional stereo resampler bounded strictly to `±max_ppm` (default `±200 ppm` per §6.6).
pub struct AdaptiveDriftResampler {
    max_ppm: f64,
    current_ppm: f64,
    target_ppm: f64,
    phase: f64,
    hist_l: [f32; 4],
    hist_r: [f32; 4],
    integral_err_s: f64,
}

impl AdaptiveDriftResampler {
    pub fn new(max_ppm: f64) -> Self {
        Self {
            max_ppm: max_ppm.clamp(10.0, 1_000.0),
            current_ppm: 0.0,
            target_ppm: 0.0,
            phase: 0.0,
            hist_l: [0.0; 4],
            hist_r: [0.0; 4],
            integral_err_s: 0.0,
        }
    }

    pub fn current_ppm(&self) -> f64 {
        self.current_ppm
    }

    pub fn set_target_ppm(&mut self, ppm: f64) {
        self.target_ppm = ppm.clamp(-self.max_ppm, self.max_ppm);
    }

    /// Updates target skew slowly from a smoothed timing error observation (`error_us`), ignoring single-spike jitter.
    pub fn observe_timing_error(&mut self, error_us: i64, dt_sec: f64) {
        if dt_sec <= 0.01 || !dt_sec.is_finite() {
            return;
        }
        // Clamp instantaneous jitter spikes to ±10 ms before integrating
        let bounded_err_s = (error_us.clamp(-10_000, 10_000) as f64) * 1e-6;
        self.integral_err_s = (self.integral_err_s + bounded_err_s * dt_sec).clamp(-0.02, 0.02);
        // Gentle PI controller (Kp = 18 ppm/ms, Ki = 1.5 ppm/(ms*s))
        let raw_ppm = (bounded_err_s * 18_000.0) + (self.integral_err_s * 1_500.0);
        self.target_ppm = raw_ppm.clamp(-self.max_ppm, self.max_ppm);
    }

    #[inline]
    fn cubic_hermite(y0: f32, y1: f32, y2: f32, y3: f32, mu: f32) -> f32 {
        let c0 = y1;
        let c1 = 0.5 * (y2 - y0);
        let c2 = y0 - 2.5 * y1 + 2.0 * y2 - 0.5 * y3;
        let c3 = 0.5 * (y3 - y0) + 1.5 * (y1 - y2);
        ((c3 * mu + c2) * mu + c1) * mu + c0
    }

    /// Resamples interleaved stereo input into `out_interleaved`, returning the number of output stereo frames written.
    pub fn process(&mut self, input_interleaved: &[f32], out_interleaved: &mut [f32]) -> usize {
        let in_frames = input_interleaved.len() / 2;
        let max_out_frames = out_interleaved.len() / 2;
        let mut out_idx = 0usize;

        for f in 0..in_frames {
            self.hist_l[0] = self.hist_l[1];
            self.hist_l[1] = self.hist_l[2];
            self.hist_l[2] = self.hist_l[3];
            self.hist_l[3] = input_interleaved[2 * f];

            self.hist_r[0] = self.hist_r[1];
            self.hist_r[1] = self.hist_r[2];
            self.hist_r[2] = self.hist_r[3];
            self.hist_r[3] = input_interleaved[2 * f + 1];

            self.current_ppm += 0.0005 * (self.target_ppm - self.current_ppm);
            let step = 1.0 + self.current_ppm * 1e-6;

            while self.phase < 1.0 && out_idx < max_out_frames {
                let mu = self.phase as f32;
                out_interleaved[2 * out_idx] = Self::cubic_hermite(
                    self.hist_l[0],
                    self.hist_l[1],
                    self.hist_l[2],
                    self.hist_l[3],
                    mu,
                );
                out_interleaved[2 * out_idx + 1] = Self::cubic_hermite(
                    self.hist_r[0],
                    self.hist_r[1],
                    self.hist_r[2],
                    self.hist_r[3],
                    mu,
                );
                out_idx += 1;
                self.phase += step;
            }
            self.phase -= 1.0;
        }
        out_idx
    }
}
