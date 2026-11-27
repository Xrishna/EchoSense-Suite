package com.echosense.suite.nativebridge

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TelemetryDecoderTest {

    @Test
    fun decodeTelemetrySnapshot_extractsHardwareMetricsEnvelopeAndPdp() {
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
        raw[41] = 42f // pulse seq

        // Envelope & PDP samples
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
        assertThat(snap.pulseSeq).isEqualTo(42)
        assertThat(snap.echoEnvelope[10]).isWithin(0.001f).of(0.91f)
        assertThat(snap.pdpBins[60]).isWithin(0.001f).of(0.68f)
        assertThat(snap.calibrationSnrDb[5]).isWithin(0.01f).of(28.5f)
        assertThat(snap.vibrationSpectrum[12]).isWithin(0.001f).of(0.44f)
    }
}
