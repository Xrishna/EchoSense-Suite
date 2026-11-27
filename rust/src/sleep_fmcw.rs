use crate::dsp::{generate_log_chirp, Biquad, SPEED_OF_SOUND_MPS};
use rustfft::{num_complex::Complex, Fft, FftPlanner};
use std::f32::consts::PI;
use std::sync::Arc;

pub const SLEEP_FFT_SIZE: usize = 4096;
pub const SLEEP_MIN_M: f32 = 0.30;
pub const SLEEP_MAX_M: f32 = 1.20;
pub const SLEEP_RANGE_BINS: usize = 32;
const RESP_BUFFER_LEN: usize = 400; // 16 s at 25 Hz sweep rate

#[derive(Clone, Debug)]
pub struct SleepOutput {
    pub respiration_wave: f32,
    pub bpm: f32,
    pub apnea_alert: bool,
    pub apnea_count: u32,
    pub movement_spike: bool,
    pub chest_distance_m: f32,
}

impl Default for SleepOutput {
    fn default() -> Self {
        Self {
            respiration_wave: 0.0,
            bpm: 0.0,
            apnea_alert: false,
            apnea_count: 0,
            movement_spike: false,
            chest_distance_m: 0.65,
        }
    }
}

pub struct SleepFmcwProcessor {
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

    // 2-stage MTI clutter state across range bins
    clutter_iir: [Complex<f32>; SLEEP_RANGE_BINS],
    clutter_initialized: bool,
    prev_z: [Complex<f32>; SLEEP_RANGE_BINS],
    prev_mti: [Complex<f32>; SLEEP_RANGE_BINS],
    bin_resp_energy: [f32; SLEEP_RANGE_BINS],
    locked_bin: usize,
    motion_axis: Complex<f32>,
    axis_initialized: bool,

    // Respiration bandpass (0.12 - 0.55 Hz at 25 Hz sweep rate) & metrics
    resp_hp: Biquad,
    resp_lp: Biquad,
    effort_lp_a: Biquad,
    effort_lp_b: Biquad,
    resp_history: [f32; RESP_BUFFER_LEN],
    resp_write: usize,
    resp_filled: usize,
    effort_history: [f32; 16],
    effort_write: usize,
    effort_filled: usize,

    sweep_rate_hz: f32,
    baseline_resp_rms: f32,
    baseline_effort_rms: f32,
    baseline_initialized: bool,
    low_amp_seconds: f32,
    in_apnea_episode: bool,
    cw_demod_lp_i: Biquad,
    cw_demod_lp_q: Biquad,
    cw_rx_phase: f32,
    cw_clutter_i: f32,
    cw_clutter_q: f32,
    cw_prev_i: f32,
    cw_prev_q: f32,

    pub latest: SleepOutput,
}

impl SleepFmcwProcessor {
    pub fn new(sample_rate: f32) -> Self {
        let mut planner = FftPlanner::<f32>::new();
        let fft_fwd = planner.plan_fft_forward(SLEEP_FFT_SIZE);
        let fft_inv = planner.plan_fft_inverse(SLEEP_FFT_SIZE);
        let fs = sample_rate.max(8000.0);
        let sweep_ms = 40.0;
        let sweep_rate_hz = 1000.0 / sweep_ms;

        let mut proc = Self {
            sample_rate: fs,
            low_hz: 18000.0,
            high_hz: 20000.0,
            use_cw_mode: false,
            sweep_ms,
            sweep_waveform: Vec::new(),
            ref_conj_fft: vec![Complex::new(0.0, 0.0); SLEEP_FFT_SIZE],
            band_mask: vec![false; SLEEP_FFT_SIZE],
            fft_fwd,
            fft_inv,
            fft_buf: vec![Complex::new(0.0, 0.0); SLEEP_FFT_SIZE],
            tx_cursor: 0,
            cw_phase: 0.0,
            rx_ring: vec![0.0; SLEEP_FFT_SIZE],
            rx_pos: 0,
            rx_hop_accum: 0,
            rx_total_samples: 0,
            clutter_iir: [Complex::new(0.0, 0.0); SLEEP_RANGE_BINS],
            clutter_initialized: false,
            prev_z: [Complex::new(0.0, 0.0); SLEEP_RANGE_BINS],
            prev_mti: [Complex::new(0.0, 0.0); SLEEP_RANGE_BINS],
            bin_resp_energy: [0.0; SLEEP_RANGE_BINS],
            locked_bin: SLEEP_RANGE_BINS / 2,
            motion_axis: Complex::new(0.0, 1.0),
            axis_initialized: false,
            resp_hp: Biquad::highpass(sweep_rate_hz, 0.12, 0.707),
            resp_lp: Biquad::lowpass(sweep_rate_hz, 0.55, 0.707),
            effort_lp_a: Biquad::lowpass(sweep_rate_hz, 0.65, 0.707),
            effort_lp_b: Biquad::lowpass(sweep_rate_hz, 0.65, 0.707),
            resp_history: [0.0; RESP_BUFFER_LEN],
            resp_write: 0,
            resp_filled: 0,
            effort_history: [0.0; 16],
            effort_write: 0,
            effort_filled: 0,
            sweep_rate_hz,
            baseline_resp_rms: 0.05,
            baseline_effort_rms: 0.005,
            baseline_initialized: false,
            low_amp_seconds: 0.0,
            in_apnea_episode: false,
            cw_demod_lp_i: Biquad::lowpass(fs, 15.0, 0.707),
            cw_demod_lp_q: Biquad::lowpass(fs, 15.0, 0.707),
            cw_rx_phase: 0.0,
            cw_clutter_i: 0.0,
            cw_clutter_q: 0.0,
            cw_prev_i: 0.0,
            cw_prev_q: 0.0,
            latest: SleepOutput::default(),
        };
        proc.rebuild_sweep();
        proc
    }

    pub fn configure(&mut self, sample_rate: f32, low_hz: f32, high_hz: f32, use_cw_mode: bool, sweep_ms: f32) {
        let mut rebuild = false;
        let fs = sample_rate.max(8000.0);
        let low = low_hz.clamp(14000.0, fs * 0.45);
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
            self.sweep_rate_hz = 1000.0 / self.sweep_ms;
            self.resp_hp = Biquad::highpass(self.sweep_rate_hz, 0.12, 0.707);
            self.resp_lp = Biquad::lowpass(self.sweep_rate_hz, 0.55, 0.707);
            self.effort_lp_a = Biquad::lowpass(self.sweep_rate_hz, 0.65, 0.707);
            self.effort_lp_b = Biquad::lowpass(self.sweep_rate_hz, 0.65, 0.707);
            self.cw_demod_lp_i = Biquad::lowpass(fs, 15.0, 0.707);
            self.cw_demod_lp_q = Biquad::lowpass(fs, 15.0, 0.707);
            self.rx_total_samples = 0;
            self.clutter_initialized = false;
            self.axis_initialized = false;
            self.baseline_initialized = false;
            self.resp_filled = 0;
            self.resp_write = 0;
            self.effort_filled = 0;
            self.effort_write = 0;
            self.low_amp_seconds = 0.0;
            self.in_apnea_episode = false;
            self.rebuild_sweep();
        }
    }

    fn sweep_len(&self) -> usize {
        ((self.sample_rate * self.sweep_ms / 1000.0).round() as usize).clamp(512, SLEEP_FFT_SIZE / 2)
    }

    fn rebuild_sweep(&mut self) {
        self.sweep_waveform = generate_log_chirp(self.sample_rate, self.low_hz, self.high_hz, self.sweep_ms);
        let energy: f32 = self.sweep_waveform.iter().map(|&x| x * x).sum::<f32>().max(1e-6);
        let inv_e = 1.0 / energy;

        for c in &mut self.ref_conj_fft {
            *c = Complex::new(0.0, 0.0);
        }
        for (i, &s) in self.sweep_waveform.iter().enumerate() {
            if i < SLEEP_FFT_SIZE {
                self.ref_conj_fft[i] = Complex::new(s, 0.0);
            }
        }
        self.fft_fwd.process(&mut self.ref_conj_fft);

        let bin_hz = self.sample_rate / SLEEP_FFT_SIZE as f32;
        let lo = (self.low_hz - 400.0).max(500.0);
        let hi = (self.high_hz + 400.0).min(self.sample_rate * 0.49);
        for k in 0..SLEEP_FFT_SIZE {
            let km = if k <= SLEEP_FFT_SIZE / 2 { k } else { SLEEP_FFT_SIZE - k };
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
        if self.use_cw_mode {
            let dphi = 2.0 * PI * self.high_hz / self.sample_rate;
            for &s in samples {
                let i_mix = self.cw_demod_lp_i.process(s * self.cw_rx_phase.cos() * 2.0);
                let q_mix = self.cw_demod_lp_q.process(-s * self.cw_rx_phase.sin() * 2.0);
                self.cw_rx_phase += dphi;
                if self.cw_rx_phase >= 2.0 * PI {
                    self.cw_rx_phase -= 2.0 * PI;
                }
                self.rx_hop_accum += 1;
                if self.rx_hop_accum >= sweep_n {
                    self.rx_hop_accum = 0;
                    // MTI clutter removal on CW IQ baseband phasor.
                    self.cw_clutter_i = 0.985 * self.cw_clutter_i + 0.015 * i_mix;
                    self.cw_clutter_q = 0.985 * self.cw_clutter_q + 0.015 * q_mix;
                    let di = i_mix - self.cw_clutter_i;
                    let dq = q_mix - self.cw_clutter_q;
                    let step_i = i_mix - self.cw_prev_i;
                    let step_q = q_mix - self.cw_prev_q;
                    self.cw_prev_i = i_mix;
                    self.cw_prev_q = q_mix;
                    let phasor = Complex::new(di, dq);
                    let step_phasor = Complex::new(step_i, step_q);
                    self.update_respiration_from_phasor(
                        phasor,
                        step_phasor,
                        (di * di + dq * dq).sqrt(),
                        SLEEP_MIN_M + 0.35,
                    );
                }
            }
            return;
        }

        for &s in samples {
            self.rx_ring[self.rx_pos] = s;
            self.rx_pos = (self.rx_pos + 1) % SLEEP_FFT_SIZE;
            self.rx_total_samples = self.rx_total_samples.saturating_add(1);
            self.rx_hop_accum += 1;
            if self.rx_hop_accum >= sweep_n {
                self.rx_hop_accum = 0;
                if self.rx_total_samples >= SLEEP_FFT_SIZE {
                    self.process_fmcw_frame(sweep_n);
                }
            }
        }
    }

    fn process_fmcw_frame(&mut self, sweep_n: usize) {
        let mut mean = 0.0f32;
        for &v in &self.rx_ring {
            mean += v;
        }
        mean /= SLEEP_FFT_SIZE as f32;

        for i in 0..SLEEP_FFT_SIZE {
            let idx = (self.rx_pos + i) % SLEEP_FFT_SIZE;
            self.fft_buf[i] = Complex::new(self.rx_ring[idx] - mean, 0.0);
        }
        self.fft_fwd.process(&mut self.fft_buf);

        for k in 0..SLEEP_FFT_SIZE {
            if !self.band_mask[k] {
                self.fft_buf[k] = Complex::new(0.0, 0.0);
                continue;
            }
            let hilbert = if k == 0 || k == SLEEP_FFT_SIZE / 2 {
                1.0
            } else if k < SLEEP_FFT_SIZE / 2 {
                2.0
            } else {
                0.0
            };
            let prod = self.fft_buf[k] * self.ref_conj_fft[k];
            self.fft_buf[k] = Complex::new(prod.re * hilbert, prod.im * hilbert);
        }
        self.fft_inv.process(&mut self.fft_buf);

        let inv_n = 1.0 / SLEEP_FFT_SIZE as f32;
        // Locate direct-path peak inside [0..sweep_n) to phase-lock each sweep.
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

        // Extract bedside range bins [0.30..1.20 m], phase-normalized to direct path, and apply MTI filter.
        let mut total_mti_energy = 0.0f32;
        let mut best_bin = self.locked_bin.min(SLEEP_RANGE_BINS - 1);
        let mut best_score = -1.0f32;
        let mut step_bins = [Complex::new(0.0, 0.0); SLEEP_RANGE_BINS];

        for b in 0..SLEEP_RANGE_BINS {
            let d = SLEEP_MIN_M + (b as f32 + 0.5) / SLEEP_RANGE_BINS as f32 * (SLEEP_MAX_M - SLEEP_MIN_M);
            let lag = (2.0 * d * self.sample_rate / SPEED_OF_SOUND_MPS).round() as usize;
            let idx = (direct_idx + lag) % SLEEP_FFT_SIZE;
            let z = self.fft_buf[idx] * inv_n * dir_conj_unit;

            if !self.clutter_initialized {
                self.clutter_iir[b] = z;
                self.prev_z[b] = z;
                self.prev_mti[b] = Complex::new(0.0, 0.0);
                continue;
            }

            // Slow IIR static clutter background estimator (alpha = 0.02 -> ~2.0 s time constant).
            let c_prev = self.clutter_iir[b];
            let c_new = Complex::new(0.98 * c_prev.re + 0.02 * z.re, 0.98 * c_prev.im + 0.02 * z.im);
            self.clutter_iir[b] = c_new;

            let mti = z - c_new;
            let dz = z - self.prev_z[b];
            self.prev_z[b] = z;
            step_bins[b] = dz;

            let delta = mti - self.prev_mti[b];
            self.prev_mti[b] = mti;

            let mti_mag = (mti.re * mti.re + mti.im * mti.im).sqrt();
            let delta_mag = (delta.re * delta.re + delta.im * delta.im).sqrt();
            total_mti_energy += delta_mag;

            // Prefer bins with smooth respiration modulation over erratic high-freq fan jitter.
            let smoothness = mti_mag / (delta_mag + 1e-4);
            let score = mti_mag * smoothness.clamp(0.2, 3.0);
            self.bin_resp_energy[b] = 0.94 * self.bin_resp_energy[b] + 0.06 * score;

            if self.bin_resp_energy[b] > best_score {
                best_score = self.bin_resp_energy[b];
                best_bin = b;
            }
        }
        if !self.clutter_initialized {
            self.clutter_initialized = true;
            return;
        }
        self.locked_bin = best_bin;

        let chest_d = SLEEP_MIN_M
            + (best_bin as f32 + 0.5) / SLEEP_RANGE_BINS as f32 * (SLEEP_MAX_M - SLEEP_MIN_M);
        let chest_phasor = self.prev_mti[best_bin];
        let chest_step = step_bins[best_bin];
        self.update_respiration_from_phasor(
            chest_phasor,
            chest_step,
            total_mti_energy / SLEEP_RANGE_BINS as f32,
            chest_d,
        );
    }

    fn update_respiration_from_phasor(
        &mut self,
        phasor: Complex<f32>,
        step_phasor: Complex<f32>,
        broadband_mti: f32,
        chest_distance_m: f32,
    ) {
        // Project MTI displacement vector onto dominant complex motion axis (normalized Oja's rule)
        // so midpoint crossings do not cause 180-degree origin-flip frequency doubling.
        let p_mag = (phasor.re * phasor.re + phasor.im * phasor.im).sqrt();
        if !self.axis_initialized && p_mag > 1e-4 {
            self.motion_axis = Complex::new(phasor.re / p_mag, phasor.im / p_mag);
            self.axis_initialized = true;
        } else if p_mag > 1e-5 {
            let ux = phasor.re / p_mag;
            let uy = phasor.im / p_mag;
            let dot_u = self.motion_axis.re * ux + self.motion_axis.im * uy;
            let alpha = 0.06 * (p_mag / (p_mag + 0.01));
            let updated_axis = Complex::new(
                (1.0 - alpha) * self.motion_axis.re + alpha * dot_u * ux,
                (1.0 - alpha) * self.motion_axis.im + alpha * dot_u * uy,
            );
            let axis_norm = (updated_axis.re * updated_axis.re + updated_axis.im * updated_axis.im).sqrt();
            if axis_norm > 1e-6 {
                self.motion_axis = Complex::new(updated_axis.re / axis_norm, updated_axis.im / axis_norm);
            }
        }

        let raw_disp = self.motion_axis.re * phasor.re + self.motion_axis.im * phasor.im;
        let filtered = self.resp_lp.process(self.resp_hp.process(raw_disp));

        // 1st-difference respiration velocity passed through 4th-order 0.65 Hz lowpass cancels static
        // reflectors and DC arc shift immediately on breath-hold while rejecting >1 Hz fan clutter.
        let raw_vel = self.motion_axis.re * step_phasor.re + self.motion_axis.im * step_phasor.im;
        let effort_filtered = self.effort_lp_b.process(self.effort_lp_a.process(raw_vel));

        self.resp_history[self.resp_write] = filtered;
        self.resp_write = (self.resp_write + 1) % RESP_BUFFER_LEN;
        self.resp_filled = (self.resp_filled + 1).min(RESP_BUFFER_LEN);

        self.effort_history[self.effort_write] = effort_filtered;
        self.effort_write = (self.effort_write + 1) % self.effort_history.len();
        self.effort_filled = (self.effort_filled + 1).min(self.effort_history.len());

        let win_len = self.resp_filled.min(25);
        let mut resp_sq = 0.0f32;
        for i in 0..win_len {
            let idx = (self.resp_write + RESP_BUFFER_LEN - 1 - i) % RESP_BUFFER_LEN;
            let v = self.resp_history[idx];
            resp_sq += v * v;
        }
        let resp_rms = (resp_sq / win_len.max(1) as f32).sqrt();

        let eff_len = self.effort_filled.max(1);
        let mut eff_sq = 0.0f32;
        for i in 0..eff_len {
            let v = self.effort_history[i];
            eff_sq += v * v;
        }
        let effort_rms = (eff_sq / eff_len as f32).sqrt();

        // Gross body movement spike detection (> 5.5x rolling baseline respiration RMS).
        let movement_spike = broadband_mti > self.baseline_resp_rms * 5.5 && broadband_mti > 0.04;

        if !self.baseline_initialized && self.resp_filled >= 75 {
            self.baseline_resp_rms = resp_rms.max(1e-3);
            self.baseline_effort_rms = effort_rms.max(1e-4);
            self.baseline_initialized = true;
        } else if self.baseline_initialized && !movement_spike {
            if resp_rms > self.baseline_resp_rms * 0.60 {
                self.baseline_resp_rms = 0.992 * self.baseline_resp_rms + 0.008 * resp_rms;
            }
            if effort_rms > self.baseline_effort_rms * 0.60 {
                self.baseline_effort_rms = 0.992 * self.baseline_effort_rms + 0.008 * effort_rms;
            }
        }

        // Apnea/hypopnea flatline detector (> 10 seconds below 22% baseline effort without gross movement).
        let dt = 1.0 / self.sweep_rate_hz.max(1.0);
        if self.baseline_initialized
            && !movement_spike
            && effort_rms < (self.baseline_effort_rms * 0.22).max(2e-5)
            && self.resp_filled >= 150
        {
            self.low_amp_seconds += dt;
            if self.low_amp_seconds >= 10.0 && !self.in_apnea_episode {
                self.in_apnea_episode = true;
                self.latest.apnea_count = self.latest.apnea_count.saturating_add(1);
            }
        } else {
            self.low_amp_seconds = 0.0;
            self.in_apnea_episode = false;
        }

        let bpm = self.estimate_bpm();

        self.latest.respiration_wave = filtered;
        self.latest.bpm = bpm;
        self.latest.apnea_alert = self.in_apnea_episode;
        self.latest.movement_spike = movement_spike;
        self.latest.chest_distance_m = chest_distance_m;
    }

    fn estimate_bpm(&self) -> f32 {
        let win_len = self.resp_filled.min(300); // latest 12 s at 25 Hz
        if win_len < 100 {
            return 0.0;
        }

        let mut window = [0.0f32; 300];
        let mut mean = 0.0f32;
        for i in 0..win_len {
            let idx = (self.resp_write + RESP_BUFFER_LEN - win_len + i) % RESP_BUFFER_LEN;
            let v = self.resp_history[idx];
            window[i] = v;
            mean += v;
        }
        mean /= win_len as f32;
        for v in &mut window[..win_len] {
            *v -= mean;
        }

        let lag_min = ((60.0 * self.sweep_rate_hz / 40.0).round() as usize).max(10);
        let lag_max = ((60.0 * self.sweep_rate_hz / 6.0).round() as usize).min(win_len * 2 / 3);
        if lag_max <= lag_min + 2 {
            return 0.0;
        }

        let mut corr = [0.0f32; 300];
        let mut max_corr = 0.0f32;
        for lag in lag_min..=lag_max {
            let mut num = 0.0f32;
            let mut den_a = 0.0f32;
            let mut den_b = 0.0f32;
            let count = win_len - lag;
            for i in 0..count {
                let a = window[i];
                let b = window[i + lag];
                num += a * b;
                den_a += a * a;
                den_b += b * b;
            }
            let denom = (den_a * den_b).sqrt();
            let c = if denom > 1e-10 { num / denom } else { 0.0 };
            corr[lag] = c;
            if c > max_corr {
                max_corr = c;
            }
        }

        if max_corr < 0.25 {
            return 0.0;
        }

        // Select the shortest-lag local maximum achieving >= 80% of global correlation peak to prevent 2T subharmonics.
        let thresh = max_corr * 0.80;
        for lag in (lag_min + 1)..lag_max {
            if corr[lag] >= thresh && corr[lag] >= corr[lag - 1] && corr[lag] >= corr[lag + 1] {
                let exact_lag = crate::dsp::parabolic_peak_index(&corr[..=lag_max], lag);
                return (60.0 * self.sweep_rate_hz / exact_lag.max(1.0)).clamp(4.0, 45.0);
            }
        }
        0.0
    }
}
