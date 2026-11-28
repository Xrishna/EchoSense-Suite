package com.echosense.suite.ui.accel

import android.app.Application
import android.content.Intent
import android.media.AudioTrack
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.echosense.suite.accel.AccelBenchmarkGenerator
import com.echosense.suite.accel.AccelHardwareInfo
import com.echosense.suite.accel.HighRateAccelerometerTracker
import com.echosense.suite.accel.WavExporter
import com.echosense.suite.nativebridge.AcousticCoreBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class AccelLabSubMode(val label: String) {
    VIBRATION_ANALYSER("Vibration FFT (10–200 Hz)"),
    SPEECH_RESTORER("16×–40× Speech Restorer"),
}

data class AccelLabUiState(
    val nativeLibraryReady: Boolean = false,
    val subMode: AccelLabSubMode = AccelLabSubMode.VIBRATION_ANALYSER,
    val hardwareInfo: AccelHardwareInfo = AccelHardwareInfo(),
    val isStreaming: Boolean = false,
    val peakFreqHz: Float = 0f,
    val rmsMps2: Float = 0f,
    val spectrum: FloatArray = FloatArray(AcousticCoreBridge.VIBRATION_SPECTRUM_BINS),
    val waterfallHistory: List<FloatArray> = emptyList(),
    val waterfallPaused: Boolean = false,
    val isCapturingSpeech: Boolean = false,
    val capturedSamplesCount: Int = 0,
    val speedFactor: Float = 20f,
    val restoredAudio: FloatArray = FloatArray(0),
    val restoredSampleRateHz: Int = 16_000,
    val isPlayingAudio: Boolean = false,
    val exportedWavFile: File? = null,
    val statusBanner: String = "Querying HIGH_SAMPLING_RATE_SENSORS capability...",
)

class AccelLabViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        const val MAX_WATERFALL_SLICES = 60
        private const val POLL_MS = 40L
    }

    private val tracker = HighRateAccelerometerTracker(application)
    private val scratchTelemetry = FloatArray(AcousticCoreBridge.TELEMETRY_BUFFER_SIZE)
    private val captureFallbackBuffer = ArrayList<Float>(16_384 * 3)

    private var pollJob: Job? = null
    private var activeTrack: AudioTrack? = null
    private var captureSampleRateHz: Float = 400f

    private val _uiState = MutableStateFlow(AccelLabUiState())
    val uiState: StateFlow<AccelLabUiState> = _uiState.asStateFlow()

    init {
        val nativeReady = AcousticCoreBridge.ensureInitialized(application)
        val hw = tracker.queryHardwareInfo()
        _uiState.update {
            it.copy(
                nativeLibraryReady = nativeReady,
                hardwareInfo = hw,
                statusBanner = if (hw.isAvailable) {
                    String.format(
                        Locale.US,
                        "%s · Reported max %.0f Hz (%s)",
                        hw.sensorName,
                        hw.theoreticalMaxHz,
                        if (hw.highRateUnlocked) "High-Rate >200 Hz Unlocked" else "Standard Rate",
                    )
                } else {
                    "No hardware accelerometer found · Synthetic benchmark mode available"
                },
            )
        }
    }

    fun selectSubMode(subMode: AccelLabSubMode) {
        _uiState.update { it.copy(subMode = subMode) }
    }

    fun toggleStreaming() {
        if (_uiState.value.isStreaming) stopStreaming() else startStreaming()
    }

    fun startStreaming() {
        if (!_uiState.value.nativeLibraryReady) return
        val ok = tracker.startStreaming { xyz, measuredFs ->
            captureSampleRateHz = measuredFs
            AcousticCoreBridge.pushAccelerometerSamples(xyz, measuredFs)
        }
        if (!ok) {
            _uiState.update { it.copy(statusBanner = "Failed to register TYPE_ACCELEROMETER listener") }
            return
        }
        _uiState.update { it.copy(isStreaming = true, statusBanner = "High-rate accelerometer FFT stream active") }

        pollJob?.cancel()
        pollJob = viewModelScope.launch(Dispatchers.Default) {
            while (isActive) {
                val snap = AcousticCoreBridge.pollTelemetry(scratchTelemetry)
                val hw = tracker.queryHardwareInfo()
                if (snap != null) {
                    _uiState.update { prev ->
                        val nextWf = if (!prev.waterfallPaused && prev.subMode == AccelLabSubMode.VIBRATION_ANALYSER) {
                            (prev.waterfallHistory + snap.vibrationSpectrum.copyOf()).takeLast(MAX_WATERFALL_SLICES)
                        } else {
                            prev.waterfallHistory
                        }
                        prev.copy(
                            hardwareInfo = hw,
                            peakFreqHz = snap.accelPeakFreqHz,
                            rmsMps2 = snap.accelRmsMps2,
                            spectrum = snap.vibrationSpectrum.copyOf(),
                            waterfallHistory = nextWf,
                            capturedSamplesCount = if (prev.isCapturingSpeech) tracker.capturedFrameCount() else prev.capturedSamplesCount,
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            hardwareInfo = hw,
                            capturedSamplesCount = if (it.isCapturingSpeech) tracker.capturedFrameCount() else it.capturedSamplesCount,
                        )
                    }
                }
                delay(POLL_MS)
            }
        }
    }

    fun stopStreaming() {
        pollJob?.cancel()
        pollJob = null
        tracker.stopStreaming()
        _uiState.update {
            it.copy(
                isStreaming = false,
                isCapturingSpeech = false,
                statusBanner = "Accelerometer FFT stream paused",
            )
        }
    }

    fun toggleWaterfallPause() {
        _uiState.update { it.copy(waterfallPaused = !it.waterfallPaused) }
    }

    fun clearWaterfall() {
        _uiState.update { it.copy(waterfallHistory = emptyList()) }
    }

    fun updateSpeedFactor(factor: Float) {
        _uiState.update { it.copy(speedFactor = factor.coerceIn(16f, 40f)) }
    }

    fun injectVibrationBenchmark() {
        if (!_uiState.value.nativeLibraryReady) return
        val fs = 400f
        val xyz = AccelBenchmarkGenerator.generateMechanicalVibration(fs, durationSec = 1.6f, fundamentalHz = 54f)
        AcousticCoreBridge.pushAccelerometerSamples(xyz, fs)
        val snap = AcousticCoreBridge.pollTelemetry(scratchTelemetry)
        if (snap != null) {
            _uiState.update { prev ->
                val filledWf = MutableList(12) { snap.vibrationSpectrum.copyOf() }
                prev.copy(
                    peakFreqHz = snap.accelPeakFreqHz,
                    rmsMps2 = snap.accelRmsMps2,
                    spectrum = snap.vibrationSpectrum.copyOf(),
                    waterfallHistory = (prev.waterfallHistory + filledWf).takeLast(MAX_WATERFALL_SLICES),
                    statusBanner = String.format(
                        Locale.US,
                        "Injected 54 Hz (+108/162 Hz) motor vibration benchmark -> peak %.1f Hz",
                        snap.accelPeakFreqHz,
                    ),
                )
            }
        }
    }

    fun toggleSpeechCapture() {
        if (_uiState.value.isCapturingSpeech) {
            val captured = tracker.stopSpeechCapture()
            captureFallbackBuffer.clear()
            for (v in captured) captureFallbackBuffer.add(v)
            _uiState.update {
                it.copy(
                    isCapturingSpeech = false,
                    capturedSamplesCount = captured.size / 3,
                    statusBanner = "Captured ${captured.size / 3} triaxial frames (${String.format(Locale.US, "%.1f", (captured.size / 3) / captureSampleRateHz)} s) ready to restore",
                )
            }
        } else {
            if (!_uiState.value.isStreaming) startStreaming()
            tracker.startSpeechCapture()
            _uiState.update {
                it.copy(
                    isCapturingSpeech = true,
                    capturedSamplesCount = 0,
                    statusBanner = "Recording chassis vibration -> play slowed 16x–40x audio on tablet/external speaker",
                )
            }
        }
    }

    fun injectSlowedSpeechBenchmark() {
        val factor = _uiState.value.speedFactor
        captureSampleRateHz = 400f
        val xyz = AccelBenchmarkGenerator.generateSlowedSpeechCapture(
            accelFsHz = captureSampleRateHz,
            speedFactor = factor,
            durationSec = 6f,
        )
        captureFallbackBuffer.clear()
        for (v in xyz) captureFallbackBuffer.add(v)
        _uiState.update {
            it.copy(
                isCapturingSpeech = false,
                capturedSamplesCount = xyz.size / 3,
                statusBanner = "Staged 6 s (${xyz.size / 3} frames) synthetic ${factor.toInt()}× slowed formant signal",
            )
        }
        reconstructSpeech()
    }

    fun reconstructSpeech() {
        val captured = if (captureFallbackBuffer.isNotEmpty()) {
            captureFallbackBuffer.toFloatArray()
        } else {
            tracker.stopSpeechCapture()
        }
        if (captured.size < 48 || !_uiState.value.nativeLibraryReady) {
            _uiState.update { it.copy(statusBanner = "Capture at least 16 accelerometer frames first") }
            return
        }
        val factor = _uiState.value.speedFactor
        val fs = captureSampleRateHz.coerceIn(50f, 2000f)

        viewModelScope.launch(Dispatchers.Default) {
            val restored = AcousticCoreBridge.reconstructSlowedSpeech(
                xyzInterleaved = captured,
                accelSampleRateHz = fs,
                speedFactor = factor,
                outputSampleRateHz = 16_000,
            )
            _uiState.update {
                it.copy(
                    restoredAudio = restored,
                    restoredSampleRateHz = 16_000,
                    statusBanner = if (restored.isNotEmpty()) {
                        String.format(
                            Locale.US,
                            "Restored %d samples (%.2f s @ 16 kHz) at %.0f× speed compensation",
                            restored.size,
                            restored.size / 16_000f,
                            factor,
                        )
                    } else {
                        "Insufficient samples for ${factor.toInt()}× time-scale restoration (capture longer)"
                    },
                )
            }
        }
    }

    fun playRestoredAudio() {
        val samples = _uiState.value.restoredAudio
        if (samples.isEmpty()) return
        stopPlayback()
        val track = WavExporter.playPcmSamples(samples, _uiState.value.restoredSampleRateHz)
        activeTrack = track
        _uiState.update { it.copy(isPlayingAudio = track != null) }
        if (track != null) {
            val durMs = ((samples.size * 1000L) / _uiState.value.restoredSampleRateHz).coerceAtLeast(100L)
            viewModelScope.launch {
                delay(durMs + 150L)
                _uiState.update { it.copy(isPlayingAudio = false) }
            }
        }
    }

    fun stopPlayback() {
        runCatching {
            activeTrack?.stop()
            activeTrack?.release()
        }
        activeTrack = null
        _uiState.update { it.copy(isPlayingAudio = false) }
    }

    fun exportAndShareWav(onShare: ((Intent) -> Unit)? = null) {
        val samples = _uiState.value.restoredAudio
        if (samples.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val dir = File(getApplication<Application>().filesDir, "wav_exports")
            val wavFile = WavExporter.writeWavFile(
                exportDir = dir,
                fileName = "echosense_restored_${stamp}_${_uiState.value.speedFactor.toInt()}x.wav",
                samples = samples,
                sampleRateHz = _uiState.value.restoredSampleRateHz,
            )
            _uiState.update {
                it.copy(
                    exportedWavFile = wavFile,
                    statusBanner = "Saved PCM-16 WAV (${wavFile.length() / 1024} KB): ${wavFile.name}",
                )
            }
            if (onShare != null) {
                val intent = WavExporter.buildShareWavIntent(getApplication(), wavFile)
                withContext(Dispatchers.Main) {
                    onShare(intent)
                }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        stopStreaming()
        stopPlayback()
    }
}
