package com.echosense.suite.nativebridge

import android.content.Context
import java.util.concurrent.atomic.AtomicBoolean

enum class EngineMode(val code: Int) {
    CHIRP_SONAR(0),
    DUAL_DOPPLER(1),
    SLEEP_FMCW(2),
    ACCEL_LAB(3);

    companion object {
        fun fromCode(code: Int): EngineMode = entries.firstOrNull { it.code == code } ?: CHIRP_SONAR
    }
}

enum class DopplerEvent(val code: Int) {
    NONE(0),
    SWIPE_LEFT(1),
    SWIPE_RIGHT(2),
    AIR_TAP(3),
    RAPID_WAVE(4);

    companion object {
        fun fromCode(code: Int): DopplerEvent = entries.firstOrNull { it.code == code } ?: NONE
    }
}

data class ReflectorPeak(
    val distanceMeters: Float,
    val amplitude: Float,
)

data class TelemetrySnapshot(
    val mode: EngineMode = EngineMode.CHIRP_SONAR,
    val isRunning: Boolean = false,
    val sampleRateHz: Int = 48_000,
    val isExclusiveSharing: Boolean = false,
    val audioApiCode: Int = 0,
    val framesPerBurst: Int = 192,
    val inputXruns: Int = 0,
    val outputXruns: Int = 0,
    val directPathSnrDb: Float = 0f,
    val directPathPeak: Float = 0f,
    val noiseFloorRms: Float = 0f,
    val topReflectors: List<ReflectorPeak> = emptyList(),
    val calibrationActive: Boolean = false,
    val calibrationProgress: Float = 0f,
    val calibrationRolloffHz: Float = 20_000f,
    val recommendedChirpLowHz: Float = 15_000f,
    val recommendedChirpHighHz: Float = 20_000f,
    val recommendedDopplerLeftHz: Float = 18_500f,
    val recommendedDopplerRightHz: Float = 19_800f,
    val recommendedDopplerSensitivity: Float = 1.0f,
    val dopplerEvent: DopplerEvent = DopplerEvent.NONE,
    val dopplerEventSeq: Int = 0,
    val dopplerSlidePosition: Float = 0f,
    val dopplerSlideVelocity: Float = 0f,
    val dopplerLowerBandRms: Float = 0f,
    val dopplerLeftEnergy: Float = 0f,
    val dopplerRightEnergy: Float = 0f,
    val sleepRespirationWave: Float = 0f,
    val sleepBpm: Float = 0f,
    val sleepApneaAlert: Boolean = false,
    val sleepApneaCount: Int = 0,
    val sleepMovementSpike: Boolean = false,
    val sleepChestDistanceM: Float = 0.65f,
    val accelSampleRateHz: Float = 400f,
    val accelPeakFreqHz: Float = 0f,
    val accelRmsMps2: Float = 0f,
    val pulseSeq: Int = 0,
    val echoEnvelope: FloatArray = FloatArray(AcousticCoreBridge.PDP_BINS),
    val pdpBins: FloatArray = FloatArray(AcousticCoreBridge.PDP_BINS),
    val calibrationSnrDb: FloatArray = FloatArray(AcousticCoreBridge.CALIBRATION_STEP_COUNT),
    val vibrationSpectrum: FloatArray = FloatArray(AcousticCoreBridge.VIBRATION_SPECTRUM_BINS),
) {
    val audioApiLabel: String
        get() = when (audioApiCode) {
            2 -> "AAudio"
            1 -> "OpenSL ES"
            else -> "Auto"
        }

    val sharingModeLabel: String
        get() = if (isExclusiveSharing) "Exclusive" else "Shared"
}

object AcousticCoreBridge {
    const val TELEMETRY_BUFFER_SIZE = 600
    const val PDP_BINS = 200
    const val TRACE_48K_LEN = 1120
    const val CALIBRATION_STEP_COUNT = 13
    const val VIBRATION_SPECTRUM_BINS = 128

    private const val ENVELOPE_OFFSET = 42
    private const val PDP_OFFSET = 242
    private const val CALIB_SNR_OFFSET = 442
    private const val VIBRATION_OFFSET = 455

    private val libraryLoaded = AtomicBoolean(false)
    private val contextInitialized = AtomicBoolean(false)

    @Volatile
    var lastLoadError: String? = null
        private set

    fun ensureInitialized(context: Context): Boolean {
        if (!libraryLoaded.get()) {
            val loaded = runCatching {
                System.loadLibrary("acoustic_core")
                true
            }.onFailure { err ->
                lastLoadError = err.message ?: err::class.java.simpleName
            }.getOrDefault(false)
            if (!loaded) return false
            libraryLoaded.set(true)
        }
        if (contextInitialized.compareAndSet(false, true)) {
            val ok = runCatching { nativeInit(context.applicationContext) }.getOrDefault(false)
            if (!ok) {
                contextInitialized.set(false)
                return false
            }
        }
        return true
    }

    fun isAvailable(): Boolean = libraryLoaded.get() && contextInitialized.get()

    fun startEngine(mode: EngineMode, sampleRateHz: Int = 48_000, outputGain: Float = 0.40f): Boolean {
        if (!isAvailable()) return false
        return nativeStartEngine(mode.code, sampleRateHz, outputGain)
    }

    fun stopEngine() {
        if (isAvailable()) nativeStopEngine()
    }

    fun setMode(mode: EngineMode) {
        if (isAvailable()) nativeSetMode(mode.code)
    }

    fun setOutputGain(outputGain: Float) {
        if (isAvailable()) nativeSetOutputGain(outputGain)
    }

    fun configureChirp(
        lowHz: Float,
        highHz: Float,
        durationMs: Float = 10f,
        intervalMs: Float = 100f,
        clutterThreshold: Float = 0.15f,
        echoGain: Float = 0.12f,
    ) {
        if (isAvailable()) {
            nativeConfigureChirp(lowHz, highHz, durationMs, intervalMs, clutterThreshold, echoGain)
        }
    }

    fun configureDoppler(
        leftHz: Float,
        rightHz: Float,
        sensitivity: Float = 1.0f,
        displayRotation: Int = 0,
    ) {
        if (isAvailable()) {
            nativeConfigureDoppler(leftHz, rightHz, sensitivity, displayRotation)
        }
    }

    fun configureSleep(
        lowHz: Float = 18_000f,
        highHz: Float = 20_000f,
        useCwMode: Boolean = false,
        sweepMs: Float = 40f,
    ) {
        if (isAvailable()) {
            nativeConfigureSleep(lowHz, highHz, useCwMode, sweepMs)
        }
    }

    fun startCalibration(): Boolean {
        if (!isAvailable()) return false
        return nativeStartCalibration()
    }

    fun stopCalibration() {
        if (isAvailable()) nativeStopCalibration()
    }

    fun pushAccelerometerSamples(xyzInterleaved: FloatArray, sampleRateHz: Float) {
        if (isAvailable() && xyzInterleaved.isNotEmpty()) {
            nativePushAccelerometerSamples(xyzInterleaved, sampleRateHz)
        }
    }

    fun reconstructSlowedSpeech(
        xyzInterleaved: FloatArray,
        accelSampleRateHz: Float,
        speedFactor: Float,
        outputSampleRateHz: Int = 16_000,
    ): FloatArray {
        if (!isAvailable() || xyzInterleaved.isEmpty()) return FloatArray(0)
        return nativeReconstructSlowedSpeech(xyzInterleaved, accelSampleRateHz, speedFactor, outputSampleRateHz)
    }

    fun pollTelemetry(scratchBuffer: FloatArray): TelemetrySnapshot? {
        if (!isAvailable() || scratchBuffer.size < TELEMETRY_BUFFER_SIZE) return null
        val copied = nativePollTelemetry(scratchBuffer)
        if (copied <= 0) return null
        return decodeTelemetrySnapshot(scratchBuffer)
    }

    fun copyLatestChirpTrace48k(outIr48k: FloatArray, outRawRx48k: FloatArray): Int {
        if (!isAvailable() || outIr48k.size < TRACE_48K_LEN || outRawRx48k.size < TRACE_48K_LEN) {
            return -1
        }
        return nativeCopyLatestChirpTrace48k(outIr48k, outRawRx48k)
    }

    fun decodeTelemetrySnapshot(buf: FloatArray): TelemetrySnapshot {
        require(buf.size >= TELEMETRY_BUFFER_SIZE) {
            "Telemetry buffer must be at least $TELEMETRY_BUFFER_SIZE floats, got ${buf.size}"
        }
        val peaks = buildList {
            for (slot in 0 until 3) {
                val dist = buf[11 + slot * 2]
                val amp = buf[12 + slot * 2]
                if (dist > 0f && amp > 0f) {
                    add(ReflectorPeak(distanceMeters = dist, amplitude = amp))
                }
            }
        }
        return TelemetrySnapshot(
            mode = EngineMode.fromCode(buf[0].toInt()),
            isRunning = buf[1] > 0.5f,
            sampleRateHz = buf[2].toInt().coerceAtLeast(8000),
            isExclusiveSharing = buf[3] > 0.5f,
            audioApiCode = buf[4].toInt(),
            framesPerBurst = buf[5].toInt(),
            inputXruns = buf[6].toInt(),
            outputXruns = buf[7].toInt(),
            directPathSnrDb = buf[8],
            directPathPeak = buf[9],
            noiseFloorRms = buf[10],
            topReflectors = peaks,
            calibrationActive = buf[17] > 0.5f,
            calibrationProgress = buf[18].coerceIn(0f, 1f),
            calibrationRolloffHz = buf[19],
            recommendedChirpLowHz = buf[20],
            recommendedChirpHighHz = buf[21],
            recommendedDopplerLeftHz = buf[22],
            recommendedDopplerRightHz = buf[23],
            recommendedDopplerSensitivity = buf[24],
            dopplerEvent = DopplerEvent.fromCode(buf[25].toInt()),
            dopplerEventSeq = buf[26].toInt(),
            dopplerSlidePosition = buf[27],
            dopplerSlideVelocity = buf[28],
            dopplerLowerBandRms = buf[29],
            dopplerLeftEnergy = buf[30],
            dopplerRightEnergy = buf[31],
            sleepRespirationWave = buf[32],
            sleepBpm = buf[33],
            sleepApneaAlert = buf[34] > 0.5f,
            sleepApneaCount = buf[35].toInt(),
            sleepMovementSpike = buf[36] > 0.5f,
            sleepChestDistanceM = buf[37],
            accelSampleRateHz = buf[38],
            accelPeakFreqHz = buf[39],
            accelRmsMps2 = buf[40],
            pulseSeq = buf[41].toInt(),
            echoEnvelope = buf.copyOfRange(ENVELOPE_OFFSET, ENVELOPE_OFFSET + PDP_BINS),
            pdpBins = buf.copyOfRange(PDP_OFFSET, PDP_OFFSET + PDP_BINS),
            calibrationSnrDb = buf.copyOfRange(CALIB_SNR_OFFSET, CALIB_SNR_OFFSET + CALIBRATION_STEP_COUNT),
            vibrationSpectrum = buf.copyOfRange(VIBRATION_OFFSET, VIBRATION_OFFSET + VIBRATION_SPECTRUM_BINS),
        )
    }

    private external fun nativeInit(context: Context): Boolean
    private external fun nativeStartEngine(mode: Int, sampleRateHz: Int, outputGain: Float): Boolean
    private external fun nativeStopEngine()
    private external fun nativeSetOutputGain(outputGain: Float)
    private external fun nativeSetMode(mode: Int)
    private external fun nativeConfigureChirp(
        lowHz: Float,
        highHz: Float,
        durationMs: Float,
        intervalMs: Float,
        clutterThreshold: Float,
        echoGain: Float,
    )
    private external fun nativeConfigureDoppler(
        leftHz: Float,
        rightHz: Float,
        sensitivity: Float,
        displayRotation: Int,
    )
    private external fun nativeConfigureSleep(
        lowHz: Float,
        highHz: Float,
        useCwMode: Boolean,
        sweepMs: Float,
    )
    private external fun nativeStartCalibration(): Boolean
    private external fun nativeStopCalibration()
    private external fun nativePushAccelerometerSamples(xyzInterleaved: FloatArray, sampleRateHz: Float)
    private external fun nativeReconstructSlowedSpeech(
        xyzInterleaved: FloatArray,
        accelSampleRateHz: Float,
        speedFactor: Float,
        outputSampleRateHz: Int,
    ): FloatArray
    private external fun nativePollTelemetry(outFloats: FloatArray): Int
    private external fun nativeCopyLatestChirpTrace48k(outIr48k: FloatArray, outRawRx48k: FloatArray): Int
}
