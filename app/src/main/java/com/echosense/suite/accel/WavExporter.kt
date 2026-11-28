package com.echosense.suite.accel

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import androidx.core.content.FileProvider
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Encodes float mono PCM [-1.0..1.0] into standard 44-byte RIFF/WAVE 16-bit PCM files,
 * builds Android FileProvider share intents, and provides direct AudioTrack playback.
 */
object WavExporter {

    fun encodePcm16MonoWav(samples: FloatArray, sampleRateHz: Int = 16_000): ByteArray {
        val dataSize = samples.size * 2
        val totalSize = 44 + dataSize
        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)

        // RIFF chunk descriptor
        buf.put("RIFF".toByteArray(Charsets.US_ASCII))
        buf.putInt(36 + dataSize)
        buf.put("WAVE".toByteArray(Charsets.US_ASCII))

        // fmt sub-chunk
        buf.put("fmt ".toByteArray(Charsets.US_ASCII))
        buf.putInt(16) // PCM sub-chunk size
        buf.putShort(1) // PCM audio format
        buf.putShort(1) // Mono
        buf.putInt(sampleRateHz)
        buf.putInt(sampleRateHz * 2) // ByteRate = SampleRate * Channels * BitsPerSample/8
        buf.putShort(2) // BlockAlign = Channels * BitsPerSample/8
        buf.putShort(16) // BitsPerSample

        // data sub-chunk
        buf.put("data".toByteArray(Charsets.US_ASCII))
        buf.putInt(dataSize)
        for (s in samples) {
            val pcm = (s.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
            buf.putShort(pcm)
        }
        return buf.array()
    }

    fun writeWavFile(
        exportDir: File,
        fileName: String,
        samples: FloatArray,
        sampleRateHz: Int = 16_000,
    ): File {
        if (!exportDir.exists()) exportDir.mkdirs()
        val safeName = if (fileName.endsWith(".wav", ignoreCase = true)) fileName else "$fileName.wav"
        val outFile = File(exportDir, safeName)
        outFile.writeBytes(encodePcm16MonoWav(samples, sampleRateHz))
        return outFile
    }

    fun buildShareWavIntent(context: Context, wavFile: File): Intent {
        val authority = "${context.packageName}.fileprovider"
        val uri = FileProvider.getUriForFile(context, authority, wavFile)
        return Intent(Intent.ACTION_SEND).apply {
            type = "audio/wav"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "EchoSense Restored Speech Audio (${wavFile.name})")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun playPcmSamples(samples: FloatArray, sampleRateHz: Int = 16_000): AudioTrack? {
        if (samples.isEmpty()) return null
        val pcm = ShortArray(samples.size) { i ->
            (samples[i].coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
        }
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(pcm.size * 2)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRateHz)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(maxOf(minBuf, pcm.size * 2))
            .build()

        track.write(pcm, 0, pcm.size)
        track.play()
        return track
    }
}
