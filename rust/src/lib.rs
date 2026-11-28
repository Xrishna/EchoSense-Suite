pub mod acoustics;
pub mod certiapt;
pub mod doppler;
pub mod dsp;
pub mod engine;
pub mod sleep_fmcw;

use acoustics::synthesize_masking_noise;
use certiapt::FRC_BANDS;
use dsp::{DEEPROOM_SPEC_LEN, ELF_SPEC_LEN, TRACE_48K_LEN};
use engine::{AcousticEngine, EngineMode, TELEMETRY_BUFFER_SIZE};
use jni::objects::{JClass, JFloatArray, JIntArray, JObject};
use jni::sys::{jboolean, jbyteArray, jfloat, jfloatArray, jint, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use std::sync::OnceLock;

static ENGINE: OnceLock<AcousticEngine> = OnceLock::new();

#[cfg(target_os = "android")]
static ANDROID_CTX_REF: OnceLock<jni::objects::GlobalRef> = OnceLock::new();
#[cfg(target_os = "android")]
static NDK_INIT_ONCE: std::sync::Once = std::sync::Once::new();
#[cfg(target_os = "android")]
static LOGGER_INIT_ONCE: std::sync::Once = std::sync::Once::new();

fn engine() -> &'static AcousticEngine {
    ENGINE.get_or_init(AcousticEngine::new)
}

#[cfg(target_os = "android")]
#[no_mangle]
pub extern "C" fn JNI_OnLoad(_vm: jni::JavaVM, _reserved: *mut std::ffi::c_void) -> jint {
    LOGGER_INIT_ONCE.call_once(|| {
        android_logger::init_once(
            android_logger::Config::default()
                .with_max_level(log::LevelFilter::Info)
                .with_tag("AcousticCore"),
        );
    });
    jni::JNIVersion::V6.into()
}

#[no_mangle]
pub extern "system" fn Java_com_echosense_suite_nativebridge_AcousticCoreBridge_nativeInit(
    mut env: JNIEnv,
    _class: JClass,
    context: JObject,
) -> jboolean {
    #[cfg(target_os = "android")]
    {
        if context.is_null() {
            return JNI_FALSE;
        }
        let vm = match env.get_java_vm() {
            Ok(v) => v,
            Err(_) => return JNI_FALSE,
        };
        let global = match env.new_global_ref(&context) {
            Ok(g) => g,
            Err(_) => return JNI_FALSE,
        };
        let stored = ANDROID_CTX_REF.get_or_init(|| global);
        let raw_ctx = stored.as_obj().as_raw();
        let vm_ptr = vm.get_java_vm_pointer();
        NDK_INIT_ONCE.call_once(|| unsafe {
            ndk_context::initialize_android_context(vm_ptr.cast(), raw_ctx.cast());
        });
    }
    let _ = (&mut env, &context);
    let _ = engine();
    JNI_TRUE
}

#[no_mangle]
pub extern "system" fn Java_com_echosense_suite_nativebridge_AcousticCoreBridge_nativeStartEngine(
    _env: JNIEnv,
    _class: JClass,
    mode: jint,
    sample_rate_hz: jint,
    output_gain: jfloat,
) -> jboolean {
    let ok = engine().start(EngineMode::from_i32(mode), sample_rate_hz, output_gain);
    if ok { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_com_echosense_suite_nativebridge_AcousticCoreBridge_nativeStopEngine(
    _env: JNIEnv,
    _class: JClass,
) {
    engine().stop();
}

#[no_mangle]
pub extern "system" fn Java_com_echosense_suite_nativebridge_AcousticCoreBridge_nativeSetOutputGain(
    _env: JNIEnv,
    _class: JClass,
    output_gain: jfloat,
) {
    engine().set_output_gain(output_gain);
}

#[no_mangle]
pub extern "system" fn Java_com_echosense_suite_nativebridge_AcousticCoreBridge_nativeSetMode(
    _env: JNIEnv,
    _class: JClass,
    mode: jint,
) {
    engine().set_mode(EngineMode::from_i32(mode));
}

#[no_mangle]
pub extern "system" fn Java_com_echosense_suite_nativebridge_AcousticCoreBridge_nativeConfigureChirp(
    _env: JNIEnv,
    _class: JClass,
    low_hz: jfloat,
    high_hz: jfloat,
    duration_ms: jfloat,
    interval_ms: jfloat,
    clutter_threshold: jfloat,
    echo_gain: jfloat,
) {
    engine().configure_chirp(
        low_hz,
        high_hz,
        duration_ms,
        interval_ms,
        clutter_threshold,
        echo_gain,
    );
}

#[no_mangle]
pub extern "system" fn Java_com_echosense_suite_nativebridge_AcousticCoreBridge_nativeConfigureChirpEnv(
    _env: JNIEnv,
    _class: JClass,
    use_deeproom_pulse: jboolean,
    ambient_temp_c: jfloat,
) {
    engine().configure_chirp_env(use_deeproom_pulse != JNI_FALSE, ambient_temp_c);
}

#[no_mangle]
pub extern "system" fn Java_com_echosense_suite_nativebridge_AcousticCoreBridge_nativeConfigureDoppler(
    _env: JNIEnv,
    _class: JClass,
    left_hz: jfloat,
    right_hz: jfloat,
    sensitivity: jfloat,
    display_rotation: jint,
) {
    engine().configure_doppler(left_hz, right_hz, sensitivity, display_rotation);
}

#[no_mangle]
pub extern "system" fn Java_com_echosense_suite_nativebridge_AcousticCoreBridge_nativeConfigureNightMotion(
    _env: JNIEnv,
    _class: JClass,
    low_hz: jfloat,
    high_hz: jfloat,
    use_cw_mode: jboolean,
    sweep_ms: jfloat,
) {
    engine().configure_night_motion(low_hz, high_hz, use_cw_mode != JNI_FALSE, sweep_ms);
}

#[no_mangle]
pub extern "system" fn Java_com_echosense_suite_nativebridge_AcousticCoreBridge_nativeStartCertiAptSweep(
    _env: JNIEnv,
    _class: JClass,
    stealth_20pct: jboolean,
) -> jboolean {
    if engine().start_certiapt_sweep(stealth_20pct != JNI_FALSE) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_com_echosense_suite_nativebridge_AcousticCoreBridge_nativeStopCertiAptSweep(
    _env: JNIEnv,
    _class: JClass,
) {
    engine().stop_certiapt_sweep();
}

#[no_mangle]
pub extern "system" fn Java_com_echosense_suite_nativebridge_AcousticCoreBridge_nativeStartAcousticSweep(
    _env: JNIEnv,
    _class: JClass,
    channel_target: jint,
    low_hz: jfloat,
    high_hz: jfloat,
    duration_ms: jfloat,
) -> jboolean {
    if engine().start_acoustic_sweep(channel_target, low_hz, high_hz, duration_ms) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_com_echosense_suite_nativebridge_AcousticCoreBridge_nativeProbeHardwareCapabilities(
    env: JNIEnv,
    _class: JClass,
    out_caps: JIntArray,
) -> jint {
    let len = env.get_array_length(&out_caps).unwrap_or(0) as usize;
    if len < 9 {
        return 0;
    }
    let caps = engine().probe_hardware_capabilities();
    if env.set_int_array_region(&out_caps, 0, &caps).is_ok() {
        9
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_com_echosense_suite_nativebridge_AcousticCoreBridge_nativePollWorkspace1Lab(
    env: JNIEnv,
    _class: JClass,
    out_scalars: JFloatArray,
    out_frc_db: JFloatArray,
    out_driver_db: JFloatArray,
    out_deeproom: JFloatArray,
    out_elf: JFloatArray,
) -> jint {
    let mut scalars = [0.0f32; 24];
    let mut frc_db = [0.0f32; FRC_BANDS];
    let mut driver_db = [0.0f32; FRC_BANDS];
    let mut deeproom = [0.0f32; DEEPROOM_SPEC_LEN];
    let mut elf = [0.0f32; ELF_SPEC_LEN];
    let written = engine().poll_workspace1_lab(
        &mut scalars,
        &mut frc_db,
        &mut driver_db,
        &mut deeproom,
        &mut elf,
    );
    if written <= 0 {
        return 0;
    }
    if env.get_array_length(&out_scalars).unwrap_or(0) >= 24 {
        let _ = env.set_float_array_region(&out_scalars, 0, &scalars);
    }
    if env.get_array_length(&out_frc_db).unwrap_or(0) >= FRC_BANDS as i32 {
        let _ = env.set_float_array_region(&out_frc_db, 0, &frc_db);
    }
    if env.get_array_length(&out_driver_db).unwrap_or(0) >= FRC_BANDS as i32 {
        let _ = env.set_float_array_region(&out_driver_db, 0, &driver_db);
    }
    if env.get_array_length(&out_deeproom).unwrap_or(0) >= DEEPROOM_SPEC_LEN as i32 {
        let _ = env.set_float_array_region(&out_deeproom, 0, &deeproom);
    }
    if env.get_array_length(&out_elf).unwrap_or(0) >= ELF_SPEC_LEN as i32 {
        let _ = env.set_float_array_region(&out_elf, 0, &elf);
    }
    written
}

#[no_mangle]
pub extern "system" fn Java_com_echosense_suite_nativebridge_AcousticCoreBridge_nativeExportRoomIrWav(
    env: JNIEnv,
    _class: JClass,
    sample_rate_hz: jint,
) -> jbyteArray {
    let wav = engine().export_room_ir_wav(sample_rate_hz.max(8000) as u32);
    let signed: Vec<i8> = wav.into_iter().map(|b| b as i8).collect();
    match env.new_byte_array(signed.len() as i32) {
        Ok(arr) => {
            let _ = env.set_byte_array_region(&arr, 0, &signed);
            arr.into_raw()
        }
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_echosense_suite_nativebridge_AcousticCoreBridge_nativeSynthesizeMaskingNoise(
    env: JNIEnv,
    _class: JClass,
    samples: jint,
    sample_rate_hz: jint,
    kind: jint,
    center_hz: jfloat,
) -> jfloatArray {
    let n = samples.clamp(256, 240_000) as usize;
    let buf = synthesize_masking_noise(n, sample_rate_hz.max(8000) as f32, kind, center_hz, 0xA5A5_1337);
    match env.new_float_array(buf.len() as i32) {
        Ok(arr) => {
            let _ = env.set_float_array_region(&arr, 0, &buf);
            arr.into_raw()
        }
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_echosense_suite_nativebridge_AcousticCoreBridge_nativeStartCalibration(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    if engine().start_calibration() {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_com_echosense_suite_nativebridge_AcousticCoreBridge_nativeStopCalibration(
    _env: JNIEnv,
    _class: JClass,
) {
    engine().stop_calibration();
}

#[no_mangle]
pub extern "system" fn Java_com_echosense_suite_nativebridge_AcousticCoreBridge_nativePushAccelerometerSamples(
    env: JNIEnv,
    _class: JClass,
    xyz_interleaved: JFloatArray,
    sample_rate_hz: jfloat,
) {
    let len = env.get_array_length(&xyz_interleaved).unwrap_or(0) as usize;
    if len < 3 {
        return;
    }
    let mut buf = vec![0.0f32; len];
    if env.get_float_array_region(&xyz_interleaved, 0, &mut buf).is_ok() {
        engine().push_accelerometer_samples(&buf, sample_rate_hz);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_echosense_suite_nativebridge_AcousticCoreBridge_nativeReconstructSlowedSpeech(
    env: JNIEnv,
    _class: JClass,
    xyz_interleaved: JFloatArray,
    accel_sample_rate_hz: jfloat,
    speed_factor: jfloat,
    output_sample_rate_hz: jint,
) -> jfloatArray {
    let len = env.get_array_length(&xyz_interleaved).unwrap_or(0) as usize;
    let mut input = vec![0.0f32; len];
    if len < 3 || env.get_float_array_region(&xyz_interleaved, 0, &mut input).is_err() {
        return env
            .new_float_array(0)
            .map(JFloatArray::into_raw)
            .unwrap_or(std::ptr::null_mut());
    }

    let restored = dsp::reconstruct_slowed_speech(
        &input,
        accel_sample_rate_hz,
        speed_factor,
        output_sample_rate_hz.max(8000) as u32,
    );

    match env.new_float_array(restored.len() as i32) {
        Ok(arr) => {
            if !restored.is_empty() {
                let _ = env.set_float_array_region(&arr, 0, &restored);
            }
            arr.into_raw()
        }
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_echosense_suite_nativebridge_AcousticCoreBridge_nativePollTelemetry(
    env: JNIEnv,
    _class: JClass,
    out_floats: JFloatArray,
) -> jint {
    let len = env.get_array_length(&out_floats).unwrap_or(0) as usize;
    if len < TELEMETRY_BUFFER_SIZE {
        return 0;
    }
    let mut buf = [0.0f32; TELEMETRY_BUFFER_SIZE];
    let written = engine().poll_telemetry(&mut buf);
    if written > 0 && env.set_float_array_region(&out_floats, 0, &buf[..written]).is_ok() {
        written as jint
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_com_echosense_suite_nativebridge_AcousticCoreBridge_nativeCopyLatestChirpTrace48k(
    env: JNIEnv,
    _class: JClass,
    out_ir_48k: JFloatArray,
    out_raw_rx_48k: JFloatArray,
) -> jint {
    let ir_len = env.get_array_length(&out_ir_48k).unwrap_or(0) as usize;
    let raw_len = env.get_array_length(&out_raw_rx_48k).unwrap_or(0) as usize;
    if ir_len < TRACE_48K_LEN || raw_len < TRACE_48K_LEN {
        return -1;
    }
    let mut ir_buf = vec![0.0f32; TRACE_48K_LEN];
    let mut raw_buf = vec![0.0f32; TRACE_48K_LEN];
    let seq = engine().copy_latest_chirp_trace_48k(&mut ir_buf, &mut raw_buf);
    if seq < 0 {
        return -1;
    }
    if env.set_float_array_region(&out_ir_48k, 0, &ir_buf).is_ok()
        && env.set_float_array_region(&out_raw_rx_48k, 0, &raw_buf).is_ok()
    {
        seq as jint
    } else {
        -1
    }
}
