use crate::certiapt::{FRC_BANDS, FRC_HIGH_HZ, FRC_LOW_HZ};
use crate::dsp::{hann_window, parabolic_peak_index, speed_of_sound_mps, Biquad};
use rustfft::{num_complex::Complex, FftPlanner};
use std::f32::consts::PI;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(i32)]
pub enum SweepChannelTarget {
    StereoLR = 0,
    DriverFL = 1,
    DriverFR = 2,
    DriverRL = 3,
    DriverRR = 4,
}

impl SweepChannelTarget {
    pub fn from_i32(v: i32) -> Self {
        match v {
            1 => Self::DriverFL,
            2 => Self::DriverFR,
            3 => Self::DriverRL,
            4 => Self::DriverRR,
            _ => Self::StereoLR,
        }
    }
}

#[derive(Clone, Debug, Default)]
pub struct RoomAcousticsMetrics {
    pub rt60_sec: f32,
    pub c50_db: f32,
    pub c80_db: f32,
    pub decay_r2: f32,
}

#[derive(Clone, Debug, Default)]
pub struct InterferenceMetrics {
    pub hum_50hz_db: f32,
    pub hum_60hz_db: f32,
    pub hum_detected: bool,
    pub coil_whine_hz: f32,
    pub coil_whine_snr_db: f32,
    pub coil_whine_detected: bool,
    pub howl_notch_hz: f32,
    pub howl_notch_prominence_db: f32,
    pub tdoa_azimuth_deg: f32,
    pub tdoa_confidence: f32,
    pub pitch_hz: f32,
    pub pitch_confidence: f32,
}

#[derive(Clone, Debug)]
pub struct DriverSweepResult {
    pub target: SweepChannelTarget,
    pub thd_rattle_ratio: f32,
    pub peak_spl_rel_db: f32,
    pub rolloff_hz: f32,
    pub band_db: [f32; FRC_BANDS],
}

impl Default for DriverSweepResult {
    fn default() -> Self {
        Self {
            target: SweepChannelTarget::StereoLR,
            thd_rattle_ratio: 0.0,
            peak_spl_rel_db: 0.0,
            rolloff_hz: 20_000.0,
            band_db: [0.0; FRC_BANDS],
        }
    }
}

/// Computes Schroeder backward-integrated RT60 plus C50 (speech) and C80 (music) clarity from an IR.
pub fn analyze_room_ir(ir: &[f32], sample_rate_hz: f32) -> RoomAcousticsMetrics {
    if ir.len() < 128 {
        return RoomAcousticsMetrics::default();
    }
    let fs = sample_rate_hz.max(8000.0);

    // Locate direct-path peak start so pre-trigger silence does not skew early energy windows.
    let mut start_idx = 0usize;
    let mut peak = 0.0f32;
    for (i, &s) in ir.iter().enumerate() {
        let a = s.abs();
        if a > peak {
            peak = a;
            start_idx = i;
        }
    }
    if peak < 1e-7 {
        return RoomAcousticsMetrics::default();
    }

    let tail = &ir[start_idx..];
    let n = tail.len();
    let e_sq: Vec<f64> = tail.iter().map(|&v| (v as f64) * (v as f64)).collect();

    // C50 (0..50 ms / 50 ms..inf) and C80 (0..80 ms / 80 ms..inf).
    let n_50ms = ((fs * 0.050).round() as usize).clamp(1, n);
    let n_80ms = ((fs * 0.080).round() as usize).clamp(1, n);
    let e_early_50: f64 = e_sq[..n_50ms].iter().sum();
    let e_late_50: f64 = e_sq[n_50ms..].iter().sum::<f64>().max(1e-12);
    let c50_db = (10.0 * (e_early_50.max(1e-12) / e_late_50).log10()) as f32;

    let e_early_80: f64 = e_sq[..n_80ms].iter().sum();
    let e_late_80: f64 = e_sq[n_80ms..].iter().sum::<f64>().max(1e-12);
    let c80_db = (10.0 * (e_early_80.max(1e-12) / e_late_80).log10()) as f32;

    // Schroeder reverse cumulative integral.
    let mut schroeder = vec![0.0f64; n];
    let mut running = 0.0f64;
    for i in (0..n).rev() {
        running += e_sq[i];
        schroeder[i] = running;
    }
    let e_total = schroeder[0].max(1e-15);

    let mut xs = Vec::new();
    let mut ys = Vec::new();
    for (i, &val) in schroeder.iter().enumerate() {
        let db = 10.0 * (val / e_total).max(1e-12).log10();
        if db <= -5.0 && db >= -35.0 {
            xs.push(i as f64 / fs as f64);
            ys.push(db);
        }
    }
    // Fallback to T15/T20 if short buffer captured.
    if xs.len() < 8 {
        xs.clear();
        ys.clear();
        for (i, &val) in schroeder.iter().enumerate() {
            let db = 10.0 * (val / e_total).max(1e-12).log10();
            if db <= -2.0 && db >= -22.0 {
                xs.push(i as f64 / fs as f64);
                ys.push(db);
            }
        }
    }

    let (rt60_sec, decay_r2) = if xs.len() >= 4 {
        let m = xs.len() as f64;
        let mean_x = xs.iter().sum::<f64>() / m;
        let mean_y = ys.iter().sum::<f64>() / m;
        let mut cov = 0.0f64;
        let mut var_x = 0.0f64;
        let mut var_y = 0.0f64;
        for (&x, &y) in xs.iter().zip(ys.iter()) {
            let dx = x - mean_x;
            let dy = y - mean_y;
            cov += dx * dy;
            var_x += dx * dx;
            var_y += dy * dy;
        }
        let slope = cov / var_x.max(1e-12);
        let r2 = if var_x > 1e-12 && var_y > 1e-12 {
            ((cov * cov) / (var_x * var_y)).clamp(0.0, 1.0) as f32
        } else {
            0.0
        };
        let rt60 = if slope < -1.0 {
            (-60.0 / slope).clamp(0.05, 8.0) as f32
        } else {
            0.0
        };
        (rt60, r2)
    } else {
        (0.0, 0.0)
    };

    RoomAcousticsMetrics {
        rt60_sec,
        c50_db: c50_db.clamp(-25.0, 40.0),
        c80_db: c80_db.clamp(-25.0, 40.0),
        decay_r2,
    }
}

/// Goertzel power at exact target frequency in dB relative to full scale.
pub fn goertzel_mag_db(samples: &[f32], sample_rate_hz: f32, target_hz: f32) -> f32 {
    if samples.is_empty() {
        return -120.0;
    }
    let n = samples.len() as f32;
    let w = 2.0 * PI * target_hz / sample_rate_hz.max(8000.0);
    let coeff = 2.0 * w.cos();
    let mut s0;
    let mut s1 = 0.0f64;
    let mut s2 = 0.0f64;
    let c64 = coeff as f64;
    for &x in samples {
        s0 = (x as f64) + c64 * s1 - s2;
        s2 = s1;
        s1 = s0;
    }
    let power = (s1 * s1 + s2 * s2 - c64 * s1 * s2).max(1e-18);
    let amp = (2.0 * power.sqrt() as f32) / n.max(1.0);
    20.0 * amp.max(1e-6).log10()
}

/// Scans mono RX for 50/60 Hz mains hum, 8-22 kHz coil whine, feedback howl peaks, and YIN pitch.
pub fn analyze_interference_spectrum(samples: &[f32], sample_rate_hz: f32) -> InterferenceMetrics {
    if samples.len() < 1024 {
        return InterferenceMetrics::default();
    }
    let fs = sample_rate_hz.clamp(8000.0, 192_000.0);
    let n = samples.len().min(4096).next_power_of_two();
    let win = hann_window(n);

    // Hum detection via exact Goertzel + fundamental prominence vs 35/75 Hz neighbors.
    let seg = &samples[samples.len() - n..];
    let hum50 = goertzel_mag_db(seg, fs, 50.0);
    let hum100 = goertzel_mag_db(seg, fs, 100.0);
    let hum60 = goertzel_mag_db(seg, fs, 60.0);
    let ref_base = 0.5 * (goertzel_mag_db(seg, fs, 37.0) + goertzel_mag_db(seg, fs, 77.0));
    let hum_50_comb = hum50.max(hum100);
    let hum_detected = (hum_50_comb - ref_base > 8.0 && hum_50_comb > -65.0)
        || (hum60 - ref_base > 8.0 && hum60 > -65.0);

    let mut planner = FftPlanner::<f32>::new();
    let fft = planner.plan_fft_forward(n);
    let mean = seg.iter().sum::<f32>() / n as f32;
    let mut buf: Vec<Complex<f32>> = (0..n)
        .map(|i| Complex::new((seg[i] - mean) * win[i], 0.0))
        .collect();
    fft.process(&mut buf);

    let bin_hz = fs / n as f32;
    let scale = 2.0 / (n as f32 * 0.5);
    let half = n / 2;
    let mut mag_db = vec![-120.0f32; half];
    for k in 1..half {
        let c = buf[k];
        let a = (c.re * c.re + c.im * c.im).sqrt() * scale;
        mag_db[k] = 20.0 * a.max(1e-6).log10();
    }

    // 8-22 kHz narrowband coil whine scan.
    let k_cw_lo = ((8000.0 / bin_hz).ceil() as usize).clamp(4, half - 4);
    let k_cw_hi = (((22_000.0f32.min(fs * 0.48)) / bin_hz).floor() as usize).clamp(k_cw_lo, half - 4);
    let mut best_cw_hz = 0.0f32;
    let mut best_cw_snr = 0.0f32;
    for k in k_cw_lo..=k_cw_hi {
        let mut neigh = Vec::with_capacity(16);
        for d in 4..=12 {
            if k >= d {
                neigh.push(mag_db[k - d]);
            }
            if k + d < half {
                neigh.push(mag_db[k + d]);
            }
        }
        if neigh.is_empty() {
            continue;
        }
        neigh.sort_by(|a, b| a.total_cmp(b));
        let median_floor = neigh[neigh.len() / 2];
        let snr = mag_db[k] - median_floor;
        if snr > best_cw_snr {
            best_cw_snr = snr;
            best_cw_hz = k as f32 * bin_hz;
        }
    }

    // Feedback howl peak detector across 200 Hz .. 7500 Hz.
    let k_hw_lo = ((200.0 / bin_hz).ceil() as usize).clamp(4, half - 4);
    let k_hw_hi = ((7500.0 / bin_hz).floor() as usize).clamp(k_hw_lo, half - 4);
    let mut best_howl_hz = 0.0f32;
    let mut best_howl_db = 0.0f32;
    for k in k_hw_lo..=k_hw_hi {
        let floor = 0.5 * (mag_db[k - 3] + mag_db[k + 3]);
        let prom = mag_db[k] - floor;
        if prom > best_howl_db && mag_db[k] > -48.0 {
            best_howl_db = prom;
            best_howl_hz = k as f32 * bin_hz;
        }
    }

    let (pitch_hz, pitch_conf) = detect_pitch_yin(seg, fs);

    InterferenceMetrics {
        hum_50hz_db: hum_50_comb,
        hum_60hz_db: hum60,
        hum_detected,
        coil_whine_hz: best_cw_hz,
        coil_whine_snr_db: best_cw_snr,
        coil_whine_detected: best_cw_snr >= 14.0,
        howl_notch_hz: best_howl_hz,
        howl_notch_prominence_db: best_howl_db,
        tdoa_azimuth_deg: 0.0,
        tdoa_confidence: 0.0,
        pitch_hz,
        pitch_confidence: pitch_conf,
    }
}

/// Stereo mic TDoA direction-of-arrival compass in [-90, +90] degrees.
pub fn compute_tdoa_compass_deg(
    left_rx: &[f32],
    right_rx: &[f32],
    sample_rate_hz: f32,
    mic_spacing_m: f32,
    temp_c: f32,
) -> (f32, f32) {
    let n = left_rx.len().min(right_rx.len());
    if n < 64 {
        return (0.0, 0.0);
    }
    let fs = sample_rate_hz.clamp(8000.0, 192_000.0);
    let c = speed_of_sound_mps(temp_c);
    let max_tau = (mic_spacing_m.clamp(0.04, 0.50) / c) * fs;
    let max_lag = (max_tau.ceil() as isize).clamp(1, (n as isize / 4).max(1));

    let norm_l: f64 = left_rx[..n].iter().map(|&x| (x as f64) * (x as f64)).sum();
    let norm_r: f64 = right_rx[..n].iter().map(|&x| (x as f64) * (x as f64)).sum();
    let denom = (norm_l * norm_r).sqrt().max(1e-12);

    let mut corrs = Vec::with_capacity((2 * max_lag + 1) as usize);
    for lag in -max_lag..=max_lag {
        let mut dot = 0.0f64;
        for i in 0..n {
            let j = i as isize + lag;
            if j >= 0 && (j as usize) < n {
                dot += left_rx[i] as f64 * right_rx[j as usize] as f64;
            }
        }
        corrs.push((dot / denom) as f32);
    }

    let mut best_i = max_lag as usize;
    let mut best_v = -1.0f32;
    for (idx, &v) in corrs.iter().enumerate() {
        if v > best_v {
            best_v = v;
            best_i = idx;
        }
    }
    let frac_idx = parabolic_peak_index(&corrs, best_i);
    let lag_samples = frac_idx - max_lag as f32;
    let sin_theta = ((lag_samples / fs) * c / mic_spacing_m.max(0.04)).clamp(-1.0, 1.0);
    let deg = sin_theta.asin().to_degrees();
    (deg, best_v.clamp(0.0, 1.0))
}

/// YIN fundamental pitch estimator across 55 Hz .. 1500 Hz. Returns `(pitch_hz, confidence)`.
pub fn detect_pitch_yin(samples: &[f32], sample_rate_hz: f32) -> (f32, f32) {
    let fs = sample_rate_hz.clamp(8000.0, 192_000.0);
    let min_lag = ((fs / 1500.0).floor() as usize).max(4);
    let max_lag = ((fs / 55.0).ceil() as usize).min(samples.len() / 2);
    if max_lag <= min_lag + 2 || samples.len() < max_lag * 2 {
        return (0.0, 0.0);
    }

    let w = max_lag;
    let mut d = vec![0.0f64; max_lag + 1];
    for tau in 1..=max_lag {
        let mut sum = 0.0f64;
        for i in 0..w {
            let diff = samples[i] as f64 - samples[i + tau] as f64;
            sum += diff * diff;
        }
        d[tau] = sum;
    }

    let mut cmnd = vec![1.0f32; max_lag + 1];
    let mut running = 0.0f64;
    for tau in 1..=max_lag {
        running += d[tau];
        cmnd[tau] = if running > 1e-12 {
            ((d[tau] * tau as f64) / running) as f32
        } else {
            1.0
        };
    }

    let threshold = 0.18f32;
    let mut best_tau = 0usize;
    let mut min_val = 1.0f32;
    for tau in min_lag..max_lag {
        if cmnd[tau] < threshold {
            let mut local = tau;
            while local + 1 < max_lag && cmnd[local + 1] < cmnd[local] {
                local += 1;
            }
            best_tau = local;
            min_val = cmnd[local];
            break;
        }
    }
    if best_tau == 0 {
        for tau in min_lag..=max_lag {
            if cmnd[tau] < min_val {
                min_val = cmnd[tau];
                best_tau = tau;
            }
        }
    }
    if best_tau == 0 || min_val > 0.35 {
        return (0.0, (1.0 - min_val).clamp(0.0, 1.0));
    }
    let refined = parabolic_peak_index(
        &cmnd.iter().map(|&v| -v).collect::<Vec<f32>>(),
        best_tau,
    )
    .max(min_lag as f32);
    let freq = fs / refined;
    (freq, (1.0 - min_val).clamp(0.0, 1.0))
}

/// Analyzes swept sine response (20 Hz - 22 kHz or driver rattle check) against TX energy.
pub fn analyze_driver_sweep(
    rx: &[f32],
    sample_rate_hz: f32,
    low_hz: f32,
    high_hz: f32,
    target: SweepChannelTarget,
) -> DriverSweepResult {
    if rx.len() < 1024 {
        return DriverSweepResult {
            target,
            ..DriverSweepResult::default()
        };
    }
    let fs = sample_rate_hz.clamp(8000.0, 192_000.0);
    let n_fft = rx.len().next_power_of_two().clamp(1024, 65536);
    let win = hann_window(rx.len());
    let mut buf = vec![Complex::new(0.0f32, 0.0f32); n_fft];
    for (i, &s) in rx.iter().enumerate() {
        buf[i] = Complex::new(s * win[i], 0.0);
    }
    let mut planner = FftPlanner::<f32>::new();
    let fft = planner.plan_fft_forward(n_fft);
    fft.process(&mut buf);

    let bin_hz = fs / n_fft as f32;
    let nyq_bin = n_fft / 2 - 1;
    let mut band_db = [-60.0f32; FRC_BANDS];
    let mut band_freqs = [0.0f32; FRC_BANDS];
    for (i, slot) in band_freqs.iter_mut().enumerate() {
        let t = i as f32 / (FRC_BANDS - 1) as f32;
        *slot = FRC_LOW_HZ * (FRC_HIGH_HZ / FRC_LOW_HZ).powf(t);
    }

    let mut peak_db = -120.0f32;
    let mut total_energy = 0.0f64;
    let mut sub_energy = 0.0f64;
    let k_lo_cut = ((low_hz.max(20.0) / bin_hz).floor() as usize).clamp(1, nyq_bin);

    for b in 0..FRC_BANDS {
        let f_c = band_freqs[b];
        let bw = (f_c * 0.10).max(bin_hz);
        let k0 = (((f_c - bw) / bin_hz).floor() as usize).clamp(1, nyq_bin);
        let k1 = (((f_c + bw) / bin_hz).ceil() as usize).clamp(k0, nyq_bin);
        let mut avg_p = 0.0f64;
        for k in k0..=k1 {
            let c = buf[k];
            avg_p += (c.re * c.re + c.im * c.im) as f64;
        }
        avg_p /= (k1 - k0 + 1) as f64;
        let db = 10.0 * (avg_p as f32).max(1e-14).log10();
        band_db[b] = db;
        if db > peak_db {
            peak_db = db;
        }
    }

    for k in k_lo_cut..=nyq_bin {
        let c = buf[k];
        let p = (c.re * c.re + c.im * c.im) as f64;
        total_energy += p;
        let f = k as f32 * bin_hz;
        if f > high_hz.min(fs * 0.45) {
            sub_energy += p;
        }
    }

    let mut rolloff_hz = low_hz;
    for b in 0..FRC_BANDS {
        band_db[b] -= peak_db;
        if band_db[b] >= -10.0 && band_freqs[b] <= high_hz {
            rolloff_hz = band_freqs[b];
        }
    }

    // Rattle score estimated from out-of-band / high-frequency harmonic buzz energy.
    let thd_rattle_ratio = if total_energy > 1e-12 {
        (sub_energy / total_energy).sqrt().clamp(0.0, 1.0) as f32
    } else {
        0.0
    };

    DriverSweepResult {
        target,
        thd_rattle_ratio,
        peak_spl_rel_db: peak_db,
        rolloff_hz,
        band_db,
    }
}

/// Real-time 5-band parametric EQ + Dialogue Boost + Feedback Notch + Linkwitz Crossfeed + Auto-Ducking chain.
pub struct AudioProcessorChain {
    sample_rate: f32,
    bands_l: [Biquad; 5],
    bands_r: [Biquad; 5],
    dialogue_l: Biquad,
    dialogue_r: Biquad,
    notch_l: Biquad,
    notch_r: Biquad,
    crossfeed_lp_l: Biquad,
    crossfeed_lp_r: Biquad,
    pub eq_enabled: bool,
    pub eq_gains_db: [f32; 5],
    pub dialogue_boost_db: f32,
    pub notch_hz: f32,
    pub crossfeed_mix: f32,
    pub auto_duck_enabled: bool,
    vad_env: f32,
}

impl AudioProcessorChain {
    pub const EQ_CENTERS_HZ: [f32; 5] = [120.0, 450.0, 1400.0, 4200.0, 9500.0];

    pub fn new(sample_rate_hz: f32) -> Self {
        let fs = sample_rate_hz.clamp(8000.0, 192_000.0);
        let unity = [Biquad::peaking(fs, 1000.0, 1.0, 0.0); 5];
        Self {
            sample_rate: fs,
            bands_l: unity,
            bands_r: unity,
            dialogue_l: Biquad::peaking(fs, 2400.0, 0.85, 0.0),
            dialogue_r: Biquad::peaking(fs, 2400.0, 0.85, 0.0),
            notch_l: Biquad::peaking(fs, 1000.0, 1.0, 0.0),
            notch_r: Biquad::peaking(fs, 1000.0, 1.0, 0.0),
            crossfeed_lp_l: Biquad::lowpass(fs, 700.0, 0.707),
            crossfeed_lp_r: Biquad::lowpass(fs, 700.0, 0.707),
            eq_enabled: false,
            eq_gains_db: [0.0; 5],
            dialogue_boost_db: 0.0,
            notch_hz: 0.0,
            crossfeed_mix: 0.0,
            auto_duck_enabled: false,
            vad_env: 0.0,
        }
    }

    pub fn configure(
        &mut self,
        sample_rate_hz: f32,
        eq_enabled: bool,
        eq_gains_db: [f32; 5],
        dialogue_boost_db: f32,
        notch_hz: f32,
        crossfeed_mix: f32,
        auto_duck_enabled: bool,
    ) {
        self.sample_rate = sample_rate_hz.clamp(8000.0, 192_000.0);
        self.eq_enabled = eq_enabled;
        self.eq_gains_db = eq_gains_db;
        self.dialogue_boost_db = dialogue_boost_db.clamp(0.0, 9.0);
        self.notch_hz = notch_hz;
        self.crossfeed_mix = crossfeed_mix.clamp(0.0, 0.5);
        self.auto_duck_enabled = auto_duck_enabled;

        for (i, &fc) in Self::EQ_CENTERS_HZ.iter().enumerate() {
            let g = if eq_enabled { eq_gains_db[i].clamp(-12.0, 12.0) } else { 0.0 };
            self.bands_l[i] = Biquad::peaking(self.sample_rate, fc, 1.1, g);
            self.bands_r[i] = Biquad::peaking(self.sample_rate, fc, 1.1, g);
        }
        self.dialogue_l = Biquad::peaking(self.sample_rate, 2400.0, 0.85, self.dialogue_boost_db);
        self.dialogue_r = Biquad::peaking(self.sample_rate, 2400.0, 0.85, self.dialogue_boost_db);
        if notch_hz >= 80.0 && notch_hz <= self.sample_rate * 0.45 {
            self.notch_l = Biquad::notch(self.sample_rate, notch_hz, 8.0);
            self.notch_r = Biquad::notch(self.sample_rate, notch_hz, 8.0);
        } else {
            self.notch_l = Biquad::peaking(self.sample_rate, 1000.0, 1.0, 0.0);
            self.notch_r = Biquad::peaking(self.sample_rate, 1000.0, 1.0, 0.0);
        }
        self.crossfeed_lp_l = Biquad::lowpass(self.sample_rate, 700.0, 0.707);
        self.crossfeed_lp_r = Biquad::lowpass(self.sample_rate, 700.0, 0.707);
    }

    #[inline]
    pub fn process_stereo(&mut self, in_l: f32, in_r: f32, sidechain_vad_rms: f32) -> (f32, f32) {
        let mut l = in_l;
        let mut r = in_r;
        if self.eq_enabled {
            for i in 0..5 {
                l = self.bands_l[i].process(l);
                r = self.bands_r[i].process(r);
            }
        }
        if self.dialogue_boost_db > 0.1 {
            l = self.dialogue_l.process(l);
            r = self.dialogue_r.process(r);
        }
        if self.notch_hz >= 80.0 {
            l = self.notch_l.process(l);
            r = self.notch_r.process(r);
        }
        if self.crossfeed_mix > 0.005 {
            let x_r = self.crossfeed_lp_r.process(r) * self.crossfeed_mix;
            let x_l = self.crossfeed_lp_l.process(l) * self.crossfeed_mix;
            let keep = 1.0 - self.crossfeed_mix * 0.5;
            l = l * keep + x_r;
            r = r * keep + x_l;
        }
        if self.auto_duck_enabled {
            let coeff = if sidechain_vad_rms > self.vad_env { 0.02 } else { 0.0015 };
            self.vad_env += coeff * (sidechain_vad_rms - self.vad_env);
            let duck_gain = if self.vad_env > 0.04 {
                (1.0 - (self.vad_env - 0.04) * 3.0).clamp(0.30, 1.0)
            } else {
                1.0
            };
            l *= duck_gain;
            r *= duck_gain;
        }
        (l.clamp(-1.0, 1.0), r.clamp(-1.0, 1.0))
    }
}

/// Band-matched masking synthesizer: `kind`: 0=White, 1=Pink, 2=Brown, 3=Band-Shaped around `center_hz`.
pub fn synthesize_masking_noise(
    len: usize,
    sample_rate_hz: f32,
    kind: i32,
    center_hz: f32,
    seed: u32,
) -> Vec<f32> {
    if len == 0 {
        return Vec::new();
    }
    let fs = sample_rate_hz.clamp(8000.0, 192_000.0);
    let mut prng = if seed == 0 { 0xCAFE_BABE } else { seed };
    let mut out = Vec::with_capacity(len);
    let mut b0 = 0.0f32;
    let mut b1 = 0.0f32;
    let mut b2 = 0.0f32;
    let mut brown = 0.0f32;
    let mut bp = Biquad::peaking(fs, center_hz.clamp(120.0, fs * 0.42), 1.4, 8.0);

    for _ in 0..len {
        prng ^= prng << 13;
        prng ^= prng >> 17;
        prng ^= prng << 5;
        let white = ((prng >> 8) as f32 / 8_388_608.0) - 1.0;
        let sample = match kind {
            1 => {
                b0 = 0.99765 * b0 + white * 0.0990460;
                b1 = 0.96300 * b1 + white * 0.2965164;
                b2 = 0.57000 * b2 + white * 1.0526913;
                (b0 + b1 + b2 + white * 0.1848) * 0.18
            }
            2 => {
                brown = (brown + 0.02 * white) / 1.02;
                brown * 3.0
            }
            3 => bp.process(white) * 0.35,
            _ => white * 0.25,
        };
        out.push(sample.clamp(-0.95, 0.95));
    }
    out
}

/// Encodes mono f32 [-1, 1] buffer into a complete 16-bit PCM RIFF WAVE file byte vector.
pub fn encode_wav_pcm16(samples: &[f32], sample_rate_hz: u32) -> Vec<u8> {
    let fs = sample_rate_hz.clamp(8000, 192_000);
    let data_bytes = (samples.len() * 2) as u32;
    let riff_size = 36u32.saturating_add(data_bytes);
    let mut out = Vec::with_capacity(44 + data_bytes as usize);
    out.extend_from_slice(b"RIFF");
    out.extend_from_slice(&riff_size.to_le_bytes());
    out.extend_from_slice(b"WAVE");
    out.extend_from_slice(b"fmt ");
    out.extend_from_slice(&16u32.to_le_bytes()); // PCM chunk size
    out.extend_from_slice(&1u16.to_le_bytes()); // PCM format
    out.extend_from_slice(&1u16.to_le_bytes()); // Mono
    out.extend_from_slice(&fs.to_le_bytes());
    out.extend_from_slice(&(fs * 2).to_le_bytes()); // Byte rate
    out.extend_from_slice(&2u16.to_le_bytes()); // Block align
    out.extend_from_slice(&16u16.to_le_bytes()); // Bits per sample
    out.extend_from_slice(b"data");
    out.extend_from_slice(&data_bytes.to_le_bytes());
    for &s in samples {
        let q = (s.clamp(-1.0, 1.0) * 32767.0).round() as i16;
        out.extend_from_slice(&q.to_le_bytes());
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_schroeder_rt60_and_clarity() {
        let fs = 48_000.0f32;
        let len = (fs * 0.8) as usize;
        // For energy decay E(t) = exp(-2t / amp_tau) reaching -60 dB (1e-6 = exp(-13.8155)) at RT60 = 0.60 s:
        let amp_tau = 0.60f32 / 6.907755f32;
        let ir: Vec<f32> = (0..len)
            .map(|i| {
                if i < 20 {
                    0.0
                } else {
                    let t = (i - 20) as f32 / fs;
                    let carrier = ((i as f32) * 0.73).sin() + 0.5 * ((i as f32) * 1.31).cos();
                    carrier * (-t / amp_tau).exp()
                }
            })
            .collect();
        let metrics = analyze_room_ir(&ir, fs);
        assert!(metrics.rt60_sec > 0.42 && metrics.rt60_sec < 0.80, "rt60={}", metrics.rt60_sec);
        assert!(metrics.decay_r2 > 0.90, "r2={}", metrics.decay_r2);
        assert!(metrics.c50_db > -10.0 && metrics.c80_db > metrics.c50_db);
    }

    #[test]
    fn test_coil_whine_50hz_hum_tdoa_and_pitch() {
        let fs = 48_000.0f32;
        let n = 4096;
        let sig: Vec<f32> = (0..n)
            .map(|i| {
                let t = i as f32 / fs;
                0.08 * (2.0 * PI * 50.0 * t).sin() + 0.06 * (2.0 * PI * 14_250.0 * t).sin()
            })
            .collect();
        let inf = analyze_interference_spectrum(&sig, fs);
        assert!(inf.hum_detected, "hum50={}", inf.hum_50hz_db);
        assert!(inf.coil_whine_detected, "cw={}", inf.coil_whine_snr_db);
        assert!((inf.coil_whine_hz - 14_250.0).abs() < 40.0);

        // 440 Hz tuning pitch check
        let a4: Vec<f32> = (0..n).map(|i| (2.0 * PI * 440.0 * (i as f32 / fs)).sin()).collect();
        let (f0, conf) = detect_pitch_yin(&a4, fs);
        assert!((f0 - 440.0).abs() < 2.0, "f0={f0}");
        assert!(conf > 0.90);

        // TDoA compass: delayed right mic => source towards left (-azimuth)
        let src: Vec<f32> = (0..1024).map(|i| ((i as f32) * 0.21).sin() + ((i as f32) * 0.47).cos()).collect();
        let mut right = vec![0.0f32; 1024];
        right[12..].copy_from_slice(&src[..1012]);
        let (az, tdoa_conf) = compute_tdoa_compass_deg(&src, &right, fs, 0.24, 20.0);
        assert!(az.abs() > 15.0 && tdoa_conf > 0.7, "az={az}, conf={tdoa_conf}");
    }

    #[test]
    fn test_audio_chain_masking_and_wav() {
        let mut chain = AudioProcessorChain::new(48_000.0);
        chain.configure(48_000.0, true, [0.0, 0.0, 4.0, 0.0, 0.0], 3.0, 0.0, 0.2, true);
        let mut last_l = 0.0f32;
        let mut last_r = 0.0f32;
        for _ in 0..32 {
            let (l, r) = chain.process_stereo(0.25, 0.0, 0.15);
            last_l = l;
            last_r = r;
        }
        assert!(last_l.abs() > 0.0 && last_r.abs() > 0.005, "l={last_l}, r={last_r}");

        let pink = synthesize_masking_noise(2048, 48_000.0, 1, 1000.0, 42);
        let wav = encode_wav_pcm16(&pink, 48_000);
        assert_eq!(&wav[0..4], b"RIFF");
        assert_eq!(&wav[8..12], b"WAVE");
        assert_eq!(wav.len(), 44 + 2048 * 2);
    }
}
