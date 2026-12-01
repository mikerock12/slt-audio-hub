//! SLT Sync 12-probe acoustic correlation, MAD outlier rejection, and delay compensation planner (§6.2–6.5).

use crate::biquad::BiquadStereo;
use crate::fft::normalized_xcorr_fft;

pub const REQUIRED_VALID_PROBES: usize = 12;
pub const MAX_DELAY_LIMIT_US: u64 = 2_000_000; // 2000 ms maximum per endpoint (§6.4)

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SyncError {
    InvalidInput,
    RouteChanged,
    ClippedSignal,
    LowSnr,
    LowConfidence,
    OutOfBoundsLatency,
    InsufficientValidProbes { valid: usize, required: usize },
    DelayOutOfRange { required_us: u64, limit_us: u64 },
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct TimeMapping {
    pub sample_rate: u32,
    /// Monotonic emission timestamp (us) of `reference[0]`.
    pub reference_start_monotonic_us: i64,
    /// Monotonic capture timestamp (us) of `capture[0]`.
    pub capture_start_monotonic_us: i64,
    pub expected_route_generation: u64,
    pub observed_route_generation: u64,
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct ProbeLimits {
    pub max_search_window_ms: u32,
    pub min_snr_db: f32,
    pub min_confidence: f32,
    pub clip_threshold: f32,
    pub min_latency_us: i64,
    pub max_latency_us: i64,
}

impl Default for ProbeLimits {
    fn default() -> Self {
        Self {
            max_search_window_ms: 2_000,
            min_snr_db: 7.5,
            min_confidence: 0.20,
            clip_threshold: 0.985,
            min_latency_us: 0,
            max_latency_us: 2_000_000,
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct ProbeResult {
    pub latency_us: i64,
    pub confidence: f32,
    pub snr_db: f32,
    pub clipped: bool,
    pub route_generation: u64,
    pub valid: bool,
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct LatencyStats {
    pub median_us: i64,
    pub mad_us: u64,
    pub p05_us: i64,
    pub p95_us: i64,
    pub jitter_us: u64,
    pub mean_confidence: f32,
    pub accepted: u16,
    pub rejected: u16,
    pub complete_twelve: bool,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct EndpointSync {
    pub median_us: i64,
    pub jitter_us: u64,
    pub delay_us: u64,
    pub accepted: u16,
    pub rejected: u16,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SyncPlan {
    pub target_arrival_us: i64,
    pub safety_margin_us: u64,
    pub endpoints: Vec<EndpointSync>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ValidationOutcome {
    SyncVerified,
    NeedsRecalibration,
    Unverified,
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct ValidationReport {
    pub max_spread_before_us: u64,
    pub max_spread_after_us: u64,
    pub uncertainty_us: u64,
    pub reduced_spread: bool,
    pub outcome: ValidationOutcome,
}

/// Estimates acoustic arrival latency for a single probe event (§6.4).
/// Selects the earliest direct-path peak exceeding an adaptive fraction of the global correlation peak
/// so late room reflections with constructive interference do not bias direct-arrival timing.
pub fn estimate_probe(
    reference: &[f32],
    capture: &[f32],
    time_mapping: TimeMapping,
    limits: ProbeLimits,
) -> Result<ProbeResult, SyncError> {
    if reference.len() < 16
        || capture.len() <= reference.len()
        || time_mapping.sample_rate < 8_000
        || reference.iter().any(|x| !x.is_finite())
        || capture.iter().any(|x| !x.is_finite())
    {
        return Err(SyncError::InvalidInput);
    }

    if time_mapping.observed_route_generation != time_mapping.expected_route_generation {
        return Ok(ProbeResult {
            latency_us: 0,
            confidence: 0.0,
            snr_db: 0.0,
            clipped: false,
            route_generation: time_mapping.observed_route_generation,
            valid: false,
        });
    }

    let peak_abs = capture.iter().fold(0.0f32, |acc, &x| acc.max(x.abs()));
    let clipped = peak_abs >= limits.clip_threshold;

    // Band-pass both reference and capture to 420–6800 Hz (matching the 500–6000 Hz chirp band)
    // so low-frequency room/HVAC rumble (< 400 Hz) does not inflate window energy and crush confidence,
    // while identical filtering on both preserves exact zero relative group delay.
    let filter_bandpass = |sig: &[f32]| -> Vec<f32> {
        let mut hp = BiquadStereo::butterworth_highpass(time_mapping.sample_rate, 420.0);
        let mut lp = BiquadStereo::butterworth_lowpass(time_mapping.sample_rate, 6_800.0);
        let mut out = Vec::with_capacity(sig.len());
        for &s in sig {
            let (h, _) = hp.process_frame(s, 0.0);
            let (b, _) = lp.process_frame(h, 0.0);
            out.push(b);
        }
        out
    };
    let filtered_ref = filter_bandpass(reference);
    let filtered_cap = filter_bandpass(capture);

    let max_lag_samples = (((limits.max_search_window_ms as u64)
        * (time_mapping.sample_rate as u64))
        / 1000) as usize;
    let xcorr = normalized_xcorr_fft(&filtered_ref, &filtered_cap, max_lag_samples);
    if xcorr.is_empty() {
        return Err(SyncError::InvalidInput);
    }

    let mut global_max = 0.0f32;
    let mut global_idx = 0usize;
    let mut sum_sq = 0.0f64;
    for (idx, &val) in xcorr.iter().enumerate() {
        let abs_v = val.max(0.0);
        sum_sq += (val as f64) * (val as f64);
        if abs_v > global_max {
            global_max = abs_v;
            global_idx = idx;
        }
    }

    if global_max <= 1e-5 {
        return Ok(ProbeResult {
            latency_us: 0,
            confidence: 0.0,
            snr_db: -60.0,
            clipped,
            route_generation: time_mapping.observed_route_generation,
            valid: false,
        });
    }

    // Estimate correlation SNR relative to off-peak floor
    let guard = (time_mapping.sample_rate as usize / 200).max(8); // ~5 ms guard around peak
    let mut floor_sq = 0.0f64;
    let mut floor_cnt = 0usize;
    for (idx, &val) in xcorr.iter().enumerate() {
        if idx + guard < global_idx || idx > global_idx + guard {
            floor_sq += (val as f64) * (val as f64);
            floor_cnt += 1;
        }
    }
    let rms_floor = if floor_cnt > 0 {
        (floor_sq / (floor_cnt as f64)).sqrt().max(1e-6)
    } else {
        (sum_sq / (xcorr.len() as f64)).sqrt().max(1e-6)
    };
    let snr_db = (20.0 * ((global_max as f64) / rms_floor).log10()) as f32;

    // Direct-path arrival selection: choose earliest local peak >= 0.72 * global_max and above noise threshold
    let direct_threshold = (global_max * 0.72).max(limits.min_confidence);
    let mut chosen_idx = global_idx;
    for idx in 1..(xcorr.len().saturating_sub(1)) {
        let v = xcorr[idx];
        if v >= direct_threshold && v >= xcorr[idx - 1] && v >= xcorr[idx + 1] {
            chosen_idx = idx;
            break;
        }
    }

    // Parabolic sub-sample peak refinement when SNR is sufficient
    let mut fractional_offset = 0.0f64;
    if snr_db >= limits.min_snr_db && chosen_idx > 0 && chosen_idx + 1 < xcorr.len() {
        let y_prev = xcorr[chosen_idx - 1] as f64;
        let y_curr = xcorr[chosen_idx] as f64;
        let y_next = xcorr[chosen_idx + 1] as f64;
        let denom = y_prev - 2.0 * y_curr + y_next;
        if denom.abs() > 1e-9 {
            fractional_offset = (0.5 * (y_prev - y_next) / denom).clamp(-0.5, 0.5);
        }
    }

    let lag_samples = (chosen_idx as f64) + fractional_offset;
    let lag_us = ((lag_samples * 1_000_000.0) / (time_mapping.sample_rate as f64)).round() as i64;
    let arrival_monotonic_us = time_mapping
        .capture_start_monotonic_us
        .checked_add(lag_us)
        .ok_or(SyncError::OutOfBoundsLatency)?;
    let latency_us = arrival_monotonic_us
        .checked_sub(time_mapping.reference_start_monotonic_us)
        .ok_or(SyncError::OutOfBoundsLatency)?;

    let confidence = xcorr[chosen_idx].clamp(0.0, 1.0);
    let valid = !clipped
        && snr_db >= limits.min_snr_db
        && confidence >= limits.min_confidence
        && latency_us >= limits.min_latency_us
        && latency_us <= limits.max_latency_us;

    Ok(ProbeResult {
        latency_us,
        confidence,
        snr_db,
        clipped,
        route_generation: time_mapping.observed_route_generation,
        valid,
    })
}

fn median_sorted_i64(sorted: &[i64]) -> i64 {
    let n = sorted.len();
    if n == 0 {
        return 0;
    }
    if n % 2 == 1 {
        sorted[n / 2]
    } else {
        let a = sorted[n / 2 - 1] as i128;
        let b = sorted[n / 2] as i128;
        ((a + b) / 2) as i64
    }
}

fn percentile_sorted_i64(sorted: &[i64], pct: f64) -> i64 {
    if sorted.is_empty() {
        return 0;
    }
    let p = pct.clamp(0.0, 1.0);
    let pos = p * ((sorted.len() - 1) as f64);
    let lo = pos.floor() as usize;
    let hi = pos.ceil() as usize;
    if lo == hi {
        sorted[lo]
    } else {
        let frac = pos - (lo as f64);
        let interp = (sorted[lo] as f64) * (1.0 - frac) + (sorted[hi] as f64) * frac;
        interp.round() as i64
    }
}

/// Computes robust median, MAD outlier rejection (`max(3 * 1.4826 * MAD, 2000 us)`), and jitter (§6.2–6.4).
/// Set `require_twelve = true` to enforce the 12-valid-events calibration gate; `false` allows partial inspection.
pub fn robust_estimate(
    probes: &[ProbeResult],
    require_twelve: bool,
) -> Result<LatencyStats, SyncError> {
    if probes.is_empty() {
        return Err(SyncError::InvalidInput);
    }

    let expected_gen = probes[0].route_generation;
    let mut initial_valid = Vec::with_capacity(probes.len());
    let mut rejected_count = 0usize;

    for p in probes {
        if p.route_generation != expected_gen {
            return Err(SyncError::RouteChanged);
        }
        if p.valid
            && !p.clipped
            && p.confidence.is_finite()
            && p.snr_db.is_finite()
            && p.latency_us >= 0
        {
            initial_valid.push(*p);
        } else {
            rejected_count += 1;
        }
    }

    if initial_valid.is_empty() {
        return Err(SyncError::InsufficientValidProbes {
            valid: 0,
            required: REQUIRED_VALID_PROBES,
        });
    }

    let mut latencies: Vec<i64> = initial_valid.iter().map(|p| p.latency_us).collect();
    latencies.sort_unstable();
    let initial_median = median_sorted_i64(&latencies);

    let mut abs_devs: Vec<i64> = latencies
        .iter()
        .map(|&l| (l - initial_median).abs())
        .collect();
    abs_devs.sort_unstable();
    let mad_raw = median_sorted_i64(&abs_devs).max(0) as u64;

    // Spec §6.2 step 8: max(3 * 1.4826 * MAD, 2 ms = 2000 us)
    let scaled_mad = ((mad_raw as f64) * 3.0 * 1.4826).round() as i64;
    let outlier_threshold_us = scaled_mad.max(2_000);

    let mut inliers = Vec::with_capacity(initial_valid.len());
    for p in initial_valid {
        if (p.latency_us - initial_median).abs() <= outlier_threshold_us {
            inliers.push(p);
        } else {
            rejected_count += 1;
        }
    }

    if require_twelve && inliers.len() < REQUIRED_VALID_PROBES {
        return Err(SyncError::InsufficientValidProbes {
            valid: inliers.len(),
            required: REQUIRED_VALID_PROBES,
        });
    }

    if inliers.is_empty() {
        return Err(SyncError::InsufficientValidProbes {
            valid: 0,
            required: REQUIRED_VALID_PROBES,
        });
    }

    let mut inlier_lat: Vec<i64> = inliers.iter().map(|p| p.latency_us).collect();
    inlier_lat.sort_unstable();
    let final_median = median_sorted_i64(&inlier_lat);
    let p05 = percentile_sorted_i64(&inlier_lat, 0.05);
    let p95 = percentile_sorted_i64(&inlier_lat, 0.95);
    let jitter_us = (p95 - p05).max(0) as u64;
    let mean_conf = inliers.iter().map(|p| p.confidence).sum::<f32>() / (inliers.len() as f32);

    Ok(LatencyStats {
        median_us: final_median,
        mad_us: mad_raw,
        p05_us: p05,
        p95_us: p95,
        jitter_us,
        mean_confidence: mean_conf,
        accepted: inliers.len() as u16,
        rejected: rejected_count as u16,
        complete_twelve: inliers.len() >= REQUIRED_VALID_PROBES,
    })
}

/// Builds the delay compensation plan aligning faster speakers to the slowest speaker (`T = max(L[i]) + margin`).
/// Never truncates delays silently: returns `SyncError::DelayOutOfRange` if any endpoint exceeds budget (§6.4).
pub fn build_delay_plan(
    stats: &[LatencyStats],
    margin_us: u64,
    buffer_budget_us: u64,
) -> Result<SyncPlan, SyncError> {
    if stats.is_empty() {
        return Err(SyncError::InvalidInput);
    }
    let effective_limit = buffer_budget_us.min(MAX_DELAY_LIMIT_US);
    let max_median = stats
        .iter()
        .map(|s| s.median_us)
        .max()
        .ok_or(SyncError::InvalidInput)?;
    if max_median < 0 {
        return Err(SyncError::InvalidInput);
    }

    let target_arrival_us = max_median
        .checked_add(margin_us as i64)
        .ok_or(SyncError::OutOfBoundsLatency)?;

    let mut endpoints = Vec::with_capacity(stats.len());
    for s in stats {
        if s.median_us < 0 {
            return Err(SyncError::InvalidInput);
        }
        let diff = (target_arrival_us - s.median_us).max(0) as u64;
        if diff > effective_limit {
            return Err(SyncError::DelayOutOfRange {
                required_us: diff,
                limit_us: effective_limit,
            });
        }
        endpoints.push(EndpointSync {
            median_us: s.median_us,
            jitter_us: s.jitter_us,
            delay_us: diff,
            accepted: s.accepted,
            rejected: s.rejected,
        });
    }

    Ok(SyncPlan {
        target_arrival_us,
        safety_margin_us: margin_us,
        endpoints,
    })
}

/// Evaluates simultaneous group validation measurements before and after applying compensation (§6.5).
pub fn validate_group(
    before_medians_us: &[i64],
    after_medians_us: &[i64],
    uncertainty_us: u64,
) -> ValidationReport {
    if before_medians_us.len() < 2 || before_medians_us.len() != after_medians_us.len() {
        return ValidationReport {
            max_spread_before_us: 0,
            max_spread_after_us: 0,
            uncertainty_us,
            reduced_spread: false,
            outcome: ValidationOutcome::Unverified,
        };
    }

    let spread = |vals: &[i64]| -> u64 {
        let min_v = *vals.iter().min().unwrap_or(&0);
        let max_v = *vals.iter().max().unwrap_or(&0);
        (max_v - min_v).max(0) as u64
    };

    let before_spread = spread(before_medians_us);
    let after_spread = spread(after_medians_us);
    let reduced = after_spread <= before_spread;

    // Engineering MVP target per §6.5: <= 5000 us (5 ms) with acceptable uncertainty
    let outcome = if uncertainty_us > 5_000 {
        ValidationOutcome::Unverified
    } else if after_spread <= 5_000 {
        ValidationOutcome::SyncVerified
    } else {
        ValidationOutcome::NeedsRecalibration
    };

    ValidationReport {
        max_spread_before_us: before_spread,
        max_spread_after_us: after_spread,
        uncertainty_us,
        reduced_spread: reduced,
        outcome,
    }
}
