//! In-place iterative radix-2 FFT and normalized cross-correlation utilities.

use std::f32::consts::PI;

#[derive(Clone, Copy, Debug, Default)]
pub struct Complex32 {
    pub re: f32,
    pub im: f32,
}

impl Complex32 {
    #[inline]
    pub const fn new(re: f32, im: f32) -> Self {
        Self { re, im }
    }

    #[inline]
    pub fn conj(self) -> Self {
        Self {
            re: self.re,
            im: -self.im,
        }
    }

    #[inline]
    pub fn cmul(self, rhs: Self) -> Self {
        Self {
            re: self.re * rhs.re - self.im * rhs.im,
            im: self.re * rhs.im + self.im * rhs.re,
        }
    }
}

/// Computes in-place radix-2 Cooley-Tukey FFT (or IFFT when `inverse == true`).
/// `buf.len()` must be a power of two.
pub fn fft_radix2(buf: &mut [Complex32], inverse: bool) {
    let n = buf.len();
    assert!(n.is_power_of_two(), "FFT size must be a power of two");
    if n <= 1 {
        return;
    }

    let mut j = 0usize;
    for i in 1..n {
        let mut bit = n >> 1;
        while j & bit != 0 {
            j ^= bit;
            bit >>= 1;
        }
        j ^= bit;
        if i < j {
            buf.swap(i, j);
        }
    }

    let sign = if inverse { 1.0f32 } else { -1.0f32 };
    let mut len = 2usize;
    while len <= n {
        let ang = sign * 2.0 * PI / (len as f32);
        let wlen = Complex32::new(ang.cos(), ang.sin());
        let half = len >> 1;
        let mut i = 0;
        while i < n {
            let mut w = Complex32::new(1.0, 0.0);
            for k in 0..half {
                let u = buf[i + k];
                let v = buf[i + k + half].cmul(w);
                buf[i + k] = Complex32::new(u.re + v.re, u.im + v.im);
                buf[i + k + half] = Complex32::new(u.re - v.re, u.im - v.im);
                w = w.cmul(wlen);
            }
            i += len;
        }
        len <<= 1;
    }

    if inverse {
        let inv_n = 1.0 / (n as f32);
        for c in buf.iter_mut() {
            c.re *= inv_n;
            c.im *= inv_n;
        }
    }
}

/// Computes normalized cross-correlation `N[lag]` for non-negative lags `0..=max_lag`
/// where `capture` is correlated against `reference` using FFT convolution and prefix-sum energy normalization.
pub fn normalized_xcorr_fft(reference: &[f32], capture: &[f32], max_lag: usize) -> Vec<f32> {
    let ref_len = reference.len();
    let cap_len = capture.len();
    if ref_len == 0 || cap_len < ref_len {
        return Vec::new();
    }

    let usable_max_lag = max_lag.min(cap_len - ref_len);
    let ref_energy: f64 = reference.iter().map(|&x| (x as f64) * (x as f64)).sum();
    if ref_energy <= 1e-12 || !ref_energy.is_finite() {
        return vec![0.0; usable_max_lag + 1];
    }

    let conv_len = (cap_len + ref_len).next_power_of_two();
    let mut a = vec![Complex32::default(); conv_len];
    let mut b = vec![Complex32::default(); conv_len];

    for (idx, &sample) in capture.iter().enumerate() {
        a[idx].re = if sample.is_finite() { sample } else { 0.0 };
    }
    for (idx, &sample) in reference.iter().enumerate() {
        b[idx].re = if sample.is_finite() { sample } else { 0.0 };
    }

    fft_radix2(&mut a, false);
    fft_radix2(&mut b, false);

    for (ca, cb) in a.iter_mut().zip(b.iter()) {
        *ca = ca.cmul(cb.conj());
    }
    fft_radix2(&mut a, true);

    // Prefix sum of squared capture samples for sliding window energy normalization
    let mut prefix_sq = Vec::with_capacity(cap_len + 1);
    prefix_sq.push(0.0f64);
    let mut acc = 0.0f64;
    for &s in capture {
        let v = if s.is_finite() { s as f64 } else { 0.0 };
        acc += v * v;
        prefix_sq.push(acc);
    }

    let mut out = Vec::with_capacity(usable_max_lag + 1);
    for lag in 0..=usable_max_lag {
        let win_energy = (prefix_sq[lag + ref_len] - prefix_sq[lag]).max(0.0);
        let denom = (ref_energy * win_energy).sqrt();
        if denom > 1e-9 {
            let corr = (a[lag].re as f64 / denom).clamp(-1.0, 1.0);
            out.push(corr as f32);
        } else {
            out.push(0.0);
        }
    }
    out
}

/// Direct time-domain normalized cross-correlation for small fixture verification.
pub fn normalized_xcorr_direct(reference: &[f32], capture: &[f32], max_lag: usize) -> Vec<f32> {
    let ref_len = reference.len();
    let cap_len = capture.len();
    if ref_len == 0 || cap_len < ref_len {
        return Vec::new();
    }
    let usable_max_lag = max_lag.min(cap_len - ref_len);
    let ref_energy: f64 = reference.iter().map(|&x| (x as f64) * (x as f64)).sum();
    if ref_energy <= 1e-12 {
        return vec![0.0; usable_max_lag + 1];
    }

    let mut out = Vec::with_capacity(usable_max_lag + 1);
    for lag in 0..=usable_max_lag {
        let mut dot = 0.0f64;
        let mut win_e = 0.0f64;
        for i in 0..ref_len {
            let r = reference[i] as f64;
            let c = capture[lag + i] as f64;
            dot += r * c;
            win_e += c * c;
        }
        let denom = (ref_energy * win_e).sqrt();
        if denom > 1e-9 {
            out.push((dot / denom).clamp(-1.0, 1.0) as f32);
        } else {
            out.push(0.0);
        }
    }
    out
}
