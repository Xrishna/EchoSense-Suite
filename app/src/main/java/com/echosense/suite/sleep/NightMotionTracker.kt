package com.echosense.suite.sleep

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.abs

enum class NightEventKind(val label: String) {
    GROSS_MOTION("Gross Motion"),
    ACOUSTIC_BURST("Snore/Cough/Bruxism Burst"),
}

@Serializable
data class NightMotionEvent(
    val offsetSeconds: Int,
    val kindName: String,
    val energy: Float,
    val ambientDbSpl: Float,
    val distanceM: Float,
) {
    val kind: NightEventKind
        get() = NightEventKind.entries.firstOrNull { it.name == kindName } ?: NightEventKind.GROSS_MOTION
}

data class NightActivitySummary(
    val durationSeconds: Int = 0,
    val meanAmbientDbSpl: Float = 32f,
    val peakAmbientDbSpl: Float = 32f,
    val grossMotionCount: Int = 0,
    val nocturnalBurstCount: Int = 0,
    val sleepWindowConsistencyPct: Float = 100f,
    val quietMinutesPct: Float = 100f,
)

/**
 * Tracks strictly non-vital nocturnal gross motion spikes, ambient dB SPL timeline,
 * snore/cough/bruxism impulsive burst cadence, and sleep-window schedule consistency.
 */
class NightMotionTracker {
    companion object {
        private val codec = Json { encodeDefaults = true }
    }

    private val timelineEvents = mutableListOf<NightMotionEvent>()
    private val dbSamples = mutableListOf<Float>()

    private var latestElapsedSec = 0f
    private var maxDbSpl = 32f
    private var totalMotionCount = 0
    private var totalBurstCount = 0
    private var wasMotionSpike = false
    private var quietSampleCount = 0

    fun reset() {
        timelineEvents.clear()
        dbSamples.clear()
        latestElapsedSec = 0f
        maxDbSpl = 32f
        totalMotionCount = 0
        totalBurstCount = 0
        wasMotionSpike = false
        quietSampleCount = 0
    }

    fun addSample(
        elapsedSec: Float,
        grossMotionEnergy: Float,
        grossMotionSpike: Boolean,
        ambientDbSpl: Float,
        motionEventCountTotal: Int,
        nocturnalBurstCountTotal: Int,
        nearestMotionDistanceM: Float,
    ) {
        latestElapsedSec = elapsedSec.coerceAtLeast(latestElapsedSec)
        dbSamples.add(ambientDbSpl)
        if (ambientDbSpl > maxDbSpl) maxDbSpl = ambientDbSpl
        if (!grossMotionSpike && ambientDbSpl < 50f) quietSampleCount += 1

        if (motionEventCountTotal > totalMotionCount || (grossMotionSpike && !wasMotionSpike)) {
            totalMotionCount = maxOf(totalMotionCount + 1, motionEventCountTotal)
            timelineEvents.add(
                NightMotionEvent(
                    offsetSeconds = elapsedSec.toInt().coerceAtLeast(0),
                    kindName = NightEventKind.GROSS_MOTION.name,
                    energy = grossMotionEnergy,
                    ambientDbSpl = ambientDbSpl,
                    distanceM = nearestMotionDistanceM,
                ),
            )
        }
        wasMotionSpike = grossMotionSpike

        if (nocturnalBurstCountTotal > totalBurstCount) {
            totalBurstCount = nocturnalBurstCountTotal
            timelineEvents.add(
                NightMotionEvent(
                    offsetSeconds = elapsedSec.toInt().coerceAtLeast(0),
                    kindName = NightEventKind.ACOUSTIC_BURST.name,
                    energy = grossMotionEnergy,
                    ambientDbSpl = ambientDbSpl,
                    distanceM = nearestMotionDistanceM,
                ),
            )
        }
    }

    fun events(): List<NightMotionEvent> = timelineEvents.toList()

    fun encodeEventsJson(): String = codec.encodeToString(timelineEvents)

    fun summary(previousWindowDurationSec: Int? = null): NightActivitySummary {
        val meanDb = if (dbSamples.isNotEmpty()) dbSamples.average().toFloat() else 32f
        val quietPct = if (dbSamples.isNotEmpty()) {
            (quietSampleCount * 100f / dbSamples.size.toFloat()).coerceIn(0f, 100f)
        } else {
            100f
        }
        val curDur = latestElapsedSec.toInt().coerceAtLeast(0)
        val consistency = if (previousWindowDurationSec != null && previousWindowDurationSec > 0 && curDur > 0) {
            val diffRatio = abs(curDur - previousWindowDurationSec).toFloat() / maxOf(curDur, previousWindowDurationSec).toFloat()
            (100f * (1f - diffRatio)).coerceIn(0f, 100f)
        } else {
            quietPct.coerceIn(70f, 100f)
        }
        return NightActivitySummary(
            durationSeconds = curDur,
            meanAmbientDbSpl = meanDb,
            peakAmbientDbSpl = maxDbSpl,
            grossMotionCount = totalMotionCount,
            nocturnalBurstCount = totalBurstCount,
            sleepWindowConsistencyPct = consistency,
            quietMinutesPct = quietPct,
        )
    }
}

object NightMotionSimulator {
    data class SimTick(
        val elapsedSec: Float,
        val motionEnergy: Float,
        val motionSpike: Boolean,
        val ambientDbSpl: Float,
        val motionTotal: Int,
        val burstTotal: Int,
        val distanceM: Float,
    )

    fun generateNightWindow(durationMinutes: Int = 6): List<SimTick> {
        val totalSec = durationMinutes * 60
        val out = ArrayList<SimTick>(totalSec)
        var motions = 0
        var bursts = 0
        for (sec in 0 until totalSec) {
            val isMove = sec in listOf(42, 115, 240, 318)
            val isBurst = sec in listOf(78, 184, 276)
            if (isMove) motions += 1
            if (isBurst) bursts += 1
            val energy = if (isMove) 0.19f else 0.012f
            val db = when {
                isBurst -> 66.5f
                isMove -> 48.0f
                else -> 31.5f + ((sec % 7) * 0.4f)
            }
            out.add(
                SimTick(
                    elapsedSec = sec.toFloat(),
                    motionEnergy = energy,
                    motionSpike = isMove,
                    ambientDbSpl = db,
                    motionTotal = motions,
                    burstTotal = bursts,
                    distanceM = if (isMove) 0.95f else 1.15f,
                ),
            )
        }
        return out
    }
}
