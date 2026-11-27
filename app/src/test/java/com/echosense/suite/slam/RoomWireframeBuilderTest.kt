package com.echosense.suite.slam

import com.echosense.suite.nativebridge.ReflectorPeak
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class RoomWireframeBuilderTest {

    @Test
    fun `gravity-projected gyro integrates horizontal yaw even when tablet is tilted 35 degrees`() {
        val imu = ImuKinematics()
        // Tablet pitched 35 deg back toward user (gravity in device coords = (0, sin(35)*g, cos(35)*g))
        val tiltRad = (35.0 * PI / 180.0).toFloat()
        val ay = (9.80665f * sin(tiltRad))
        val az = (9.80665f * cos(tiltRad))
        var tNs = 1_000_000L
        repeat(10) {
            imu.onAccelerometer(0f, ay, az, tNs)
            tNs += 20_000_000L
        }

        // Rotate clockwise 90 deg around gravity at 1.0 rad/s (negated projection onto g_hat)
        val omega = (PI / 2.0).toFloat() // 90 deg/s for 1.0 second
        val gy = -(omega * sin(tiltRad))
        val gz = -(omega * cos(tiltRad))
        val dtNs = 20_000_000L // 50 Hz -> 50 steps = 1.0s
        var pose = imu.snapshot(tNs)
        repeat(51) {
            pose = imu.onGyroscope(0f, gy, gz, tNs)
            tNs += dtNs
        }

        assertThat(pose.unwrappedHeadingDeg).isWithin(5f).of(90f)
        assertThat(pose.pitchDeg).isWithin(3f).of(35f)
    }

    @Test
    fun `corner segmentation and u-PDP reconstruct 3D wireframe dimensions accurately`() {
        val builder = RoomWireframeBuilder()
        val simPulses = SyntheticRoomSimulator.simulateRectangularRoomWalk(
            widthM = 4.6f,
            lengthM = 3.4f,
            heightM = 2.75f,
            floorClearanceM = 0.95f,
            wallStandoffM = 0.85f,
        )

        var cornersTriggered = 0
        for ((seq, pose, pdp) in simPulses) {
            val status = builder.pushPulse(
                pulseSeq = seq,
                timestampNs = pose.latestTimestampNs,
                unwrappedHeadingDeg = pose.unwrappedHeadingDeg,
                pitchDeg = pose.pitchDeg,
                walkDistanceM = pose.walkDistanceM,
                directPathSnrDb = 24f,
                pdpBins = pdp,
                envelopeBins = pdp,
                topReflectors = listOf(ReflectorPeak(0.85f, 0.90f), ReflectorPeak(0.95f, 0.72f)),
            )
            if (status.cornerJustTriggered) cornersTriggered++
        }

        assertThat(cornersTriggered).isEqualTo(3) // 3 turns separate 4 walls
        val wf = builder.buildWireframe()

        assertThat(wf.isLoopClosed).isTrue()
        assertThat(wf.wallSegments).hasSize(4)
        assertThat(wf.uPdpFloorM).isWithin(0.12f).of(0.95f)
        assertThat(wf.uPdpCeilingM).isWithin(0.15f).of(1.80f)
        assertThat(wf.heightM).isWithin(0.20f).of(2.75f)
        assertThat(wf.widthM).isWithin(0.35f).of(4.60f)
        assertThat(wf.lengthM).isWithin(0.35f).of(3.40f)
        assertThat(wf.floorVertices).hasSize(4)
        assertThat(wf.loopClosureErrorM).isLessThan(0.25f)
        assertThat(wf.floorAreaM2).isWithin(2.0f).of(4.6f * 3.4f)
    }
}
