use rustfft::{num_complex::Complex, Fft, FftPlanner};
use std::f32::consts::PI;
use std::sync::Arc;

pub const SPEED_OF_SOUND_MPS: f32 = 343.0;
pub const CHIRP_FFT_SIZE: usize = 8192;
pub const PDP_BINS: usize = 200;
pub const DEEPROOM_BINS: usize = 28;
pub const DEEPROOM_FRAMES: usize = 5;
pub const DEEPROOM_SPEC_LEN: usize = DEEPROOM_BINS * DEEPROOM_FRAMES;
pub const ELF_SPEC_ROWS: usize = 12;
pub const ELF_SPEC_COLS: usize = 48;
pub const ELF_SPEC_LEN: usize = ELF_SPEC_ROWS * ELF_SPEC_COLS;
pub const TRACE_48K_LEN: usize = 1120; // ~4.0 m two-way window at 48 kHz (2 * 4.0 * 48000 / 343)

#[inline]
pub fn speed_of_sound_mps(temp_c: f32) -> f32 {
    331.3 + 0.606 * temp_c.clamp(-15.0, 55.0)
}
pub const ENVELOPE_MIN_M: f32 = 0.0;
pub const ENVELOPE_MAX_M: f32 = 4.0;
pub const PDP_MIN_M: f32 = 0.25;
pub const PDP_MAX_M: f32 = 4.0;
pub const CALIBRATION_STEP_COUNT: usize = 13;
pub const CALIBRATION_FREQS_HZ: [f32; CALIBRATION_STEP_COUNT] = [
    14000.0, 14500.0, 15000.0, 15500.0, 16000.0, 16500.0, 17000.0,
    17500.0, 18000.0, 18500.0, 19000.0, 19500.0, 20000.0,
];
pub const VIBRATION_FFT_SIZE: usize = 512;
pub const VIBRATION_SPECTRUM_BINS: usize = 128;

#[derive(Clone, Copy, Debug, Default)]
pub struct ReflectorPeak {
    pub distance_m: f32,
    pub amplitude: f32,
}

#[derive(Clone, Debug)]
pub struct ChirpOutput {
    pub direct_idx: usize,
    pub direct_snr_db: f32,
    pub direct_peak: f32,
    pub noise_rms: f32,
    pub envelope_bins: [f32; PDP_BINS],
    pub pdp_bins: [f32; PDP_BINS],
    pub deeproom_spec: [f32; DEEPROOM_SPEC_LEN],
    pub elf_spec: [f32; ELF_SPEC_LEN],
    pub top_peaks: [ReflectorPeak; 3],
}

impl Default for ChirpOutput {
    fn default() -> Self {
        Self {
            direct_idx: 0,
            direct_snr_db: 0.0,
            direct_peak: 0.0,
            noise_rms: 0.0,
            envelope_bins: [0.0; PDP_BINS],
            pdp_bins: [0.0; PDP_BINS],
            deeproom_spec: [0.0; DEEPROOM_SPEC_LEN],
            elf_spec: [0.0; ELF_SPEC_LEN],
            top_peaks: [ReflectorPeak::default(); 3],
        }
    }
}

#[derive(Clone, Debug)]
pub struct CalibrationResult {
    pub snr_db: [f32; CALIBRATION_STEP_COUNT],
    pub rolloff_hz: f32,
    pub recommended_chirp_low_hz: f32,
    pub recommended_chirp_high_hz: f32,
    pub recommended_doppler_left_hz: f32,
    pub recommended_doppler_right_hz: f32,
    pub recommended_doppler_sensitivity: f32,
}

impl Default for CalibrationResult {
    fn default() -> Self {
        Self {
            snr_db: [0.0; CALIBRATION_STEP_COUNT],
            rolloff_hz: 20000.0,
            recommended_chirp_low_hz: 15000.0,
            recommended_chirp_high_hz: 20000.0,
            recommended_doppler_left_hz: 18500.0,
            recommended_doppler_right_hz: 19800.0,
            recommended_doppler_sensitivity: 1.0,
        }
    }
}

#[derive(Clone, Copy, Debug)]
pub struct Biquad {
    b0: f32,
    b1: f32,
    b2: f32,
    a1: f32,
    a2: f32,
    z1: f32,
    z2: f32,
}

impl Biquad {
    pub fn highpass(fs: f32, fc: f32, q: f32) -> Self {
        let fc = fc.clamp(0.01, fs * 0.45);
        let w0 = 2.0 * PI * fc / fs;
        let cos_w0 = w0.cos();
        let alpha = w0.sin() / (2.0 * q.max(0.1));
        let a0 = 1.0 + alpha;
        Self {
            b0: ((1.0 + cos_w0) * 0.5) / a0,
            b1: (-(1.0 + cos_w0)) / a0,
            b2: ((1.0 + cos_w0) * 0.5) / a0,
            a1: (-2.0 * cos_w0) / a0,
            a2: (1.0 - alpha) / a0,
            z1: 0.0,
            z2: 0.0,
        }
    }

    pub fn lowpass(fs: f32, fc: f32, q: f32) -> Self {
        let fc = fc.clamp(0.01, fs * 0.48);
        let w0 = 2.0 * PI * fc / fs;
        let cos_w0 = w0.cos();
        let alpha = w0.sin() / (2.0 * q.max(0.1));
        let a0 = 1.0 + alpha;
        Self {
            b0: ((1.0 - cos_w0) * 0.5) / a0,
            b1: (1.0 - cos_w0) / a0,
            b2: ((1.0 - cos_w0) * 0.5) / a0,
            a1: (-2.0 * cos_w0) / a0,
            a2: (1.0 - alpha) / a0,
            z1: 0.0,
            z2: 0.0,
        }
    }

    pub fn peaking(fs: f32, fc: f32, q: f32, gain_db: f32) -> Self {
        let fc = fc.clamp(20.0, fs * 0.48);
        let a = 10.0f32.powf(gain_db / 40.0);
        let w0 = 2.0 * PI * fc / fs;
        let cos_w0 = w0.cos();
        let alpha = w0.sin() / (2.0 * q.max(0.2));
        let a0 = 1.0 + alpha / a;
        Self {
            b0: (1.0 + alpha * a) / a0,
            b1: (-2.0 * cos_w0) / a0,
            b2: (1.0 - alpha * a) / a0,
            a1: (-2.0 * cos_w0) / a0,
            a2: (1.0 - alpha / a) / a0,
            z1: 0.0,
            z2: 0.0,
        }
    }

    pub fn notch(fs: f32, fc: f32, q: f32) -> Self {
        let fc = fc.clamp(20.0, fs * 0.48);
        let w0 = 2.0 * PI * fc / fs;
        let cos_w0 = w0.cos();
        let alpha = w0.sin() / (2.0 * q.max(0.2));
        let a0 = 1.0 + alpha;
        Self {
            b0: 1.0 / a0,
            b1: (-2.0 * cos_w0) / a0,
            b2: 1.0 / a0,
            a1: (-2.0 * cos_w0) / a0,
            a2: (1.0 - alpha) / a0,
            z1: 0.0,
            z2: 0.0,
        }
    }

    pub fn reset(&mut self) {
        self.z1 = 0.0;
        self.z2 = 0.0;
    }

    #[inline]
    pub fn process(&mut self, x: f32) -> f32 {
        let y = self.b0 * x + self.z1;
        self.z1 = self.b1 * x - self.a1 * y + self.z2;
        self.z2 = self.b2 * x - self.a2 * y;
        y
    }
}

pub fn hann_window(len: usize) -> Vec<f32> {
    if len <= 1 {
        return vec![1.0; len];
    }
    let denom = (len - 1) as f32;
    (0..len)
        .map(|n| 0.5 * (1.0 - (2.0 * PI * n as f32 / denom).cos()))
        .collect()
}

pub fn generate_deeproom_pulse(sample_rate: f32, center_hz: f32, duration_ms: f32) -> Vec<f32> {
    let n = ((sample_rate * duration_ms.clamp(1.0, 4.0) / 1000.0).round() as usize).max(16);
    let win = hann_window(n);
    let fc = center_hz.clamp(10_000.0, sample_rate * 0.47);
    (0..n)
        .map(|i| (2.0 * PI * fc * (i as f32 / sample_rate)).sin() * win[i])
        .collect()
}

pub fn generate_log_chirp(
    sample_rate: f32,
    low_hz: f32,
    high_hz: f32,
    duration_ms: f32,
) -> Vec<f32> {
    let n = ((sample_rate * duration_ms / 1000.0).round() as usize).max(16);
    let win = hann_window(n);
    let dur_s = n as f32 / sample_rate;
    let f0 = low_hz.max(100.0);
    let f1 = high_hz.max(f0 + 10.0).min(sample_rate * 0.48);

    let mut out = Vec::with_capacity(n);
    let ratio = f1 / f0;
    let ln_ratio = ratio.ln();

    for (i, w) in win.iter().enumerate() {
        let t = i as f32 / sample_rate;
        let phase = if (f1 - f0).abs() < 1.0 || ln_ratio.abs() < 1e-6 {
            2.0 * PI * f0 * t
        } else {
            let k = ratio.powf(t / dur_s);
            2.0 * PI * f0 * dur_s * (k - 1.0) / ln_ratio
        };
        out.push(phase.sin() * w);
    }
    out
}

#[inline]
pub fn parabolic_peak_index(vals: &[f32], idx: usize) -> f32 {
    if idx == 0 || idx + 1 >= vals.len() {
        return idx as f32;
    }
    let y0 = vals[idx - 1];
    let y1 = vals[idx];
    let y2 = vals[idx + 1];
    let denom = 2.0 * (y0 - 2.0 * y1 + y2);
    if denom.abs() < 1e-12 {
        idx as f32
    } else {
        let delta = ((y0 - y2) / denom).clamp(-0.5, 0.5);
        idx as f32 + delta
    }
}

pub struct ChirpSonarProcessor {
    pub sample_rate: f32,
    pub low_hz: f32,
    pub high_hz: f32,
    pub duration_ms: f32,
    pub interval_ms: f32,
    pub clutter_threshold: f32,
    pub echo_gain: f32,
    pub use_deeproom_pulse: bool,
    pub ambient_temp_c: f32,
    pub speed_of_sound: f32,

    chirp_samples: Vec<f32>,
    ref_conj_fft: Vec<Complex<f32>>,
    band_mask: Vec<bool>,
    fft_fwd: Arc<dyn Fft<f32>>,
    fft_inv: Arc<dyn Fft<f32>>,
    stft_fft: Arc<dyn Fft<f32>>,
    stft_window: Vec<f32>,
    stft_buf: Vec<Complex<f32>>,
    scratch_buf: Vec<Complex<f32>>,
    envelope_buf: Vec<f32>,
    latest_ir_48k: Vec<f32>,
    latest_rx_48k: Vec<f32>,
    deeproom_hist: [[f32; DEEPROOM_BINS]; DEEPROOM_FRAMES],
    deeproom_cursor: usize,
    locked_direct_idx: Option<usize>,
}

impl ChirpSonarProcessor {
    pub fn new(sample_rate: f32) -> Self {
        let mut planner = FftPlanner::<f32>::new();
        let fft_fwd = planner.plan_fft_forward(CHIRP_FFT_SIZE);
        let fft_inv = planner.plan_fft_inverse(CHIRP_FFT_SIZE);
        let stft_fft = planner.plan_fft_forward(128);

        let mut processor = Self {
            sample_rate,
            low_hz: 15000.0,
            high_hz: 20000.0,
            duration_ms: 10.0,
            interval_ms: 100.0,
            clutter_threshold: 0.15,
            echo_gain: 0.12,
            use_deeproom_pulse: false,
            ambient_temp_c: 19.3,
            speed_of_sound: SPEED_OF_SOUND_MPS,
            chirp_samples: Vec::new(),
            ref_conj_fft: vec![Complex::new(0.0, 0.0); CHIRP_FFT_SIZE],
            band_mask: vec![false; CHIRP_FFT_SIZE],
            fft_fwd,
            fft_inv,
            stft_fft,
            stft_window: hann_window(128),
            stft_buf: vec![Complex::new(0.0, 0.0); 128],
            scratch_buf: vec![Complex::new(0.0, 0.0); CHIRP_FFT_SIZE],
            envelope_buf: vec![0.0; CHIRP_FFT_SIZE],
            latest_ir_48k: vec![0.0; TRACE_48K_LEN],
            latest_rx_48k: vec![0.0; TRACE_48K_LEN],
            deeproom_hist: [[0.0; DEEPROOM_BINS]; DEEPROOM_FRAMES],
            deeproom_cursor: 0,
            locked_direct_idx: None,
        };
        processor.rebuild_reference();
        processor
    }

    pub fn set_environment(&mut self, use_deeproom_pulse: bool, ambient_temp_c: f32) {
        let pulse_changed = self.use_deeproom_pulse != use_deeproom_pulse;
        self.use_deeproom_pulse = use_deeproom_pulse;
        self.ambient_temp_c = ambient_temp_c.clamp(-15.0, 55.0);
        self.speed_of_sound = if (self.ambient_temp_c - 19.3).abs() < 0.05 {
            SPEED_OF_SOUND_MPS
        } else {
            speed_of_sound_mps(self.ambient_temp_c)
        };
        if pulse_changed {
            self.rebuild_reference();
            self.locked_direct_idx = None;
        }
    }

    pub fn configure(
        &mut self,
        sample_rate: f32,
        low_hz: f32,
        high_hz: f32,
        duration_ms: f32,
        interval_ms: f32,
        clutter_threshold: f32,
        echo_gain: f32,
    ) {
        let mut changed = false;
        if (self.sample_rate - sample_rate).abs() > 0.5
            || (self.low_hz - low_hz).abs() > 0.5
            || (self.high_hz - high_hz).abs() > 0.5
            || (self.duration_ms - duration_ms).abs() > 0.05
        {
            changed = true;
        }
        self.sample_rate = sample_rate.max(8000.0);
        self.low_hz = low_hz.clamp(1000.0, self.sample_rate * 0.45);
        self.high_hz = high_hz.clamp(self.low_hz + 200.0, self.sample_rate * 0.48);
        self.duration_ms = duration_ms.clamp(2.0, 30.0);
        self.interval_ms = interval_ms.clamp(40.0, 500.0);
        self.clutter_threshold = clutter_threshold.clamp(0.02, 0.85);
        self.echo_gain = echo_gain.clamp(0.02, 0.60);

        if changed {
            self.rebuild_reference();
            self.locked_direct_idx = None;
        }
    }

    pub fn chirp_waveform(&self) -> &[f32] {
        &self.chirp_samples
    }

    pub fn latest_ir_48k(&self) -> &[f32] {
        &self.latest_ir_48k
    }

    pub fn latest_rx_48k(&self) -> &[f32] {
        &self.latest_rx_48k
    }

    pub fn pri_samples(&self) -> usize {
        ((self.sample_rate * self.interval_ms / 1000.0).round() as usize)
            .clamp(512, CHIRP_FFT_SIZE - 1600)
    }

    fn rebuild_reference(&mut self) {
        self.chirp_samples = if self.use_deeproom_pulse {
            generate_deeproom_pulse(self.sample_rate, self.high_hz.min(20_000.0), 2.0)
        } else {
            generate_log_chirp(
                self.sample_rate,
                self.low_hz,
                self.high_hz,
                self.duration_ms,
            )
        };

        let energy: f32 = self.chirp_samples.iter().map(|&s| s * s).sum::<f32>().max(1e-6);
        let norm_scale = 1.0 / energy;

        for c in &mut self.ref_conj_fft {
            *c = Complex::new(0.0, 0.0);
        }
        for (i, &s) in self.chirp_samples.iter().enumerate() {
            if i < CHIRP_FFT_SIZE {
                self.ref_conj_fft[i] = Complex::new(s, 0.0);
            }
        }
        self.fft_fwd.process(&mut self.ref_conj_fft);

        let bin_hz = self.sample_rate / CHIRP_FFT_SIZE as f32;
        let pass_lo = (self.low_hz - 450.0).max(500.0);
        let pass_hi = (self.high_hz + 450.0).min(self.sample_rate * 0.495);

        for k in 0..CHIRP_FFT_SIZE {
            let k_mirror = if k <= CHIRP_FFT_SIZE / 2 {
                k
            } else {
                CHIRP_FFT_SIZE - k
            };
            let freq = k_mirror as f32 * bin_hz;
            let in_band = freq >= pass_lo && freq <= pass_hi;
            self.band_mask[k] = in_band;
            let c = self.ref_conj_fft[k];
            self.ref_conj_fft[k] = Complex::new(c.re * norm_scale, -c.im * norm_scale);
        }
    }

    pub fn process_window(&mut self, rx_8192: &[f32]) -> ChirpOutput {
        if rx_8192.len() < CHIRP_FFT_SIZE {
            return ChirpOutput::default();
        }

        let mean: f32 = rx_8192[..CHIRP_FFT_SIZE].iter().sum::<f32>() / CHIRP_FFT_SIZE as f32;
        for (i, dst) in self.scratch_buf.iter_mut().enumerate() {
            *dst = Complex::new(rx_8192[i] - mean, 0.0);
        }

        self.fft_fwd.process(&mut self.scratch_buf);

        // Matched filter + bandpass + Marple frequency-domain Hilbert analytic signal multiplier.
        for k in 0..CHIRP_FFT_SIZE {
            if !self.band_mask[k] {
                self.scratch_buf[k] = Complex::new(0.0, 0.0);
                continue;
            }
            let hilbert_scale = if k == 0 || k == CHIRP_FFT_SIZE / 2 {
                1.0
            } else if k < CHIRP_FFT_SIZE / 2 {
                2.0
            } else {
                0.0
            };
            let prod = self.scratch_buf[k] * self.ref_conj_fft[k];
            self.scratch_buf[k] = Complex::new(prod.re * hilbert_scale, prod.im * hilbert_scale);
        }

        self.fft_inv.process(&mut self.scratch_buf);

        let inv_n = 1.0 / CHIRP_FFT_SIZE as f32;
        for (i, dst) in self.envelope_buf.iter_mut().enumerate() {
            let c = self.scratch_buf[i];
            *dst = (c.re * c.re + c.im * c.im).sqrt() * inv_n;
        }

        let pri = self.pri_samples();
        // Search around previously locked direct-path index first, or full PRI window.
        let (search_lo, search_hi) = match self.locked_direct_idx {
            Some(prev) if prev >= 160 && prev + 160 < pri => (prev - 160, prev + 160),
            _ => (0, pri),
        };

        let mut direct_idx = search_lo;
        let mut direct_peak = -1.0f32;
        for i in search_lo..search_hi {
            if self.envelope_buf[i] > direct_peak {
                direct_peak = self.envelope_buf[i];
                direct_idx = i;
            }
        }

        // Fall back to full PRI search if lock drifted or peak vanished.
        if search_lo > 0 && direct_peak < 1e-4 {
            for i in 0..pri {
                if self.envelope_buf[i] > direct_peak {
                    direct_peak = self.envelope_buf[i];
                    direct_idx = i;
                }
            }
        }
        self.locked_direct_idx = Some(direct_idx);

        // Estimate noise floor from quiet tail region strictly past 4.0 m and well before next chirp.
        let (noise_lo, noise_hi) = if direct_idx + 2600 < CHIRP_FFT_SIZE {
            (direct_idx + 1700, direct_idx + 2500)
        } else {
            let hi = direct_idx.saturating_sub(1200);
            let lo = hi.saturating_sub(800);
            (lo, hi)
        };
        let noise_rms = if noise_hi > noise_lo {
            let sum_sq: f32 = self.envelope_buf[noise_lo..noise_hi]
                .iter()
                .map(|&v| v * v)
                .sum();
            (sum_sq / (noise_hi - noise_lo) as f32).sqrt()
        } else {
            1e-6
        };

        let direct_snr_db = 20.0 * (direct_peak / noise_rms.max(1e-7)).max(1e-4).log10();
        let echo_denom = (direct_peak * self.echo_gain)
            .max(noise_rms * 10.0)
            .max(1e-5);
        let direct_denom = direct_peak.max(1e-5);

        let inv_direct = 1.0 / direct_denom;
        for lag in 0..TRACE_48K_LEN {
            let idx = direct_idx + lag;
            if idx < CHIRP_FFT_SIZE {
                self.latest_ir_48k[lag] = (self.envelope_buf[idx] * inv_direct).min(2.0);
                self.latest_rx_48k[lag] = rx_8192[idx];
            } else {
                self.latest_ir_48k[lag] = 0.0;
                self.latest_rx_48k[lag] = 0.0;
            }
        }

        let mut envelope_bins = [0.0f32; PDP_BINS];
        for (b, out_val) in envelope_bins.iter_mut().enumerate() {
            let d0 = ENVELOPE_MIN_M + (b as f32 / PDP_BINS as f32) * (ENVELOPE_MAX_M - ENVELOPE_MIN_M);
            let d1 = ENVELOPE_MIN_M
                + ((b + 1) as f32 / PDP_BINS as f32) * (ENVELOPE_MAX_M - ENVELOPE_MIN_M);
            let s0 = (2.0 * d0 * self.sample_rate / self.speed_of_sound).floor() as usize;
            let s1 = (2.0 * d1 * self.sample_rate / self.speed_of_sound).ceil() as usize;
            let mut max_env = 0.0f32;
            for lag in s0..=s1 {
                let idx = direct_idx + lag;
                if idx < CHIRP_FFT_SIZE {
                    max_env = max_env.max(self.envelope_buf[idx]);
                }
            }
            let d_mid = 0.5 * (d0 + d1);
            let normalized = if d_mid < 0.22 {
                (max_env / direct_denom).min(1.0)
            } else {
                let tgc = 1.0 + 0.35 * d_mid;
                (max_env * tgc / echo_denom).min(1.0)
            };
            *out_val = normalized;
        }

        let mut pdp_raw = [0.0f32; PDP_BINS];
        let mut pdp_bins = [0.0f32; PDP_BINS];
        for b in 0..PDP_BINS {
            let d0 = PDP_MIN_M + (b as f32 / PDP_BINS as f32) * (PDP_MAX_M - PDP_MIN_M);
            let d1 = PDP_MIN_M + ((b + 1) as f32 / PDP_BINS as f32) * (PDP_MAX_M - PDP_MIN_M);
            let s0 = (2.0 * d0 * self.sample_rate / self.speed_of_sound).floor() as usize;
            let s1 = (2.0 * d1 * self.sample_rate / self.speed_of_sound).ceil() as usize;
            let mut max_env = 0.0f32;
            for lag in s0..=s1 {
                let idx = direct_idx + lag;
                if idx < CHIRP_FFT_SIZE {
                    max_env = max_env.max(self.envelope_buf[idx]);
                }
            }
            let d_mid = 0.5 * (d0 + d1);
            let tgc = 1.0 + 0.35 * d_mid;
            let val = (max_env * tgc / echo_denom).min(1.0);
            pdp_raw[b] = val;
            pdp_bins[b] = if val >= self.clutter_threshold { val } else { 0.0 };
        }

        let top_peaks = extract_top_reflectors(&pdp_raw, self.clutter_threshold, self.speed_of_sound);

        // Downsample 200-bin PDP into 28 DeepRoom range bins and roll 5-frame history (28x5 = 140).
        let mut frame28 = [0.0f32; DEEPROOM_BINS];
        for (idx28, slot) in frame28.iter_mut().enumerate() {
            let start = (idx28 * PDP_BINS) / DEEPROOM_BINS;
            let end = (((idx28 + 1) * PDP_BINS) / DEEPROOM_BINS).max(start + 1).min(PDP_BINS);
            let max_v = pdp_raw[start..end].iter().copied().fold(0.0f32, f32::max);
            *slot = (1.0 + max_v * 9.0).log10() / 1.0; // normalized log amplitude [0, 1]
        }
        self.deeproom_hist[self.deeproom_cursor] = frame28;
        self.deeproom_cursor = (self.deeproom_cursor + 1) % DEEPROOM_FRAMES;
        let mut deeproom_spec = [0.0f32; DEEPROOM_SPEC_LEN];
        for f in 0..DEEPROOM_FRAMES {
            let src_idx = (self.deeproom_cursor + f) % DEEPROOM_FRAMES;
            let base = f * DEEPROOM_BINS;
            deeproom_spec[base..base + DEEPROOM_BINS].copy_from_slice(&self.deeproom_hist[src_idx]);
        }

        // Compute 12x48 ELF STFT spectrogram over latest 48 kHz echo trace window (128-pt FFT).
        let mut elf_spec = [0.0f32; ELF_SPEC_LEN];
        let bin_hz = self.sample_rate / 128.0;
        let row_lo_hz = self.low_hz.min(14_000.0);
        let row_hi_hz = self.high_hz.max(row_lo_hz + 1000.0).min(self.sample_rate * 0.49);
        let max_col_start = TRACE_48K_LEN.saturating_sub(128);
        let mut max_elf = 1e-6f32;
        for col in 0..ELF_SPEC_COLS {
            let start = (col * max_col_start) / (ELF_SPEC_COLS - 1).max(1);
            for i in 0..128 {
                let s = self.latest_rx_48k.get(start + i).copied().unwrap_or(0.0);
                self.stft_buf[i] = Complex::new(s * self.stft_window[i], 0.0);
            }
            self.stft_fft.process(&mut self.stft_buf);
            for row in 0..ELF_SPEC_ROWS {
                let freq = row_lo_hz + (row as f32 / (ELF_SPEC_ROWS - 1) as f32) * (row_hi_hz - row_lo_hz);
                let k = ((freq / bin_hz).round() as usize).clamp(1, 63);
                let c0 = self.stft_buf[k];
                let mag = (c0.re * c0.re + c0.im * c0.im).sqrt();
                elf_spec[row * ELF_SPEC_COLS + col] = mag;
                max_elf = max_elf.max(mag);
            }
        }
        let inv_elf = 1.0 / max_elf;
        for v in &mut elf_spec {
            *v = ((*v * inv_elf) * 9.0 + 1.0).log10().clamp(0.0, 1.0);
        }

        ChirpOutput {
            direct_idx,
            direct_snr_db,
            direct_peak,
            noise_rms,
            envelope_bins,
            pdp_bins,
            deeproom_spec,
            elf_spec,
            top_peaks,
        }
    }
}

fn extract_top_reflectors(pdp: &[f32; PDP_BINS], threshold: f32, _c: f32) -> [ReflectorPeak; 3] {
    let mut candidates: Vec<(usize, f32)> = Vec::new();
    for i in 1..(PDP_BINS - 1) {
        let v = pdp[i];
        if v >= threshold && v >= pdp[i - 1] && v >= pdp[i + 1] {
            candidates.push((i, v));
        }
    }
    candidates.sort_by(|a, b| b.1.total_cmp(&a.1));

    let mut chosen: Vec<(usize, f32)> = Vec::with_capacity(3);
    let min_bin_sep = 8usize; // ~0.15 m separation
    for (idx, amp) in candidates {
        if chosen.iter().all(|&(c_idx, _)| idx.abs_diff(c_idx) >= min_bin_sep) {
            chosen.push((idx, amp));
            if chosen.len() == 3 {
                break;
            }
        }
    }

    let mut out = [ReflectorPeak::default(); 3];
    let span = PDP_MAX_M - PDP_MIN_M;
    for (slot, &(idx, amp)) in chosen.iter().enumerate() {
        let frac_idx = parabolic_peak_index(pdp, idx);
        let dist = PDP_MIN_M + ((frac_idx + 0.5) / PDP_BINS as f32) * span;
        out[slot] = ReflectorPeak {
            distance_m: dist.clamp(PDP_MIN_M, PDP_MAX_M),
            amplitude: amp,
        };
    }
    out
}

pub struct CalibrationSweep {
    sample_rate: f32,
    fft_size: usize,
    fft_fwd: Arc<dyn Fft<f32>>,
    window: Vec<f32>,
    buf: Vec<Complex<f32>>,
    pub active: bool,
    pub step_index: usize,
    pub step_samples_collected: usize,
    step_samples_target: usize,
    step_rx: Vec<f32>,
    tx_phase: f32,
    pub result: CalibrationResult,
}

impl CalibrationSweep {
    pub fn new(sample_rate: f32) -> Self {
        let fft_size = 2048;
        let mut planner = FftPlanner::<f32>::new();
        let fft_fwd = planner.plan_fft_forward(fft_size);
        let step_samples_target = ((sample_rate * 0.20).round() as usize).max(4096);
        Self {
            sample_rate,
            fft_size,
            fft_fwd,
            window: hann_window(fft_size),
            buf: vec![Complex::new(0.0, 0.0); fft_size],
            active: false,
            step_index: 0,
            step_samples_collected: 0,
            step_samples_target,
            step_rx: vec![0.0; step_samples_target],
            tx_phase: 0.0,
            result: CalibrationResult::default(),
        }
    }

    pub fn start(&mut self, sample_rate: f32) {
        self.sample_rate = sample_rate.max(8000.0);
        self.step_samples_target = ((self.sample_rate * 0.20).round() as usize).max(4096);
        self.step_rx.resize(self.step_samples_target, 0.0);
        self.active = true;
        self.step_index = 0;
        self.step_samples_collected = 0;
        self.tx_phase = 0.0;
        self.result = CalibrationResult::default();
    }

    pub fn stop(&mut self) {
        self.active = false;
    }

    pub fn progress(&self) -> f32 {
        if !self.active {
            if self.step_index >= CALIBRATION_STEP_COUNT {
                1.0
            } else {
                0.0
            }
        } else {
            let sub = self.step_samples_collected as f32 / self.step_samples_target.max(1) as f32;
            ((self.step_index as f32 + sub) / CALIBRATION_STEP_COUNT as f32).clamp(0.0, 1.0)
        }
    }

    pub fn current_freq_hz(&self) -> f32 {
        let idx = self.step_index.min(CALIBRATION_STEP_COUNT - 1);
        CALIBRATION_FREQS_HZ[idx]
    }

    #[inline]
    pub fn next_tx_sample(&mut self) -> f32 {
        if !self.active || self.step_index >= CALIBRATION_STEP_COUNT {
            return 0.0;
        }
        let freq = self.current_freq_hz();
        let dphi = 2.0 * PI * freq / self.sample_rate;
        let s = self.tx_phase.sin();
        self.tx_phase += dphi;
        if self.tx_phase >= 2.0 * PI {
            self.tx_phase -= 2.0 * PI;
        }
        s
    }

    /// Feeds RX samples; returns true when calibration completes.
    pub fn push_rx(&mut self, samples: &[f32]) -> bool {
        if !self.active {
            return false;
        }
        for &s in samples {
            if self.step_index >= CALIBRATION_STEP_COUNT {
                self.finalize_recommendations();
                self.active = false;
                return true;
            }
            self.step_rx[self.step_samples_collected] = s;
            self.step_samples_collected += 1;

            if self.step_samples_collected >= self.step_samples_target {
                let snr = self.measure_step_snr(self.current_freq_hz());
                self.result.snr_db[self.step_index] = snr;
                self.step_index += 1;
                self.step_samples_collected = 0;

                if self.step_index >= CALIBRATION_STEP_COUNT {
                    self.finalize_recommendations();
                    self.active = false;
                    return true;
                }
            }
        }
        false
    }

    fn measure_step_snr(&mut self, target_hz: f32) -> f32 {
        let skip = (self.step_samples_target / 3).min(self.step_samples_target.saturating_sub(self.fft_size));
        let slice = &self.step_rx[skip..skip + self.fft_size];
        let mean = slice.iter().sum::<f32>() / self.fft_size as f32;

        for i in 0..self.fft_size {
            self.buf[i] = Complex::new((slice[i] - mean) * self.window[i], 0.0);
        }
        self.fft_fwd.process(&mut self.buf);

        let bin_hz = self.sample_rate / self.fft_size as f32;
        let center_bin = ((target_hz / bin_hz).round() as usize).clamp(4, self.fft_size / 2 - 4);

        let mut sig_power = 0.0f32;
        for b in (center_bin - 2)..=(center_bin + 2) {
            let c = self.buf[b];
            sig_power += c.re * c.re + c.im * c.im;
        }

        let mut noise_power = 0.0f32;
        let mut noise_bins = 0usize;
        let lo_start = center_bin.saturating_sub(32).max(4);
        let lo_end = center_bin.saturating_sub(8);
        for b in lo_start..lo_end {
            let c = self.buf[b];
            noise_power += c.re * c.re + c.im * c.im;
            noise_bins += 1;
        }
        let hi_start = center_bin + 8;
        let hi_end = (center_bin + 32).min(self.fft_size / 2 - 2);
        for b in hi_start..hi_end {
            let c = self.buf[b];
            noise_power += c.re * c.re + c.im * c.im;
            noise_bins += 1;
        }

        let avg_noise = (noise_power / noise_bins.max(1) as f32).max(1e-14);
        let peak_bin_power = sig_power / 2.0;
        10.0 * (peak_bin_power / avg_noise).max(1e-4).log10()
    }

    fn finalize_recommendations(&mut self) {
        let snrs = &self.result.snr_db;
        let baseline = (snrs[0] + snrs[1] + snrs[2] + snrs[3]) * 0.25;
        let min_acceptable = (baseline - 9.0).max(10.0);

        let mut cutoff_hz = CALIBRATION_FREQS_HZ[0];
        for (i, &snr) in snrs.iter().enumerate() {
            if snr >= min_acceptable {
                cutoff_hz = CALIBRATION_FREQS_HZ[i];
            }
        }
        self.result.rolloff_hz = cutoff_hz;

        if cutoff_hz >= 19500.0 {
            self.result.recommended_chirp_low_hz = 15000.0;
            self.result.recommended_chirp_high_hz = 20000.0;
            self.result.recommended_doppler_left_hz = 18500.0;
            self.result.recommended_doppler_right_hz = 19800.0;
        } else if cutoff_hz >= 17500.0 {
            self.result.recommended_chirp_low_hz = 14000.0;
            self.result.recommended_chirp_high_hz = cutoff_hz;
            self.result.recommended_doppler_left_hz = (cutoff_hz - 1600.0).max(14200.0);
            self.result.recommended_doppler_right_hz = (cutoff_hz - 300.0).max(15500.0);
        } else {
            self.result.recommended_chirp_low_hz = 10000.0;
            self.result.recommended_chirp_high_hz = cutoff_hz.max(15000.0);
            self.result.recommended_doppler_left_hz = 15200.0;
            self.result.recommended_doppler_right_hz = 16500.0;
        }

        // Higher baseline SNR allows finer sensitivity; noisy/attenuated mics raise margin.
        let sens = (1.8 - (baseline - 15.0) * 0.035).clamp(0.65, 2.2);
        self.result.recommended_doppler_sensitivity = sens;
    }
}

#[derive(Clone, Debug)]
pub struct AccelMetrics {
    pub sample_rate_hz: f32,
    pub peak_freq_hz: f32,
    pub rms_mps2: f32,
    pub spectrum: [f32; VIBRATION_SPECTRUM_BINS],
}

impl Default for AccelMetrics {
    fn default() -> Self {
        Self {
            sample_rate_hz: 400.0,
            peak_freq_hz: 0.0,
            rms_mps2: 0.0,
            spectrum: [0.0; VIBRATION_SPECTRUM_BINS],
        }
    }
}

pub struct AccelLabProcessor {
    fft_fwd: Arc<dyn Fft<f32>>,
    window: Vec<f32>,
    fft_buf: Vec<Complex<f32>>,
    ring: Vec<f32>,
    write_pos: usize,
    filled: usize,
    hp_x: Biquad,
    hp_y: Biquad,
    hp_z: Biquad,
    sample_rate_hz: f32,
    pub latest: AccelMetrics,
}

impl AccelLabProcessor {
    pub fn new() -> Self {
        let mut planner = FftPlanner::<f32>::new();
        let fft_fwd = planner.plan_fft_forward(VIBRATION_FFT_SIZE);
        let fs = 400.0;
        Self {
            fft_fwd,
            window: hann_window(VIBRATION_FFT_SIZE),
            fft_buf: vec![Complex::new(0.0, 0.0); VIBRATION_FFT_SIZE],
            ring: vec![0.0; VIBRATION_FFT_SIZE],
            write_pos: 0,
            filled: 0,
            hp_x: Biquad::highpass(fs, 5.0, 0.707),
            hp_y: Biquad::highpass(fs, 5.0, 0.707),
            hp_z: Biquad::highpass(fs, 5.0, 0.707),
            sample_rate_hz: fs,
            latest: AccelMetrics::default(),
        }
    }

    pub fn push_xyz(&mut self, xyz_interleaved: &[f32], sample_rate_hz: f32) {
        let fs = sample_rate_hz.clamp(50.0, 2000.0);
        if (fs - self.sample_rate_hz).abs() > 10.0 {
            self.sample_rate_hz = fs;
            self.hp_x = Biquad::highpass(fs, 5.0, 0.707);
            self.hp_y = Biquad::highpass(fs, 5.0, 0.707);
            self.hp_z = Biquad::highpass(fs, 5.0, 0.707);
        }

        for chunk in xyz_interleaved.chunks_exact(3) {
            let hx = self.hp_x.process(chunk[0]);
            let hy = self.hp_y.process(chunk[1]);
            let hz = self.hp_z.process(chunk[2]);
            // Signed Z-weighted combination preserves vibration waveform polarity while capturing multi-axis energy.
            let combined = hz + 0.5 * hx + 0.5 * hy;
            self.ring[self.write_pos] = combined;
            self.write_pos = (self.write_pos + 1) % VIBRATION_FFT_SIZE;
            self.filled = (self.filled + 1).min(VIBRATION_FFT_SIZE);
        }

        if self.filled >= VIBRATION_FFT_SIZE {
            self.compute_spectrum();
        }
    }

    fn compute_spectrum(&mut self) {
        let mut sum_sq = 0.0f32;
        for i in 0..VIBRATION_FFT_SIZE {
            let idx = (self.write_pos + i) % VIBRATION_FFT_SIZE;
            let v = self.ring[idx];
            sum_sq += v * v;
            self.fft_buf[i] = Complex::new(v * self.window[i], 0.0);
        }
        self.fft_fwd.process(&mut self.fft_buf);

        let rms = (sum_sq / VIBRATION_FFT_SIZE as f32).sqrt();
        let bin_hz = self.sample_rate_hz / VIBRATION_FFT_SIZE as f32;
        let min_bin = ((10.0 / bin_hz).ceil() as usize).max(1);
        let max_bin = ((200.0 / bin_hz).floor() as usize).min(VIBRATION_FFT_SIZE / 2 - 1);

        let mut peak_bin = min_bin;
        let mut peak_mag = 0.0f32;
        let scale = 2.0 / (VIBRATION_FFT_SIZE as f32 * 0.5);

        let mut spectrum = [0.0f32; VIBRATION_SPECTRUM_BINS];
        for (i, dst) in spectrum.iter_mut().enumerate() {
            let bin = (i * (VIBRATION_FFT_SIZE / 2)) / VIBRATION_SPECTRUM_BINS;
            let c0 = self.fft_buf[bin];
            let m0 = (c0.re * c0.re + c0.im * c0.im).sqrt() * scale;
            let c1 = self.fft_buf[(bin + 1).min(VIBRATION_FFT_SIZE / 2 - 1)];
            let m1 = (c1.re * c1.re + c1.im * c1.im).sqrt() * scale;
            let mag = m0.max(m1);
            *dst = mag;
            if bin >= min_bin && bin <= max_bin && mag > peak_mag {
                peak_mag = mag;
                peak_bin = bin;
            }
        }

        self.latest = AccelMetrics {
            sample_rate_hz: self.sample_rate_hz,
            peak_freq_hz: parabolic_peak_index(&spectrum, (peak_bin * VIBRATION_SPECTRUM_BINS) / (VIBRATION_FFT_SIZE / 2))
                * (self.sample_rate_hz * 0.5 / VIBRATION_SPECTRUM_BINS as f32),
            rms_mps2: rms,
            spectrum,
        };
    }
}

/// Reconstructs intelligible speech from slowed-down chassis speaker playback recorded via accelerometer.
pub fn reconstruct_slowed_speech(
    xyz_interleaved: &[f32],
    accel_fs_hz: f32,
    speed_factor: f32,
    output_fs_hz: u32,
) -> Vec<f32> {
    let n_frames = xyz_interleaved.len() / 3;
    if n_frames < 16 {
        return Vec::new();
    }
    let accel_fs = accel_fs_hz.clamp(50.0, 2000.0);
    let factor = speed_factor.clamp(2.0, 64.0);
    let out_fs = output_fs_hz.clamp(8000, 48000) as f32;

    // 1. Remove per-axis gravity/DC and find dominant-variance signed axis weights.
    let mut mean = [0.0f64; 3];
    for frame in xyz_interleaved.chunks_exact(3) {
        mean[0] += frame[0] as f64;
        mean[1] += frame[1] as f64;
        mean[2] += frame[2] as f64;
    }
    for m in &mut mean {
        *m /= n_frames as f64;
    }

    let mut var = [0.0f64; 3];
    for frame in xyz_interleaved.chunks_exact(3) {
        for c in 0..3 {
            let d = frame[c] as f64 - mean[c];
            var[c] += d * d;
        }
    }
    let dom = if var[2] >= var[0] && var[2] >= var[1] {
        2
    } else if var[1] >= var[0] {
        1
    } else {
        0
    };

    let mut sign_corr = [0.0f64; 3];
    for frame in xyz_interleaved.chunks_exact(3) {
        let ref_v = frame[dom] as f64 - mean[dom];
        for c in 0..3 {
            sign_corr[c] += (frame[c] as f64 - mean[c]) * ref_v;
        }
    }
    let mut weights = [0.0f32; 3];
    for c in 0..3 {
        let s = if sign_corr[c] >= 0.0 { 1.0 } else { -1.0 };
        weights[c] = s * (var[c].sqrt() as f32);
    }
    let w_norm = (weights[0] * weights[0] + weights[1] * weights[1] + weights[2] * weights[2])
        .sqrt()
        .max(1e-6);
    for w in &mut weights {
        *w /= w_norm;
    }

    let mut mono = Vec::with_capacity(n_frames);
    for frame in xyz_interleaved.chunks_exact(3) {
        let v = (frame[0] - mean[0] as f32) * weights[0]
            + (frame[1] - mean[1] as f32) * weights[1]
            + (frame[2] - mean[2] as f32) * weights[2];
        mono.push(v);
    }

    // 2. Zero-phase bandpass in accelerometer domain (targets speech scaled down by speed_factor).
    let hp_fc = (100.0 / factor).clamp(4.0, accel_fs * 0.2);
    let lp_fc = (3800.0 / factor).clamp(hp_fc + 10.0, accel_fs * 0.45);
    let mut hp = Biquad::highpass(accel_fs, hp_fc, 0.707);
    let mut lp = Biquad::lowpass(accel_fs, lp_fc, 0.707);
    for x in &mut mono {
        *x = lp.process(hp.process(*x));
    }
    hp.reset();
    lp.reset();
    for x in mono.iter_mut().rev() {
        *x = lp.process(hp.process(*x));
    }

    // 3. Time-scale resample from effective_fs = accel_fs * factor -> out_fs via cubic Catmull-Rom.
    let effective_fs = accel_fs * factor;
    let out_len = ((n_frames as f64 * out_fs as f64) / effective_fs as f64).floor() as usize;
    if out_len < 8 {
        return Vec::new();
    }

    let step = effective_fs as f64 / out_fs as f64;
    let mut out = Vec::with_capacity(out_len);
    let mut max_abs = 1e-6f32;

    for i in 0..out_len {
        let pos = i as f64 * step;
        let idx = pos.floor() as isize;
        let frac = (pos - idx as f64) as f32;

        let s0 = mono[(idx - 1).clamp(0, n_frames as isize - 1) as usize];
        let s1 = mono[idx.clamp(0, n_frames as isize - 1) as usize];
        let s2 = mono[(idx + 1).clamp(0, n_frames as isize - 1) as usize];
        let s3 = mono[(idx + 2).clamp(0, n_frames as isize - 1) as usize];

        let t2 = frac * frac;
        let t3 = t2 * frac;
        let sample = 0.5
            * ((2.0 * s1)
                + (-s0 + s2) * frac
                + (2.0 * s0 - 5.0 * s1 + 4.0 * s2 - s3) * t2
                + (-s0 + 3.0 * s1 - 3.0 * s2 + s3) * t3);
        max_abs = max_abs.max(sample.abs());
        out.push(sample);
    }

    let gain = 0.88 / max_abs;
    for s in &mut out {
        *s = (*s * gain).tanh();
    }
    out
}
