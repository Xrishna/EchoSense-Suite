package com.echosense.suite.slam

import com.echosense.suite.nativebridge.AcousticCoreBridge
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.math.abs

class SlamExportAndSpotMapTest {

    @Test
    fun `session exporter writes valid ES48 binary header and pyroomacoustics JSON manifest`() {
        val dir = Files.createTempDirectory("echosense_slam_test").toFile()
        try {
            val builder = RoomWireframeBuilder()
            val sim = SyntheticRoomSimulator.simulateRectangularRoomWalk(4.2f, 3.2f, 2.7f).take(12)
            val frames = sim.mapIndexed { idx, (seq, pose, pdp) ->
                builder.pushPulse(
                    pulseSeq = seq,
                    timestampNs = pose.latestTimestampNs,
                    unwrappedHeadingDeg = pose.unwrappedHeadingDeg,
                    pitchDeg = pose.pitchDeg,
                    walkDistanceM = pose.walkDistanceM,
                    directPathSnrDb = 22f,
                    pdpBins = pdp,
                    envelopeBins = pdp,
                    topReflectors = emptyList(),
                )
                RecordedSlamFrame(
                    pulseSeq = seq,
                    timestampNs = pose.latestTimestampNs,
                    wallSegmentIndex = 0,
                    headingDeg = pose.unwrappedHeadingDeg,
                    pitchDeg = pose.pitchDeg,
                    walkDistanceM = pose.walkDistanceM,
                    posX = idx * 0.1f,
                    posY = 0f,
                    directPathSnrDb = 22f,
                    ir48k = FloatArray(AcousticCoreBridge.TRACE_48K_LEN) { i -> if (i == 0) 1f else 0.1f },
                    rawRx48k = FloatArray(AcousticCoreBridge.TRACE_48K_LEN) { 0.05f },
                    pdpBins = pdp,
                )
            }
            val imu = listOf(
                ImuSampleRecord(1000L, 0f, 0f, 9.81f, 0.01f, 0f, 0.2f, 0f, 10f, 0f),
                ImuSampleRecord(20_000_000L, 0.1f, 0f, 9.80f, 0f, 0f, 0f, 0.2f, 10f, 0.05f),
            )
            val wf = builder.buildWireframe()

            val result = SlamSessionExporter.exportToDirectory(
                exportDir = dir,
                sessionId = "unit_test_01",
                chirpLowHz = 15_000f,
                chirpHighHz = 20_000f,
                frames = frames,
                imuSamples = imu,
                wireframe = wf,
                createdEpochMs = 123456789L,
            )

            assertThat(result.jsonFile.exists()).isTrue()
            assertThat(result.binaryFile.exists()).isTrue()
            val jsonText = result.jsonFile.readText()
            assertThat(jsonText).contains("pyroomacoustics")
            assertThat(jsonText).contains("ResNet-18")
            assertThat(jsonText).contains("128-D ELF")
            assertThat(jsonText).contains("g2o")

            val binBytes = result.binaryFile.readBytes()
            val buf = ByteBuffer.wrap(binBytes).order(ByteOrder.LITTLE_ENDIAN)
            val magic = ByteArray(4)
            buf.get(magic)
            assertThat(String(magic, Charsets.US_ASCII)).isEqualTo("ES48")
            assertThat(buf.int).isEqualTo(1)
            assertThat(buf.int).isEqualTo(48_000)
            assertThat(buf.int).isEqualTo(frames.size)
            assertThat(buf.int).isEqualTo(AcousticCoreBridge.TRACE_48K_LEN)
            assertThat(buf.int).isEqualTo(AcousticCoreBridge.TRACE_48K_LEN)
            assertThat(buf.int).isEqualTo(AcousticCoreBridge.PDP_BINS)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `builtin spectral runtime produces L2-normalized 128-D ELF embeddings and compact under 4MB spot map localizes cleanly`() {
        val runtime = BuiltinSpectralElfRuntime()
        val builder = RoomWireframeBuilder()
        val sim = SyntheticRoomSimulator.simulateRectangularRoomWalk(4.6f, 3.4f, 2.75f)

        val positions = sim.map { (seq, pose, pdp) ->
            val st = builder.pushPulse(
                pulseSeq = seq,
                timestampNs = pose.latestTimestampNs,
                unwrappedHeadingDeg = pose.unwrappedHeadingDeg,
                pitchDeg = pose.pitchDeg,
                walkDistanceM = pose.walkDistanceM,
                directPathSnrDb = 24f,
                pdpBins = pdp,
                envelopeBins = pdp,
                topReflectors = emptyList(),
            )
            val pt = builder.latestTrajectoryPoint()
            Triple(st.wallCount - 1, pt, pose to pdp)
        }

        // Create 8 distinct acoustic spot anchors by shifting spatial echo signatures uniquely along spots
        val anchors = (0 until 8).map { spotIdx ->
            val distinctPdp = FloatArray(RoomWireframeBuilder.PDP_BINS)
            val anchorX = 0.6f + spotIdx * 0.48f
            val anchorY = 0.7f + (spotIdx % 3) * 0.85f
            val b1 = RoomWireframeBuilder.distanceMToBin(0.55f + spotIdx * 0.28f)
            val b2 = RoomWireframeBuilder.distanceMToBin(1.10f + (spotIdx % 4) * 0.42f)
            distinctPdp[b1] = 0.92f
            distinctPdp[(b1 + 1).coerceAtMost(distinctPdp.lastIndex)] = 0.65f
            distinctPdp[b2] = 0.78f

            val ir = FloatArray(AcousticCoreBridge.TRACE_48K_LEN) { lag ->
                val d = lag * 343f / (2f * 48_000f)
                distinctPdp[RoomWireframeBuilder.distanceMToBin(d)]
            }
            val emb = runtime.inferEmbedding(listOf(ir), listOf(distinctPdp))
            assertThat(emb.size).isEqualTo(ELF_EMBEDDING_DIM)
            val normSq = emb.fold(0f) { acc, v -> acc + v * v }
            assertThat(abs(normSq - 1f)).isLessThan(0.01f)

            SpotAnchor(
                id = spotIdx,
                wallIndex = spotIdx / 2,
                xM = anchorX,
                yM = anchorY,
                yawDeg = (spotIdx * 45f) % 360f,
                embedding = emb,
            )
        }

        // Also validate room trajectory builder size assumption wasn't unused
        assertThat(positions.size).isGreaterThan(20)

        val map = CompactSpotMap(
            mapName = "test_room",
            widthM = 4.6f,
            lengthM = 3.4f,
            heightM = 2.75f,
            anchors = anchors,
        )
        val compactBytes = map.toCompactBinary()
        assertThat(compactBytes.size).isLessThan(MAX_SPOT_MAP_BYTES)

        val reloaded = CompactSpotMap.fromBytes(compactBytes).getOrThrow()
        assertThat(reloaded.anchors.size).isEqualTo(anchors.size)

        val target = anchors[4]
        val oneShot = reloaded.localizeOneShot(target.embedding)
        assertThat(oneShot).isNotNull()
        assertThat(oneShot!!.matchedAnchorId).isEqualTo(target.id)
        assertThat(oneShot.confidence).isGreaterThan(0.95f)

        val filter = ElfTrajectoryFilter(reloaded)
        val filtered = filter.update(
            queryEmbedding = target.embedding,
            deltaWalkM = 0.2f,
            deltaHeadingDeg = 0f,
            currentHeadingDeg = target.yawDeg,
        )
        assertThat(filtered).isNotNull()
        assertThat(filtered!!.isTrajectoryMode).isTrue()
        assertThat(filtered.estimatedXM).isWithin(0.8f).of(target.xM)
    }
}
