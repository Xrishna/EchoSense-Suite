package com.echosense.suite.nativebridge

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TelemetryDecoderTest {

    @Test
    fun decodeTelemetrySnapshot_extractsHardwareMetricsNightMotionAndPdp() {
        val raw = FloatArray(AcousticCoreBridge.TELEMETRY_BUFFER_SIZE)
        raw[0] = EngineMode.CHIRP_SONAR.code.toFloat()
        raw[1] = 1.0f
        raw[2] = 48_000f
        raw[3] = 1.0f
        raw[4] = 2.0f // AAudio
        raw[5] = 192f
        raw[6] = 0f
        raw[7] = 1f
        raw[8] = 31.4f // direct SNR dB
        raw[9] = 0.85f
        raw[10] = 0.02f
        raw[11] = 1.42f // peak 1 distance
        raw[12] = 0.68f // peak 1 amp
        raw[13] = 2.95f // peak 2 distance
        raw[14] = 0.34f // peak 2 amp
        raw[19] = 19_000f // rolloff Hz
        raw[32] = 0.42f // nightMotionEnergy
        raw[33] = 1.0f // nightMotionSpike
        raw[34] = 44.5f // nightAmbientDbSpl
        raw[35] = 3.0f // nightBurstCount
        raw[36] = 5.0f // nightMotionCount
        raw[37] = 0.82f // nightMotionDistanceM
        raw[41] = 42f // pulse seq

        // Envelope & PDP & Calibration & Vibration samples
        raw[42 + 10] = 0.91f
        raw[242 + 60] = 0.68f
        raw[442 + 5] = 28.5f
        raw[455 + 12] = 0.44f

        val snap = AcousticCoreBridge.decodeTelemetrySnapshot(raw)

        assertThat(snap.mode).isEqualTo(EngineMode.CHIRP_SONAR)
        assertThat(snap.isRunning).isTrue()
        assertThat(snap.sampleRateHz).isEqualTo(48_000)
        assertThat(snap.isExclusiveSharing).isTrue()
        assertThat(snap.audioApiLabel).isEqualTo("AAudio")
        assertThat(snap.framesPerBurst).isEqualTo(192)
        assertThat(snap.outputXruns).isEqualTo(1)
        assertThat(snap.directPathSnrDb).isWithin(0.01f).of(31.4f)
        assertThat(snap.topReflectors).hasSize(2)
        assertThat(snap.topReflectors[0].distanceMeters).isWithin(0.001f).of(1.42f)
        assertThat(snap.topReflectors[1].distanceMeters).isWithin(0.001f).of(2.95f)
        assertThat(snap.calibrationRolloffHz).isWithin(0.1f).of(19_000f)
        assertThat(snap.nightMotionEnergy).isWithin(0.01f).of(0.42f)
        assertThat(snap.nightMotionSpike).isTrue()
        assertThat(snap.nightAmbientDbSpl).isWithin(0.1f).of(44.5f)
        assertThat(snap.nightBurstCount).isEqualTo(3)
        assertThat(snap.nightMotionCount).isEqualTo(5)
        assertThat(snap.nightMotionDistanceM).isWithin(0.01f).of(0.82f)
        assertThat(snap.pulseSeq).isEqualTo(42)
        assertThat(snap.echoEnvelope[10]).isWithin(0.001f).of(0.91f)
        assertThat(snap.pdpBins[60]).isWithin(0.001f).of(0.68f)
        assertThat(snap.calibrationSnrDb[5]).isWithin(0.01f).of(28.5f)
        assertThat(snap.vibrationSpectrum[12]).isWithin(0.001f).of(0.44f)
    }

    @Test
    fun decodeWorkspace1LabSnapshot_extractsAcousticsCertiAptAndSpectrograms() {
        val scalars = FloatArray(24)
        scalars[0] = 0.52f // RT60
        scalars[1] = 6.4f // C50
        scalars[2] = 9.1f // C80
        scalars[3] = 0.96f // R2
        scalars[4] = -38.0f // 50 Hz hum dB
        scalars[6] = 1.0f // hum detected
        scalars[7] = 14_400f // coil whine Hz
        scalars[8] = 18.5f // coil whine SNR
        scalars[9] = 1.0f // coil whine detected
        scalars[17] = 0.08f // W1 eps
        scalars[18] = 0.18f // psi gap
        scalars[19] = 0.76f // certified LB

        val frc = FloatArray(AcousticCoreBridge.FRC_BANDS) { -it * 0.1f }
        val drv = FloatArray(AcousticCoreBridge.FRC_BANDS) { -it * 0.05f }
        val deepRoom = FloatArray(AcousticCoreBridge.DEEPROOM_SPEC_LEN) { 0.45f }
        val elf = FloatArray(AcousticCoreBridge.ELF_SPEC_LEN) { 0.65f }

        val lab = AcousticCoreBridge.decodeWorkspace1LabSnapshot(scalars, frc, drv, deepRoom, elf)
        assertThat(lab.rt60Sec).isWithin(0.01f).of(0.52f)
        assertThat(lab.c50Db).isWithin(0.01f).of(6.4f)
        assertThat(lab.humDetected).isTrue()
        assertThat(lab.coilWhineDetected).isTrue()
        assertThat(lab.coilWhineHz).isWithin(1f).of(14_400f)
        assertThat(lab.certifiedLowerBound).isWithin(0.01f).of(0.76f)
        assertThat(lab.deeproomSpec28x5).hasLength(AcousticCoreBridge.DEEPROOM_SPEC_LEN)
        assertThat(lab.elfSpec12x48).hasLength(AcousticCoreBridge.ELF_SPEC_LEN)
    }
}
