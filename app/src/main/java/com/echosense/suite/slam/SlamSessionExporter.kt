package com.echosense.suite.slam

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.echosense.suite.nativebridge.AcousticCoreBridge
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class RecordedSlamFrame(
    val pulseSeq: Int,
    val timestampNs: Long,
    val wallSegmentIndex: Int,
    val headingDeg: Float,
    val pitchDeg: Float,
    val walkDistanceM: Float,
    val posX: Float,
    val posY: Float,
    val directPathSnrDb: Float,
    val ir48k: FloatArray,
    val rawRx48k: FloatArray,
    val pdpBins: FloatArray,
)

data class SlamExportResult(
    val jsonFile: File,
    val binaryFile: File,
    val frameCount: Int,
    val imuSampleCount: Int,
    val totalBytes: Long,
)

@Serializable
data class SlamPipelineSpecJson(
    val dataset_format: String = "echosense_elf_slam_v1",
    val sample_rate_hz: Int = 48_000,
    val chirp_low_hz: Float,
    val chirp_high_hz: Float,
    val speed_of_sound_mps: Float = 343.0f,
    val ir_48k_samples_per_pulse: Int = AcousticCoreBridge.TRACE_48K_LEN,
    val raw_rx_48k_samples_per_pulse: Int = AcousticCoreBridge.TRACE_48K_LEN,
    val pdp_bins: Int = AcousticCoreBridge.PDP_BINS,
    val offline_training_target: String = "pyroomacoustics + ResNet-18 + 3-layer MLP -> 128-D ELF",
    val loop_closure_curation: String = "DBSCAN + RANSAC geometric verification -> g2o SE(2)/SE(3) pose graph",
)

@Serializable
data class ExportedWallJson(
    val wall_index: Int,
    val pulse_count: Int,
    val mean_heading_deg: Float,
    val walked_length_m: Float,
    val normal_distance_m: Float,
    val confidence: Float,
)

@Serializable
data class ExportedFrameMetaJson(
    val pulse_seq: Int,
    val timestamp_ns: Long,
    val wall_index: Int,
    val heading_deg: Float,
    val pitch_deg: Float,
    val walk_distance_m: Float,
    val pos_x_m: Float,
    val pos_y_m: Float,
    val direct_snr_db: Float,
    val binary_record_index: Int,
)

@Serializable
data class ExportedImuJson(
    val timestamp_ns: Long,
    val ax: Float,
    val ay: Float,
    val az: Float,
    val gx: Float,
    val gy: Float,
    val gz: Float,
    val heading_deg: Float,
    val pitch_deg: Float,
    val walk_distance_m: Float,
)

@Serializable
data class ExportedWireframeJson(
    val width_m: Float,
    val length_m: Float,
    val height_m: Float,
    val floor_area_m2: Float,
    val volume_m3: Float,
    val perimeter_m: Float,
    val loop_closure_error_m: Float,
    val u_pdp_floor_m: Float,
    val u_pdp_ceiling_m: Float,
    val floor_vertices_xy: List<List<Float>>,
    val unified_pdp: List<Float>,
    val wall_segments: List<ExportedWallJson>,
)

@Serializable
data class SlamSessionManifestJson(
    val session_id: String,
    val created_epoch_ms: Long,
    val binary_trace_filename: String,
    val pipeline: SlamPipelineSpecJson,
    val wireframe: ExportedWireframeJson,
    val frames: List<ExportedFrameMetaJson>,
    val imu_samples: List<ExportedImuJson>,
)

/**
 * Exports synchronized 48 kHz ultrasonic echo IR + raw RX traces, 200-bin PDP vectors, IMU samples,
 * and zero-ML room wireframe metadata to JSON + little-endian binary `.bin` ready for PyTorch training.
 */
object SlamSessionExporter {
    const val BINARY_MAGIC = "ES48"
    const val BINARY_VERSION = 1

    private val prettyJson = Json {
        prettyPrint = true
        encodeDefaults = true
    }

    fun exportToDirectory(
        exportDir: File,
        sessionId: String,
        chirpLowHz: Float,
        chirpHighHz: Float,
        frames: List<RecordedSlamFrame>,
        imuSamples: List<ImuSampleRecord>,
        wireframe: RoomWireframe3D,
        createdEpochMs: Long = System.currentTimeMillis(),
    ): SlamExportResult {
        if (!exportDir.exists()) exportDir.mkdirs()

        val safeId = sessionId.replace(Regex("[^A-Za-z0-9_-]"), "_")
        val binFile = File(exportDir, "elf_slam_traces_${safeId}.bin")
        val jsonFile = File(exportDir, "elf_slam_session_${safeId}.json")

        writeBinaryTraces(binFile, frames, imuSamples)

        val manifest = SlamSessionManifestJson(
            session_id = safeId,
            created_epoch_ms = createdEpochMs,
            binary_trace_filename = binFile.name,
            pipeline = SlamPipelineSpecJson(
                chirp_low_hz = chirpLowHz,
                chirp_high_hz = chirpHighHz,
            ),
            wireframe = ExportedWireframeJson(
                width_m = wireframe.widthM,
                length_m = wireframe.lengthM,
                height_m = wireframe.heightM,
                floor_area_m2 = wireframe.floorAreaM2,
                volume_m3 = wireframe.volumeM3,
                perimeter_m = wireframe.perimeterM,
                loop_closure_error_m = wireframe.loopClosureErrorM,
                u_pdp_floor_m = wireframe.uPdpFloorM,
                u_pdp_ceiling_m = wireframe.uPdpCeilingM,
                floor_vertices_xy = wireframe.floorVertices.map { listOf(it.x, it.y) },
                unified_pdp = wireframe.unifiedPdp.toList(),
                wall_segments = wireframe.wallSegments.map {
                    ExportedWallJson(
                        wall_index = it.wallIndex,
                        pulse_count = it.pulseCount,
                        mean_heading_deg = it.meanHeadingDeg,
                        walked_length_m = it.walkedLengthM,
                        normal_distance_m = it.medianNormalDistanceM,
                        confidence = it.confidence,
                    )
                },
            ),
            frames = frames.mapIndexed { idx, f ->
                ExportedFrameMetaJson(
                    pulse_seq = f.pulseSeq,
                    timestamp_ns = f.timestampNs,
                    wall_index = f.wallSegmentIndex,
                    heading_deg = f.headingDeg,
                    pitch_deg = f.pitchDeg,
                    walk_distance_m = f.walkDistanceM,
                    pos_x_m = f.posX,
                    pos_y_m = f.posY,
                    direct_snr_db = f.directPathSnrDb,
                    binary_record_index = idx,
                )
            },
            imu_samples = imuSamples.map {
                ExportedImuJson(
                    timestamp_ns = it.timestampNs,
                    ax = it.ax,
                    ay = it.ay,
                    az = it.az,
                    gx = it.gx,
                    gy = it.gy,
                    gz = it.gz,
                    heading_deg = it.headingDeg,
                    pitch_deg = it.pitchDeg,
                    walk_distance_m = it.walkDistanceM,
                )
            },
        )

        jsonFile.writeText(prettyJson.encodeToString(manifest))

        return SlamExportResult(
            jsonFile = jsonFile,
            binaryFile = binFile,
            frameCount = frames.size,
            imuSampleCount = imuSamples.size,
            totalBytes = jsonFile.length() + binFile.length(),
        )
    }

    private fun writeBinaryTraces(
        binFile: File,
        frames: List<RecordedSlamFrame>,
        imuSamples: List<ImuSampleRecord>,
    ) {
        val irLen = AcousticCoreBridge.TRACE_48K_LEN
        val pdpLen = AcousticCoreBridge.PDP_BINS
        val headerBuf = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN)
        headerBuf.put(BINARY_MAGIC.toByteArray(Charsets.US_ASCII))
        headerBuf.putInt(BINARY_VERSION)
        headerBuf.putInt(48_000)
        headerBuf.putInt(frames.size)
        headerBuf.putInt(irLen)
        headerBuf.putInt(irLen)
        headerBuf.putInt(pdpLen)

        val recordFloats = irLen + irLen + pdpLen
        val frameBuf = ByteBuffer.allocate(36 + recordFloats * 4).order(ByteOrder.LITTLE_ENDIAN)
        val imuBuf = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)

        DataOutputStream(BufferedOutputStream(FileOutputStream(binFile), 65536)).use { out ->
            out.write(headerBuf.array())
            for (f in frames) {
                frameBuf.clear()
                frameBuf.putLong(f.timestampNs)
                frameBuf.putInt(f.pulseSeq)
                frameBuf.putInt(f.wallSegmentIndex)
                frameBuf.putFloat(f.headingDeg)
                frameBuf.putFloat(f.pitchDeg)
                frameBuf.putFloat(f.posX)
                frameBuf.putFloat(f.posY)
                frameBuf.putFloat(f.directPathSnrDb)
                for (i in 0 until irLen) frameBuf.putFloat(f.ir48k.getOrElse(i) { 0f })
                for (i in 0 until irLen) frameBuf.putFloat(f.rawRx48k.getOrElse(i) { 0f })
                for (i in 0 until pdpLen) frameBuf.putFloat(f.pdpBins.getOrElse(i) { 0f })
                out.write(frameBuf.array())
            }
            val imuCountBuf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(imuSamples.size)
            out.write(imuCountBuf.array())
            for (s in imuSamples) {
                imuBuf.clear()
                imuBuf.putLong(s.timestampNs)
                imuBuf.putFloat(s.ax)
                imuBuf.putFloat(s.ay)
                imuBuf.putFloat(s.az)
                imuBuf.putFloat(s.gx)
                imuBuf.putFloat(s.gy)
                imuBuf.putFloat(s.gz)
                imuBuf.putFloat(s.headingDeg)
                imuBuf.putFloat(s.pitchDeg)
                imuBuf.putFloat(s.walkDistanceM)
                out.write(imuBuf.array())
            }
        }
    }

    fun buildShareIntent(context: Context, export: SlamExportResult): Intent {
        val authority = "${context.packageName}.fileprovider"
        val uris = arrayListOf<Uri>(
            FileProvider.getUriForFile(context, authority, export.jsonFile),
            FileProvider.getUriForFile(context, authority, export.binaryFile),
        )
        return Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            putExtra(Intent.EXTRA_SUBJECT, "EchoSense ELF-SLAM Session (${export.frameCount} pulses @ 48 kHz)")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
