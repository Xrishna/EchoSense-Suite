package com.echosense.suite.sleep

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SleepStageClassifierTest {

    @Test
    fun `epoch classifier distinguishes Deep REM Light and Awake accurately`() {
        assertThat(SleepStageClassifier.classifyEpoch(12.2f, 0.03f, 0, 0)).isEqualTo(SleepStage.DEEP)
        assertThat(SleepStageClassifier.classifyEpoch(18.0f, 0.19f, 0, 0)).isEqualTo(SleepStage.REM)
        assertThat(SleepStageClassifier.classifyEpoch(15.0f, 0.11f, 0, 0)).isEqualTo(SleepStage.LIGHT)
        assertThat(SleepStageClassifier.classifyEpoch(16.0f, 0.10f, 2, 0)).isEqualTo(SleepStage.AWAKE)
    }

    @Test
    fun `simulated overnight cycle records epochs movements apnea pauses and sleep efficiency`() {
        val classifier = SleepStageClassifier(epochDurationSeconds = 30)
        val sim = SleepSessionSimulator.generateCycle(durationMinutes = 6)

        for (f in sim) {
            classifier.addSample(
                elapsedSec = f.elapsedSec,
                respirationWave = f.wave,
                bpm = f.bpm,
                apneaCountTotal = f.apneaCountTotal,
                movementSpike = f.movementSpike,
            )
        }
        classifier.finalizePendingEpoch()

        val epochs = classifier.getEpochs()
        val summary = classifier.computeSummary(includePending = false)

        assertThat(epochs.size).isAtLeast(10)
        assertThat(summary.totalApneaCount).isEqualTo(1)
        assertThat(summary.tossAndTurnCount).isAtLeast(2)
        assertThat(summary.deepSeconds).isGreaterThan(0)
        assertThat(summary.sleepEfficiencyPct).isAtLeast(30f)
        assertThat(summary.sleepEfficiencyPct).isAtMost(99f)
    }
}
