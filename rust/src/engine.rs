use crate::acoustics::{
    analyze_driver_sweep, analyze_interference_spectrum, analyze_room_ir, DriverSweepResult,
    InterferenceMetrics, RoomAcousticsMetrics, SweepChannelTarget,
};
use crate::certiapt::{CertiAptProfiler, FrcProfile, FRC_BANDS};
use crate::doppler::{DopplerOutput, DualToneDopplerProcessor};
use crate::dsp::{
    AccelLabProcessor, AccelMetrics, CalibrationResult, CalibrationSweep, ChirpOutput,
    ChirpSonarProcessor, CALIBRATION_FREQS_HZ, CALIBRATION_STEP_COUNT, CHIRP_FFT_SIZE,
    DEEPROOM_SPEC_LEN, ELF_SPEC_LEN, PDP_BINS, TRACE_48K_LEN, VIBRATION_SPECTRUM_BINS,
};
use crate::sleep_fmcw::{NightMotionOutput, NightMotionProcessor};
use std::f32::consts::PI;
use std::sync::atomic::{AtomicBool, AtomicI32, AtomicU32, AtomicU8, Ordering};
use std::sync::{Arc, Mutex};
use std::thread::JoinHandle;
use std::time::Duration;

pub const TELEMETRY_BUFFER_SIZE: usize = 600;
const TX_LUT_MAX_LEN: usize = 4096;
#[cfg(target_os = "android")]
const RING_BUFFER_FRAMES: usize = 65536;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(u8)]
pub enum EngineMode {
    ChirpSonar = 0,
    DualDoppler = 1,
    NightMotion = 2,
    AccelLab = 3,
}

impl EngineMode {
    pub fn from_i32(v: i32) -> Self {
        match v {
            1 => Self::DualDoppler,
            2 => Self::NightMotion,
            3 => Self::AccelLab,
            _ => Self::ChirpSonar,
        }
    }
}

#[derive(Clone, Debug)]
pub struct TelemetrySnapshot {
    pub mode: EngineMode,
    pub running: bool,
    pub sample_rate_hz: i32,
    pub exclusive_sharing: bool,
    pub audio_api_code: i32,
    pub frames_per_burst: i32,
    pub input_xruns: i32,
    pub output_xruns: i32,
    pub chirp: ChirpOutput,
    pub calib_active: bool,
    pub calib_progress: f32,
    pub calib_result: CalibrationResult,
    pub doppler: DopplerOutput,
    pub night_motion: NightMotionOutput,
    pub accel: AccelMetrics,
    pub pulse_seq: u32,
}

impl Default for TelemetrySnapshot {
    fn default() -> Self {
        Self {
            mode: EngineMode::ChirpSonar,
            running: false,
            sample_rate_hz: 48_000,
            exclusive_sharing: false,
            audio_api_code: 0,
            frames_per_burst: 192,
            input_xruns: 0,
            output_xruns: 0,
            chirp: ChirpOutput::default(),
            calib_active: false,
            calib_progress: 0.0,
            calib_result: CalibrationResult::default(),
            doppler: DopplerOutput::default(),
            night_motion: NightMotionOutput::default(),
            accel: AccelMetrics::default(),
            pulse_seq: 0,
        }
    }
}

#[derive(Clone, Debug)]
pub struct Workspace1LabSnapshot {
    pub frc: FrcProfile,
    pub certiapt_active: bool,
    pub acoustics: RoomAcousticsMetrics,
    pub interference: InterferenceMetrics,
    pub driver_sweep: DriverSweepResult,
    pub sweep_active: bool,
    pub sweep_progress: f32,
    pub deeproom_spec: [f32; DEEPROOM_SPEC_LEN],
    pub elf_spec: [f32; ELF_SPEC_LEN],
    pub hw_caps: [i32; 9],
}

impl Default for Workspace1LabSnapshot {
    fn default() -> Self {
        Self {
            frc: FrcProfile::default(),
            certiapt_active: false,
            acoustics: RoomAcousticsMetrics::default(),
            interference: InterferenceMetrics::default(),
            driver_sweep: DriverSweepResult::default(),
            sweep_active: false,
            sweep_progress: 0.0,
            deeproom_spec: [0.0; DEEPROOM_SPEC_LEN],
            elf_spec: [0.0; ELF_SPEC_LEN],
            hw_caps: [1, 0, 0, 0, 0, 0, 0, 192, 48_000],
        }
    }
}

impl TelemetrySnapshot {
    pub fn pack_into(&self, out: &mut [f32]) -> usize {
        if out.len() < TELEMETRY_BUFFER_SIZE {
            return 0;
        }
        out[..TELEMETRY_BUFFER_SIZE].fill(0.0);

        out[0] = (self.mode as u8) as f32;
        out[1] = if self.running { 1.0 } else { 0.0 };
        out[2] = self.sample_rate_hz as f32;
        out[3] = if self.exclusive_sharing { 1.0 } else { 0.0 };
        out[4] = self.audio_api_code as f32;
        out[5] = self.frames_per_burst as f32;
        out[6] = self.input_xruns as f32;
        out[7] = self.output_xruns as f32;

        out[8] = self.chirp.direct_snr_db;
        out[9] = self.chirp.direct_peak;
        out[10] = self.chirp.noise_rms;
        for (slot, peak) in self.chirp.top_peaks.iter().enumerate() {
            out[11 + slot * 2] = peak.distance_m;
            out[12 + slot * 2] = peak.amplitude;
        }

        out[17] = if self.calib_active { 1.0 } else { 0.0 };
        out[18] = self.calib_progress;
        out[19] = self.calib_result.rolloff_hz;
        out[20] = self.calib_result.recommended_chirp_low_hz;
        out[21] = self.calib_result.recommended_chirp_high_hz;
        out[22] = self.calib_result.recommended_doppler_left_hz;
        out[23] = self.calib_result.recommended_doppler_right_hz;
        out[24] = self.calib_result.recommended_doppler_sensitivity;

        out[25] = (self.doppler.event as i32) as f32;
        out[26] = self.doppler.event_seq as f32;
        out[27] = self.doppler.slide_position;
        out[28] = self.doppler.slide_velocity;
        out[29] = self.doppler.lower_band_rms;
        out[30] = self.doppler.left_energy;
        out[31] = self.doppler.right_energy;

        out[32] = self.night_motion.gross_motion_energy;
        out[33] = if self.night_motion.gross_motion_spike { 1.0 } else { 0.0 };
        out[34] = self.night_motion.ambient_db_spl;
        out[35] = self.night_motion.nocturnal_burst_count as f32;
        out[36] = self.night_motion.motion_event_count as f32;
        out[37] = self.night_motion.nearest_motion_distance_m;

        out[38] = self.accel.sample_rate_hz;
        out[39] = self.accel.peak_freq_hz;
        out[40] = self.accel.rms_mps2;
        out[41] = self.pulse_seq as f32;

        out[42..42 + PDP_BINS].copy_from_slice(&self.chirp.envelope_bins);
        out[242..242 + PDP_BINS].copy_from_slice(&self.chirp.pdp_bins);
        out[442..442 + CALIBRATION_STEP_COUNT].copy_from_slice(&self.calib_result.snr_db);
        out[455..455 + VIBRATION_SPECTRUM_BINS].copy_from_slice(&self.accel.spectrum);

        TELEMETRY_BUFFER_SIZE
    }
}

#[derive(Clone, Debug)]
pub struct EchoTrace48k {
    pub pulse_seq: u32,
    pub ir_48k: Vec<f32>,
    pub raw_rx_48k: Vec<f32>,
}

impl Default for EchoTrace48k {
    fn default() -> Self {
        Self {
            pulse_seq: 0,
            ir_48k: vec![0.0; TRACE_48K_LEN],
            raw_rx_48k: vec![0.0; TRACE_48K_LEN],
        }
    }
}

pub struct EngineAtomics {
    pub running: AtomicBool,
    pub mode: AtomicU8,
    pub config_gen: AtomicU32,
    pub output_gain_bits: AtomicU32,
    pub sample_rate_hz: AtomicI32,
    pub exclusive_sharing: AtomicBool,
    pub audio_api_code: AtomicI32,
    pub frames_per_burst: AtomicI32,
    pub input_xruns: AtomicI32,
    pub output_xruns: AtomicI32,

    pub chirp_low_hz: AtomicU32,
    pub chirp_high_hz: AtomicU32,
    pub chirp_dur_ms: AtomicU32,
    pub chirp_interval_ms: AtomicU32,
    pub clutter_threshold: AtomicU32,
    pub echo_gain: AtomicU32,

    pub doppler_left_hz: AtomicU32,
    pub doppler_right_hz: AtomicU32,
    pub doppler_sens: AtomicU32,
    pub display_rotation: AtomicI32,

    pub night_low_hz: AtomicU32,
    pub night_high_hz: AtomicU32,
    pub night_cw_mode: AtomicBool,
    pub night_sweep_ms: AtomicU32,

    pub calib_active: AtomicBool,
    pub calib_freq_bits: AtomicU32,

    pub use_deeproom_pulse: AtomicBool,
    pub ambient_temp_c_bits: AtomicU32,
    pub certiapt_active: AtomicBool,
    pub certiapt_stealth: AtomicBool,
    pub sweep_active: AtomicBool,
    pub sweep_target: AtomicI32,
    pub sweep_low_hz: AtomicU32,
    pub sweep_high_hz: AtomicU32,
    pub sweep_dur_ms: AtomicU32,
}

impl EngineAtomics {
    pub fn new() -> Self {
        Self {
            running: AtomicBool::new(false),
            mode: AtomicU8::new(EngineMode::ChirpSonar as u8),
            config_gen: AtomicU32::new(1),
            output_gain_bits: AtomicU32::new(0.40f32.to_bits()),
            sample_rate_hz: AtomicI32::new(48_000),
            exclusive_sharing: AtomicBool::new(false),
            audio_api_code: AtomicI32::new(0),
            frames_per_burst: AtomicI32::new(192),
            input_xruns: AtomicI32::new(0),
            output_xruns: AtomicI32::new(0),

            chirp_low_hz: AtomicU32::new(15_000.0f32.to_bits()),
            chirp_high_hz: AtomicU32::new(20_000.0f32.to_bits()),
            chirp_dur_ms: AtomicU32::new(10.0f32.to_bits()),
            chirp_interval_ms: AtomicU32::new(100.0f32.to_bits()),
            clutter_threshold: AtomicU32::new(0.15f32.to_bits()),
            echo_gain: AtomicU32::new(0.12f32.to_bits()),

            doppler_left_hz: AtomicU32::new(18_500.0f32.to_bits()),
            doppler_right_hz: AtomicU32::new(19_800.0f32.to_bits()),
            doppler_sens: AtomicU32::new(1.0f32.to_bits()),
            display_rotation: AtomicI32::new(0),

            night_low_hz: AtomicU32::new(18_000.0f32.to_bits()),
            night_high_hz: AtomicU32::new(20_000.0f32.to_bits()),
            night_cw_mode: AtomicBool::new(false),
            night_sweep_ms: AtomicU32::new(40.0f32.to_bits()),

            calib_active: AtomicBool::new(false),
            calib_freq_bits: AtomicU32::new(CALIBRATION_FREQS_HZ[0].to_bits()),

            use_deeproom_pulse: AtomicBool::new(false),
            ambient_temp_c_bits: AtomicU32::new(19.3f32.to_bits()),
            certiapt_active: AtomicBool::new(false),
            certiapt_stealth: AtomicBool::new(false),
            sweep_active: AtomicBool::new(false),
            sweep_target: AtomicI32::new(0),
            sweep_low_hz: AtomicU32::new(40.0f32.to_bits()),
            sweep_high_hz: AtomicU32::new(20_000.0f32.to_bits()),
            sweep_dur_ms: AtomicU32::new(1200.0f32.to_bits()),
        }
    }

    #[inline]
    fn f32(a: &AtomicU32) -> f32 {
        f32::from_bits(a.load(Ordering::Relaxed))
    }

    fn bump_gen(&self) {
        self.config_gen.fetch_add(1, Ordering::Release);
    }
}

/// Lock-free, allocation-free TX synthesizer used directly inside the real-time Oboe output callback.
#[allow(dead_code)]
struct TxSynthesizer {
    sample_rate: f32,
    mode: EngineMode,
    gain: f32,
    seen_gen: u32,

    chirp_lut: [f32; TX_LUT_MAX_LEN],
    chirp_len: usize,
    chirp_pri: usize,
    chirp_cursor: usize,

    doppler_left_hz: f32,
    doppler_right_hz: f32,
    phase_l: f32,
    phase_r: f32,

    night_lut: [f32; TX_LUT_MAX_LEN],
    night_len: usize,
    night_cursor: usize,
    night_cw_mode: bool,
    night_cw_hz: f32,
    night_cw_phase: f32,

    calib_phase: f32,
    use_deeproom_pulse: bool,
    certiapt_prng: u32,
    sweep_phase: f32,
    sweep_sample: usize,
    sweep_total_samples: usize,
    sweep_low_hz: f32,
    sweep_high_hz: f32,
    sweep_target: SweepChannelTarget,
}

#[allow(dead_code)]
impl TxSynthesizer {
    fn new(sample_rate: f32) -> Self {
        Self {
            sample_rate: sample_rate.max(8000.0),
            mode: EngineMode::ChirpSonar,
            gain: 0.40,
            seen_gen: 0,
            chirp_lut: [0.0; TX_LUT_MAX_LEN],
            chirp_len: 480,
            chirp_pri: 4800,
            chirp_cursor: 0,
            doppler_left_hz: 18_500.0,
            doppler_right_hz: 19_800.0,
            phase_l: 0.0,
            phase_r: 0.0,
            night_lut: [0.0; TX_LUT_MAX_LEN],
            night_len: 1920,
            night_cursor: 0,
            night_cw_mode: false,
            night_cw_hz: 20_000.0,
            night_cw_phase: 0.0,
            calib_phase: 0.0,
            use_deeproom_pulse: false,
            certiapt_prng: 0x9E37_79B9,
            sweep_phase: 0.0,
            sweep_sample: 0,
            sweep_total_samples: 48_000,
            sweep_low_hz: 40.0,
            sweep_high_hz: 20_000.0,
            sweep_target: SweepChannelTarget::StereoLR,
        }
    }

    fn sync_from_atomics(&mut self, atomics: &EngineAtomics) {
        let gen = atomics.config_gen.load(Ordering::Acquire);
        if gen == self.seen_gen {
            return;
        }
        self.seen_gen = gen;
        self.sample_rate = (atomics.sample_rate_hz.load(Ordering::Relaxed) as f32).max(8000.0);
        self.mode = EngineMode::from_i32(atomics.mode.load(Ordering::Relaxed) as i32);
        let raw_gain = EngineAtomics::f32(&atomics.output_gain_bits).clamp(0.0, 0.95);
        self.gain = if atomics.certiapt_stealth.load(Ordering::Relaxed) {
            raw_gain.min(0.20)
        } else {
            raw_gain
        };
        self.use_deeproom_pulse = atomics.use_deeproom_pulse.load(Ordering::Relaxed);

        let c_lo = EngineAtomics::f32(&atomics.chirp_low_hz).clamp(1000.0, self.sample_rate * 0.45);
        let c_hi = EngineAtomics::f32(&atomics.chirp_high_hz).clamp(c_lo + 200.0, self.sample_rate * 0.48);
        let c_dur = if self.use_deeproom_pulse {
            2.0
        } else {
            EngineAtomics::f32(&atomics.chirp_dur_ms).clamp(2.0, 30.0)
        };
        let c_int = EngineAtomics::f32(&atomics.chirp_interval_ms).clamp(40.0, 500.0);
        self.chirp_len = ((self.sample_rate * c_dur / 1000.0).round() as usize).clamp(16, TX_LUT_MAX_LEN);
        self.chirp_pri = ((self.sample_rate * c_int / 1000.0).round() as usize).max(self.chirp_len + 64);
        if self.use_deeproom_pulse {
            let fc = c_hi.min(20_000.0);
            fill_log_chirp_lut(&mut self.chirp_lut[..self.chirp_len], self.sample_rate, fc, fc);
        } else {
            fill_log_chirp_lut(&mut self.chirp_lut[..self.chirp_len], self.sample_rate, c_lo, c_hi);
        }

        self.doppler_left_hz = EngineAtomics::f32(&atomics.doppler_left_hz).clamp(12000.0, 20400.0);
        self.doppler_right_hz = EngineAtomics::f32(&atomics.doppler_right_hz).clamp(12000.0, 20400.0);

        let s_lo = EngineAtomics::f32(&atomics.night_low_hz).clamp(14000.0, self.sample_rate * 0.45);
        let s_hi = EngineAtomics::f32(&atomics.night_high_hz).clamp(s_lo + 200.0, self.sample_rate * 0.48);
        let s_ms = EngineAtomics::f32(&atomics.night_sweep_ms).clamp(25.0, 80.0);
        self.night_cw_mode = atomics.night_cw_mode.load(Ordering::Relaxed);
        self.night_cw_hz = s_hi;
        self.night_len = ((self.sample_rate * s_ms / 1000.0).round() as usize).clamp(512, TX_LUT_MAX_LEN);
        fill_log_chirp_lut(&mut self.night_lut[..self.night_len], self.sample_rate, s_lo, s_hi);

        self.sweep_low_hz = EngineAtomics::f32(&atomics.sweep_low_hz).clamp(20.0, 18_000.0);
        self.sweep_high_hz = EngineAtomics::f32(&atomics.sweep_high_hz).clamp(self.sweep_low_hz + 100.0, self.sample_rate * 0.47);
        let sweep_ms = EngineAtomics::f32(&atomics.sweep_dur_ms).clamp(250.0, 3000.0);
        self.sweep_total_samples = ((self.sample_rate * sweep_ms / 1000.0).round() as usize).max(2048);
        self.sweep_target = SweepChannelTarget::from_i32(atomics.sweep_target.load(Ordering::Relaxed));
        if !atomics.sweep_active.load(Ordering::Relaxed) {
            self.sweep_sample = 0;
            self.sweep_phase = 0.0;
        }
        if !atomics.certiapt_active.load(Ordering::Relaxed) {
            self.certiapt_prng = 0x9E37_79B9;
        }
    }

    #[inline]
    fn render_frame(&mut self, atomics: &EngineAtomics) -> (f32, f32) {
        if atomics.certiapt_active.load(Ordering::Relaxed) {
            let mut x = self.certiapt_prng;
            x ^= x << 13;
            x ^= x >> 17;
            x ^= x << 5;
            let r1 = ((x >> 8) as f32 / 8_388_608.0) - 1.0;
            x ^= x << 13;
            x ^= x >> 17;
            x ^= x << 5;
            self.certiapt_prng = x;
            let r2 = ((x >> 8) as f32 / 8_388_608.0) - 1.0;
            let g = if atomics.certiapt_stealth.load(Ordering::Relaxed) {
                self.gain.min(0.20)
            } else {
                self.gain.max(0.32)
            };
            let v = 0.5 * (r1 + r2) * g;
            return (v, v);
        }

        if atomics.sweep_active.load(Ordering::Relaxed) {
            let prog = (self.sweep_sample as f32 / self.sweep_total_samples.max(1) as f32).clamp(0.0, 1.0);
            let ratio = self.sweep_high_hz / self.sweep_low_hz.max(20.0);
            let inst_hz = self.sweep_low_hz * ratio.powf(prog);
            self.sweep_phase += 2.0 * PI * inst_hz / self.sample_rate;
            if self.sweep_phase >= 2.0 * PI {
                self.sweep_phase -= 2.0 * PI;
            }
            self.sweep_sample = (self.sweep_sample + 1) % self.sweep_total_samples.max(1);
            let v = self.sweep_phase.sin() * self.gain.max(0.28);
            return match self.sweep_target {
                SweepChannelTarget::DriverFL | SweepChannelTarget::DriverRL => (v, 0.0),
                SweepChannelTarget::DriverFR | SweepChannelTarget::DriverRR => (0.0, v),
                SweepChannelTarget::StereoLR => (v, v),
            };
        }

        if atomics.calib_active.load(Ordering::Relaxed) {
            let freq = EngineAtomics::f32(&atomics.calib_freq_bits).clamp(1000.0, self.sample_rate * 0.48);
            let dphi = 2.0 * PI * freq / self.sample_rate;
            let v = self.calib_phase.sin() * self.gain.max(0.35);
            self.calib_phase += dphi;
            if self.calib_phase >= 2.0 * PI {
                self.calib_phase -= 2.0 * PI;
            }
            return (v, v);
        }

        match self.mode {
            EngineMode::ChirpSonar => {
                let s = if self.chirp_cursor < self.chirp_len {
                    self.chirp_lut[self.chirp_cursor] * self.gain
                } else {
                    0.0
                };
                self.chirp_cursor += 1;
                if self.chirp_cursor >= self.chirp_pri {
                    self.chirp_cursor = 0;
                }
                (s, s)
            }
            EngineMode::DualDoppler => {
                let dphi_l = 2.0 * PI * self.doppler_left_hz / self.sample_rate;
                let dphi_r = 2.0 * PI * self.doppler_right_hz / self.sample_rate;
                let l = self.phase_l.sin() * self.gain;
                let r = self.phase_r.sin() * self.gain;
                self.phase_l += dphi_l;
                if self.phase_l >= 2.0 * PI {
                    self.phase_l -= 2.0 * PI;
                }
                self.phase_r += dphi_r;
                if self.phase_r >= 2.0 * PI {
                    self.phase_r -= 2.0 * PI;
                }
                (l, r)
            }
            EngineMode::NightMotion => {
                if self.night_cw_mode {
                    let dphi = 2.0 * PI * self.night_cw_hz / self.sample_rate;
                    let s = self.night_cw_phase.sin() * self.gain;
                    self.night_cw_phase += dphi;
                    if self.night_cw_phase >= 2.0 * PI {
                        self.night_cw_phase -= 2.0 * PI;
                    }
                    (s, s)
                } else {
                    let s = self.night_lut[self.night_cursor] * self.gain;
                    self.night_cursor = (self.night_cursor + 1) % self.night_len;
                    (s, s)
                }
            }
            EngineMode::AccelLab => (0.0, 0.0),
        }
    }
}

#[allow(dead_code)]
fn fill_log_chirp_lut(dst: &mut [f32], sample_rate: f32, f0: f32, f1: f32) {
    let n = dst.len();
    if n <= 1 {
        return;
    }
    let dur_s = n as f32 / sample_rate;
    let ratio = f1 / f0;
    let ln_ratio = ratio.ln();
    let denom = (n - 1) as f32;
    for (i, slot) in dst.iter_mut().enumerate() {
        let win = 0.5 * (1.0 - (2.0 * PI * i as f32 / denom).cos());
        let t = i as f32 / sample_rate;
        let phase = if (f1 - f0).abs() < 1.0 || ln_ratio.abs() < 1e-6 {
            2.0 * PI * f0 * t
        } else {
            let k = ratio.powf(t / dur_s);
            2.0 * PI * f0 * dur_s * (k - 1.0) / ln_ratio
        };
        *slot = phase.sin() * win;
    }
}

pub struct AcousticEngine {
    atomics: Arc<EngineAtomics>,
    telemetry: Arc<Mutex<TelemetrySnapshot>>,
    latest_trace: Arc<Mutex<EchoTrace48k>>,
    lab_state: Arc<Mutex<Workspace1LabSnapshot>>,
    accel_proc: Mutex<AccelLabProcessor>,
    worker_threads: Mutex<Vec<JoinHandle<()>>>,
}

impl AcousticEngine {
    pub fn new() -> Self {
        Self {
            atomics: Arc::new(EngineAtomics::new()),
            telemetry: Arc::new(Mutex::new(TelemetrySnapshot::default())),
            latest_trace: Arc::new(Mutex::new(EchoTrace48k::default())),
            lab_state: Arc::new(Mutex::new(Workspace1LabSnapshot::default())),
            accel_proc: Mutex::new(AccelLabProcessor::new()),
            worker_threads: Mutex::new(Vec::new()),
        }
    }

    pub fn set_output_gain(&self, output_gain: f32) {
        self.atomics
            .output_gain_bits
            .store(output_gain.clamp(0.02, 0.95).to_bits(), Ordering::Relaxed);
        self.atomics.bump_gen();
    }

    pub fn set_mode(&self, mode: EngineMode) {
        self.atomics.mode.store(mode as u8, Ordering::Relaxed);
        self.atomics.bump_gen();
        if let Ok(mut snap) = self.telemetry.lock() {
            snap.mode = mode;
        }
    }

    pub fn configure_chirp(
        &self,
        low_hz: f32,
        high_hz: f32,
        duration_ms: f32,
        interval_ms: f32,
        clutter_threshold: f32,
        echo_gain: f32,
    ) {
        self.atomics.chirp_low_hz.store(low_hz.to_bits(), Ordering::Relaxed);
        self.atomics.chirp_high_hz.store(high_hz.to_bits(), Ordering::Relaxed);
        self.atomics.chirp_dur_ms.store(duration_ms.to_bits(), Ordering::Relaxed);
        self.atomics.chirp_interval_ms.store(interval_ms.to_bits(), Ordering::Relaxed);
        self.atomics.clutter_threshold.store(clutter_threshold.to_bits(), Ordering::Relaxed);
        self.atomics.echo_gain.store(echo_gain.to_bits(), Ordering::Relaxed);
        self.atomics.bump_gen();
    }

    pub fn configure_doppler(&self, left_hz: f32, right_hz: f32, sensitivity: f32, display_rotation: i32) {
        self.atomics.doppler_left_hz.store(left_hz.to_bits(), Ordering::Relaxed);
        self.atomics.doppler_right_hz.store(right_hz.to_bits(), Ordering::Relaxed);
        self.atomics.doppler_sens.store(sensitivity.to_bits(), Ordering::Relaxed);
        self.atomics.display_rotation.store(display_rotation, Ordering::Relaxed);
        self.atomics.bump_gen();
    }

    pub fn configure_night_motion(&self, low_hz: f32, high_hz: f32, use_cw_mode: bool, sweep_ms: f32) {
        self.atomics.night_low_hz.store(low_hz.to_bits(), Ordering::Relaxed);
        self.atomics.night_high_hz.store(high_hz.to_bits(), Ordering::Relaxed);
        self.atomics.night_cw_mode.store(use_cw_mode, Ordering::Relaxed);
        self.atomics.night_sweep_ms.store(sweep_ms.to_bits(), Ordering::Relaxed);
        self.atomics.bump_gen();
    }

    pub fn configure_chirp_env(&self, use_deeproom_pulse: bool, ambient_temp_c: f32) {
        self.atomics.use_deeproom_pulse.store(use_deeproom_pulse, Ordering::Relaxed);
        self.atomics.ambient_temp_c_bits.store(ambient_temp_c.to_bits(), Ordering::Relaxed);
        self.atomics.bump_gen();
    }

    pub fn start_certiapt_sweep(&self, stealth_20pct: bool) -> bool {
        if !self.atomics.running.load(Ordering::Acquire) {
            return false;
        }
        self.atomics.certiapt_stealth.store(stealth_20pct, Ordering::Relaxed);
        self.atomics.certiapt_active.store(true, Ordering::Release);
        self.atomics.bump_gen();
        true
    }

    pub fn stop_certiapt_sweep(&self) {
        self.atomics.certiapt_active.store(false, Ordering::Release);
        self.atomics.bump_gen();
    }

    pub fn start_acoustic_sweep(&self, target: i32, low_hz: f32, high_hz: f32, dur_ms: f32) -> bool {
        if !self.atomics.running.load(Ordering::Acquire) {
            return false;
        }
        self.atomics.sweep_target.store(target, Ordering::Relaxed);
        self.atomics.sweep_low_hz.store(low_hz.to_bits(), Ordering::Relaxed);
        self.atomics.sweep_high_hz.store(high_hz.to_bits(), Ordering::Relaxed);
        self.atomics.sweep_dur_ms.store(dur_ms.to_bits(), Ordering::Relaxed);
        self.atomics.sweep_active.store(true, Ordering::Release);
        self.atomics.bump_gen();
        true
    }

    pub fn poll_workspace1_lab(
        &self,
        out_scalars: &mut [f32],
        out_frc_db: &mut [f32],
        out_driver_db: &mut [f32],
        out_deeproom: &mut [f32],
        out_elf: &mut [f32],
    ) -> i32 {
        let Ok(lab) = self.lab_state.lock() else {
            return 0;
        };
        if out_scalars.len() >= 24 {
            out_scalars[0] = lab.acoustics.rt60_sec;
            out_scalars[1] = lab.acoustics.c50_db;
            out_scalars[2] = lab.acoustics.c80_db;
            out_scalars[3] = lab.acoustics.decay_r2;
            out_scalars[4] = lab.interference.hum_50hz_db;
            out_scalars[5] = lab.interference.hum_60hz_db;
            out_scalars[6] = if lab.interference.hum_detected { 1.0 } else { 0.0 };
            out_scalars[7] = lab.interference.coil_whine_hz;
            out_scalars[8] = lab.interference.coil_whine_snr_db;
            out_scalars[9] = if lab.interference.coil_whine_detected { 1.0 } else { 0.0 };
            out_scalars[10] = lab.interference.howl_notch_hz;
            out_scalars[11] = lab.interference.howl_notch_prominence_db;
            out_scalars[12] = lab.interference.pitch_hz;
            out_scalars[13] = lab.interference.pitch_confidence;
            out_scalars[14] = lab.frc.rolloff_hz;
            out_scalars[15] = lab.frc.ambient_noise_dbfs;
            out_scalars[16] = lab.frc.mic_drift_db;
            out_scalars[17] = lab.frc.wasserstein_eps;
            out_scalars[18] = lab.frc.psi_gap;
            out_scalars[19] = lab.frc.certified_lower_bound;
            out_scalars[20] = if lab.certiapt_active { 1.0 } else { 0.0 };
            out_scalars[21] = lab.frc.progress;
            out_scalars[22] = lab.driver_sweep.thd_rattle_ratio;
            out_scalars[23] = if lab.sweep_active { 1.0 } else { 0.0 };
        }
        if out_frc_db.len() >= FRC_BANDS {
            out_frc_db[..FRC_BANDS].copy_from_slice(&lab.frc.mag_db);
        }
        if out_driver_db.len() >= FRC_BANDS {
            out_driver_db[..FRC_BANDS].copy_from_slice(&lab.driver_sweep.band_db);
        }
        if out_deeproom.len() >= DEEPROOM_SPEC_LEN {
            out_deeproom[..DEEPROOM_SPEC_LEN].copy_from_slice(&lab.deeproom_spec);
        }
        if out_elf.len() >= ELF_SPEC_LEN {
            out_elf[..ELF_SPEC_LEN].copy_from_slice(&lab.elf_spec);
        }
        24
    }

    pub fn export_room_ir_wav(&self, sample_rate_hz: u32) -> Vec<u8> {
        let ir = if let Ok(trace) = self.latest_trace.lock() {
            trace.ir_48k.clone()
        } else {
            vec![0.0; TRACE_48K_LEN]
        };
        crate::acoustics::encode_wav_pcm16(&ir, sample_rate_hz)
    }

    pub fn probe_hardware_capabilities(&self) -> [i32; 9] {
        #[cfg(target_os = "android")]
        let caps = android_audio::probe_hardware_capabilities();
        #[cfg(not(target_os = "android"))]
        let caps = [1, 0, 0, 0, 0, 0, 0, 192, 48_000];
        if let Ok(mut lab) = self.lab_state.lock() {
            lab.hw_caps = caps;
        }
        caps
    }

    pub fn start_calibration(&self) -> bool {
        if !self.atomics.running.load(Ordering::Acquire) {
            return false;
        }
        self.atomics
            .calib_freq_bits
            .store(CALIBRATION_FREQS_HZ[0].to_bits(), Ordering::Relaxed);
        self.atomics.calib_active.store(true, Ordering::Release);
        self.atomics.bump_gen();
        true
    }

    pub fn stop_calibration(&self) {
        self.atomics.calib_active.store(false, Ordering::Release);
        self.atomics.bump_gen();
    }

    pub fn push_accelerometer_samples(&self, xyz_interleaved: &[f32], sample_rate_hz: f32) {
        if let Ok(mut accel) = self.accel_proc.lock() {
            accel.push_xyz(xyz_interleaved, sample_rate_hz);
            let latest = accel.latest.clone();
            if let Ok(mut snap) = self.telemetry.lock() {
                snap.accel = latest;
            }
        }
    }

    pub fn poll_telemetry(&self, out: &mut [f32]) -> usize {
        if let Ok(snap) = self.telemetry.lock() {
            snap.pack_into(out)
        } else {
            0
        }
    }

    pub fn copy_latest_chirp_trace_48k(&self, out_ir: &mut [f32], out_raw_rx: &mut [f32]) -> i32 {
        if out_ir.len() < TRACE_48K_LEN || out_raw_rx.len() < TRACE_48K_LEN {
            return -1;
        }
        if let Ok(trace) = self.latest_trace.lock() {
            out_ir[..TRACE_48K_LEN].copy_from_slice(&trace.ir_48k[..TRACE_48K_LEN]);
            out_raw_rx[..TRACE_48K_LEN].copy_from_slice(&trace.raw_rx_48k[..TRACE_48K_LEN]);
            trace.pulse_seq as i32
        } else {
            -1
        }
    }

    #[cfg(target_os = "android")]
    pub fn start(&self, mode: EngineMode, sample_rate_hz: i32, output_gain: f32) -> bool {
        self.stop();

        let rate = sample_rate_hz.clamp(16_000, 96_000);
        self.atomics.mode.store(mode as u8, Ordering::Relaxed);
        self.atomics.sample_rate_hz.store(rate, Ordering::Relaxed);
        self.atomics.output_gain_bits.store(output_gain.clamp(0.02, 0.95).to_bits(), Ordering::Relaxed);
        self.atomics.input_xruns.store(0, Ordering::Relaxed);
        self.atomics.output_xruns.store(0, Ordering::Relaxed);
        self.atomics.calib_active.store(false, Ordering::Relaxed);
        self.atomics.running.store(true, Ordering::Release);
        self.atomics.bump_gen();

        let (producer, consumer) = rtrb::RingBuffer::<f32>::new(RING_BUFFER_FRAMES);
        let (ready_tx, ready_rx) = std::sync::mpsc::sync_channel::<bool>(1);

        let atomics_audio = Arc::clone(&self.atomics);
        let audio_handle = std::thread::Builder::new()
            .name("echosense-audio".to_string())
            .spawn(move || {
                android_audio::run_audio_supervisor(atomics_audio, producer, rate, ready_tx);
            });

        let audio_handle = match audio_handle {
            Ok(h) => h,
            Err(e) => {
                log::error!("Failed to spawn echosense-audio thread: {e}");
                self.atomics.running.store(false, Ordering::Release);
                return false;
            }
        };

        let streams_ok = ready_rx.recv_timeout(Duration::from_secs(3)).unwrap_or(false);
        if !streams_ok {
            self.atomics.running.store(false, Ordering::Release);
            let _ = audio_handle.join();
            return false;
        }
        if let Ok(mut snap) = self.telemetry.lock() {
            populate_hw_stats(&self.atomics, &mut snap);
            snap.mode = mode;
        }

        let atomics_dsp = Arc::clone(&self.atomics);
        let telemetry_dsp = Arc::clone(&self.telemetry);
        let trace_dsp = Arc::clone(&self.latest_trace);
        let lab_dsp = Arc::clone(&self.lab_state);
        let dsp_handle = std::thread::Builder::new()
            .name("echosense-dsp".to_string())
            .spawn(move || {
                run_dsp_worker(atomics_dsp, telemetry_dsp, trace_dsp, lab_dsp, consumer);
            });

        match dsp_handle {
            Ok(h) => {
                if let Ok(mut threads) = self.worker_threads.lock() {
                    threads.push(audio_handle);
                    threads.push(h);
                }
                true
            }
            Err(e) => {
                log::error!("Failed to spawn echosense-dsp thread: {e}");
                self.atomics.running.store(false, Ordering::Release);
                let _ = audio_handle.join();
                false
            }
        }
    }

    #[cfg(not(target_os = "android"))]
    pub fn start(&self, mode: EngineMode, sample_rate_hz: i32, output_gain: f32) -> bool {
        self.atomics.mode.store(mode as u8, Ordering::Relaxed);
        self.atomics.sample_rate_hz.store(sample_rate_hz, Ordering::Relaxed);
        self.atomics.output_gain_bits.store(output_gain.to_bits(), Ordering::Relaxed);
        self.atomics.running.store(true, Ordering::Release);
        self.atomics.bump_gen();
        true
    }

    pub fn stop(&self) {
        self.atomics.running.store(false, Ordering::Release);
        self.atomics.calib_active.store(false, Ordering::Release);
        self.atomics.certiapt_active.store(false, Ordering::Release);
        self.atomics.sweep_active.store(false, Ordering::Release);
        let handles: Vec<JoinHandle<()>> = if let Ok(mut threads) = self.worker_threads.lock() {
            threads.drain(..).collect()
        } else {
            Vec::new()
        };
        for h in handles {
            let _ = h.join();
        }
        if let Ok(mut snap) = self.telemetry.lock() {
            snap.running = false;
            snap.calib_active = false;
        }
        if let Ok(mut lab) = self.lab_state.lock() {
            lab.certiapt_active = false;
            lab.sweep_active = false;
        }
    }
}

#[allow(dead_code)]
fn run_dsp_worker(
    atomics: Arc<EngineAtomics>,
    telemetry: Arc<Mutex<TelemetrySnapshot>>,
    latest_trace: Arc<Mutex<EchoTrace48k>>,
    lab_state: Arc<Mutex<Workspace1LabSnapshot>>,
    mut consumer: rtrb::Consumer<f32>,
) {
    let mut fs = (atomics.sample_rate_hz.load(Ordering::Relaxed) as f32).max(8000.0);
    let mut chirp_proc = ChirpSonarProcessor::new(fs);
    let mut doppler_proc = DualToneDopplerProcessor::new(fs);
    let mut night_proc = NightMotionProcessor::new(fs);
    let mut calib_sweep = CalibrationSweep::new(fs);
    let mut certi_prof = CertiAptProfiler::new(fs);

    let mut batch: Vec<f32> = Vec::with_capacity(2048);
    let mut chirp_rx_buf: Vec<f32> = Vec::with_capacity(CHIRP_FFT_SIZE * 2);
    let mut sweep_rx_buf: Vec<f32> = Vec::with_capacity(16384);
    let mut interference_ring: Vec<f32> = Vec::with_capacity(4096);

    let mut seen_gen = 0u32;
    let mut was_calib = false;
    let mut was_certi = false;
    let mut was_sweep = false;
    let mut sweep_target_samples = 48_000usize;
    let mut calib_settle_samples = 0usize;
    let mut last_calib_step = usize::MAX;
    let mut pulse_seq = 0u32;

    while atomics.running.load(Ordering::Acquire) {
        let gen = atomics.config_gen.load(Ordering::Acquire);
        if gen != seen_gen {
            seen_gen = gen;
            fs = (atomics.sample_rate_hz.load(Ordering::Relaxed) as f32).max(8000.0);
            chirp_proc.configure(
                fs,
                EngineAtomics::f32(&atomics.chirp_low_hz),
                EngineAtomics::f32(&atomics.chirp_high_hz),
                EngineAtomics::f32(&atomics.chirp_dur_ms),
                EngineAtomics::f32(&atomics.chirp_interval_ms),
                EngineAtomics::f32(&atomics.clutter_threshold),
                EngineAtomics::f32(&atomics.echo_gain),
            );
            chirp_proc.set_environment(
                atomics.use_deeproom_pulse.load(Ordering::Relaxed),
                EngineAtomics::f32(&atomics.ambient_temp_c_bits),
            );
            doppler_proc.configure(
                fs,
                EngineAtomics::f32(&atomics.doppler_left_hz),
                EngineAtomics::f32(&atomics.doppler_right_hz),
                EngineAtomics::f32(&atomics.doppler_sens),
                atomics.display_rotation.load(Ordering::Relaxed),
            );
            night_proc.configure(
                fs,
                EngineAtomics::f32(&atomics.night_low_hz),
                EngineAtomics::f32(&atomics.night_high_hz),
                atomics.night_cw_mode.load(Ordering::Relaxed),
                EngineAtomics::f32(&atomics.night_sweep_ms),
            );
        }

        batch.clear();
        while batch.len() < 2048 {
            match consumer.pop() {
                Ok(s) => batch.push(s),
                Err(_) => break,
            }
        }

        if batch.is_empty() {
            std::thread::sleep(Duration::from_millis(2));
            continue;
        }

        interference_ring.extend_from_slice(&batch);
        if interference_ring.len() > 4096 {
            let drain = interference_ring.len() - 4096;
            interference_ring.drain(..drain);
        }
        if interference_ring.len() >= 4096 {
            let inf = analyze_interference_spectrum(&interference_ring, fs);
            if let Ok(mut lab) = lab_state.lock() {
                lab.interference = inf;
            }
        }

        let certi_now = atomics.certiapt_active.load(Ordering::Acquire);
        if certi_now && !was_certi {
            certi_prof.start(fs, atomics.certiapt_stealth.load(Ordering::Relaxed), 3.0);
        } else if !certi_now && was_certi {
            certi_prof.stop();
        }
        was_certi = certi_now;
        if certi_now {
            let finished = certi_prof.push_rx(&batch, None);
            if finished {
                atomics.certiapt_active.store(false, Ordering::Release);
                was_certi = false;
            }
            if let Ok(mut lab) = lab_state.lock() {
                lab.certiapt_active = !finished;
                lab.frc = certi_prof.profile.clone();
            }
            continue;
        }

        let sweep_now = atomics.sweep_active.load(Ordering::Acquire);
        if sweep_now && !was_sweep {
            sweep_rx_buf.clear();
            let dur_ms = EngineAtomics::f32(&atomics.sweep_dur_ms).clamp(250.0, 3000.0);
            sweep_target_samples = ((fs * dur_ms / 1000.0).round() as usize).clamp(4096, 131_072);
        }
        was_sweep = sweep_now;
        if sweep_now {
            sweep_rx_buf.extend_from_slice(&batch);
            let done = sweep_rx_buf.len() >= sweep_target_samples;
            if done {
                let target = SweepChannelTarget::from_i32(atomics.sweep_target.load(Ordering::Relaxed));
                let lo = EngineAtomics::f32(&atomics.sweep_low_hz);
                let hi = EngineAtomics::f32(&atomics.sweep_high_hz);
                let res = analyze_driver_sweep(&sweep_rx_buf, fs, lo, hi, target);
                atomics.sweep_active.store(false, Ordering::Release);
                was_sweep = false;
                if let Ok(mut lab) = lab_state.lock() {
                    lab.driver_sweep = res;
                    lab.sweep_active = false;
                    lab.sweep_progress = 1.0;
                }
            } else if let Ok(mut lab) = lab_state.lock() {
                lab.sweep_active = true;
                lab.sweep_progress = (sweep_rx_buf.len() as f32 / sweep_target_samples.max(1) as f32).clamp(0.0, 1.0);
            }
            continue;
        }

        let calib_now = atomics.calib_active.load(Ordering::Acquire);
        if calib_now && !was_calib {
            calib_sweep.start(fs);
            last_calib_step = 0;
            calib_settle_samples = (fs * 0.05) as usize;
            atomics
                .calib_freq_bits
                .store(CALIBRATION_FREQS_HZ[0].to_bits(), Ordering::Relaxed);
        } else if !calib_now && was_calib {
            calib_sweep.stop();
        }
        was_calib = calib_now;

        let mode = EngineMode::from_i32(atomics.mode.load(Ordering::Relaxed) as i32);

        if calib_now {
            let mut idx = 0usize;
            if calib_settle_samples > 0 {
                let skip = calib_settle_samples.min(batch.len());
                calib_settle_samples -= skip;
                idx = skip;
            }
            if idx < batch.len() {
                let finished = calib_sweep.push_rx(&batch[idx..]);
                if calib_sweep.step_index != last_calib_step && !finished {
                    last_calib_step = calib_sweep.step_index;
                    calib_settle_samples = (fs * 0.05) as usize;
                    atomics
                        .calib_freq_bits
                        .store(calib_sweep.current_freq_hz().to_bits(), Ordering::Relaxed);
                }
                if finished {
                    atomics.calib_active.store(false, Ordering::Release);
                    was_calib = false;
                }
                if let Ok(mut snap) = telemetry.lock() {
                    snap.running = true;
                    snap.calib_active = !finished;
                    snap.calib_progress = if finished { 1.0 } else { calib_sweep.progress() };
                    snap.calib_result = calib_sweep.result.clone();
                }
            }
            continue;
        }

        match mode {
            EngineMode::ChirpSonar => {
                chirp_rx_buf.extend_from_slice(&batch);
                while chirp_rx_buf.len() >= CHIRP_FFT_SIZE {
                    let out = chirp_proc.process_window(&chirp_rx_buf[..CHIRP_FFT_SIZE]);
                    let pri = chirp_proc.pri_samples();
                    let drift = out.direct_idx as isize - 512;
                    let advance = if drift.abs() > 160 && out.direct_snr_db > 6.0 {
                        (pri as isize + drift).clamp(pri as isize / 2, (pri * 3 / 2) as isize) as usize
                    } else {
                        pri
                    };
                    chirp_rx_buf.drain(..advance.min(chirp_rx_buf.len()));
                    pulse_seq = pulse_seq.wrapping_add(1);

                    let ir_ref = chirp_proc.latest_ir_48k();
                    let acoustics = analyze_room_ir(ir_ref, fs);
                    if let Ok(mut trace) = latest_trace.lock() {
                        trace.pulse_seq = pulse_seq;
                        trace.ir_48k.copy_from_slice(ir_ref);
                        trace.raw_rx_48k.copy_from_slice(chirp_proc.latest_rx_48k());
                    }
                    if let Ok(mut lab) = lab_state.lock() {
                        lab.acoustics = acoustics;
                        lab.deeproom_spec.copy_from_slice(&out.deeproom_spec);
                        lab.elf_spec.copy_from_slice(&out.elf_spec);
                    }

                    if let Ok(mut snap) = telemetry.lock() {
                        populate_hw_stats(&atomics, &mut snap);
                        snap.mode = EngineMode::ChirpSonar;
                        snap.chirp = out;
                        snap.pulse_seq = pulse_seq;
                    }
                }
            }
            EngineMode::DualDoppler => {
                chirp_rx_buf.clear();
                doppler_proc.push_rx_samples(&batch);
                pulse_seq = pulse_seq.wrapping_add(1);
                if let Ok(mut snap) = telemetry.lock() {
                    populate_hw_stats(&atomics, &mut snap);
                    snap.mode = EngineMode::DualDoppler;
                    snap.doppler = doppler_proc.latest.clone();
                    snap.pulse_seq = pulse_seq;
                }
            }
            EngineMode::NightMotion => {
                chirp_rx_buf.clear();
                night_proc.push_rx_samples(&batch);
                pulse_seq = pulse_seq.wrapping_add(1);
                if let Ok(mut snap) = telemetry.lock() {
                    populate_hw_stats(&atomics, &mut snap);
                    snap.mode = EngineMode::NightMotion;
                    snap.night_motion = night_proc.latest.clone();
                    snap.pulse_seq = pulse_seq;
                }
            }
            EngineMode::AccelLab => {
                chirp_rx_buf.clear();
            }
        }
    }
}

#[allow(dead_code)]
fn populate_hw_stats(atomics: &EngineAtomics, snap: &mut TelemetrySnapshot) {
    snap.running = atomics.running.load(Ordering::Relaxed);
    snap.sample_rate_hz = atomics.sample_rate_hz.load(Ordering::Relaxed);
    snap.exclusive_sharing = atomics.exclusive_sharing.load(Ordering::Relaxed);
    snap.audio_api_code = atomics.audio_api_code.load(Ordering::Relaxed);
    snap.frames_per_burst = atomics.frames_per_burst.load(Ordering::Relaxed);
    snap.input_xruns = atomics.input_xruns.load(Ordering::Relaxed);
    snap.output_xruns = atomics.output_xruns.load(Ordering::Relaxed);
}

#[cfg(target_os = "android")]
mod android_audio {
    use super::{EngineAtomics, TxSynthesizer};
    use oboe::{
        AudioApi, AudioInputCallback, AudioInputStreamSafe, AudioOutputCallback,
        AudioOutputStreamSafe, AudioStream, AudioStreamBase, AudioStreamBuilder,
        AudioStreamSafe, ContentType, DataCallbackResult, Error as OboeError, InputPreset,
        Mono, PerformanceMode, SharingMode, Stereo, Usage,
    };
    use std::sync::atomic::Ordering;
    use std::sync::mpsc::SyncSender;
    use std::sync::Arc;
    use std::time::Duration;

    struct RtInputCallback {
        producer: rtrb::Producer<f32>,
        atomics: Arc<EngineAtomics>,
    }

    impl AudioInputCallback for RtInputCallback {
        type FrameType = (f32, Mono);

        fn on_audio_ready(
            &mut self,
            audio_stream: &mut dyn AudioInputStreamSafe,
            audio_data: &[f32],
        ) -> DataCallbackResult {
            for &sample in audio_data {
                if self.producer.push(sample).is_err() {
                    break;
                }
            }
            if let Ok(xruns) = audio_stream.get_xrun_count() {
                self.atomics.input_xruns.store(xruns, Ordering::Relaxed);
            }
            if self.atomics.running.load(Ordering::Relaxed) {
                DataCallbackResult::Continue
            } else {
                DataCallbackResult::Stop
            }
        }

        fn on_error_before_close(&mut self, _stream: &mut dyn AudioInputStreamSafe, error: OboeError) {
            log::warn!("Oboe input error before close: {:?}", error);
        }
    }

    struct RtOutputCallback {
        synth: TxSynthesizer,
        atomics: Arc<EngineAtomics>,
    }

    impl AudioOutputCallback for RtOutputCallback {
        type FrameType = (f32, Stereo);

        fn on_audio_ready(
            &mut self,
            audio_stream: &mut dyn AudioOutputStreamSafe,
            audio_data: &mut [(f32, f32)],
        ) -> DataCallbackResult {
            self.synth.sync_from_atomics(&self.atomics);
            for frame in audio_data.iter_mut() {
                *frame = self.synth.render_frame(&self.atomics);
            }
            if let Ok(xruns) = audio_stream.get_xrun_count() {
                self.atomics.output_xruns.store(xruns, Ordering::Relaxed);
            }
            if self.atomics.running.load(Ordering::Relaxed) {
                DataCallbackResult::Continue
            } else {
                DataCallbackResult::Stop
            }
        }

        fn on_error_before_close(&mut self, _stream: &mut dyn AudioOutputStreamSafe, error: OboeError) {
            log::warn!("Oboe output error before close: {:?}", error);
        }
    }

    fn probe_input_config(rate: i32) -> (AudioApi, SharingMode, InputPreset) {
        let attempts = [
            (AudioApi::AAudio, SharingMode::Exclusive, InputPreset::Unprocessed),
            (AudioApi::AAudio, SharingMode::Shared, InputPreset::Unprocessed),
            (AudioApi::Unspecified, SharingMode::Shared, InputPreset::Unprocessed),
            (AudioApi::Unspecified, SharingMode::Shared, InputPreset::VoiceRecognition),
        ];

        for &(api, sharing, preset) in &attempts {
            if let Ok(mut stream) = AudioStreamBuilder::default()
                .set_input()
                .set_audio_api(api)
                .set_performance_mode(PerformanceMode::LowLatency)
                .set_sharing_mode(sharing)
                .set_input_preset(preset)
                .set_sample_rate(rate)
                .set_f32()
                .set_mono()
                .open_stream()
            {
                let granted_sharing = stream.get_sharing_mode();
                let granted_api = AudioStreamSafe::get_audio_api(&stream);
                let _ = stream.close();
                std::thread::sleep(Duration::from_millis(15));
                if sharing == SharingMode::Exclusive && granted_sharing != SharingMode::Exclusive {
                    continue;
                }
                return (granted_api, granted_sharing, preset);
            }
        }
        (AudioApi::Unspecified, SharingMode::Shared, InputPreset::VoiceRecognition)
    }

    pub fn probe_hardware_capabilities() -> [i32; 9] {
        let mut caps = [0i32; 9];
        for (slot, rate) in [48_000i32, 96_000, 192_000].iter().enumerate() {
            let in_ok = AudioStreamBuilder::default()
                .set_input()
                .set_audio_api(AudioApi::AAudio)
                .set_performance_mode(PerformanceMode::LowLatency)
                .set_input_preset(InputPreset::Unprocessed)
                .set_sample_rate(*rate)
                .set_f32()
                .set_mono()
                .open_stream()
                .map(|mut s| {
                    let ok = s.get_sample_rate() == *rate;
                    if slot == 0 {
                        caps[6] = if AudioStreamSafe::get_audio_api(&s) == AudioApi::AAudio { 1 } else { 0 };
                        caps[7] = s.get_frames_per_burst();
                        caps[8] = s.get_sample_rate();
                        caps[3] = if s.get_sharing_mode() == SharingMode::Exclusive { 1 } else { 0 };
                    }
                    let _ = s.close();
                    ok
                })
                .unwrap_or(false);
            let out_ok = AudioStreamBuilder::default()
                .set_output()
                .set_audio_api(AudioApi::AAudio)
                .set_performance_mode(PerformanceMode::LowLatency)
                .set_sample_rate(*rate)
                .set_f32()
                .set_stereo()
                .open_stream()
                .map(|mut s| {
                    let ok = s.get_sample_rate() == *rate;
                    if slot == 0 && s.get_sharing_mode() == SharingMode::Exclusive {
                        caps[4] = 1;
                    }
                    let _ = s.close();
                    ok
                })
                .unwrap_or(false);
            caps[slot] = if in_ok && out_ok { 1 } else { 0 };
        }
        caps[5] = AudioStreamBuilder::default()
            .set_input()
            .set_audio_api(AudioApi::AAudio)
            .set_sample_rate(48_000)
            .set_f32()
            .set_stereo()
            .open_stream()
            .map(|mut s| {
                let is_stereo = matches!(s.get_channel_count(), oboe::ChannelCount::Stereo);
                let _ = s.close();
                is_stereo
            })
            .map(|b| if b { 1 } else { 0 })
            .unwrap_or(0);
        caps
    }

    pub fn run_audio_supervisor(
        atomics: Arc<EngineAtomics>,
        producer: rtrb::Producer<f32>,
        rate: i32,
        ready_tx: SyncSender<bool>,
    ) {
        let (api_in, sharing_in, preset_in) = probe_input_config(rate);

        let mut input_stream = match AudioStreamBuilder::default()
            .set_input()
            .set_audio_api(api_in)
            .set_performance_mode(PerformanceMode::LowLatency)
            .set_sharing_mode(sharing_in)
            .set_input_preset(preset_in)
            .set_sample_rate(rate)
            .set_f32()
            .set_mono()
            .set_callback(RtInputCallback {
                producer,
                atomics: Arc::clone(&atomics),
            })
            .open_stream()
        {
            Ok(s) => s,
            Err(e) => {
                log::error!("Failed to open Oboe input stream: {:?}", e);
                let _ = ready_tx.send(false);
                return;
            }
        };

        let actual_rate = input_stream.get_sample_rate().max(16_000);
        atomics.sample_rate_hz.store(actual_rate, Ordering::Relaxed);
        atomics
            .exclusive_sharing
            .store(input_stream.get_sharing_mode() == SharingMode::Exclusive, Ordering::Relaxed);
        atomics.frames_per_burst.store(input_stream.get_frames_per_burst(), Ordering::Relaxed);
        let api_code = match AudioStreamSafe::get_audio_api(&input_stream) {
            AudioApi::AAudio => 2,
            AudioApi::OpenSLES => 1,
            _ => 0,
        };
        atomics.audio_api_code.store(api_code, Ordering::Relaxed);
        atomics.bump_gen();

        let exclusive_out_ok = AudioStreamBuilder::default()
            .set_output()
            .set_audio_api(AudioApi::AAudio)
            .set_performance_mode(PerformanceMode::LowLatency)
            .set_sharing_mode(SharingMode::Exclusive)
            .set_sample_rate(actual_rate)
            .set_f32()
            .set_stereo()
            .set_usage(Usage::Media)
            .set_content_type(ContentType::Sonification)
            .open_stream()
            .map(|mut s| {
                let is_excl = s.get_sharing_mode() == SharingMode::Exclusive;
                let _ = s.close();
                is_excl
            })
            .unwrap_or(false);

        let sharing_out = if exclusive_out_ok {
            SharingMode::Exclusive
        } else {
            SharingMode::Shared
        };

        let mut output_stream = match AudioStreamBuilder::default()
            .set_output()
            .set_audio_api(AudioApi::AAudio)
            .set_performance_mode(PerformanceMode::LowLatency)
            .set_sharing_mode(sharing_out)
            .set_sample_rate(actual_rate)
            .set_f32()
            .set_stereo()
            .set_usage(Usage::Media)
            .set_content_type(ContentType::Sonification)
            .set_callback(RtOutputCallback {
                synth: TxSynthesizer::new(actual_rate as f32),
                atomics: Arc::clone(&atomics),
            })
            .open_stream()
        {
            Ok(s) => s,
            Err(e) => {
                log::error!("Failed to open Oboe output stream: {:?}", e);
                let _ = input_stream.close();
                let _ = ready_tx.send(false);
                return;
            }
        };

        if let Err(e) = output_stream.start() {
            log::error!("Failed to start Oboe output stream: {:?}", e);
            let _ = output_stream.close();
            let _ = input_stream.close();
            let _ = ready_tx.send(false);
            return;
        }

        if let Err(e) = input_stream.start() {
            log::error!("Failed to start Oboe input stream: {:?}", e);
            let _ = output_stream.stop();
            let _ = output_stream.close();
            let _ = input_stream.close();
            let _ = ready_tx.send(false);
            return;
        }

        let _ = ready_tx.send(true);

        while atomics.running.load(Ordering::Acquire) {
            std::thread::sleep(Duration::from_millis(20));
        }

        let _ = input_stream.stop();
        let _ = output_stream.stop();
        let _ = input_stream.close();
        let _ = output_stream.close();
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::doppler::DopplerGesture;
    use crate::dsp::{generate_log_chirp, reconstruct_slowed_speech, SPEED_OF_SOUND_MPS};

    #[test]
    fn test_chirp_sonar_detects_walls_and_filters_clutter() {
        let fs = 48_000.0;
        let mut proc = ChirpSonarProcessor::new(fs);
        proc.configure(fs, 15_000.0, 20_000.0, 10.0, 100.0, 0.15, 0.12);

        let chirp = generate_log_chirp(fs, 15_000.0, 20_000.0, 10.0);
        let mut rx = vec![0.0f32; CHIRP_FFT_SIZE];
        let direct_pos = 512usize;
        let lag_1 = ((2.0 * 1.25 * fs) / SPEED_OF_SOUND_MPS).round() as usize;
        let lag_2 = ((2.0 * 2.80 * fs) / SPEED_OF_SOUND_MPS).round() as usize;

        for (i, &s) in chirp.iter().enumerate() {
            rx[direct_pos + i] += 0.8 * s;
            rx[direct_pos + lag_1 + i] += 0.16 * s;
            rx[direct_pos + lag_2 + i] += 0.10 * s;
        }
        // Add small broadband noise
        for (i, sample) in rx.iter_mut().enumerate() {
            let pseudo = ((i as f32 * 0.137).sin() * 0.002) + ((i as f32 * 0.713).cos() * 0.002);
            *sample += pseudo;
        }

        let out = proc.process_window(&rx);
        assert!(out.direct_idx.abs_diff(direct_pos) <= 2, "direct_idx={}", out.direct_idx);
        assert!(out.direct_snr_db > 25.0, "snr={}", out.direct_snr_db);
        assert!((out.top_peaks[0].distance_m - 1.25).abs() < 0.08, "p0={:?}", out.top_peaks[0]);
        assert!((out.top_peaks[1].distance_m - 2.80).abs() < 0.08, "p1={:?}", out.top_peaks[1]);
        assert!(out.pdp_bins.iter().all(|&v| v == 0.0 || v >= 0.15));
    }

    #[test]
    fn test_calibration_detects_rolloff() {
        let fs = 48_000.0;
        let mut calib = CalibrationSweep::new(fs);
        calib.start(fs);
        let step_len = (fs * 0.20).round() as usize;
        let mut lcg: u32 = 0x1234_5678;

        for step in 0..CALIBRATION_STEP_COUNT {
            let freq = CALIBRATION_FREQS_HZ[step];
            let amp = if freq <= 17500.0 { 0.45 } else { 0.02 };
            let mut buf = Vec::with_capacity(step_len);
            for n in 0..step_len {
                let t = n as f32 / fs;
                lcg = lcg.wrapping_mul(1664525).wrapping_add(1013904223);
                let white = ((lcg >> 8) as f32 / 16_777_216.0 - 0.5) * 0.015;
                buf.push(amp * (2.0 * PI * freq * t).sin() + white);
            }
            calib.push_rx(&buf);
        }

        assert!(
            calib.result.rolloff_hz >= 17000.0 && calib.result.rolloff_hz <= 18500.0,
            "rolloff_hz={:?}, snrs={:?}",
            calib.result.rolloff_hz,
            calib.result.snr_db
        );
        assert!(calib.result.recommended_doppler_right_hz < 19000.0);
    }

    #[test]
    fn test_doppler_swipe_and_rotation_remap() {
        let fs = 48_000.0;
        let mut proc = DualToneDopplerProcessor::new(fs);
        proc.configure(fs, 18_500.0, 19_800.0, 1.4, 0);

        let block = 1024;
        // 1. Quiet calibration baseline (0.3s) + loud 400 Hz music + continuous L/R carriers
        for b in 0..15 {
            let mut rx = vec![0.0f32; block];
            for i in 0..block {
                let t = ((b * block + i) as f32) / fs;
                rx[i] = 0.05 * (2.0 * PI * 400.0 * t).sin()
                    + 0.02 * (2.0 * PI * 18_500.0 * t).sin()
                    + 0.02 * (2.0 * PI * 19_800.0 * t).sin();
            }
            proc.push_rx_samples(&rx);
        }

        // 2. Simulate hand swiping L -> R (left sideband surge first, then right positive Doppler surge)
        let mut saw_right_swipe = false;
        for b in 15..35 {
            let mut rx = vec![0.0f32; block];
            for i in 0..block {
                let t = ((b * block + i) as f32) / fs;
                let music = 0.05 * (2.0 * PI * 400.0 * t).sin()
                    + 0.02 * (2.0 * PI * 18_500.0 * t).sin()
                    + 0.02 * (2.0 * PI * 19_800.0 * t).sin();
                let left_doppler = if b < 21 {
                    0.06 * (2.0 * PI * (18_500.0 - 120.0) * t).sin()
                } else {
                    0.0
                };
                let right_doppler = if b >= 19 && b < 27 {
                    0.06 * (2.0 * PI * (19_800.0 + 130.0) * t).sin()
                } else {
                    0.0
                };
                rx[i] = music + left_doppler + right_doppler;
            }
            proc.push_rx_samples(&rx);
            if proc.latest.event == DopplerGesture::SwipeRight {
                saw_right_swipe = true;
            }
        }
        assert!(saw_right_swipe, "Expected SwipeRight, got {:?}", proc.latest.event);
    }

    #[test]
    fn test_night_motion_and_burst_detection() {
        let fs = 48_000.0;
        let mut proc = NightMotionProcessor::new(fs);
        proc.configure(fs, 18_000.0, 20_000.0, false, 40.0);

        let sweep = generate_log_chirp(fs, 18_000.0, 20_000.0, 40.0);
        let sweep_n = sweep.len();
        let lag_wall = ((2.0 * 1.15 * fs) / SPEED_OF_SOUND_MPS).round() as usize;
        let lag_body = ((2.0 * 0.72 * fs) / SPEED_OF_SOUND_MPS).round() as usize;

        // 1. Static quiet baseline (3 seconds) -> zero motion spikes.
        for _ in 0..75 {
            let mut rx = vec![0.0f32; sweep_n];
            for i in 0..sweep_n {
                rx[i] += 0.7 * sweep[i];
                if i >= lag_wall {
                    rx[i] += 0.22 * sweep[i - lag_wall];
                }
            }
            proc.push_rx_samples(&rx);
        }

        // 2. Gross positional displacement + audible room sound burst (1 kHz transient).
        let mut saw_motion_spike = false;
        let mut saw_burst = false;
        for m in 0..60 {
            let mut rx = vec![0.0f32; sweep_n];
            let shift = ((m as f32 * 0.4).sin() * 14.0).round() as isize;
            for i in 0..sweep_n {
                rx[i] += 0.7 * sweep[i];
                if i >= lag_wall {
                    rx[i] += 0.22 * sweep[i - lag_wall];
                }
                let idx = i as isize - lag_body as isize - shift;
                if idx >= 0 && (idx as usize) < sweep_n {
                    rx[i] += 0.28 * sweep[idx as usize];
                }
                if m >= 12 && m < 18 {
                    let t = i as f32 / fs;
                    rx[i] += 0.25 * (2.0 * PI * 900.0 * t).sin();
                }
            }
            proc.push_rx_samples(&rx);
            if proc.latest.gross_motion_spike {
                saw_motion_spike = true;
            }
            if proc.latest.nocturnal_burst_count >= 1 {
                saw_burst = true;
            }
        }

        assert!(saw_motion_spike || proc.latest.motion_event_count >= 1);
        assert!(saw_burst, "Expected audible transient burst count >= 1");
    }

    #[test]
    fn test_deeproom_28x5_and_elf_12x48_spectrograms() {
        let fs = 48_000.0;
        let mut proc = ChirpSonarProcessor::new(fs);
        proc.set_environment(true, 24.0);
        assert!((proc.speed_of_sound - 345.844).abs() < 0.05);
        let pulse = proc.chirp_waveform().to_vec();
        let lag = ((2.0 * 1.10 * fs) / proc.speed_of_sound).round() as usize;
        let mut rx = vec![0.0f32; CHIRP_FFT_SIZE];
        for (i, &c) in pulse.iter().enumerate() {
            rx[512 + i] += c;
            rx[512 + lag + i] += 0.45 * c;
        }
        let out = proc.process_window(&rx);
        assert!(out.deeproom_spec.iter().any(|&v| v > 0.1));
        assert!(out.elf_spec.iter().any(|&v| v > 0.2));
    }

    #[test]
    fn test_slowed_speech_reconstruction() {
        let accel_fs = 400.0f32;
        let speed_factor = 20.0f32;
        // A 500 Hz audio tone slowed 20x plays at 25 Hz on the accelerometer.
        let n = 800; // 2 seconds at 400 Hz
        let mut xyz = Vec::with_capacity(n * 3);
        for i in 0..n {
            let t = i as f32 / accel_fs;
            let vib = 0.05 * (2.0 * PI * 25.0 * t).sin();
            xyz.push(0.1);
            xyz.push(-0.2);
            xyz.push(9.81 + vib);
        }
        let restored = reconstruct_slowed_speech(&xyz, accel_fs, speed_factor, 16_000);
        // 2 s at 20x speed = 0.1 s -> ~1600 output samples at 16 kHz.
        assert!(restored.len() > 1400 && restored.len() < 1700, "len={}", restored.len());
        let peak = restored.iter().fold(0.0f32, |m, &v| m.max(v.abs()));
        assert!(peak > 0.5 && peak <= 1.0, "peak={}", peak);
    }

    #[test]
    fn test_chirp_48khz_trace_capture() {
        let fs = 48_000.0;
        let mut proc = ChirpSonarProcessor::new(fs);
        let chirp = proc.chirp_waveform().to_vec();
        let lag_wall = ((2.0 * 1.40 * fs) / crate::dsp::SPEED_OF_SOUND_MPS).round() as usize;
        let mut rx = vec![0.0f32; CHIRP_FFT_SIZE];
        for (i, &c) in chirp.iter().enumerate() {
            rx[512 + i] += c;
            rx[512 + lag_wall + i] += 0.35 * c;
        }
        let out = proc.process_window(&rx);
        assert_eq!(proc.latest_ir_48k().len(), TRACE_48K_LEN);
        assert_eq!(proc.latest_rx_48k().len(), TRACE_48K_LEN);
        assert!((proc.latest_ir_48k()[0] - 1.0).abs() < 0.05);
        assert!(proc.latest_ir_48k()[lag_wall] > 0.20, "wall ir={}", proc.latest_ir_48k()[lag_wall]);
        assert!(out.direct_snr_db > 15.0);
    }
}
