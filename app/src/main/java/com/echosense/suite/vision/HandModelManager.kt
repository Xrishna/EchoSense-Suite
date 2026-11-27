package com.echosense.suite.vision

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder

class HandModelManager(private val context: Context) {

    companion object {
        const val ASSET_MODEL_NAME = "hand_landmarker.task"
        const val MODEL_DOWNLOAD_URL =
            "https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/latest/hand_landmarker.task"
    }

    private fun downloadedModelFile(): File =
        File(File(context.filesDir, "models"), ASSET_MODEL_NAME)

    fun isModelAvailable(): Boolean {
        val localFile = downloadedModelFile()
        if (localFile.exists() && localFile.length() > 100_000L) return true
        return runCatching {
            context.assets.open(ASSET_MODEL_NAME).use { true }
        }.getOrDefault(false)
    }

    fun loadDirectModelBuffer(): ByteBuffer? {
        val localFile = downloadedModelFile()
        if (localFile.exists() && localFile.length() > 100_000L) {
            return runCatching {
                val bytes = localFile.readBytes()
                ByteBuffer.allocateDirect(bytes.size).apply {
                    order(ByteOrder.nativeOrder())
                    put(bytes)
                    rewind()
                }
            }.getOrNull()
        }

        return runCatching {
            context.assets.open(ASSET_MODEL_NAME).use { input ->
                val bytes = input.readBytes()
                ByteBuffer.allocateDirect(bytes.size).apply {
                    order(ByteOrder.nativeOrder())
                    put(bytes)
                    rewind()
                }
            }
        }.getOrNull()
    }

    suspend fun downloadModel(onProgress: (Float) -> Unit): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val target = downloadedModelFile()
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, "$ASSET_MODEL_NAME.tmp")

            val conn = (URL(MODEL_DOWNLOAD_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                requestMethod = "GET"
            }
            conn.connect()
            if (conn.responseCode !in 200..299) {
                error("HTTP ${conn.responseCode} downloading MediaPipe hand model")
            }

            val totalBytes = conn.contentLengthLong.coerceAtLeast(1L)
            var downloaded = 0L
            conn.inputStream.use { input ->
                FileOutputStream(tmp).use { output ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        output.write(buf, 0, read)
                        downloaded += read
                        onProgress((downloaded.toFloat() / totalBytes).coerceIn(0f, 1f))
                    }
                }
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                error("Failed to finalize downloaded model file")
            }
            onProgress(1f)
            target
        }
    }
}
