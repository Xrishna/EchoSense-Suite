package com.echosense.suite.ui.sonar

import android.Manifest
import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.echosense.suite.android16.HapticSonarFeedback
import com.echosense.suite.android16.LiveUpdateEligibilityStatus
import com.echosense.suite.android16.PromotedLiveUpdateManager
import com.echosense.suite.data.AcousticCalibrationProfile
import com.echosense.suite.data.CalibrationRepository
import com.echosense.suite.nativebridge.AcousticCoreBridge
import com.echosense.suite.nativebridge.EngineMode
import com.echosense.suite.nativebridge.HardwareCapabilitiesProbe
import com.echosense.suite.nativebridge.TelemetrySnapshot
import com.echosense.suite.nativebridge.Workspace1LabSnapshot
import com.echosense.suite.shizuku.ShizukuBridge
import com.echosense.suite.shizuku.ShizukuStatusSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.roundToInt

enum class Workspace1Tab(val label: String) {
    LIVE_SONAR("Sonar & Waterfall"),
    CERTIAPT_SPECTROGRAMS("CertiAPT & DeepRoom/ELF"),
    ACOUSTICS_TRUTH("Hardware Truth & Studio"),
}

data class HardwareTruthReport(
    val running: Boolean = false,
    val complete: Boolean = false,
    val caps: HardwareCapabilitiesProbe = HardwareCapabilitiesProbe(),
    val lowLatencyFeature: Boolean = false,
    val proAudioFeature: Boolean = false,
    val accelMaxHz: Int = 0,
    val gyroMaxHz: Int = 0,
    val magMaxHz: Int = 0,
    val micDescriptions: List<String> = emptyList(),
    val speakerDescriptions: List<String> = emptyList(),
    val buildModel: String = "${Build.MANUFACTURER} ${Build.MODEL}",
    val androidVersion: String = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
    val speedOfSoundMps: Float = 343.0f,
    val checkedAtEpochMs: Long = 0L,
)

data class DriverSweepSummary(
    val targetCode: Int,
    val targetLabel: String,
    val rolloffHz: Float,
    val thdRattleRatio: Float,
    val bandDb: FloatArray,
)

data class SonarUiState(
    val activeTab: Workspace1Tab = Workspace1Tab.LIVE_SONAR,
    val hasRecordPermission: Boolean = false,
    val nativeLibraryReady: Boolean = false,
    val nativeError: String? = null,
    val isRunning: Boolean = false,
    val waterfallPaused: Boolean = false,
    val hardwareOutputSampleRateHz: Int = 48_000,
    val hardwareFramesPerBurst: Int = 192,
    val externalAudioConnected: Boolean = false,
    val outputRouteLabel: String = "Built-in Quad Speakers",
    val profile: AcousticCalibrationProfile = AcousticCalibrationProfile(),
    val telemetry: TelemetrySnapshot = TelemetrySnapshot(),
    val lab: Workspace1LabSnapshot = Workspace1LabSnapshot(),
    val waterfallHistory: List<FloatArray> = emptyList(),
    val calibrationAppliedNotice: String? = null,
    val calibrationResultReady: Boolean = false,
    // Phase 1 Upgrade Controls
    val certiAptStealth20Pct: Boolean = false,
    val useDeepRoom2msPulse: Boolean = false,
    val ambientTempC: Float = 20.0f,
    val hardwareTruth: HardwareTruthReport = HardwareTruthReport(),
    val shizukuStatus: ShizukuStatusSnapshot = ShizukuStatusSnapshot(),
    val liveUpdateStatus: LiveUpdateEligibilityStatus? = null,
    val miniPillEnabled: Boolean = true,
    val zoomLoupeEnabled: Boolean = false,
    val hapticsEnabled: Boolean = true,
    // Acoustic Engineering Studio
    val eqEnabled: Boolean = false,
    val eqBandsDb: List<Float> = listOf(0f, 0f, 0f, 0f, 0f),
    val dialogueBoostDb: Float = 0f,
    val autoNotchEnabled: Boolean = false,
    val crossfeedEnabled: Boolean = false,
    val autoDuckEnabled: Boolean = false,
    val audioEffectNotice: String = "AudioEffect idle (bypass)",
    val selectedSweepTarget: Int = 0,
    val driverSweeps: Map<Int, DriverSweepSummary> = emptyMap(),
    val maskingKind: Int = 1,
    val maskingCenterHz: Float = 1000f,
    val isPlayingMasking: Boolean = false,
    val irExportStatus: String? = null,
)

class SonarViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        const val MAX_WATERFALL_PULSES = 60
        private const val TELEMETRY_POLL_MS = 28L
    }

    private val repository = CalibrationRepository(application)
    private val audioManager = application.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val sensorManager = application.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val shizukuBridge = ShizukuBridge.getInstance(application)
    private val liveUpdateManager = PromotedLiveUpdateManager(application)

    private val scratchTelemetry = FloatArray(AcousticCoreBridge.TELEMETRY_BUFFER_SIZE)
    private val scratchScalars = FloatArray(24)
    private val scratchFrcDb = FloatArray(AcousticCoreBridge.FRC_BANDS)
    private val scratchDriverDb = FloatArray(AcousticCoreBridge.FRC_BANDS)
    private val scratchDeepRoom = FloatArray(AcousticCoreBridge.DEEPROOM_SPEC_LEN)
    private val scratchElf = FloatArray(AcousticCoreBridge.ELF_SPEC_LEN)

    private val _uiState = MutableStateFlow(SonarUiState())
    val uiState: StateFlow<SonarUiState> = _uiState.asStateFlow()

    private var pollJob: Job? = null
    private var maskingJob: Job? = null
    private var truthJob: Job? = null
    private var lastPulseSeq = -1
    private var wasCalibrationActive = false
    private var wasCertiAptActive = false
    private var wasSweepActive = false
    private var lastCapturedSweepTarget = 0

    init {
        val nativeReady = AcousticCoreBridge.ensureInitialized(application)
        val granted = ContextCompat.checkSelfPermission(
            application,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED

        _uiState.update {
            it.copy(
                hasRecordPermission = granted,
                nativeLibraryReady = nativeReady,
                nativeError = if (nativeReady) null else (AcousticCoreBridge.lastLoadError ?: "libacoustic_core.so not found"),
                liveUpdateStatus = liveUpdateManager.getStatus(),
            )
        }
        refreshAudioRouting()
        runQuickHardwareSnapshot()

        viewModelScope.launch {
            val saved = repository.profileFlow.first()
            _uiState.update { it.copy(profile = saved) }
            pushProfileToNative(saved)
        }
        viewModelScope.launch {
            shizukuBridge.status.collectLatest { st ->
                _uiState.update { it.copy(shizukuStatus = st) }
            }
        }
    }

    fun selectTab(tab: Workspace1Tab) {
        _uiState.update { it.copy(activeTab = tab) }
    }

    fun onPermissionChanged(granted: Boolean) {
        _uiState.update { it.copy(hasRecordPermission = granted) }
    }

    fun toggleMiniPill() {
        _uiState.update { it.copy(miniPillEnabled = !it.miniPillEnabled) }
    }

    fun toggleZoomLoupe() {
        _uiState.update { it.copy(zoomLoupeEnabled = !it.zoomLoupeEnabled) }
    }

    fun toggleHaptics() {
        _uiState.update { it.copy(hapticsEnabled = !it.hapticsEnabled) }
    }

    fun refreshAudioRouting() {
        val sampleRate = audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)
            ?.toIntOrNull()
            ?.coerceIn(16_000, 192_000)
            ?: 48_000
        val framesPerBurst = audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)
            ?.toIntOrNull()
            ?.coerceIn(32, 4096)
            ?: 192

        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val externalDevice = outputs.firstOrNull { dev ->
            dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                dev.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                dev.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                dev.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }

        val routeLabel = when {
            externalDevice != null -> "${externalDevice.productName} (Headset/BT)"
            else -> "Built-in Quad Speakers (Android Stereo L/R Endpoint)"
        }

        _uiState.update {
            it.copy(
                hardwareOutputSampleRateHz = sampleRate,
                hardwareFramesPerBurst = framesPerBurst,
                externalAudioConnected = externalDevice != null,
                outputRouteLabel = routeLabel,
            )
        }
    }

    private fun maxSensorHz(type: Int): Int {
        val sensor = sensorManager.getDefaultSensor(type) ?: return 0
        val minDelayUs = sensor.minDelay
        return if (minDelayUs > 0) (1_000_000 / minDelayUs) else 0
    }

    private fun runQuickHardwareSnapshot() {
        val pm = getApplication<Application>().packageManager
        val mics = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).map { dev ->
            "${dev.productName} (type=${dev.type}, ch=${dev.channelCounts.joinToString("/")})"
        }
        val speakers = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { dev ->
            "${dev.productName} (type=${dev.type}, rates=${dev.sampleRates.joinToString("/")})"
        }
        val t = _uiState.value.ambientTempC
        _uiState.update {
            it.copy(
                hardwareTruth = it.hardwareTruth.copy(
                    lowLatencyFeature = pm.hasSystemFeature(PackageManager.FEATURE_AUDIO_LOW_LATENCY),
                    proAudioFeature = pm.hasSystemFeature(PackageManager.FEATURE_AUDIO_PRO),
                    accelMaxHz = maxSensorHz(Sensor.TYPE_ACCELEROMETER),
                    gyroMaxHz = maxSensorHz(Sensor.TYPE_GYROSCOPE),
                    magMaxHz = maxSensorHz(Sensor.TYPE_MAGNETIC_FIELD),
                    micDescriptions = mics,
                    speakerDescriptions = speakers,
                    speedOfSoundMps = 331.3f + 0.606f * t,
                ),
            )
        }
    }

    fun runFullHardwareTruthDiagnostic() {
        if (!_uiState.value.nativeLibraryReady) return
        truthJob?.cancel()
        truthJob = viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(hardwareTruth = it.hardwareTruth.copy(running = true)) }
            liveUpdateManager.postLabProgress(
                title = "EchoSense Hardware Truth Diagnostic",
                subtitle = "Probing 48/96/192 kHz AAudio, Exclusive mode & IMUs",
                shortChipText = "HW Probe",
                progress01 = 0.45f,
            )
            val wasRunning = _uiState.value.isRunning
            if (wasRunning) {
                AcousticCoreBridge.stopEngine()
            }
            val caps = AcousticCoreBridge.probeHardwareCapabilities()
            if (wasRunning && _uiState.value.hasRecordPermission) {
                AcousticCoreBridge.startEngine(
                    mode = EngineMode.CHIRP_SONAR,
                    sampleRateHz = _uiState.value.hardwareOutputSampleRateHz,
                    outputGain = _uiState.value.profile.outputGain,
                )
            }
            runQuickHardwareSnapshot()
            shizukuBridge.refreshState()
            val liveStatus = liveUpdateManager.postLabProgress(
                title = "Hardware Truth Complete",
                subtitle = "96k=${caps.rate96kOk} · Excl=${caps.exclusiveInOk}/${caps.exclusiveOutOk} · Accel=${_uiState.value.hardwareTruth.accelMaxHz}Hz",
                shortChipText = "HW OK",
                progress01 = 1.0f,
            )
            _uiState.update {
                it.copy(
                    hardwareTruth = it.hardwareTruth.copy(
                        running = false,
                        complete = true,
                        caps = caps,
                        checkedAtEpochMs = System.currentTimeMillis(),
                    ),
                    liveUpdateStatus = liveStatus,
                )
            }
            if (_uiState.value.hapticsEnabled) {
                HapticSonarFeedback.pulseCalibrationComplete(getApplication())
            }
        }
    }

    fun requestShizukuOrBind() {
        shizukuBridge.requestPermissionOrBind()
    }

    fun openAndroid16PromotionSettings() {
        runCatching {
            getApplication<Application>().startActivity(liveUpdateManager.buildPromotionSettingsIntent())
        }
    }

    fun postSampleLiveUpdate() {
        val s = _uiState.value
        val status = liveUpdateManager.postLabProgress(
            title = "EchoSense WS1 Acoustic Probe",
            subtitle = "SNR ${"%.1f".format(s.telemetry.directPathSnrDb)} dB · RT60 ${"%.2f".format(s.lab.rt60Sec)}s",
            shortChipText = "${"%.0f".format(s.telemetry.directPathSnrDb)}dB",
            progress01 = if (s.telemetry.calibrationActive) s.telemetry.calibrationProgress else 1.0f,
        )
        _uiState.update { it.copy(liveUpdateStatus = status) }
    }

    fun toggleSonar() {
        if (_uiState.value.isRunning) stopSonar() else startSonar()
    }

    fun startSonar(): Boolean {
        val state = _uiState.value
        if (!state.hasRecordPermission || !state.nativeLibraryReady) return false
        refreshAudioRouting()

        val profile = _uiState.value.profile
        pushProfileToNative(profile)
        val started = AcousticCoreBridge.startEngine(
            mode = EngineMode.CHIRP_SONAR,
            sampleRateHz = _uiState.value.hardwareOutputSampleRateHz,
            outputGain = profile.outputGain,
        )
        if (started) {
            lastPulseSeq = -1
            _uiState.update { it.copy(isRunning = true, calibrationAppliedNotice = null) }
            startPollingLoop()
            if (_uiState.value.hapticsEnabled) {
                HapticSonarFeedback.pulseClick(getApplication())
            }
        }
        return started
    }

    fun stopSonar() {
        pollJob?.cancel()
        pollJob = null
        AcousticCoreBridge.stopCalibration()
        AcousticCoreBridge.stopCertiAptSweep()
        AcousticCoreBridge.stopEngine()
        wasCalibrationActive = false
        wasCertiAptActive = false
        wasSweepActive = false
        _uiState.update {
            it.copy(
                isRunning = false,
                telemetry = it.telemetry.copy(isRunning = false, calibrationActive = false),
            )
        }
    }

    fun setDeepRoomPulseMode(enabled: Boolean) {
        _uiState.update { it.copy(useDeepRoom2msPulse = enabled) }
        AcousticCoreBridge.configureChirpEnv(enabled, _uiState.value.ambientTempC)
    }

    fun updateAmbientTemp(tempC: Float) {
        val clamped = tempC.coerceIn(-10f, 45f)
        val cMps = 331.3f + 0.606f * clamped
        _uiState.update {
            it.copy(
                ambientTempC = clamped,
                hardwareTruth = it.hardwareTruth.copy(speedOfSoundMps = cMps),
            )
        }
        AcousticCoreBridge.configureChirpEnv(_uiState.value.useDeepRoom2msPulse, clamped)
    }

    fun toggleCertiAptStealth() {
        _uiState.update { it.copy(certiAptStealth20Pct = !it.certiAptStealth20Pct) }
    }

    fun runCertiApt3sCalibration() {
        val state = _uiState.value
        if (!state.hasRecordPermission || !state.nativeLibraryReady) return
        if (!state.isRunning && !startSonar()) return
        wasCertiAptActive = true
        AcousticCoreBridge.startCertiAptSweep(state.certiAptStealth20Pct)
        liveUpdateManager.postLabProgress(
            title = if (state.certiAptStealth20Pct) "CertiAPT Stealth FRC (20%)" else "CertiAPT White-Noise FRC",
            subtitle = "3.0 s broadband hardware transfer response profiling",
            shortChipText = "CertiAPT",
            progress01 = 0.1f,
        )
    }

    fun runDriverOrRoomSweep(targetCode: Int) {
        val state = _uiState.value
        if (!state.hasRecordPermission || !state.nativeLibraryReady) return
        if (!state.isRunning && !startSonar()) return
        lastCapturedSweepTarget = targetCode
        wasSweepActive = true
        _uiState.update { it.copy(selectedSweepTarget = targetCode) }
        val (lo, hi) = if (targetCode == 0) 40f to 20_000f else 80f to 16_000f
        AcousticCoreBridge.startAcousticSweep(
            channelTarget = targetCode,
            lowHz = lo,
            highHz = hi,
            durationMs = 1200f,
        )
    }

    fun updateEqEnabled(enabled: Boolean) {
        _uiState.update { it.copy(eqEnabled = enabled) }
        applyGlobalAudioEffect()
    }

    fun updateEqBand(index: Int, db: Float) {
        val list = _uiState.value.eqBandsDb.toMutableList()
        if (index in list.indices) {
            list[index] = db.coerceIn(-10f, 10f)
            _uiState.update { it.copy(eqBandsDb = list) }
            if (_uiState.value.eqEnabled) applyGlobalAudioEffect()
        }
    }

    fun updateDialogueBoost(db: Float) {
        _uiState.update { it.copy(dialogueBoostDb = db.coerceIn(0f, 9f)) }
        applyGlobalAudioEffect()
    }

    fun toggleCrossfeed() {
        _uiState.update { it.copy(crossfeedEnabled = !it.crossfeedEnabled) }
    }

    fun toggleAutoDuck() {
        _uiState.update { it.copy(autoDuckEnabled = !it.autoDuckEnabled) }
    }

    fun applyAutoEqFromRoomCurve() {
        val frc = _uiState.value.lab.frcBandDb
        // Pick 5 corrective inverse gains (-6..+6 dB) spaced across 64 log bands.
        val sampleIdxs = listOf(4, 15, 28, 42, 54)
        val corrected = sampleIdxs.map { idx -> (-frc.getOrElse(idx) { 0f } * 0.45f).coerceIn(-6f, 6f) }
        _uiState.update { it.copy(eqEnabled = true, eqBandsDb = corrected) }
        applyGlobalAudioEffect()
    }

    private fun applyGlobalAudioEffect() {
        val s = _uiState.value
        val notice = shizukuBridge.applyGlobalAudioEffectProfile(
            enabled = s.eqEnabled,
            bandGainsDb = s.eqBandsDb.toFloatArray(),
            dialogueBoostDb = s.dialogueBoostDb,
        )
        _uiState.update { it.copy(audioEffectNotice = notice) }
    }

    fun setMaskingKind(kind: Int) {
        _uiState.update { it.copy(maskingKind = kind.coerceIn(0, 3)) }
    }

    fun toggleMaskingNoisePlayback() {
        if (_uiState.value.isPlayingMasking) {
            maskingJob?.cancel()
            maskingJob = null
            _uiState.update { it.copy(isPlayingMasking = false) }
            return
        }
        val state = _uiState.value
        if (!state.nativeLibraryReady) return
        val fs = 48_000
        val samples = AcousticCoreBridge.synthesizeMaskingNoise(
            samples = fs * 2,
            sampleRateHz = fs,
            kind = state.maskingKind,
            centerHz = state.maskingCenterHz,
        )
        if (samples.isEmpty()) return
        val pcm = ShortArray(samples.size) { i ->
            (samples[i].coerceIn(-1f, 1f) * 28_000f).roundToInt().coerceIn(-32768, 32767).toShort()
        }
        _uiState.update { it.copy(isPlayingMasking = true) }
        maskingJob = viewModelScope.launch(Dispatchers.IO) {
            val bufBytes = AudioTrack.getMinBufferSize(fs, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
                .coerceAtLeast(pcm.size * 2)
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(fs)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(bufBytes)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            try {
                track.write(pcm, 0, pcm.size)
                track.setLoopPoints(0, pcm.size, -1)
                track.play()
                while (isActive) {
                    delay(120L)
                }
            } finally {
                runCatching { track.stop() }
                runCatching { track.release() }
                _uiState.update { it.copy(isPlayingMasking = false) }
            }
        }
    }

    fun exportRoomIrWav(shareAfterSave: Boolean) {
        val state = _uiState.value
        if (!state.nativeLibraryReady) return
        viewModelScope.launch(Dispatchers.IO) {
            val fs = state.telemetry.sampleRateHz.coerceAtLeast(8000)
            val bytes = AcousticCoreBridge.exportRoomIrWav(fs)
            if (bytes.size <= 44) {
                _uiState.update { it.copy(irExportStatus = "No IR captured yet — run Sonar first") }
                return@launch
            }
            val fileName = "EchoSense_RoomIR_${fs}Hz_${System.currentTimeMillis()}.wav"
            val exportDir = File(getApplication<Application>().filesDir, "wav_exports").apply { mkdirs() }
            val cacheFile = File(exportDir, fileName)
            cacheFile.writeBytes(bytes)

            val savedMsg = runCatching {
                val resolver = getApplication<Application>().contentResolver
                val cv = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, "audio/wav")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/EchoSense_IR")
                    }
                }
                val uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cv)
                if (uri != null) {
                    resolver.openOutputStream(uri)?.use { it.write(bytes) }
                }
                "Saved $fileName (${bytes.size / 1024} KB)"
            }.getOrElse {
                "Cached ${cacheFile.name} (${bytes.size / 1024} KB)"
            }
            _uiState.update { it.copy(irExportStatus = savedMsg) }

            if (shareAfterSave) {
                val shareUri = FileProvider.getUriForFile(
                    getApplication(),
                    "${getApplication<Application>().packageName}.fileprovider",
                    cacheFile,
                )
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "audio/wav"
                    putExtra(Intent.EXTRA_STREAM, shareUri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val chooser = Intent.createChooser(shareIntent, "Share Room Impulse Response WAV").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                getApplication<Application>().startActivity(chooser)
            }
        }
    }

    fun selectBandPreset(lowHz: Float, highHz: Float) {
        updateProfile { it.copy(chirpLowHz = lowHz, chirpHighHz = highHz) }
    }

    fun updateChirpBand(lowHz: Float, highHz: Float) {
        val safeLow = lowHz.coerceIn(8_000f, 18_500f)
        val safeHigh = highHz.coerceIn(safeLow + 1_000f, 20_500f)
        updateProfile { it.copy(chirpLowHz = safeLow, chirpHighHz = safeHigh) }
    }

    fun updateClutterThreshold(threshold: Float) {
        val clamped = threshold.coerceIn(0.05f, 0.35f)
        updateProfile { it.copy(clutterThreshold = clamped) }
    }

    fun updateEchoGain(echoGain: Float) {
        val clamped = echoGain.coerceIn(0.05f, 0.30f)
        updateProfile { it.copy(echoGain = clamped) }
    }

    fun updateOutputGain(outputGain: Float) {
        val clamped = outputGain.coerceIn(0.10f, 0.85f)
        _uiState.update { it.copy(profile = it.profile.copy(outputGain = clamped)) }
        AcousticCoreBridge.setOutputGain(clamped)
        persistProfile(_uiState.value.profile)
    }

    fun toggleWaterfallPause() {
        _uiState.update { it.copy(waterfallPaused = !it.waterfallPaused) }
    }

    fun clearWaterfall() {
        _uiState.update { it.copy(waterfallHistory = emptyList()) }
    }

    fun runCalibrationSweep() {
        val state = _uiState.value
        if (!state.hasRecordPermission || !state.nativeLibraryReady) return
        if (!state.isRunning && !startSonar()) return
        wasCalibrationActive = true
        _uiState.update {
            it.copy(
                calibrationResultReady = false,
                calibrationAppliedNotice = null,
            )
        }
        AcousticCoreBridge.startCalibration()
        liveUpdateManager.postLabProgress(
            title = "EchoSense 14-20 kHz Calibration",
            subtitle = "Sweeping 13 ultrasonic carrier steps",
            shortChipText = "Calib",
            progress01 = 0.05f,
        )
    }

    fun cancelCalibration() {
        wasCalibrationActive = false
        AcousticCoreBridge.stopCalibration()
        liveUpdateManager.cancelLiveUpdate()
    }

    fun applyCalibratedRecommendations() {
        val t = _uiState.value.telemetry
        val updated = _uiState.value.profile.copy(
            chirpLowHz = t.recommendedChirpLowHz,
            chirpHighHz = t.recommendedChirpHighHz,
            dopplerLeftHz = t.recommendedDopplerLeftHz,
            dopplerRightHz = t.recommendedDopplerRightHz,
            dopplerSensitivity = t.recommendedDopplerSensitivity,
            measuredRolloffHz = t.calibrationRolloffHz,
            lastCalibratedEpochMs = System.currentTimeMillis(),
        )
        _uiState.update {
            it.copy(
                profile = updated,
                calibrationResultReady = false,
                calibrationAppliedNotice = "Applied ${updated.chirpLowHz.toInt() / 1000}-${updated.chirpHighHz.toInt() / 1000} kHz chirp & ${updated.dopplerLeftHz.toInt()}/${updated.dopplerRightHz.toInt()} Hz Doppler",
            )
        }
        pushProfileToNative(updated)
        persistProfile(updated)
    }

    private fun updateProfile(transform: (AcousticCalibrationProfile) -> AcousticCalibrationProfile) {
        val next = transform(_uiState.value.profile)
        _uiState.update { it.copy(profile = next) }
        pushProfileToNative(next)
        persistProfile(next)
    }

    private fun pushProfileToNative(profile: AcousticCalibrationProfile) {
        AcousticCoreBridge.configureChirp(
            lowHz = profile.chirpLowHz,
            highHz = profile.chirpHighHz,
            durationMs = 10f,
            intervalMs = 100f,
            clutterThreshold = profile.clutterThreshold,
            echoGain = profile.echoGain,
        )
        AcousticCoreBridge.configureChirpEnv(
            useDeepRoomPulse = _uiState.value.useDeepRoom2msPulse,
            ambientTempC = _uiState.value.ambientTempC,
        )
        AcousticCoreBridge.configureDoppler(
            leftHz = profile.dopplerLeftHz,
            rightHz = profile.dopplerRightHz,
            sensitivity = profile.dopplerSensitivity,
            displayRotation = 0,
        )
    }

    private fun persistProfile(profile: AcousticCalibrationProfile) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.saveProfile(profile)
        }
    }

    private fun startPollingLoop() {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            while (isActive) {
                val snapshot = AcousticCoreBridge.pollTelemetry(scratchTelemetry)
                val lab = AcousticCoreBridge.pollWorkspace1Lab(
                    scratchScalars,
                    scratchFrcDb,
                    scratchDriverDb,
                    scratchDeepRoom,
                    scratchElf,
                )
                if (snapshot != null) {
                    val finishedCalibration = wasCalibrationActive && !snapshot.calibrationActive && snapshot.calibrationProgress >= 0.99f
                    if (finishedCalibration) {
                        liveUpdateManager.postLabProgress(
                            title = "Calibration Complete",
                            subtitle = "Rolloff ${snapshot.calibrationRolloffHz.toInt()} Hz",
                            shortChipText = "Ready",
                            progress01 = 1f,
                        )
                        if (_uiState.value.hapticsEnabled) {
                            HapticSonarFeedback.pulseCalibrationComplete(getApplication())
                        }
                    } else if (snapshot.calibrationActive) {
                        liveUpdateManager.postLabProgress(
                            title = "14-20 kHz Calibration",
                            subtitle = "Step ${(snapshot.calibrationProgress * 13).toInt()}/13",
                            shortChipText = "${(snapshot.calibrationProgress * 100).toInt()}%",
                            progress01 = snapshot.calibrationProgress,
                        )
                    }
                    wasCalibrationActive = snapshot.calibrationActive

                    val nextLab = lab ?: _uiState.value.lab
                    if (wasCertiAptActive && !nextLab.certiAptActive && nextLab.certiAptProgress >= 0.99f) {
                        liveUpdateManager.postLabProgress(
                            title = "CertiAPT FRC Profile Ready",
                            subtitle = "eps=${"%.3f".format(nextLab.wassersteinEps)} · LB=${"%.1f".format(nextLab.certifiedLowerBound * 100f)}%",
                            shortChipText = "FRC OK",
                            progress01 = 1f,
                        )
                        if (_uiState.value.hapticsEnabled) {
                            HapticSonarFeedback.pulseCalibrationComplete(getApplication())
                        }
                    }
                    wasCertiAptActive = nextLab.certiAptActive

                    val finishedSweep = wasSweepActive && !nextLab.sweepActive
                    wasSweepActive = nextLab.sweepActive

                    _uiState.update { current ->
                        val nextHistory = if (
                            !current.waterfallPaused &&
                            !snapshot.calibrationActive &&
                            snapshot.pulseSeq != lastPulseSeq &&
                            snapshot.pulseSeq > 0
                        ) {
                            lastPulseSeq = snapshot.pulseSeq
                            buildList(MAX_WATERFALL_PULSES) {
                                add(snapshot.pdpBins)
                                addAll(current.waterfallHistory.take(MAX_WATERFALL_PULSES - 1))
                            }
                        } else {
                            current.waterfallHistory
                        }

                        val nextSweeps = if (finishedSweep) {
                            val label = when (lastCapturedSweepTarget) {
                                1 -> "FL"
                                2 -> "FR"
                                3 -> "RL"
                                4 -> "RR"
                                else -> "Stereo L/R"
                            }
                            current.driverSweeps + (
                                lastCapturedSweepTarget to DriverSweepSummary(
                                    targetCode = lastCapturedSweepTarget,
                                    targetLabel = label,
                                    rolloffHz = nextLab.certiAptRolloffHz,
                                    thdRattleRatio = nextLab.driverThdRattle,
                                    bandDb = nextLab.driverBandDb.copyOf(),
                                )
                            )
                        } else {
                            current.driverSweeps
                        }

                        current.copy(
                            isRunning = snapshot.isRunning,
                            telemetry = snapshot,
                            lab = nextLab,
                            waterfallHistory = nextHistory,
                            calibrationResultReady = current.calibrationResultReady || finishedCalibration,
                            driverSweeps = nextSweeps,
                        )
                    }
                }
                delay(TELEMETRY_POLL_MS)
            }
        }
    }

    override fun onCleared() {
        pollJob?.cancel()
        maskingJob?.cancel()
        truthJob?.cancel()
        AcousticCoreBridge.stopEngine()
        super.onCleared()
    }
}
