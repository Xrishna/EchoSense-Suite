package com.echosense.suite.nativebridge

import android.content.Context
import java.util.concurrent.atomic.AtomicBoolean

enum class EngineMode(val code: Int) {
    CHIRP_SONAR(0),
    DUAL_DOPPLER(1),
    NIGHT_MOTION(2),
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
    val nightMotionEnergy: Float = 0f,
    val nightMotionSpike: Boolean = false,
    val nightAmbientDbSpl: Float = 32f,
    val nightBurstCount: Int = 0,
    val nightMotionCount: Int = 0,
    val nightMotionDistanceM: Float = 1.0f,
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

data class Workspace1LabSnapshot(
    val rt60Sec: Float = 0f,
    val c50Db: Float = 0f,
    val c80Db: Float = 0f,
    val decayR2: Float = 0f,
    val hum50HzDb: Float = -120f,
    val hum60HzDb: Float = -120f,
    val humDetected: Boolean = false,
    val coilWhineHz: Float = 0f,
    val coilWhineSnrDb: Float = 0f,
    val coilWhineDetected: Boolean = false,
    val howlNotchHz: Float = 0f,
    val howlNotchProminenceDb: Float = 0f,
    val pitchHz: Float = 0f,
    val pitchConfidence: Float = 0f,
    val certiAptRolloffHz: Float = 20_000f,
    val ambientNoiseDbfs: Float = -60f,
    val micDriftDb: Float = 0f,
    val wassersteinEps: Float = 0f,
    val psiGap: Float = 0f,
    val certifiedLowerBound: Float = 0.92f,
    val certiAptActive: Boolean = false,
    val certiAptProgress: Float = 0f,
    val driverThdRattle: Float = 0f,
    val sweepActive: Boolean = false,
    val frcBandDb: FloatArray = FloatArray(AcousticCoreBridge.FRC_BANDS),
    val driverBandDb: FloatArray = FloatArray(AcousticCoreBridge.FRC_BANDS),
    val deeproomSpec28x5: FloatArray = FloatArray(AcousticCoreBridge.DEEPROOM_SPEC_LEN),
    val elfSpec12x48: FloatArray = FloatArray(AcousticCoreBridge.ELF_SPEC_LEN),
)

data class HardwareCapabilitiesProbe(
    val rate48kOk: Boolean = true,
    val rate96kOk: Boolean = false,
    val rate192kOk: Boolean = false,
    val exclusiveInOk: Boolean = false,
    val exclusiveOutOk: Boolean = false,
    val stereoMicInputOk: Boolean = false,
    val aaudioActive: Boolean = false,
    val framesPerBurst: Int = 192,
    val defaultRateHz: Int = 48_000,
)

object AcousticCoreBridge {
    const val TELEMETRY_BUFFER_SIZE = 600
    const val PDP_BINS = 200
    const val TRACE_48K_LEN = 1120
    const val CALIBRATION_STEP_COUNT = 13
    const val VIBRATION_SPECTRUM_BINS = 128
    const val FRC_BANDS = 64
    const val DEEPROOM_BINS = 28
    const val DEEPROOM_FRAMES = 5
    const val DEEPROOM_SPEC_LEN = DEEPROOM_BINS * DEEPROOM_FRAMES
    const val ELF_SPEC_ROWS = 12
    const val ELF_SPEC_COLS = 48
    const val ELF_SPEC_LEN = ELF_SPEC_ROWS * ELF_SPEC_COLS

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

    fun configureNightMotion(
        lowHz: Float = 18_000f,
        highHz: Float = 20_000f,
        useCwMode: Boolean = false,
        sweepMs: Float = 40f,
    ) {
        if (isAvailable()) {
            nativeConfigureNightMotion(lowHz, highHz, useCwMode, sweepMs)
        }
    }

    fun configureChirpEnv(useDeepRoomPulse: Boolean, ambientTempC: Float) {
        if (isAvailable()) {
            nativeConfigureChirpEnv(useDeepRoomPulse, ambientTempC)
        }
    }

    fun startCertiAptSweep(stealth20Pct: Boolean): Boolean {
        if (!isAvailable()) return false
        return nativeStartCertiAptSweep(stealth20Pct)
    }

    fun stopCertiAptSweep() {
        if (isAvailable()) nativeStopCertiAptSweep()
    }

    fun startAcousticSweep(
        channelTarget: Int = 0,
        lowHz: Float = 40f,
        highHz: Float = 20_000f,
        durationMs: Float = 1200f,
    ): Boolean {
        if (!isAvailable()) return false
        return nativeStartAcousticSweep(channelTarget, lowHz, highHz, durationMs)
    }

    fun probeHardwareCapabilities(): HardwareCapabilitiesProbe {
        if (!isAvailable()) return HardwareCapabilitiesProbe()
        val out = IntArray(9)
        val count = nativeProbeHardwareCapabilities(out)
        if (count < 9) return HardwareCapabilitiesProbe()
        return HardwareCapabilitiesProbe(
            rate48kOk = out[0] > 0,
            rate96kOk = out[1] > 0,
            rate192kOk = out[2] > 0,
            exclusiveInOk = out[3] > 0,
            exclusiveOutOk = out[4] > 0,
            stereoMicInputOk = out[5] > 0,
            aaudioActive = out[6] > 0,
            framesPerBurst = out[7].coerceAtLeast(32),
            defaultRateHz = out[8].coerceAtLeast(8000),
        )
    }

    fun pollWorkspace1Lab(
        scalars: FloatArray = FloatArray(24),
        frcDb: FloatArray = FloatArray(FRC_BANDS),
        driverDb: FloatArray = FloatArray(FRC_BANDS),
        deeproom: FloatArray = FloatArray(DEEPROOM_SPEC_LEN),
        elfSpec: FloatArray = FloatArray(ELF_SPEC_LEN),
    ): Workspace1LabSnapshot? {
        if (!isAvailable()) return null
        val n = nativePollWorkspace1Lab(scalars, frcDb, driverDb, deeproom, elfSpec)
        if (n <= 0) return null
        return decodeWorkspace1LabSnapshot(scalars, frcDb, driverDb, deeproom, elfSpec)
    }

    fun decodeWorkspace1LabSnapshot(
        scalars: FloatArray,
        frcDb: FloatArray,
        driverDb: FloatArray,
        deeproom: FloatArray,
        elfSpec: FloatArray,
    ): Workspace1LabSnapshot {
        require(scalars.size >= 24)
        return Workspace1LabSnapshot(
            rt60Sec = scalars[0],
            c50Db = scalars[1],
            c80Db = scalars[2],
            decayR2 = scalars[3],
            hum50HzDb = scalars[4],
            hum60HzDb = scalars[5],
            humDetected = scalars[6] > 0.5f,
            coilWhineHz = scalars[7],
            coilWhineSnrDb = scalars[8],
            coilWhineDetected = scalars[9] > 0.5f,
            howlNotchHz = scalars[10],
            howlNotchProminenceDb = scalars[11],
            pitchHz = scalars[12],
            pitchConfidence = scalars[13],
            certiAptRolloffHz = scalars[14],
            ambientNoiseDbfs = scalars[15],
            micDriftDb = scalars[16],
            wassersteinEps = scalars[17],
            psiGap = scalars[18],
            certifiedLowerBound = scalars[19],
            certiAptActive = scalars[20] > 0.5f,
            certiAptProgress = scalars[21],
            driverThdRattle = scalars[22],
            sweepActive = scalars[23] > 0.5f,
            frcBandDb = frcDb.copyOf(FRC_BANDS),
            driverBandDb = driverDb.copyOf(FRC_BANDS),
            deeproomSpec28x5 = deeproom.copyOf(DEEPROOM_SPEC_LEN),
            elfSpec12x48 = elfSpec.copyOf(ELF_SPEC_LEN),
        )
    }

    fun exportRoomIrWav(sampleRateHz: Int = 48_000): ByteArray {
        if (!isAvailable()) return ByteArray(0)
        return nativeExportRoomIrWav(sampleRateHz)
    }

    fun synthesizeMaskingNoise(
        samples: Int = 24_000,
        sampleRateHz: Int = 48_000,
        kind: Int = 1,
        centerHz: Float = 1000f,
    ): FloatArray {
        if (!isAvailable()) return FloatArray(0)
        return nativeSynthesizeMaskingNoise(samples, sampleRateHz, kind, centerHz)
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
            nightMotionEnergy = buf[32],
            nightMotionSpike = buf[33] > 0.5f,
            nightAmbientDbSpl = buf[34],
            nightBurstCount = buf[35].toInt(),
            nightMotionCount = buf[36].toInt(),
            nightMotionDistanceM = buf[37],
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
    private external fun nativeConfigureChirpEnv(useDeepRoomPulse: Boolean, ambientTempC: Float)
    private external fun nativeConfigureDoppler(
        leftHz: Float,
        rightHz: Float,
        sensitivity: Float,
        displayRotation: Int,
    )
    private external fun nativeConfigureNightMotion(
        lowHz: Float,
        highHz: Float,
        useCwMode: Boolean,
        sweepMs: Float,
    )
    private external fun nativeStartCertiAptSweep(stealth20Pct: Boolean): Boolean
    private external fun nativeStopCertiAptSweep()
    private external fun nativeStartAcousticSweep(
        channelTarget: Int,
        lowHz: Float,
        highHz: Float,
        durationMs: Float,
    ): Boolean
    private external fun nativeProbeHardwareCapabilities(outCaps: IntArray): Int
    private external fun nativePollWorkspace1Lab(
        outScalars: FloatArray,
        outFrcDb: FloatArray,
        outDriverDb: FloatArray,
        outDeeproom: FloatArray,
        outElf: FloatArray,
    ): Int
    private external fun nativeExportRoomIrWav(sampleRateHz: Int): ByteArray
    private external fun nativeSynthesizeMaskingNoise(
        samples: Int,
        sampleRateHz: Int,
        kind: Int,
        centerHz: Float,
    ): FloatArray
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
