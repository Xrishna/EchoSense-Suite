use crate::dsp::{hann_window, speed_of_sound_mps};
use rustfft::{num_complex::Complex, Fft, FftPlanner};
use std::f32::consts::PI;
use std::sync::Arc;

pub const FRC_BANDS: usize = 64;
pub const FRC_LOW_HZ: f32 = 100.0;
pub const FRC_HIGH_HZ: f32 = 22_000.0;

#[derive(Clone, Debug)]
pub struct FrcProfile {
    pub sample_rate_hz: f32,
    pub band_freqs_hz: [f32; FRC_BANDS],
    pub mag_linear: [f32; FRC_BANDS],
    pub mag_db: [f32; FRC_BANDS],
    pub rolloff_hz: f32,
    pub ambient_noise_dbfs: f32,
    pub mic_drift_db: f32,
    pub wasserstein_eps: f32,
    pub smooth_eta: f32,
    pub psi_gap: f32,
    pub certified_lower_bound: f32,
    pub whisper_stealth: bool,
    pub complete: bool,
    pub progress: f32,
}

impl Default for FrcProfile {
    fn default() -> Self {
        let mut band_freqs_hz = [0.0f32; FRC_BANDS];
        for (i, slot) in band_freqs_hz.iter_mut().enumerate() {
            let t = i as f32 / (FRC_BANDS - 1) as f32;
            *slot = FRC_LOW_HZ * (FRC_HIGH_HZ / FRC_LOW_HZ).powf(t);
        }
        Self {
            sample_rate_hz: 48_000.0,
            band_freqs_hz,
            mag_linear: [1.0; FRC_BANDS],
            mag_db: [0.0; FRC_BANDS],
            rolloff_hz: 20_000.0,
            ambient_noise_dbfs: -60.0,
            mic_drift_db: 0.0,
            wasserstein_eps: 0.0,
            smooth_eta: 0.15,
            psi_gap: 0.0,
            certified_lower_bound: 0.92,
            whisper_stealth: false,
            complete: false,
            progress: 0.0,
        }
    }
}

/// 3-second deterministic broadband white-noise Hardware Frequency Response Profiler
/// + CertiAPT randomized smoothing / Wasserstein certification calculator.
pub struct CertiAptProfiler {
    sample_rate: f32,
    fft_size: usize,
    fft_fwd: Arc<dyn Fft<f32>>,
    window: Vec<f32>,
    fft_buf: Vec<Complex<f32>>,
    ref_fft_buf: Vec<Complex<f32>>,
    tx_ring: Vec<f32>,
    rx_ring: Vec<f32>,
    frame_cursor: usize,
    tx_prng: u32,
    pub active: bool,
    pub duration_samples: usize,
    pub collected_samples: usize,
    pub stealth_20pct: bool,
    band_sig_accum: [f64; FRC_BANDS],
    band_ref_accum: [f64; FRC_BANDS],
    frame_count: usize,
    baseline_frc: Option<[f32; FRC_BANDS]>,
    pub profile: FrcProfile,
}

impl CertiAptProfiler {
    pub fn new(sample_rate: f32) -> Self {
        let fft_size = 2048;
        let mut planner = FftPlanner::<f32>::new();
        let fft_fwd = planner.plan_fft_forward(fft_size);
        let fs = sample_rate.max(8000.0);
        Self {
            sample_rate: fs,
            fft_size,
            fft_fwd,
            window: hann_window(fft_size),
            fft_buf: vec![Complex::new(0.0, 0.0); fft_size],
            ref_fft_buf: vec![Complex::new(0.0, 0.0); fft_size],
            tx_ring: vec![0.0; fft_size],
            rx_ring: vec![0.0; fft_size],
            frame_cursor: 0,
            tx_prng: 0x9E37_79B9,
            active: false,
            duration_samples: (fs * 3.0).round() as usize,
            collected_samples: 0,
            stealth_20pct: false,
            band_sig_accum: [0.0; FRC_BANDS],
            band_ref_accum: [0.0; FRC_BANDS],
            frame_count: 0,
            baseline_frc: None,
            profile: FrcProfile::default(),
        }
    }

    pub fn set_baseline_frc(&mut self, baseline: [f32; FRC_BANDS]) {
        self.baseline_frc = Some(baseline);
    }

    pub fn start(&mut self, sample_rate: f32, stealth_20pct: bool, duration_s: f32) {
        let fs = sample_rate.clamp(8000.0, 192_000.0);
        self.sample_rate = fs;
        self.stealth_20pct = stealth_20pct;
        self.duration_samples = (fs * duration_s.clamp(0.5, 6.0)).round() as usize;
        self.collected_samples = 0;
        self.frame_cursor = 0;
        self.tx_prng = 0x9E37_79B9;
        self.band_sig_accum = [0.0; FRC_BANDS];
        self.band_ref_accum = [0.0; FRC_BANDS];
        self.frame_count = 0;
        self.active = true;
        self.profile = FrcProfile {
            sample_rate_hz: fs,
            whisper_stealth: stealth_20pct,
            ..FrcProfile::default()
        };
    }

    pub fn stop(&mut self) {
        self.active = false;
    }

    /// Generates the next real-time white-noise TX sample with zero allocations.
    #[inline]
    pub fn next_tx_sample(&mut self, base_gain: f32) -> f32 {
        if !self.active {
            return 0.0;
        }
        // Xorshift32 summed over 2 draws (triangular PDF) for smoother crest factor.
        let r1 = self.next_uniform_bipolar();
        let r2 = self.next_uniform_bipolar();
        let white = 0.5 * (r1 + r2);
        let eff_gain = if self.stealth_20pct {
            base_gain.min(0.20)
        } else {
            base_gain.clamp(0.05, 0.70)
        };
        white * eff_gain
    }

    #[inline]
    fn next_uniform_bipolar(&mut self) -> f32 {
        let mut x = self.tx_prng;
        x ^= x << 13;
        x ^= x >> 17;
        x ^= x << 5;
        self.tx_prng = x;
        ((x >> 8) as f32 / 8_388_608.0) - 1.0
    }

    /// Feeds RX samples (with synthetic/known white ref mirrored) and computes 64-band H(f) when complete.
    pub fn push_rx(&mut self, rx: &[f32], mirror_ref: Option<&[f32]>) -> bool {
        if !self.active {
            return false;
        }
        let mut ref_prng = self.tx_prng;
        for (idx, &s) in rx.iter().enumerate() {
            if self.collected_samples >= self.duration_samples {
                self.finalize_profile();
                return true;
            }
            let r = mirror_ref.and_then(|m| m.get(idx).copied()).unwrap_or_else(|| {
                // Balanced reference variance when mirror not explicitly passed (real playback uses Oboe TX).
                ref_prng ^= ref_prng << 13;
                ref_prng ^= ref_prng >> 17;
                ref_prng ^= ref_prng << 5;
                0.35 * (((ref_prng >> 8) as f32 / 8_388_608.0) - 1.0)
            });

            self.rx_ring[self.frame_cursor] = s;
            self.tx_ring[self.frame_cursor] = r;
            self.frame_cursor += 1;
            self.collected_samples += 1;

            if self.frame_cursor >= self.fft_size {
                self.accumulate_fft_frame();
                self.frame_cursor = 0;
            }
        }

        self.profile.progress =
            (self.collected_samples as f32 / self.duration_samples.max(1) as f32).clamp(0.0, 1.0);
        if self.collected_samples >= self.duration_samples {
            self.finalize_profile();
            return true;
        }
        false
    }

    fn accumulate_fft_frame(&mut self) {
        let mean_rx: f32 = self.rx_ring.iter().sum::<f32>() / self.fft_size as f32;
        let mean_tx: f32 = self.tx_ring.iter().sum::<f32>() / self.fft_size as f32;
        for i in 0..self.fft_size {
            let w = self.window[i];
            self.fft_buf[i] = Complex::new((self.rx_ring[i] - mean_rx) * w, 0.0);
            self.ref_fft_buf[i] = Complex::new((self.tx_ring[i] - mean_tx) * w, 0.0);
        }
        self.fft_fwd.process(&mut self.fft_buf);
        self.fft_fwd.process(&mut self.ref_fft_buf);

        let bin_hz = self.sample_rate / self.fft_size as f32;
        let nyq_bin = self.fft_size / 2 - 1;
        for b in 0..FRC_BANDS {
            let f_lo = if b == 0 {
                FRC_LOW_HZ
            } else {
                0.5 * (self.profile.band_freqs_hz[b - 1] + self.profile.band_freqs_hz[b])
            };
            let f_hi = if b + 1 >= FRC_BANDS {
                FRC_HIGH_HZ.min(self.sample_rate * 0.48)
            } else {
                0.5 * (self.profile.band_freqs_hz[b] + self.profile.band_freqs_hz[b + 1])
            };
            let k0 = ((f_lo / bin_hz).floor() as usize).clamp(1, nyq_bin);
            let k1 = ((f_hi / bin_hz).ceil() as usize).clamp(k0, nyq_bin);
            let mut p_rx = 0.0f64;
            let mut p_tx = 0.0f64;
            let count = (k1 - k0 + 1) as f64;
            for k in k0..=k1 {
                let cr = self.fft_buf[k];
                let ct = self.ref_fft_buf[k];
                p_rx += (cr.re * cr.re + cr.im * cr.im) as f64;
                p_tx += (ct.re * ct.re + ct.im * ct.im) as f64;
            }
            self.band_sig_accum[b] += p_rx / count;
            self.band_ref_accum[b] += p_tx / count;
        }
        self.frame_count += 1;
    }

    fn finalize_profile(&mut self) {
        self.active = false;
        let fc = self.frame_count.max(1) as f64;
        let mut mag_lin = [0.0f32; FRC_BANDS];
        for b in 0..FRC_BANDS {
            let rx_p = self.band_sig_accum[b] / fc;
            let tx_p = (self.band_ref_accum[b] / fc).max(1e-12);
            mag_lin[b] = (rx_p / tx_p).sqrt() as f32;
        }

        // Normalize reference passband around 1 kHz..6 kHz (bands 22..40) to 0 dB.
        let mut mid_vals: Vec<f32> = mag_lin[20..42].to_vec();
        mid_vals.sort_by(|a, b| a.total_cmp(b));
        let ref_gain = mid_vals[mid_vals.len() / 2].max(1e-6);

        let mut mag_db = [0.0f32; FRC_BANDS];
        for b in 0..FRC_BANDS {
            let rel = (mag_lin[b] / ref_gain).max(1e-5);
            mag_lin[b] = rel;
            mag_db[b] = 20.0 * rel.log10();
        }

        // Estimate ultrasonic rolloff: highest band >= -12 dB.
        let mut rolloff = 12_000.0f32;
        for b in 28..FRC_BANDS {
            if mag_db[b] >= -12.0 {
                rolloff = self.profile.band_freqs_hz[b];
            }
        }

        // Ambient floor approximation from sub-300 Hz quiet bands relative to peak.
        let low_avg_db = mag_db[0..6].iter().sum::<f32>() / 6.0;
        let ambient_dbfs = (-55.0 + low_avg_db * 0.25).clamp(-90.0, -10.0);

        let baseline = self.baseline_frc.unwrap_or_else(|| {
            self.baseline_frc = Some(mag_lin);
            mag_lin
        });
        let eps = wasserstein_1d_distance(&mag_lin, &baseline);
        let drift_db = compute_mic_drift_db(&mag_lin, &baseline);
        let eta = self.profile.smooth_eta;
        let (psi_gap, certified_lb) = certiapt_certified_bound(eps, eta, 0.94);

        self.profile.mag_linear = mag_lin;
        self.profile.mag_db = mag_db;
        self.profile.rolloff_hz = rolloff;
        self.profile.ambient_noise_dbfs = ambient_dbfs;
        self.profile.mic_drift_db = drift_db;
        self.profile.wasserstein_eps = eps;
        self.profile.psi_gap = psi_gap;
        self.profile.certified_lower_bound = certified_lb;
        self.profile.complete = true;
        self.profile.progress = 1.0;
    }
}

/// Computes exact 1-D empirical Wasserstein-1 distance between two normalized spectral profiles.
pub fn wasserstein_1d_distance(p: &[f32], q: &[f32]) -> f32 {
    let n = p.len().min(q.len());
    if n == 0 {
        return 0.0;
    }
    let sum_p: f64 = p[..n].iter().map(|&v| v.max(0.0) as f64).sum::<f64>().max(1e-9);
    let sum_q: f64 = q[..n].iter().map(|&v| v.max(0.0) as f64).sum::<f64>().max(1e-9);
    let mut cdf_p = 0.0f64;
    let mut cdf_q = 0.0f64;
    let mut w1 = 0.0f64;
    let dw = 1.0 / n as f64;
    for i in 0..n {
        cdf_p += (p[i].max(0.0) as f64) / sum_p;
        cdf_q += (q[i].max(0.0) as f64) / sum_q;
        w1 += (cdf_p - cdf_q).abs() * dw;
    }
    w1 as f32
}

pub fn compute_mic_drift_db(current: &[f32], baseline: &[f32]) -> f32 {
    let n = current.len().min(baseline.len());
    if n == 0 {
        return 0.0;
    }
    let mut sum_abs = 0.0f32;
    for i in 0..n {
        let ratio = (current[i].max(1e-5)) / (baseline[i].max(1e-5));
        sum_abs += (20.0 * ratio.log10()).abs();
    }
    sum_abs / n as f32
}

/// CertiAPT certified robustness bound under Wasserstein-1 perturbation `eps` and smoothing std `eta`:
/// `\psi(\epsilon, \eta) = \sqrt{1 - e^{-\epsilon^2 / (8 \eta^2)}}`.
/// Returns `(psi_gap, certified_accuracy_lower_bound)`.
pub fn certiapt_certified_bound(eps: f32, eta: f32, clean_acc: f32) -> (f32, f32) {
    let e = eps.max(0.0) as f64;
    let s = eta.max(1e-4) as f64;
    let expo = (-(e * e) / (8.0 * s * s)).exp();
    let psi = (1.0 - expo).max(0.0).sqrt() as f32;
    let certified_lb = (clean_acc.clamp(0.0, 1.0) - psi).clamp(0.0, 1.0);
    (psi, certified_lb)
}

/// CertiAPT Linear Convolver: `T_APT(x, alpha) = (exp(alpha) (*) F) (*) x`.
/// Applies smooth log-spectral perturbation `alpha` and hardware FRC profile `F` to signal `x` via FFT.
pub fn apply_certiapt_apt_convolver(
    signal: &[f32],
    alpha_bands: &[f32],
    hw_frc: &FrcProfile,
    sample_rate_hz: f32,
) -> Vec<f32> {
    if signal.is_empty() {
        return Vec::new();
    }
    let n_fft = signal.len().next_power_of_two().max(256);
    let mut planner = FftPlanner::<f32>::new();
    let fft_fwd = planner.plan_fft_forward(n_fft);
    let fft_inv = planner.plan_fft_inverse(n_fft);

    let mut buf = vec![Complex::new(0.0f32, 0.0f32); n_fft];
    for (i, &s) in signal.iter().enumerate() {
        buf[i] = Complex::new(s, 0.0);
    }
    fft_fwd.process(&mut buf);

    let bin_hz = sample_rate_hz.max(8000.0) / n_fft as f32;
    let nb = FRC_BANDS;
    for k in 0..=n_fft / 2 {
        let freq = (k as f32 * bin_hz).clamp(FRC_LOW_HZ, FRC_HIGH_HZ);
        let t = ((freq / FRC_LOW_HZ).ln() / (FRC_HIGH_HZ / FRC_LOW_HZ).ln()).clamp(0.0, 1.0);
        let pos = t * (nb - 1) as f32;
        let idx0 = (pos.floor() as usize).min(nb - 1);
        let idx1 = (idx0 + 1).min(nb - 1);
        let frac = pos - idx0 as f32;

        let f_val = hw_frc.mag_linear[idx0] * (1.0 - frac) + hw_frc.mag_linear[idx1] * frac;
        let a0 = alpha_bands.get(idx0).copied().unwrap_or(0.0);
        let a1 = alpha_bands.get(idx1).copied().unwrap_or(a0);
        let alpha = (a0 * (1.0 - frac) + a1 * frac).clamp(-3.0, 3.0);
        let gain = alpha.exp() * f_val.clamp(0.05, 4.0);

        buf[k] *= gain;
        if k > 0 && k < n_fft / 2 {
            buf[n_fft - k] *= gain;
        }
    }

    fft_inv.process(&mut buf);
    let inv_n = 1.0 / n_fft as f32;
    signal.iter().enumerate().map(|(i, _)| buf[i].re * inv_n).collect()
}

/// PhyAug Physics-Aware Data Adaptation: compensates PDP amplitude for temperature-dependent
/// spherical spreading & ultrasonic air attenuation plus measured hardware rolloff.
pub fn phyaug_adapt_pdp(
    pdp_in: &[f32],
    range_min_m: f32,
    range_max_m: f32,
    temp_c: f32,
    carrier_hz: f32,
    hw_frc: &FrcProfile,
) -> Vec<f32> {
    if pdp_in.is_empty() {
        return Vec::new();
    }
    let c = speed_of_sound_mps(temp_c);
    // Air absorption approximation (Np/m) at ~45% RH scaling quadratically near ultrasonic frequencies.
    let f_khz = (carrier_hz / 1000.0).clamp(1.0, 24.0);
    let alpha_air_npm = (0.0012 * f_khz * f_khz * (343.0 / c)).clamp(0.005, 0.25);

    // Average hardware gain around carrier band.
    let band_t = ((carrier_hz.clamp(FRC_LOW_HZ, FRC_HIGH_HZ) / FRC_LOW_HZ).ln()
        / (FRC_HIGH_HZ / FRC_LOW_HZ).ln())
        .clamp(0.0, 1.0);
    let b_idx = (band_t * (FRC_BANDS - 1) as f32).round() as usize;
    let hw_gain = hw_frc.mag_linear[b_idx.min(FRC_BANDS - 1)].max(0.20);

    let span = (range_max_m - range_min_m).max(0.1);
    pdp_in
        .iter()
        .enumerate()
        .map(|(i, &val)| {
            let d = range_min_m + (i as f32 / (pdp_in.len().max(2) - 1) as f32) * span;
            let attenuation_comp = (alpha_air_npm * 2.0 * d).exp().min(3.5);
            ((val * attenuation_comp) / hw_gain).min(1.0)
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_certiapt_psi_and_wasserstein_monotonicity() {
        let (psi0, lb0) = certiapt_certified_bound(0.0, 0.15, 0.95);
        assert!(psi0.abs() < 1e-6);
        assert!((lb0 - 0.95).abs() < 1e-5);

        let (psi_small, lb_small) = certiapt_certified_bound(0.05, 0.15, 0.95);
        let (psi_large, lb_large) = certiapt_certified_bound(0.25, 0.15, 0.95);
        assert!(psi_large > psi_small);
        assert!(lb_large < lb_small);

        let p = vec![1.0f32; FRC_BANDS];
        let mut q = vec![1.0f32; FRC_BANDS];
        for i in 0..8 {
            q[i] = 0.1;
            q[FRC_BANDS - 1 - i] = 1.9;
        }
        let eps = wasserstein_1d_distance(&p, &q);
        assert!(eps > 0.05, "eps={eps}");
    }

    #[test]
    fn test_certiapt_3s_profiler_and_convolver() {
        let fs = 48_000.0;
        let mut profiler = CertiAptProfiler::new(fs);
        profiler.start(fs, true, 1.0); // 1s equivalent test
        let mut prng = 0x1357_2468u32;
        let chunk = 1024usize;
        let mut tx = vec![0.0f32; chunk];
        let mut rx = vec![0.0f32; chunk];
        let mut finished = false;
        for _ in 0..60 {
            for i in 0..chunk {
                prng ^= prng << 13;
                prng ^= prng >> 17;
                prng ^= prng << 5;
                let w = 0.2 * (((prng >> 8) as f32 / 8_388_608.0) - 1.0);
                tx[i] = w;
                rx[i] = 0.85 * w;
            }
            if profiler.push_rx(&rx, Some(&tx)) {
                finished = true;
                break;
            }
        }
        assert!(finished);
        assert!(profiler.profile.complete);
        assert!(profiler.profile.whisper_stealth);

        let signal: Vec<f32> = (0..512)
            .map(|i| (2.0 * PI * 1000.0 * (i as f32 / fs)).sin())
            .collect();
        let alpha_boost = vec![0.4f32; FRC_BANDS];
        let boosted = apply_certiapt_apt_convolver(&signal, &alpha_boost, &profiler.profile, fs);
        let rms_in: f32 = (signal.iter().map(|&x| x * x).sum::<f32>() / signal.len() as f32).sqrt();
        let rms_out: f32 = (boosted.iter().map(|&x| x * x).sum::<f32>() / boosted.len() as f32).sqrt();
        assert!(rms_out > rms_in * 1.15);
    }
}
