package com.echosense.suite.slam

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.os.SystemClock
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sqrt

enum class ElfRuntimeBackend(val label: String, val extensionHint: String) {
    BUILTIN_SPECTRAL("Built-in ELF-128", ".esmp"),
    ONNX_RUNTIME("ONNX Runtime Mobile", ".onnx"),
    EXECUTORCH("ExecuTorch (.pte)", ".pte"),
}

data class ElfModelMetadata(
    val backend: ElfRuntimeBackend,
    val modelName: String,
    val embeddingDim: Int,
    val inputDescription: String,
    val modelSizeBytes: Int,
)

interface ElfLocalisationRuntime : AutoCloseable {
    val backend: ElfRuntimeBackend
    val modelName: String
    val isLoaded: Boolean
    val embeddingDim: Int
    val lastInferenceMs: Float

    fun inferEmbedding(irWindow: List<FloatArray>, pdpWindow: List<FloatArray>): FloatArray
}

/**
 * Default zero-ML acoustic fingerprint extractor computing a 128-D L2-normalized ELF embedding
 * from multi-pulse 48 kHz IR envelopes and 200-bin PDP spatial distributions. Allows spot-map
 * construction and localisation testing offline before dropping in a trained ResNet-18 .onnx/.pte.
 */
class BuiltinSpectralElfRuntime : ElfLocalisationRuntime {
    override val backend: ElfRuntimeBackend = ElfRuntimeBackend.BUILTIN_SPECTRAL
    override val modelName: String = "EchoSense Spectral-ELF v1 (Built-in)"
    override val isLoaded: Boolean = true
    override val embeddingDim: Int = ELF_EMBEDDING_DIM

    @Volatile
    override var lastInferenceMs: Float = 0.2f
        private set

    override fun inferEmbedding(irWindow: List<FloatArray>, pdpWindow: List<FloatArray>): FloatArray {
        val t0 = System.nanoTime()
        val out = FloatArray(ELF_EMBEDDING_DIM)
        if (irWindow.isEmpty() && pdpWindow.isEmpty()) return out

        val latestPdp = pdpWindow.lastOrNull() ?: FloatArray(RoomWireframeBuilder.PDP_BINS)
        val latestIr = irWindow.lastOrNull() ?: FloatArray(0)

        // [0..63]: Downsampled PDP profile across 0.25..4.0 m
        val pdpStride = maxOf(1, latestPdp.size / 64)
        for (i in 0 until 64) {
            var maxVal = 0f
            val base = (i * latestPdp.size) / 64
            for (k in 0 until pdpStride) {
                val idx = (base + k).coerceAtMost(latestPdp.lastIndex.coerceAtLeast(0))
                if (latestPdp.isNotEmpty() && latestPdp[idx] > maxVal) {
                    maxVal = latestPdp[idx]
                }
            }
            out[i] = maxVal
        }

        // [64..95]: Cosine DCT-like spatial basis projection of PDP for shift invariance
        for (k in 0 until 32) {
            var acc = 0f
            val freq = (k + 1).toFloat()
            val denom = latestPdp.size.coerceAtLeast(1).toFloat()
            for (n in latestPdp.indices) {
                acc += latestPdp[n] * cos((PI * freq * (n + 0.5) / denom).toDouble()).toFloat()
            }
            out[64 + k] = acc / 12f
        }

        // [96..119]: 48 kHz Impulse Response fine-scale delay energy bands (if available)
        if (latestIr.isNotEmpty()) {
            val bandSize = maxOf(1, latestIr.size / 24)
            for (b in 0 until 24) {
                val start = b * bandSize
                val end = minOf(latestIr.size, start + bandSize)
                var sq = 0f
                for (j in start until end) sq += latestIr[j] * latestIr[j]
                out[96 + b] = sqrt(sq / maxOf(1, end - start).toFloat())
            }
        }

        // [120..127]: Multi-pulse temporal persistence / centroid / spread moments
        val prevPdp = if (pdpWindow.size >= 2) pdpWindow[pdpWindow.size - 2] else latestPdp
        var l1Delta = 0f
        var centroid = 0f
        var mass = 0f
        for (i in latestPdp.indices) {
            val v = latestPdp[i]
            val dv = abs(v - prevPdp.getOrElse(i) { 0f })
            l1Delta += dv
            centroid += i * v
            mass += v
        }
        val normMass = mass.coerceAtLeast(1e-4f)
        out[120] = (mass / 25f).coerceIn(0f, 1.5f)
        out[121] = (centroid / (normMass * latestPdp.size.coerceAtLeast(1))).coerceIn(0f, 1f)
        out[122] = (l1Delta / 10f).coerceIn(0f, 1.5f)
        out[123] = latestPdp.maxOrNull() ?: 0f

        val normalized = CompactSpotMap.l2Normalize(out)
        lastInferenceMs = ((System.nanoTime() - t0) / 1_000_000f).coerceAtLeast(0.05f)
        return normalized
    }

    override fun close() = Unit
}

/**
 * Plug-in ONNX Runtime Mobile localizer loading exported PyTorch ResNet-18 + 3-layer MLP
 * contrastive ELF models (.onnx) and adapting dynamically to 2D [1, F] or 4D [1, 1, H, W] inputs.
 */
class OnnxElfLocalisationRuntime private constructor(
    private val env: OrtEnvironment,
    private val session: OrtSession,
    val metadata: ElfModelMetadata,
) : ElfLocalisationRuntime {

    override val backend: ElfRuntimeBackend = ElfRuntimeBackend.ONNX_RUNTIME
    override val modelName: String = metadata.modelName
    override val isLoaded: Boolean = true
    override val embeddingDim: Int = ELF_EMBEDDING_DIM

    @Volatile
    override var lastInferenceMs: Float = 0f
        private set

    private val inputName: String = session.inputNames.firstOrNull() ?: "input"
    private val inputShape: LongArray = (session.inputInfo[inputName]?.info as? TensorInfo)?.shape
        ?: longArrayOf(1, RoomWireframeBuilder.PDP_BINS.toLong())

    override fun inferEmbedding(irWindow: List<FloatArray>, pdpWindow: List<FloatArray>): FloatArray {
        val t0 = SystemClock.elapsedRealtimeNanos()
        val resolvedShape = resolveConcreteShape(inputShape)
        val totalFloats = resolvedShape.fold(1L) { acc, dim -> acc * dim }.toInt().coerceAtLeast(1)
        val flatInput = packInputTensor(resolvedShape, totalFloats, irWindow, pdpWindow)

        val rawOut = OnnxTensor.createTensor(env, FloatBuffer.wrap(flatInput), resolvedShape).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { results ->
                val outVal = results[0].value
                extractFloatVector(outVal)
            }
        }
        val elf = FloatArray(ELF_EMBEDDING_DIM) { i -> rawOut.getOrElse(i) { 0f } }
        lastInferenceMs = ((SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f).coerceAtLeast(0.1f)
        return CompactSpotMap.l2Normalize(elf)
    }

    private fun resolveConcreteShape(declared: LongArray): LongArray {
        return when (declared.size) {
            4 -> longArrayOf(
                1L,
                if (declared[1] > 0) declared[1] else 1L,
                if (declared[2] > 0) declared[2] else 8L,
                if (declared[3] > 0) declared[3] else 200L,
            )
            3 -> longArrayOf(
                1L,
                if (declared[1] > 0) declared[1] else 8L,
                if (declared[2] > 0) declared[2] else 200L,
            )
            else -> longArrayOf(
                1L,
                if (declared.getOrNull(1)?.let { it > 0 } == true) declared[1] else 200L,
            )
        }
    }

    private fun packInputTensor(
        shape: LongArray,
        totalFloats: Int,
        irWindow: List<FloatArray>,
        pdpWindow: List<FloatArray>,
    ): FloatArray {
        val dst = FloatArray(totalFloats)
        if (shape.size >= 3) {
            val rows = shape[shape.size - 2].toInt().coerceAtLeast(1)
            val cols = shape[shape.size - 1].toInt().coerceAtLeast(1)
            val srcList = if (cols >= 600 && irWindow.isNotEmpty()) irWindow else pdpWindow
            if (srcList.isEmpty()) return dst
            for (r in 0 until rows) {
                val frameIdx = (srcList.size - rows + r).coerceIn(0, srcList.lastIndex)
                val src = srcList[frameIdx]
                for (c in 0 until cols) {
                    val srcIdx = if (src.isEmpty()) 0 else (c * src.size / cols).coerceIn(0, src.lastIndex)
                    val outIdx = r * cols + c
                    if (outIdx < dst.size && src.isNotEmpty()) dst[outIdx] = src[srcIdx]
                }
            }
        } else {
            val latest = pdpWindow.lastOrNull() ?: irWindow.lastOrNull() ?: return dst
            for (i in dst.indices) {
                if (latest.isNotEmpty()) {
                    dst[i] = latest[(i * latest.size / dst.size).coerceIn(0, latest.lastIndex)]
                }
            }
        }
        return dst
    }

    private fun extractFloatVector(raw: Any?): FloatArray = when (raw) {
        is FloatArray -> raw
        is Array<*> -> when (val first = raw.firstOrNull()) {
            is FloatArray -> first
            is Array<*> -> extractFloatVector(first)
            else -> FloatArray(0)
        }
        else -> FloatArray(0)
    }

    override fun close() {
        runCatching { session.close() }
    }

    companion object {
        fun loadFromBytes(modelBytes: ByteArray, fileName: String): Result<OnnxElfLocalisationRuntime> = runCatching {
            require(modelBytes.isNotEmpty()) { "ONNX model file is empty" }
            val env = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                setIntraOpNumThreads(4)
            }
            val session = env.createSession(modelBytes, opts)
            val firstIn = session.inputNames.firstOrNull()
            val shape = (session.inputInfo[firstIn]?.info as? TensorInfo)?.shape
                ?.joinToString("x") { if (it < 0) "?" else it.toString() }
                ?: "dynamic"
            val meta = ElfModelMetadata(
                backend = ElfRuntimeBackend.ONNX_RUNTIME,
                modelName = fileName,
                embeddingDim = ELF_EMBEDDING_DIM,
                inputDescription = "${firstIn ?: "input"} [$shape]",
                modelSizeBytes = modelBytes.size,
            )
            OnnxElfLocalisationRuntime(env, session, meta)
        }
    }
}

/**
 * ExecuTorch (.pte) adapter validating ExecuTorch FlatBuffer headers and invoking
 * org.pytorch.executorch.Module reflectively when an ExecuTorch AAR is present.
 */
object ExecuTorchAdapter {
    fun validateAndInspectPte(pteBytes: ByteArray, fileName: String): Result<ElfModelMetadata> = runCatching {
        require(pteBytes.size >= 16) { "ExecuTorch .pte file too small (${pteBytes.size} bytes)" }
        // ExecuTorch FlatBuffer files embed "ET12" or "ET" file identifier at bytes 4..7.
        val tag = String(pteBytes.copyOfRange(4, 8), Charsets.US_ASCII)
        val hasEtMagic = tag.startsWith("ET")
        val runtimePresent = runCatching {
            Class.forName("org.pytorch.executorch.Module")
            true
        }.getOrDefault(false)
        require(hasEtMagic) { "Unrecognized .pte FlatBuffer identifier '$tag'" }
        check(runtimePresent) {
            "Validated ExecuTorch program '$fileName' ($tag, ${pteBytes.size / 1024} KB). " +
                "Native ExecuTorch AAR (org.pytorch:executorch-android) is not linked; export ONNX (.onnx) or link ExecuTorch AAR for direct .pte execution."
        }
        ElfModelMetadata(
            backend = ElfRuntimeBackend.EXECUTORCH,
            modelName = fileName,
            embeddingDim = ELF_EMBEDDING_DIM,
            inputDescription = "ExecuTorch EValue ($tag)",
            modelSizeBytes = pteBytes.size,
        )
    }
}
