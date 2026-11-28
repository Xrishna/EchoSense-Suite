use crate::dsp::{generate_log_chirp, Biquad, SPEED_OF_SOUND_MPS};
use rustfft::{num_complex::Complex, Fft, FftPlanner};
use std::f32::consts::PI;
use std::sync::Arc;

pub const NIGHT_FFT_SIZE: usize = 4096;
pub const NIGHT_MIN_M: f32 = 0.30;
pub const NIGHT_MAX_M: f32 = 3.20;
pub const NIGHT_RANGE_BINS: usize = 48;

/// Strictly non-vital acoustic nighttime gross-motion and sound-burst telemetry.
/// Contains zero physiological vital signs (no breathing BPM, respiration waves, or apnea states).
#[derive(Clone, Debug)]
pub struct NightMotionOutput {
    pub gross_motion_energy: f32,
    pub gross_motion_spike: bool,
    pub ambient_db_spl: f32,
    pub nocturnal_burst_count: u32,
    pub motion_event_count: u32,
    pub nearest_motion_distance_m: f32,
}

impl Default for NightMotionOutput {
    fn default() -> Self {
        Self {
            gross_motion_energy: 0.0,
            gross_motion_spike: false,
            ambient_db_spl: 32.0,
            nocturnal_burst_count: 0,
            motion_event_count: 0,
            nearest_motion_distance_m: 1.0,
        }
    }
}

pub struct NightMotionProcessor {
    pub sample_rate: f32,
    pub low_hz: f32,
    pub high_hz: f32,
    pub use_cw_mode: bool,
    pub sweep_ms: f32,

    sweep_waveform: Vec<f32>,
    ref_conj_fft: Vec<Complex<f32>>,
    band_mask: Vec<bool>,
    fft_fwd: Arc<dyn Fft<f32>>,
    fft_inv: Arc<dyn Fft<f32>>,
    fft_buf: Vec<Complex<f32>>,

    // TX state
    tx_cursor: usize,
    cw_phase: f32,

    // RX framing
    rx_ring: Vec<f32>,
    rx_pos: usize,
    rx_hop_accum: usize,
    rx_total_samples: usize,

    // MTI clutter baseline & non-vital gross motion state
    clutter_iir: [Complex<f32>; NIGHT_RANGE_BINS],
    clutter_initialized: bool,
    prev_mti: [Complex<f32>; NIGHT_RANGE_BINS],
    baseline_mti_energy: f32,
    baseline_initialized: bool,
    frames_processed: u32,
    motion_cooldown_frames: u32,

    // Audible-band acoustic burst / dB SPL estimator (120 Hz - 4.5 kHz)
    audible_hp: Biquad,
    audible_lp: Biquad,
    ambient_rms_ema: f32,
    burst_cooldown_frames: u32,

    // CW fallback clutter state
    cw_demod_lp_i: Biquad,
    cw_demod_lp_q: Biquad,
    cw_rx_phase: f32,
    cw_clutter_i: f32,
    cw_clutter_q: f32,
    cw_prev_mti: Complex<f32>,

    pub latest: NightMotionOutput,
}

impl NightMotionProcessor {
    pub fn new(sample_rate: f32) -> Self {
        let mut planner = FftPlanner::<f32>::new();
        let fft_fwd = planner.plan_fft_forward(NIGHT_FFT_SIZE);
        let fft_inv = planner.plan_fft_inverse(NIGHT_FFT_SIZE);
        let fs = sample_rate.max(8000.0);

        let mut proc = Self {
            sample_rate: fs,
            low_hz: 18_000.0,
            high_hz: 20_000.0,
            use_cw_mode: false,
            sweep_ms: 40.0,
            sweep_waveform: Vec::new(),
            ref_conj_fft: vec![Complex::new(0.0, 0.0); NIGHT_FFT_SIZE],
            band_mask: vec![false; NIGHT_FFT_SIZE],
            fft_fwd,
            fft_inv,
            fft_buf: vec![Complex::new(0.0, 0.0); NIGHT_FFT_SIZE],
            tx_cursor: 0,
            cw_phase: 0.0,
            rx_ring: vec![0.0; NIGHT_FFT_SIZE],
            rx_pos: 0,
            rx_hop_accum: 0,
            rx_total_samples: 0,
            clutter_iir: [Complex::new(0.0, 0.0); NIGHT_RANGE_BINS],
            clutter_initialized: false,
            prev_mti: [Complex::new(0.0, 0.0); NIGHT_RANGE_BINS],
            baseline_mti_energy: 0.02,
            baseline_initialized: false,
            frames_processed: 0,
            motion_cooldown_frames: 0,
            audible_hp: Biquad::highpass(fs, 120.0, 0.707),
            audible_lp: Biquad::lowpass(fs, 4_500.0, 0.707),
            ambient_rms_ema: 0.002,
            burst_cooldown_frames: 0,
            cw_demod_lp_i: Biquad::lowpass(fs, 15.0, 0.707),
            cw_demod_lp_q: Biquad::lowpass(fs, 15.0, 0.707),
            cw_rx_phase: 0.0,
            cw_clutter_i: 0.0,
            cw_clutter_q: 0.0,
            cw_prev_mti: Complex::new(0.0, 0.0),
            latest: NightMotionOutput::default(),
        };
        proc.rebuild_sweep();
        proc
    }

    pub fn configure(&mut self, sample_rate: f32, low_hz: f32, high_hz: f32, use_cw_mode: bool, sweep_ms: f32) {
        let mut rebuild = false;
        let fs = sample_rate.max(8000.0);
        let low = low_hz.clamp(14_000.0, fs * 0.45);
        let high = high_hz.clamp(low + 200.0, fs * 0.48);
        let sweep = sweep_ms.clamp(25.0, 80.0);

        if (self.sample_rate - fs).abs() > 0.5
            || (self.low_hz - low).abs() > 0.5
            || (self.high_hz - high).abs() > 0.5
            || (self.sweep_ms - sweep).abs() > 0.1
        {
            rebuild = true;
        }
        self.sample_rate = fs;
        self.low_hz = low;
        self.high_hz = high;
        self.use_cw_mode = use_cw_mode;
        self.sweep_ms = sweep;

        if rebuild {
            self.audible_hp = Biquad::highpass(fs, 120.0, 0.707);
            self.audible_lp = Biquad::lowpass(fs, 4_500.0, 0.707);
            self.cw_demod_lp_i = Biquad::lowpass(fs, 15.0, 0.707);
            self.cw_demod_lp_q = Biquad::lowpass(fs, 15.0, 0.707);
            self.rx_ring.fill(0.0);
            self.rx_pos = 0;
            self.rx_hop_accum = 0;
            self.rx_total_samples = 0;
            self.clutter_initialized = false;
            self.baseline_initialized = false;
            self.frames_processed = 0;
            self.rebuild_sweep();
        }
    }

    fn sweep_len(&self) -> usize {
        ((self.sample_rate * self.sweep_ms / 1000.0).round() as usize).clamp(512, NIGHT_FFT_SIZE / 2)
    }

    fn rebuild_sweep(&mut self) {
        self.sweep_waveform = generate_log_chirp(self.sample_rate, self.low_hz, self.high_hz, self.sweep_ms);
        let energy: f32 = self.sweep_waveform.iter().map(|&x| x * x).sum::<f32>().max(1e-6);
        let inv_e = 1.0 / energy;

        for c in &mut self.ref_conj_fft {
            *c = Complex::new(0.0, 0.0);
        }
        for (i, &s) in self.sweep_waveform.iter().enumerate() {
            if i < NIGHT_FFT_SIZE {
                self.ref_conj_fft[i] = Complex::new(s, 0.0);
            }
        }
        self.fft_fwd.process(&mut self.ref_conj_fft);

        let bin_hz = self.sample_rate / NIGHT_FFT_SIZE as f32;
        let lo = (self.low_hz - 400.0).max(500.0);
        let hi = (self.high_hz + 400.0).min(self.sample_rate * 0.49);
        for k in 0..NIGHT_FFT_SIZE {
            let km = if k <= NIGHT_FFT_SIZE / 2 { k } else { NIGHT_FFT_SIZE - k };
            let f = km as f32 * bin_hz;
            self.band_mask[k] = f >= lo && f <= hi;
            let c = self.ref_conj_fft[k];
            self.ref_conj_fft[k] = Complex::new(c.re * inv_e, -c.im * inv_e);
        }
        self.tx_cursor = 0;
    }

    #[inline]
    pub fn next_tx_sample(&mut self) -> f32 {
        if self.use_cw_mode {
            let dphi = 2.0 * PI * self.high_hz / self.sample_rate;
            let s = self.cw_phase.sin();
            self.cw_phase += dphi;
            if self.cw_phase >= 2.0 * PI {
                self.cw_phase -= 2.0 * PI;
            }
            s
        } else {
            if self.sweep_waveform.is_empty() {
                return 0.0;
            }
            let s = self.sweep_waveform[self.tx_cursor];
            self.tx_cursor = (self.tx_cursor + 1) % self.sweep_waveform.len();
            s
        }
    }

    pub fn push_rx_samples(&mut self, samples: &[f32]) {
        let sweep_n = self.sweep_len();
        let dphi = 2.0 * PI * self.high_hz / self.sample_rate;

        for &s in samples {
            // Track audible band energy (120 Hz - 4.5 kHz) for ambient dB SPL & acoustic bursts
            let aud = self.audible_lp.process(self.audible_hp.process(s));
            let aud_sq = aud * aud;
            self.ambient_rms_ema = 0.996 * self.ambient_rms_ema + 0.004 * aud_sq.sqrt();

            if self.use_cw_mode {
                let i_mix = self.cw_demod_lp_i.process(s * self.cw_rx_phase.cos() * 2.0);
                let q_mix = self.cw_demod_lp_q.process(-s * self.cw_rx_phase.sin() * 2.0);
                self.cw_rx_phase += dphi;
                if self.cw_rx_phase >= 2.0 * PI {
                    self.cw_rx_phase -= 2.0 * PI;
                }
                self.rx_hop_accum += 1;
                if self.rx_hop_accum >= sweep_n {
                    self.rx_hop_accum = 0;
                    self.cw_clutter_i = 0.98 * self.cw_clutter_i + 0.02 * i_mix;
                    self.cw_clutter_q = 0.98 * self.cw_clutter_q + 0.02 * q_mix;
                    let mti = Complex::new(i_mix - self.cw_clutter_i, q_mix - self.cw_clutter_q);
                    let delta = (mti - self.cw_prev_mti).norm();
                    self.cw_prev_mti = mti;
                    self.update_motion_and_bursts(delta, 1.0, aud_sq.sqrt());
                }
            } else {
                self.rx_ring[self.rx_pos] = s;
                self.rx_pos = (self.rx_pos + 1) % NIGHT_FFT_SIZE;
                self.rx_total_samples = self.rx_total_samples.saturating_add(1);
                self.rx_hop_accum += 1;
                if self.rx_hop_accum >= sweep_n {
                    self.rx_hop_accum = 0;
                    if self.rx_total_samples >= NIGHT_FFT_SIZE {
                        self.process_fmcw_motion(sweep_n);
                    }
                }
            }
        }
    }

    fn process_fmcw_motion(&mut self, sweep_n: usize) {
        let mut mean = 0.0f32;
        for &v in &self.rx_ring {
            mean += v;
        }
        mean /= NIGHT_FFT_SIZE as f32;

        for i in 0..NIGHT_FFT_SIZE {
            let idx = (self.rx_pos + i) % NIGHT_FFT_SIZE;
            self.fft_buf[i] = Complex::new(self.rx_ring[idx] - mean, 0.0);
        }
        self.fft_fwd.process(&mut self.fft_buf);

        for k in 0..NIGHT_FFT_SIZE {
            if !self.band_mask[k] {
                self.fft_buf[k] = Complex::new(0.0, 0.0);
                continue;
            }
            let hilbert = if k == 0 || k == NIGHT_FFT_SIZE / 2 {
                1.0
            } else if k < NIGHT_FFT_SIZE / 2 {
                2.0
            } else {
                0.0
            };
            let prod = self.fft_buf[k] * self.ref_conj_fft[k];
            self.fft_buf[k] = Complex::new(prod.re * hilbert, prod.im * hilbert);
        }
        self.fft_inv.process(&mut self.fft_buf);

        let inv_n = 1.0 / NIGHT_FFT_SIZE as f32;
        let mut direct_idx = 0usize;
        let mut direct_mag = -1.0f32;
        for i in 0..sweep_n {
            let c = self.fft_buf[i];
            let m = c.re * c.re + c.im * c.im;
            if m > direct_mag {
                direct_mag = m;
                direct_idx = i;
            }
        }
        let c_dir = self.fft_buf[direct_idx];
        let dir_norm = (c_dir.re * c_dir.re + c_dir.im * c_dir.im).sqrt().max(1e-7);
        let dir_conj_unit = Complex::new(c_dir.re / dir_norm, -c_dir.im / dir_norm);

        let mut total_delta_energy = 0.0f32;
        let mut peak_bin = 0usize;
        let mut peak_delta = 0.0f32;

        for b in 0..NIGHT_RANGE_BINS {
            let d = NIGHT_MIN_M + (b as f32 + 0.5) / NIGHT_RANGE_BINS as f32 * (NIGHT_MAX_M - NIGHT_MIN_M);
            let lag = (2.0 * d * self.sample_rate / SPEED_OF_SOUND_MPS).round() as usize;
            let idx = (direct_idx + lag) % NIGHT_FFT_SIZE;
            let z = self.fft_buf[idx] * inv_n * dir_conj_unit;

            if !self.clutter_initialized {
                self.clutter_iir[b] = z;
                self.prev_mti[b] = Complex::new(0.0, 0.0);
                continue;
            }

            let c_prev = self.clutter_iir[b];
            let c_new = Complex::new(0.97 * c_prev.re + 0.03 * z.re, 0.97 * c_prev.im + 0.03 * z.im);
            self.clutter_iir[b] = c_new;

            let mti = z - c_new;
            let delta = (mti - self.prev_mti[b]).norm();
            self.prev_mti[b] = mti;

            total_delta_energy += delta;
            if delta > peak_delta {
                peak_delta = delta;
                peak_bin = b;
            }
        }

        if !self.clutter_initialized {
            self.clutter_initialized = true;
            return;
        }

        let mean_motion = total_delta_energy / NIGHT_RANGE_BINS as f32;
        let dist_m = NIGHT_MIN_M
            + (peak_bin as f32 + 0.5) / NIGHT_RANGE_BINS as f32 * (NIGHT_MAX_M - NIGHT_MIN_M);

        // Compute recent audible RMS directly from raw circular tail
        let tail_start = (self.rx_pos + NIGHT_FFT_SIZE - sweep_n.min(NIGHT_FFT_SIZE)) % NIGHT_FFT_SIZE;
        let mut sq = 0.0f32;
        for i in 0..sweep_n {
            let v = self.rx_ring[(tail_start + i) % NIGHT_FFT_SIZE];
            sq += v * v;
        }
        let raw_rms = (sq / sweep_n.max(1) as f32).sqrt();
        self.update_motion_and_bursts(mean_motion, dist_m, raw_rms);
    }

    fn update_motion_and_bursts(&mut self, motion_energy: f32, dist_m: f32, _raw_rms: f32) {
        self.frames_processed = self.frames_processed.saturating_add(1);
        if self.motion_cooldown_frames > 0 {
            self.motion_cooldown_frames -= 1;
        }
        if self.burst_cooldown_frames > 0 {
            self.burst_cooldown_frames -= 1;
        }

        if !self.baseline_initialized && self.frames_processed >= 12 {
            self.baseline_mti_energy = motion_energy.max(0.008);
            self.baseline_initialized = true;
        }

        let spike = self.baseline_initialized
            && motion_energy > (self.baseline_mti_energy * 4.5).max(0.035);

        if spike && self.motion_cooldown_frames == 0 {
            self.motion_cooldown_frames = 35; // ~1.4 s debounce
            self.latest.motion_event_count = self.latest.motion_event_count.saturating_add(1);
        } else if self.baseline_initialized && !spike {
            self.baseline_mti_energy = 0.99 * self.baseline_mti_energy + 0.01 * motion_energy;
        }

        // Convert smoothed audible RMS to approximate uncalibrated dB SPL [22..105 dB]
        let db_spl = (92.0 + 20.0 * self.ambient_rms_ema.max(1e-5).log10()).clamp(22.0, 105.0);
        if db_spl >= 62.0 && self.burst_cooldown_frames == 0 {
            self.burst_cooldown_frames = 30;
            self.latest.nocturnal_burst_count = self.latest.nocturnal_burst_count.saturating_add(1);
        }

        self.latest.gross_motion_energy = motion_energy;
        self.latest.gross_motion_spike = spike;
        self.latest.ambient_db_spl = db_spl;
        if spike {
            self.latest.nearest_motion_distance_m = dist_m;
        }
    }
}
