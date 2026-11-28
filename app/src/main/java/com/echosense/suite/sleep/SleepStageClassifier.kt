package com.echosense.suite.sleep

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

enum class SleepStage(val label: String) {
    AWAKE("Awake"),
    LIGHT("Light"),
    DEEP("Deep"),
    REM("REM"),
}

@Serializable
data class SleepEpoch(
    val epochIndex: Int,
    val offsetSeconds: Int,
    val stageName: String,
    val meanBpm: Float,
    val breathCv: Float,
    val movementCount: Int,
    val apneaCount: Int,
) {
    val stage: SleepStage
        get() = SleepStage.entries.firstOrNull { it.name == stageName } ?: SleepStage.LIGHT
}

@Serializable
data class MovementMarker(
    val offsetSeconds: Int,
    val intensity: Float,
)

data class SleepSummaryMetrics(
    val durationSeconds: Int = 0,
    val avgBpm: Float = 0f,
    val totalApneaCount: Int = 0,
    val tossAndTurnCount: Int = 0,
    val sleepEfficiencyPct: Float = 0f,
    val awakeSeconds: Int = 0,
    val lightSeconds: Int = 0,
    val deepSeconds: Int = 0,
    val remSeconds: Int = 0,
)

/**
 * Classifies Sleep Stages (Awake / Light / Deep / REM) across rolling epochs using
 * respiratory rate variability (CV of rolling BPM / breath cycle intervals), gross movement
 * spike density, and apnea events.
 */
class SleepStageClassifier(
    val epochDurationSeconds: Int = DEFAULT_EPOCH_SECONDS,
) {
    companion object {
        const val DEFAULT_EPOCH_SECONDS = 30
        private const val MOVEMENT_DEBOUNCE_SEC = 2.5f

        fun classifyEpoch(
            meanBpm: Float,
            breathCv: Float,
            movementCount: Int,
            apneaDelta: Int,
        ): SleepStage {
            return when {
                movementCount >= 2 || (movementCount == 1 && breathCv > 0.14f) -> SleepStage.AWAKE
                meanBpm < 4f && apneaDelta == 0 -> SleepStage.AWAKE
                movementCount == 0 && meanBpm in 8.5f..16.5f && breathCv <= 0.09f -> SleepStage.DEEP
                movementCount == 0 && (breathCv >= 0.15f || (meanBpm > 17.5f && breathCv >= 0.11f)) -> SleepStage.REM
                else -> SleepStage.LIGHT
            }
        }
    }

    private val completedEpochs = mutableListOf<SleepEpoch>()
    private val movementMarkers = mutableListOf<MovementMarker>()

    private var currentEpochIndex = 0
    private var epochStartElapsedSec = 0f
    private var latestElapsedSec = 0f

    private val epochBpmSamples = mutableListOf<Float>()
    private var epochWaveSqSum = 0.0
    private var epochSampleCount = 0
    private var epochMovementCount = 0
    private var epochStartApneaCount = 0
    private var latestTotalApneaCount = 0

    private var lastMovementEventSec = -10f
    private var wasMovementSpike = false

    var currentStage: SleepStage = SleepStage.AWAKE
        private set

    fun reset() {
        completedEpochs.clear()
        movementMarkers.clear()
        currentEpochIndex = 0
        epochStartElapsedSec = 0f
        latestElapsedSec = 0f
        epochBpmSamples.clear()
        epochWaveSqSum = 0.0
        epochSampleCount = 0
        epochMovementCount = 0
        epochStartApneaCount = 0
        latestTotalApneaCount = 0
        lastMovementEventSec = -10f
        wasMovementSpike = false
        currentStage = SleepStage.AWAKE
    }

    fun addSample(
        elapsedSec: Float,
        respirationWave: Float,
        bpm: Float,
        apneaCountTotal: Int,
        movementSpike: Boolean,
    ): SleepStage {
        latestElapsedSec = elapsedSec.coerceAtLeast(latestElapsedSec)
        latestTotalApneaCount = maxOf(latestTotalApneaCount, apneaCountTotal)

        if (bpm in 4.0f..45.0f) {
            epochBpmSamples.add(bpm)
        }
        epochWaveSqSum += (respirationWave * respirationWave).toDouble()
        epochSampleCount += 1

        if (movementSpike && !wasMovementSpike && (elapsedSec - lastMovementEventSec) >= MOVEMENT_DEBOUNCE_SEC) {
            lastMovementEventSec = elapsedSec
            epochMovementCount += 1
            movementMarkers.add(
                MovementMarker(
                    offsetSeconds = elapsedSec.toInt().coerceAtLeast(0),
                    intensity = 1.0f,
                ),
            )
        }
        wasMovementSpike = movementSpike

        // Update live provisional classification even mid-epoch.
        currentStage = evaluateCurrentWindowStage()

        if (elapsedSec - epochStartElapsedSec >= epochDurationSeconds.toFloat()) {
            flushEpoch(elapsedSec)
        }
        return currentStage
    }

    fun finalizePendingEpoch(): List<SleepEpoch> {
        if (epochSampleCount > 0) {
            flushEpoch(latestElapsedSec)
        }
        return completedEpochs.toList()
    }

    private fun evaluateCurrentWindowStage(): SleepStage {
        val (meanBpm, cv) = computeMeanAndCv(epochBpmSamples)
        val apneaDelta = (latestTotalApneaCount - epochStartApneaCount).coerceAtLeast(0)
        return classifyEpoch(meanBpm, cv, epochMovementCount, apneaDelta)
    }

    private fun flushEpoch(elapsedSec: Float) {
        val (meanBpm, cv) = computeMeanAndCv(epochBpmSamples)
        val apneaDelta = (latestTotalApneaCount - epochStartApneaCount).coerceAtLeast(0)
        val stage = classifyEpoch(meanBpm, cv, epochMovementCount, apneaDelta)
        currentStage = stage

        completedEpochs.add(
            SleepEpoch(
                epochIndex = currentEpochIndex,
                offsetSeconds = epochStartElapsedSec.toInt().coerceAtLeast(0),
                stageName = stage.name,
                meanBpm = meanBpm,
                breathCv = cv,
                movementCount = epochMovementCount,
                apneaCount = apneaDelta,
            ),
        )

        currentEpochIndex += 1
        epochStartElapsedSec = elapsedSec
        epochBpmSamples.clear()
        epochWaveSqSum = 0.0
        epochSampleCount = 0
        epochMovementCount = 0
        epochStartApneaCount = latestTotalApneaCount
    }

    private fun computeMeanAndCv(samples: List<Float>): Pair<Float, Float> {
        if (samples.isEmpty()) return 0f to 0f
        val mean = samples.average().toFloat()
        if (mean < 1e-3f) return 0f to 0f
        var varSum = 0.0
        for (v in samples) {
            val d = v - mean
            varSum += d * d
        }
        val sd = sqrt(varSum / samples.size.toDouble()).toFloat()
        return mean to (sd / mean).coerceIn(0f, 1.5f)
    }

    fun getEpochs(): List<SleepEpoch> = completedEpochs.toList()

    fun getMovements(): List<MovementMarker> = movementMarkers.toList()

    fun computeSummary(includePending: Boolean = true): SleepSummaryMetrics {
        val list = if (includePending && epochSampleCount > 0) {
            val (mBpm, cv) = computeMeanAndCv(epochBpmSamples)
            val ap = (latestTotalApneaCount - epochStartApneaCount).coerceAtLeast(0)
            val st = classifyEpoch(mBpm, cv, epochMovementCount, ap)
            completedEpochs + SleepEpoch(
                epochIndex = currentEpochIndex,
                offsetSeconds = epochStartElapsedSec.toInt().coerceAtLeast(0),
                stageName = st.name,
                meanBpm = mBpm,
                breathCv = cv,
                movementCount = epochMovementCount,
                apneaCount = ap,
            )
        } else {
            completedEpochs.toList()
        }

        if (list.isEmpty()) {
            return SleepSummaryMetrics(
                durationSeconds = latestElapsedSec.toInt(),
                totalApneaCount = latestTotalApneaCount,
                tossAndTurnCount = movementMarkers.size,
            )
        }

        var awakeSec = 0
        var lightSec = 0
        var deepSec = 0
        var remSec = 0
        var bpmSum = 0f
        var bpmCount = 0

        for (ep in list) {
            val sec = epochDurationSeconds
            when (ep.stage) {
                SleepStage.AWAKE -> awakeSec += sec
                SleepStage.LIGHT -> lightSec += sec
                SleepStage.DEEP -> deepSec += sec
                SleepStage.REM -> remSec += sec
            }
            if (ep.meanBpm > 1f) {
                bpmSum += ep.meanBpm
                bpmCount += 1
            }
        }
        val totalStageSec = (awakeSec + lightSec + deepSec + remSec).coerceAtLeast(1)
        val asleepSec = lightSec + deepSec + remSec
        val efficiency = (asleepSec * 100f / totalStageSec.toFloat()).coerceIn(0f, 100f)

        return SleepSummaryMetrics(
            durationSeconds = maxOf(latestElapsedSec.toInt(), totalStageSec),
            avgBpm = if (bpmCount > 0) bpmSum / bpmCount else 0f,
            totalApneaCount = latestTotalApneaCount,
            tossAndTurnCount = movementMarkers.size,
            sleepEfficiencyPct = efficiency,
            awakeSeconds = awakeSec,
            lightSeconds = lightSec,
            deepSeconds = deepSec,
            remSeconds = remSec,
        )
    }

    fun encodeEpochsJson(): String = Json.encodeToString(completedEpochs)

    fun encodeMovementsJson(): String = Json.encodeToString(movementMarkers)
}

/**
 * Generates an accelerated 6-minute synthetic bedside sleep cycle (Awake -> Light -> Deep -> REM + 1 apnea pause)
 * for instant morning summary & UI validation during daytime testing.
 */
object SleepSessionSimulator {
    data class SimulatedFrame(
        val elapsedSec: Float,
        val wave: Float,
        val bpm: Float,
        val apneaAlert: Boolean,
        val apneaCountTotal: Int,
        val movementSpike: Boolean,
        val chestDistanceM: Float,
    )

    fun generateCycle(durationMinutes: Int = 6): List<SimulatedFrame> {
        val totalSec = durationMinutes * 60
        val out = ArrayList<SimulatedFrame>(totalSec * 2)
        var apneas = 0
        var inApneaBefore = false

        // 2 Hz UI/tracker ticks over accelerated overnight profile
        for (tick in 0 until (totalSec * 2)) {
            val t = tick * 0.5f
            val phase = t / totalSec.toFloat()
            val (baseBpm, jitter, movement, apneaNow) = when {
                phase < 0.14f -> Quad(17.5f, 2.8f, tick % 25 == 4, false) // Awake settling
                phase < 0.42f -> Quad(14.5f, 1.1f, false, false) // Light sleep
                phase < 0.68f -> Quad(12.2f, 0.45f, false, false) // Deep slow-wave sleep
                phase < 0.88f -> {
                    val isPause = t in (totalSec * 0.76f)..(totalSec * 0.76f + 13f)
                    Quad(17.8f, 3.3f, false, isPause) // REM + one >10s apnea pause
                }
                else -> Quad(16.0f, 1.8f, tick == totalSec * 2 - 20, false) // Morning wake-up
            }

            if (apneaNow && !inApneaBefore) {
                apneas += 1
            }
            inApneaBefore = apneaNow

            val mod = sin((tick * 0.47).toDouble()).toFloat() * jitter
            val bpm = (baseBpm + mod).coerceIn(8f, 26f)
            val wave = if (apneaNow) {
                0.002f * sin((2.0 * PI * 0.25 * t)).toFloat()
            } else {
                0.08f * sin((2.0 * PI * (bpm / 60.0) * t)).toFloat()
            }
            out.add(
                SimulatedFrame(
                    elapsedSec = t,
                    wave = wave,
                    bpm = if (apneaNow) 0f else bpm,
                    apneaAlert = apneaNow,
                    apneaCountTotal = apneas,
                    movementSpike = movement,
                    chestDistanceM = 0.68f + 0.02f * abs(sin(phase * 3.0).toFloat()),
                ),
            )
        }
        return out
    }

    private data class Quad(
        val bpm: Float,
        val jitter: Float,
        val move: Boolean,
        val apnea: Boolean,
    )
}
