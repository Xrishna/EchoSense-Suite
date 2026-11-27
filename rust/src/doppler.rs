use crate::dsp::hann_window;
use rustfft::{num_complex::Complex, Fft, FftPlanner};
use std::f32::consts::PI;
use std::sync::Arc;

pub const DOPPLER_FFT_SIZE: usize = 2048;
pub const DOPPLER_HOP_SIZE: usize = 1024;
const SIDEBAND_MIN_BIN_OFFSET: usize = 2; // ~46.9 Hz at 48 kHz
const SIDEBAND_MAX_BIN_OFFSET: usize = 11; // ~257.8 Hz at 48 kHz

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(i32)]
pub enum DopplerGesture {
    None = 0,
    SwipeLeft = 1,
    SwipeRight = 2,
    AirTap = 3,
    RapidWave = 4,
}

#[derive(Clone, Debug)]
pub struct DopplerOutput {
    pub event: DopplerGesture,
    pub event_seq: u32,
    pub slide_position: f32,
    pub slide_velocity: f32,
    pub lower_band_rms: f32,
    pub left_energy: f32,
    pub right_energy: f32,
}

impl Default for DopplerOutput {
    fn default() -> Self {
        Self {
            event: DopplerGesture::None,
            event_seq: 0,
            slide_position: 0.0,
            slide_velocity: 0.0,
            lower_band_rms: 0.0,
            left_energy: 0.0,
            right_energy: 0.0,
        }
    }
}

pub struct DualToneDopplerProcessor {
    pub sample_rate: f32,
    pub left_hz: f32,
    pub right_hz: f32,
    pub sensitivity: f32,
    pub display_rotation: i32,

    phase_l: f32,
    phase_r: f32,

    fft_fwd: Arc<dyn Fft<f32>>,
    window: Vec<f32>,
    rx_ring: Vec<f32>,
    ring_pos: usize,
    hop_accum: usize,
    fft_buf: Vec<Complex<f32>>,

    noise_floor_l: f32,
    noise_floor_r: f32,
    tick_counter: u64,

    // Gesture state machine trackers
    left_peak_tick: Option<u64>,
    right_peak_tick: Option<u64>,
    last_push_tick: Option<u64>,
    last_pull_tick: Option<u64>,
    last_event_tick: u64,
    reversal_ticks: [u64; 6],
    reversal_write: usize,
    prev_net_dir: i8,

    pub latest: DopplerOutput,
}

impl DualToneDopplerProcessor {
    pub fn new(sample_rate: f32) -> Self {
        let mut planner = FftPlanner::<f32>::new();
        let fft_fwd = planner.plan_fft_forward(DOPPLER_FFT_SIZE);
        Self {
            sample_rate: sample_rate.max(8000.0),
            left_hz: 18500.0,
            right_hz: 19800.0,
            sensitivity: 1.0,
            display_rotation: 0,
            phase_l: 0.0,
            phase_r: 0.0,
            fft_fwd,
            window: hann_window(DOPPLER_FFT_SIZE),
            rx_ring: vec![0.0; DOPPLER_FFT_SIZE],
            ring_pos: 0,
            hop_accum: 0,
            fft_buf: vec![Complex::new(0.0, 0.0); DOPPLER_FFT_SIZE],
            noise_floor_l: 1e-4,
            noise_floor_r: 1e-4,
            tick_counter: 0,
            left_peak_tick: None,
            right_peak_tick: None,
            last_push_tick: None,
            last_pull_tick: None,
            last_event_tick: 0,
            reversal_ticks: [0; 6],
            reversal_write: 0,
            prev_net_dir: 0,
            latest: DopplerOutput::default(),
        }
    }

    pub fn configure(
        &mut self,
        sample_rate: f32,
        left_hz: f32,
        right_hz: f32,
        sensitivity: f32,
        display_rotation: i32,
    ) {
        self.sample_rate = sample_rate.max(8000.0);
        self.left_hz = left_hz.clamp(12000.0, 20400.0);
        self.right_hz = right_hz.clamp(12000.0, 20400.0);
        if (self.right_hz - self.left_hz).abs() < 600.0 {
            self.right_hz = (self.left_hz + 1300.0).min(20400.0);
        }
        self.sensitivity = sensitivity.clamp(0.3, 3.0);
        self.display_rotation = display_rotation.rem_euclid(4);
    }

    #[inline]
    pub fn next_tx_stereo_frame(&mut self) -> (f32, f32) {
        let dphi_l = 2.0 * PI * self.left_hz / self.sample_rate;
        let dphi_r = 2.0 * PI * self.right_hz / self.sample_rate;

        let out_l = self.phase_l.sin();
        let out_r = self.phase_r.sin();

        self.phase_l += dphi_l;
        if self.phase_l >= 2.0 * PI {
            self.phase_l -= 2.0 * PI;
        }
        self.phase_r += dphi_r;
        if self.phase_r >= 2.0 * PI {
            self.phase_r -= 2.0 * PI;
        }

        (out_l, out_r)
    }

    pub fn push_rx_samples(&mut self, samples: &[f32]) {
        for &s in samples {
            self.rx_ring[self.ring_pos] = s;
            self.ring_pos = (self.ring_pos + 1) % DOPPLER_FFT_SIZE;
            self.hop_accum += 1;

            if self.hop_accum >= DOPPLER_HOP_SIZE {
                self.hop_accum = 0;
                self.process_hop();
            }
        }
    }

    fn process_hop(&mut self) {
        self.tick_counter += 1;

        let mut mean = 0.0f32;
        for &v in &self.rx_ring {
            mean += v;
        }
        mean /= DOPPLER_FFT_SIZE as f32;

        for i in 0..DOPPLER_FFT_SIZE {
            let idx = (self.ring_pos + i) % DOPPLER_FFT_SIZE;
            self.fft_buf[i] = Complex::new((self.rx_ring[idx] - mean) * self.window[i], 0.0);
        }
        self.fft_fwd.process(&mut self.fft_buf);

        let bin_hz = self.sample_rate / DOPPLER_FFT_SIZE as f32;
        let inv_n = 1.0 / (DOPPLER_FFT_SIZE as f32 * 0.5);

        // 1. Lower-band audio RMS (120 Hz - 12 kHz) to immunize against music/video playback.
        let low_bin_start = ((120.0 / bin_hz).ceil() as usize).max(2);
        let low_bin_end = ((12000.0 / bin_hz).floor() as usize).min(DOPPLER_FFT_SIZE / 2 - 1);
        let mut lower_pwr = 0.0f32;
        for b in low_bin_start..=low_bin_end {
            let c = self.fft_buf[b];
            lower_pwr += (c.re * c.re + c.im * c.im) * inv_n * inv_n;
        }
        let lower_band_rms = (lower_pwr / (low_bin_end - low_bin_start + 1).max(1) as f32).sqrt();

        // 2. Measure positive (approaching) & negative (receding) sidebands around L & R tones.
        let bin_l = ((self.left_hz / bin_hz).round() as usize)
            .clamp(SIDEBAND_MAX_BIN_OFFSET + 2, DOPPLER_FFT_SIZE / 2 - SIDEBAND_MAX_BIN_OFFSET - 2);
        let bin_r = ((self.right_hz / bin_hz).round() as usize)
            .clamp(SIDEBAND_MAX_BIN_OFFSET + 2, DOPPLER_FFT_SIZE / 2 - SIDEBAND_MAX_BIN_OFFSET - 2);

        let (l_neg, l_pos, l_centroid) = self.measure_sidebands(bin_l, inv_n);
        let (r_neg, r_pos, r_centroid) = self.measure_sidebands(bin_r, inv_n);

        let l_total = l_neg + l_pos;
        let r_total = r_neg + r_pos;

        // Smooth noise floor tracker during quiet periods.
        let alpha = 0.04;
        if l_total < self.noise_floor_l * 2.5 {
            self.noise_floor_l = (1.0 - alpha) * self.noise_floor_l + alpha * l_total;
        }
        if r_total < self.noise_floor_r * 2.5 {
            self.noise_floor_r = (1.0 - alpha) * self.noise_floor_r + alpha * r_total;
        }

        // Dynamic threshold scales against both ultrasonic floor and audible music RMS.
        let music_guard = lower_band_rms * 0.085;
        let sens_inv = 1.0 / self.sensitivity;
        let thresh_l = (self.noise_floor_l * 3.8 + music_guard + 1.5e-4) * sens_inv;
        let thresh_r = (self.noise_floor_r * 3.8 + music_guard + 1.5e-4) * sens_inv;

        let l_active = l_total > thresh_l;
        let r_active = r_total > thresh_r;

        // Track 1D Hand Proximity Slide (theremin push/pull continuous displacement).
        let total_energy = l_total + r_total;
        let total_thresh = (thresh_l + thresh_r) * 0.5;
        let net_velocity = if total_energy > total_thresh {
            let norm_shift = ((l_pos + r_pos) - (l_neg + r_neg)) / total_energy.max(1e-7);
            let centroid_weight = (0.5 * (l_centroid + r_centroid) / 5.0).clamp(0.4, 1.8);
            (norm_shift * centroid_weight).clamp(-1.0, 1.0)
        } else {
            0.0
        };
        let next_slide = (self.latest.slide_position * 0.965 + net_velocity * 0.08).clamp(-1.0, 1.0);

        // Cooldown between discrete triggers (~18 hops = ~380 ms).
        let cooldown_ok = self.tick_counter.saturating_sub(self.last_event_tick) > 16;

        // Track envelope peaks for left/right channels (lead-lag lateral swipe detection).
        if l_active && !r_active {
            self.left_peak_tick = Some(self.tick_counter);
        }
        if r_active && !l_active {
            self.right_peak_tick = Some(self.tick_counter);
        }

        // Track push vs pull bursts for Air Tap and Rapid Wave.
        let push_dom = (l_pos + r_pos) > (l_neg + r_neg) * 1.45 && total_energy > total_thresh * 1.15;
        let pull_dom = (l_neg + r_neg) > (l_pos + r_pos) * 1.45 && total_energy > total_thresh * 1.15;

        let cur_dir: i8 = if push_dom {
            1
        } else if pull_dom {
            -1
        } else {
            0
        };
        if cur_dir != 0 && cur_dir != self.prev_net_dir {
            self.reversal_ticks[self.reversal_write] = self.tick_counter;
            self.reversal_write = (self.reversal_write + 1) % self.reversal_ticks.len();
            self.prev_net_dir = cur_dir;
        }
        if push_dom {
            self.last_push_tick = Some(self.tick_counter);
        }
        if pull_dom {
            self.last_pull_tick = Some(self.tick_counter);
        }

        let mut detected = DopplerGesture::None;

        if cooldown_ok {
            // Rapid wave: >= 4 direction reversals within ~42 hops (~0.9 s).
            let recent_reversals = self
                .reversal_ticks
                .iter()
                .filter(|&&t| t > 0 && self.tick_counter.saturating_sub(t) <= 42)
                .count();

            if recent_reversals >= 4 {
                detected = DopplerGesture::RapidWave;
                self.reversal_ticks = [0; 6];
            } else if l_active || r_active {
                // Physical L -> R or R -> L transition (lead-lag 2..14 hops = 42..300 ms).
                let l_to_r = match self.left_peak_tick {
                    Some(t_l) if r_active && self.tick_counter.saturating_sub(t_l) <= 14 && self.tick_counter > t_l + 1 => {
                        true
                    }
                    _ => l_neg > l_pos * 1.3 && r_pos > r_neg * 1.3 && l_total > thresh_l && r_total > thresh_r,
                };
                let r_to_l = match self.right_peak_tick {
                    Some(t_r) if l_active && self.tick_counter.saturating_sub(t_r) <= 14 && self.tick_counter > t_r + 1 => {
                        true
                    }
                    _ => r_neg > r_pos * 1.3 && l_pos > l_neg * 1.3 && l_total > thresh_l && r_total > thresh_r,
                };

                if l_to_r && !r_to_l {
                    detected = self.remap_swipe_for_rotation(DopplerGesture::SwipeRight);
                    self.left_peak_tick = None;
                    self.right_peak_tick = None;
                } else if r_to_l && !l_to_r {
                    detected = self.remap_swipe_for_rotation(DopplerGesture::SwipeLeft);
                    self.left_peak_tick = None;
                    self.right_peak_tick = None;
                } else if let (Some(t_push), Some(t_pull)) = (self.last_push_tick, self.last_pull_tick) {
                    // Air Tap: symmetrical bilateral push followed rapidly by pull within 3..22 hops (~60..470 ms).
                    let bilateral = l_total.min(r_total) >= l_total.max(r_total) * 0.25;
                    if bilateral
                        && t_pull > t_push
                        && (t_pull - t_push) <= 22
                        && self.tick_counter.saturating_sub(t_pull) <= 4
                    {
                        detected = DopplerGesture::AirTap;
                        self.last_push_tick = None;
                        self.last_pull_tick = None;
                    }
                }
            }
        }

        if detected != DopplerGesture::None {
            self.last_event_tick = self.tick_counter;
            self.latest.event_seq = self.latest.event_seq.wrapping_add(1);
            self.latest.event = detected;
        }

        self.latest.slide_position = next_slide;
        self.latest.slide_velocity = net_velocity;
        self.latest.lower_band_rms = lower_band_rms;
        self.latest.left_energy = l_total;
        self.latest.right_energy = r_total;
    }

    fn measure_sidebands(&self, carrier_bin: usize, inv_n: f32) -> (f32, f32, f32) {
        let mut neg_sum = 0.0f32;
        let mut pos_sum = 0.0f32;
        let mut weighted_offset = 0.0f32;
        for off in SIDEBAND_MIN_BIN_OFFSET..=SIDEBAND_MAX_BIN_OFFSET {
            let c_neg = self.fft_buf[carrier_bin - off];
            let c_pos = self.fft_buf[carrier_bin + off];
            let m_neg = (c_neg.re * c_neg.re + c_neg.im * c_neg.im).sqrt() * inv_n;
            let m_pos = (c_pos.re * c_pos.re + c_pos.im * c_pos.im).sqrt() * inv_n;
            neg_sum += m_neg;
            pos_sum += m_pos;
            weighted_offset += off as f32 * (m_neg + m_pos);
        }
        let total = neg_sum + pos_sum;
        let centroid = if total > 1e-7 {
            weighted_offset / total
        } else {
            0.0
        };
        (neg_sum, pos_sum, centroid)
    }

    /// Remaps horizontal swipe polarity when the tablet is rotated 180 deg (or portrait/reverse portrait).
    fn remap_swipe_for_rotation(&self, raw_swipe: DopplerGesture) -> DopplerGesture {
        // On tablet stereo speakers (L/R along landscape edges):
        // Rotation 0 / 90 keep physical L->R alignment; 180 / 270 flip speaker placement relative to UI X axis.
        let flip = self.display_rotation == 2 || self.display_rotation == 3;
        if !flip {
            return raw_swipe;
        }
        match raw_swipe {
            DopplerGesture::SwipeLeft => DopplerGesture::SwipeRight,
            DopplerGesture::SwipeRight => DopplerGesture::SwipeLeft,
            other => other,
        }
    }
}
