package com.echosense.suite.sleep

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class NightMotionTrackerTest {

    @Test
    fun `non-vital night tracker logs gross motion bursts and ambient dB without vitals`() {
        val tracker = NightMotionTracker()
        val ticks = NightMotionSimulator.generateNightWindow(durationMinutes = 6)

        for (tk in ticks) {
            tracker.addSample(
                elapsedSec = tk.elapsedSec,
                grossMotionEnergy = tk.motionEnergy,
                grossMotionSpike = tk.motionSpike,
                ambientDbSpl = tk.ambientDbSpl,
                motionEventCountTotal = tk.motionTotal,
                nocturnalBurstCountTotal = tk.burstTotal,
                nearestMotionDistanceM = tk.distanceM,
            )
        }

        val summary = tracker.summary(previousWindowDurationSec = 360)
        assertThat(summary.grossMotionCount).isEqualTo(4)
        assertThat(summary.nocturnalBurstCount).isEqualTo(3)
        assertThat(summary.peakAmbientDbSpl).isGreaterThan(60f)
        assertThat(summary.sleepWindowConsistencyPct).isGreaterThan(95f)
        assertThat(tracker.events().size).isEqualTo(7)
    }
}
