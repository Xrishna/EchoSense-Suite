package com.echosense.suite.ui.sonar

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.echosense.suite.data.AcousticCalibrationProfile
import com.echosense.suite.data.CalibrationRepository
import com.echosense.suite.nativebridge.AcousticCoreBridge
import com.echosense.suite.nativebridge.EngineMode
import com.echosense.suite.nativebridge.TelemetrySnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class SonarUiState(
    val hasRecordPermission: Boolean = false,
    val nativeLibraryReady: Boolean = false,
    val nativeError: String? = null,
    val isRunning: Boolean = false,
    val waterfallPaused: Boolean = false,
    val hardwareOutputSampleRateHz: Int = 48_000,
    val hardwareFramesPerBurst: Int = 192,
    val externalAudioConnected: Boolean = false,
    val outputRouteLabel: String = "Built-in Speakers",
    val profile: AcousticCalibrationProfile = AcousticCalibrationProfile(),
    val telemetry: TelemetrySnapshot = TelemetrySnapshot(),
    val waterfallHistory: List<FloatArray> = emptyList(),
    val calibrationAppliedNotice: String? = null,
    val calibrationResultReady: Boolean = false,
)

class SonarViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        const val MAX_WATERFALL_PULSES = 60
        private const val TELEMETRY_POLL_MS = 28L
    }

    private val repository = CalibrationRepository(application)
    private val audioManager = application.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val scratchTelemetry = FloatArray(AcousticCoreBridge.TELEMETRY_BUFFER_SIZE)

    private val _uiState = MutableStateFlow(SonarUiState())
    val uiState: StateFlow<SonarUiState> = _uiState.asStateFlow()

    private var pollJob: Job? = null
    private var lastPulseSeq = -1
    private var wasCalibrationActive = false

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
            )
        }
        refreshAudioRouting()

        viewModelScope.launch {
            val saved = repository.profileFlow.first()
            _uiState.update { it.copy(profile = saved) }
            pushProfileToNative(saved)
        }
    }

    fun onPermissionChanged(granted: Boolean) {
        _uiState.update { it.copy(hasRecordPermission = granted) }
    }

    fun refreshAudioRouting() {
        val sampleRate = audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)
            ?.toIntOrNull()
            ?.coerceIn(16_000, 96_000)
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
            else -> "Built-in Quad Speakers"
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

    fun toggleSonar() {
        if (_uiState.value.isRunning) {
            stopSonar()
        } else {
            startSonar()
        }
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
        }
        return started
    }

    fun stopSonar() {
        pollJob?.cancel()
        pollJob = null
        AcousticCoreBridge.stopCalibration()
        AcousticCoreBridge.stopEngine()
        wasCalibrationActive = false
        _uiState.update {
            it.copy(
                isRunning = false,
                telemetry = it.telemetry.copy(isRunning = false, calibrationActive = false),
            )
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

        if (!state.isRunning) {
            if (!startSonar()) return
        }
        wasCalibrationActive = true
        _uiState.update {
            it.copy(
                calibrationResultReady = false,
                calibrationAppliedNotice = null,
            )
        }
        AcousticCoreBridge.startCalibration()
    }

    fun cancelCalibration() {
        wasCalibrationActive = false
        AcousticCoreBridge.stopCalibration()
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
                calibrationAppliedNotice = "Applied ${updated.chirpLowHz.toInt() / 1000}–${updated.chirpHighHz.toInt() / 1000} kHz chirp & ${updated.dopplerLeftHz.toInt()}/${updated.dopplerRightHz.toInt()} Hz Doppler",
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
                if (snapshot != null) {
                    val finishedCalibration = wasCalibrationActive && !snapshot.calibrationActive && snapshot.calibrationProgress >= 0.99f
                    wasCalibrationActive = snapshot.calibrationActive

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
                                val keep = current.waterfallHistory.take(MAX_WATERFALL_PULSES - 1)
                                addAll(keep)
                            }
                        } else {
                            current.waterfallHistory
                        }

                        current.copy(
                            isRunning = snapshot.isRunning,
                            telemetry = snapshot,
                            waterfallHistory = nextHistory,
                            calibrationResultReady = current.calibrationResultReady || finishedCalibration,
                        )
                    }
                }
                delay(TELEMETRY_POLL_MS)
            }
        }
    }

    override fun onCleared() {
        pollJob?.cancel()
        AcousticCoreBridge.stopEngine()
        super.onCleared()
    }
}
