package com.echosense.suite.accel

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WavAndAccelTest {

    @Test
    fun `wav encoder writes canonical 44-byte RIFF PCM16 header and clamped samples`() {
        val samples = floatArrayOf(0f, 0.5f, -0.5f, 1.4f, -1.4f)
        val wav = WavExporter.encodePcm16MonoWav(samples, sampleRateHz = 16_000)

        assertThat(wav.size).isEqualTo(44 + samples.size * 2)
        assertThat(String(wav.copyOfRange(0, 4), Charsets.US_ASCII)).isEqualTo("RIFF")
        assertThat(String(wav.copyOfRange(8, 12), Charsets.US_ASCII)).isEqualTo("WAVE")
        assertThat(String(wav.copyOfRange(12, 16), Charsets.US_ASCII)).isEqualTo("fmt ")
        assertThat(String(wav.copyOfRange(36, 40), Charsets.US_ASCII)).isEqualTo("data")

        val buf = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        buf.position(22)
        val channels = buf.short
        val sampleRate = buf.int
        buf.position(34)
        val bitsPerSample = buf.short
        buf.position(40)
        val dataSize = buf.int

        assertThat(channels.toInt()).isEqualTo(1)
        assertThat(sampleRate).isEqualTo(16_000)
        assertThat(bitsPerSample.toInt()).isEqualTo(16)
        assertThat(dataSize).isEqualTo(samples.size * 2)

        assertThat(buf.short.toInt()).isEqualTo(0)
        assertThat(buf.short.toInt()).isIn(16380..16386)
        assertThat(buf.short.toInt()).isIn(-16386..-16380)
        assertThat(buf.short.toInt()).isEqualTo(32767)
        assertThat(buf.short.toInt()).isEqualTo(-32767)
    }

    @Test
    fun `high rate timestamp estimator detects 400 Hz delivery cleanly`() {
        val timestamps = List(40) { i -> 1_000_000_000L + i * 2_500_000L } // 2.5 ms -> 400 Hz
        val estHz = HighRateAccelerometerTracker.computeRateFromTimestampsNs(timestamps)
        assertThat(estHz).isWithin(2f).of(400f)
    }
}
