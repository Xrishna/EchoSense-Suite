package com.echosense.suite.slam

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

const val ELF_EMBEDDING_DIM = 128
const val MAX_SPOT_MAP_BYTES = 4 * 1024 * 1024 // < 4 MB compact spot map budget

data class SpotAnchor(
    val id: Int,
    val wallIndex: Int,
    val xM: Float,
    val yM: Float,
    val yawDeg: Float,
    val embedding: FloatArray,
)

data class SpotMatchCandidate(
    val anchor: SpotAnchor,
    val similarity: Float,
)

data class LocalisationEstimate(
    val estimatedXM: Float,
    val estimatedYM: Float,
    val estimatedYawDeg: Float,
    val confidence: Float,
    val uncertaintyRadiusM: Float,
    val matchedAnchorId: Int,
    val matchedWallIndex: Int,
    val topCandidates: List<SpotMatchCandidate>,
    val isTrajectoryMode: Boolean,
)

@Serializable
private data class SpotAnchorJson(
    val id: Int,
    val wallIndex: Int,
    val xM: Float,
    val yM: Float,
    val yawDeg: Float,
    val embedding: List<Float>,
)

@Serializable
private data class SpotMapJson(
    val mapName: String = "echosense_room_map",
    val embeddingDim: Int = ELF_EMBEDDING_DIM,
    val widthM: Float = 0f,
    val lengthM: Float = 0f,
    val heightM: Float = 2.65f,
    val anchors: List<SpotAnchorJson>,
)

/**
 * Compact (< 4 MB) int8-quantized acoustic ELF spot map with O(N) one-shot localization
 * and particle/HMM sequential trajectory localization.
 */
class CompactSpotMap(
    val mapName: String,
    val widthM: Float,
    val lengthM: Float,
    val heightM: Float,
    val anchors: List<SpotAnchor>,
    val serializedSizeBytes: Int = estimateCompactBinaryBytes(anchors.size),
) {
    companion object {
        const val BINARY_MAGIC = "ESMP"
        const val BINARY_VERSION = 1

        fun estimateCompactBinaryBytes(anchorCount: Int): Int =
            28 + anchorCount * (24 + ELF_EMBEDDING_DIM)

        fun l2Normalize(vec: FloatArray): FloatArray {
            var normSq = 0.0
            for (v in vec) normSq += v * v
            val inv = if (normSq > 1e-12) (1.0 / sqrt(normSq)).toFloat() else 0f
            return FloatArray(vec.size) { i -> vec[i] * inv }
        }

        private val jsonCodec = Json {
            ignoreUnknownKeys = true
            prettyPrint = false
        }

        fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
            val n = minOf(a.size, b.size)
            var dot = 0f
            var na = 0f
            var nb = 0f
            for (i in 0 until n) {
                dot += a[i] * b[i]
                na += a[i] * a[i]
                nb += b[i] * b[i]
            }
            val denom = sqrt(na * nb)
            return if (denom > 1e-7f) (dot / denom).coerceIn(-1f, 1f) else 0f
        }

        fun fromBytes(bytes: ByteArray): Result<CompactSpotMap> = runCatching {
            require(bytes.isNotEmpty() && bytes.size < MAX_SPOT_MAP_BYTES) {
                "Spot map exceeds <4 MB limit (${bytes.size} bytes)"
            }
            if (bytes.size >= 4 &&
                bytes[0] == 'E'.code.toByte() &&
                bytes[1] == 'S'.code.toByte() &&
                bytes[2] == 'M'.code.toByte() &&
                bytes[3] == 'P'.code.toByte()
            ) {
                decodeBinary(bytes)
            } else {
                decodeJson(bytes.toString(Charsets.UTF_8))
            }
        }

        private fun decodeBinary(bytes: ByteArray): CompactSpotMap {
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            buf.position(4)
            val version = buf.int
            require(version == BINARY_VERSION) { "Unsupported spot map version $version" }
            val dim = buf.int
            require(dim == ELF_EMBEDDING_DIM) { "Expected $ELF_EMBEDDING_DIM-D ELF embedding, got $dim" }
            val anchorCount = buf.int
            val width = buf.float
            val length = buf.float
            val height = buf.float
            require(anchorCount in 1..20_000) { "Invalid anchor count $anchorCount" }

            val anchors = ArrayList<SpotAnchor>(anchorCount)
            for (i in 0 until anchorCount) {
                val id = buf.int
                val wallIdx = buf.int
                val xM = buf.float
                val yM = buf.float
                val yawDeg = buf.float
                val qScale = buf.float
                val emb = FloatArray(dim)
                for (d in 0 until dim) {
                    emb[d] = buf.get().toFloat() * qScale
                }
                anchors.add(SpotAnchor(id, wallIdx, xM, yM, yawDeg, l2Normalize(emb)))
            }
            return CompactSpotMap(
                mapName = "Compact Binary Spot Map",
                widthM = width,
                lengthM = length,
                heightM = height,
                anchors = anchors,
                serializedSizeBytes = bytes.size,
            )
        }

        private fun decodeJson(text: String): CompactSpotMap {
            val parsed = jsonCodec.decodeFromString<SpotMapJson>(text)
            require(parsed.embeddingDim == ELF_EMBEDDING_DIM) {
                "Expected ${ELF_EMBEDDING_DIM}-D ELF embeddings, got ${parsed.embeddingDim}"
            }
            val anchors = parsed.anchors.map {
                SpotAnchor(
                    id = it.id,
                    wallIndex = it.wallIndex,
                    xM = it.xM,
                    yM = it.yM,
                    yawDeg = it.yawDeg,
                    embedding = l2Normalize(it.embedding.toFloatArray()),
                )
            }
            return CompactSpotMap(
                mapName = parsed.mapName,
                widthM = parsed.widthM,
                lengthM = parsed.lengthM,
                heightM = parsed.heightM,
                anchors = anchors,
                serializedSizeBytes = text.toByteArray().size,
            )
        }
    }

    fun toCompactBinary(): ByteArray {
        val totalBytes = estimateCompactBinaryBytes(anchors.size)
        require(totalBytes < MAX_SPOT_MAP_BYTES) {
            "Compact spot map size ($totalBytes B) exceeds 4 MB budget"
        }
        val buf = ByteBuffer.allocate(totalBytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(BINARY_MAGIC.toByteArray(Charsets.US_ASCII))
        buf.putInt(BINARY_VERSION)
        buf.putInt(ELF_EMBEDDING_DIM)
        buf.putInt(anchors.size)
        buf.putFloat(widthM)
        buf.putFloat(lengthM)
        buf.putFloat(heightM)
        for (a in anchors) {
            buf.putInt(a.id)
            buf.putInt(a.wallIndex)
            buf.putFloat(a.xM)
            buf.putFloat(a.yM)
            buf.putFloat(a.yawDeg)
            val norm = l2Normalize(a.embedding)
            val maxAbs = norm.maxOfOrNull { abs(it) }?.coerceAtLeast(1e-5f) ?: 1f
            val scale = maxAbs / 127f
            buf.putFloat(scale)
            for (d in 0 until ELF_EMBEDDING_DIM) {
                val q = (norm.getOrElse(d) { 0f } / scale).roundToInt().coerceIn(-127, 127)
                buf.put(q.toByte())
            }
        }
        return buf.array()
    }

    fun toJsonString(): String {
        val dto = SpotMapJson(
            mapName = mapName,
            widthM = widthM,
            lengthM = lengthM,
            heightM = heightM,
            anchors = anchors.map {
                SpotAnchorJson(it.id, it.wallIndex, it.xM, it.yM, it.yawDeg, it.embedding.toList())
            },
        )
        return jsonCodec.encodeToString(dto)
    }

    fun localizeOneShot(queryEmbedding: FloatArray, topK: Int = 3): LocalisationEstimate? {
        if (anchors.isEmpty()) return null
        val q = l2Normalize(queryEmbedding)
        val ranked = anchors.map { anchor ->
            SpotMatchCandidate(anchor, cosineSimilarity(q, anchor.embedding))
        }.sortedByDescending { it.similarity }

        val best = ranked.first()
        val top = ranked.take(topK)
        val conf = ((best.similarity + 1f) * 0.5f).coerceIn(0f, 1f)
        val spread = if (top.size >= 2 && top[1].similarity > 0.7f) {
            val dx = top[1].anchor.xM - best.anchor.xM
            val dy = top[1].anchor.yM - best.anchor.yM
            0.35f * sqrt(dx * dx + dy * dy) + 0.18f
        } else {
            (1.1f - conf).coerceIn(0.18f, 1.4f)
        }
        return LocalisationEstimate(
            estimatedXM = best.anchor.xM,
            estimatedYM = best.anchor.yM,
            estimatedYawDeg = best.anchor.yawDeg,
            confidence = conf,
            uncertaintyRadiusM = spread,
            matchedAnchorId = best.anchor.id,
            matchedWallIndex = best.anchor.wallIndex,
            topCandidates = top,
            isTrajectoryMode = false,
        )
    }
}

/**
 * Sequential Hidden-Markov / Particle belief filter over spot-map anchors combining IMU stride
 * displacement + heading change motion model with ELF cosine similarity observation likelihoods.
 */
class ElfTrajectoryFilter(
    private val map: CompactSpotMap,
) {
    private var weights: FloatArray = FloatArray(map.anchors.size) {
        if (map.anchors.isNotEmpty()) 1f / map.anchors.size else 0f
    }
    private var stepCount: Int = 0

    fun resetUniform() {
        val n = map.anchors.size
        if (n > 0) {
            val w = 1f / n.toFloat()
            weights.fill(w)
        }
        stepCount = 0
    }

    fun update(
        queryEmbedding: FloatArray,
        deltaWalkM: Float,
        deltaHeadingDeg: Float,
        currentHeadingDeg: Float,
    ): LocalisationEstimate? {
        val anchors = map.anchors
        if (anchors.isEmpty()) return null

        val q = CompactSpotMap.l2Normalize(queryEmbedding)
        val prev = weights.copyOf()
        val next = FloatArray(anchors.size)
        val sigmaPos = max(0.55f, deltaWalkM * 0.45f + 0.45f)
        val inv2SigPos2 = 1f / (2f * sigmaPos * sigmaPos)
        val radHeading = currentHeadingDeg * (PI / 180.0).toFloat()

        for (j in anchors.indices) {
            val aj = anchors[j]
            val obsSim = CompactSpotMap.cosineSimilarity(q, aj.embedding)
            val likelihood = exp(((obsSim - 1f) * 18.0f).toDouble()).toFloat()

            if (stepCount == 0) {
                next[j] = likelihood
            } else {
                var motionBelief = 0f
                for (i in anchors.indices) {
                    if (prev[i] < 1e-4f) continue
                    val ai = anchors[i]
                    val predX = ai.xM + deltaWalkM * cos(radHeading)
                    val predY = ai.yM + deltaWalkM * sin(radHeading)
                    val dx = aj.xM - predX
                    val dy = aj.yM - predY
                    val trans = exp((-(dx * dx + dy * dy) * inv2SigPos2).toDouble()).toFloat()
                    motionBelief += prev[i] * trans
                }
                next[j] = (motionBelief + 1e-5f) * likelihood
            }
        }
        stepCount += 1

        val sum = next.sum().coerceAtLeast(1e-12f)
        for (j in next.indices) {
            weights[j] = next[j] / sum
        }

        var estX = 0f
        var estY = 0f
        var sinYaw = 0f
        var cosYaw = 0f
        var bestIdx = 0
        var bestWeight = -1f
        for (j in anchors.indices) {
            val w = weights[j]
            val a = anchors[j]
            estX += w * a.xM
            estY += w * a.yM
            val yRad = a.yawDeg * (PI / 180.0).toFloat()
            sinYaw += w * sin(yRad)
            cosYaw += w * cos(yRad)
            if (w > bestWeight) {
                bestWeight = w
                bestIdx = j
            }
        }

        var variance = 0f
        for (j in anchors.indices) {
            val dx = anchors[j].xM - estX
            val dy = anchors[j].yM - estY
            variance += weights[j] * (dx * dx + dy * dy)
        }
        val spread = sqrt(variance.coerceAtLeast(0.02f))
        val estYaw = ((kotlin.math.atan2(sinYaw, cosYaw) * 180f / PI.toFloat()) + 360f) % 360f

        val ranked = anchors.indices
            .sortedByDescending { weights[it] }
            .take(3)
            .map { SpotMatchCandidate(anchors[it], weights[it]) }

        val bestAnchor = anchors[bestIdx]
        val simConf = ((CompactSpotMap.cosineSimilarity(q, bestAnchor.embedding) + 1f) * 0.5f).coerceIn(0f, 1f)

        return LocalisationEstimate(
            estimatedXM = estX,
            estimatedYM = estY,
            estimatedYawDeg = estYaw,
            confidence = max(bestWeight, simConf * 0.85f).coerceIn(0f, 1f),
            uncertaintyRadiusM = spread.coerceIn(0.12f, 2.5f),
            matchedAnchorId = bestAnchor.id,
            matchedWallIndex = bestAnchor.wallIndex,
            topCandidates = ranked,
            isTrajectoryMode = true,
        )
    }
}
