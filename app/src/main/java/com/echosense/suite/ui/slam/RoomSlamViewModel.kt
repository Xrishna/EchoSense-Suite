package com.echosense.suite.ui.slam

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.echosense.suite.data.CalibrationRepository
import com.echosense.suite.nativebridge.AcousticCoreBridge
import com.echosense.suite.nativebridge.EngineMode
import com.echosense.suite.nativebridge.ReflectorPeak
import com.echosense.suite.slam.BuiltinSpectralElfRuntime
import com.echosense.suite.slam.CompactSpotMap
import com.echosense.suite.slam.ElfLocalisationRuntime
import com.echosense.suite.slam.ElfRuntimeBackend
import com.echosense.suite.slam.ElfTrajectoryFilter
import com.echosense.suite.slam.ExecuTorchAdapter
import com.echosense.suite.slam.ImuOdometryTracker
import com.echosense.suite.slam.ImuPoseState
import com.echosense.suite.slam.ImuSampleRecord
import com.echosense.suite.slam.LocalisationEstimate
import com.echosense.suite.slam.OnnxElfLocalisationRuntime
import com.echosense.suite.slam.RecordedSlamFrame
import com.echosense.suite.slam.RoomWireframe3D
import com.echosense.suite.slam.RoomWireframeBuilder
import com.echosense.suite.slam.SlamExportResult
import com.echosense.suite.slam.SlamSessionExporter
import com.echosense.suite.slam.SpotAnchor
import com.echosense.suite.slam.SyntheticRoomSimulator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI

data class RoomSlamUiState(
    val hasRecordPermission: Boolean = false,
    val nativeLibraryReady: Boolean = false,
    val isScanning: Boolean = false,
    val recordingEnabled: Boolean = true,
    val imuPose: ImuPoseState = ImuPoseState(),
    val wallCount: Int = 0,
    val recordedFrameCount: Int = 0,
    val recordedImuCount: Int = 0,
    val currentSnrDb: Float = 0f,
    val headingDeltaInWallDeg: Float = 0f,
    val wireframe: RoomWireframe3D = RoomWireframeBuilder().buildWireframe(),
    val manualHeightOverrideM: Float? = null,
    val orbitYawDeg: Float = 36f,
    val orbitPitchDeg: Float = 28f,
    val orbitZoom: Float = 1.0f,
    val lastExport: SlamExportResult? = null,
    val exportStatus: String = "Idle · Ready to capture 48 kHz echo + IMU traces",
    val activeBackend: ElfRuntimeBackend = ElfRuntimeBackend.BUILTIN_SPECTRAL,
    val loadedModelName: String = "EchoSense Spectral-ELF v1 (Built-in)",
    val loadedModelDetail: String = "128-D acoustic spectral descriptor (swap with .onnx / .pte anytime)",
    val lastInferenceMs: Float = 0.2f,
    val spotMap: CompactSpotMap? = null,
    val trajectoryLocalisationActive: Boolean = false,
    val latestLocalisation: LocalisationEstimate? = null,
    val statusBanner: String = "Walk one closed loop along walls or run simulated 3D scan",
)

class RoomSlamViewModel(application: Application) : AndroidViewModel(application) {

    private val calibrationRepo = CalibrationRepository(application)
    private val audioManager = application.getSystemService(Application.AUDIO_SERVICE) as AudioManager
    private val imuTracker = ImuOdometryTracker(application)
    private val wireframeBuilder = RoomWireframeBuilder()

    private val scratchTelemetry = FloatArray(AcousticCoreBridge.TELEMETRY_BUFFER_SIZE)
    private val scratchIr48k = FloatArray(AcousticCoreBridge.TRACE_48K_LEN)
    private val scratchRaw48k = FloatArray(AcousticCoreBridge.TRACE_48K_LEN)

    private val recordedFrames = ArrayList<RecordedSlamFrame>(2048)
    private val recordedImuAll = ArrayList<ImuSampleRecord>(8192)
    private val recentIrWindow = ArrayDeque<FloatArray>(8)
    private val recentPdpWindow = ArrayDeque<FloatArray>(8)

    private var elfRuntime: ElfLocalisationRuntime = BuiltinSpectralElfRuntime()
    private var trajectoryFilter: ElfTrajectoryFilter? = null

    private var scanJob: Job? = null
    private var lastPulseSeq = -1
    private var lastLocWalkM = 0f
    private var lastLocHeadingDeg = 0f
    private var chirpLowHz = 15_000f
    private var chirpHighHz = 20_000f
    private var outputGain = 0.40f
    private var echoGain = 0.12f
    private var clutterThreshold = 0.15f

    private val _uiState = MutableStateFlow(RoomSlamUiState())
    val uiState: StateFlow<RoomSlamUiState> = _uiState.asStateFlow()

    init {
        val nativeReady = AcousticCoreBridge.ensureInitialized(application)
        val granted = ContextCompat.checkSelfPermission(
            application,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        _uiState.update {
            it.copy(
                hasRecordPermission = granted,
                nativeLibraryReady = nativeReady,
                imuPose = imuTracker.latestPose,
            )
        }
        viewModelScope.launch {
            val profile = calibrationRepo.profileFlow.first()
            chirpLowHz = profile.chirpLowHz
            chirpHighHz = profile.chirpHighHz
            outputGain = profile.outputGain
            echoGain = profile.echoGain
            clutterThreshold = profile.clutterThreshold
        }
    }

    fun onPermissionChanged(granted: Boolean) {
        _uiState.update { it.copy(hasRecordPermission = granted) }
    }

    fun toggleLiveScan() {
        if (_uiState.value.isScanning) {
            stopLiveScan()
        } else {
            startLiveScan()
        }
    }

    fun startLiveScan(): Boolean {
        val state = _uiState.value
        if (!state.hasRecordPermission || !state.nativeLibraryReady) return false

        val rate = audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)
            ?.toIntOrNull()
            ?.coerceIn(16_000, 96_000)
            ?: 48_000

        viewModelScope.launch {
            val profile = calibrationRepo.profileFlow.first()
            chirpLowHz = profile.chirpLowHz
            chirpHighHz = profile.chirpHighHz
            outputGain = profile.outputGain
            echoGain = profile.echoGain
            clutterThreshold = profile.clutterThreshold
            AcousticCoreBridge.configureChirp(
                lowHz = chirpLowHz,
                highHz = chirpHighHz,
                durationMs = 10f,
                intervalMs = 100f,
                clutterThreshold = clutterThreshold,
                echoGain = echoGain,
            )
        }

        val started = AcousticCoreBridge.startEngine(
            mode = EngineMode.CHIRP_SONAR,
            sampleRateHz = rate,
            outputGain = outputGain,
        )
        if (!started) {
            _uiState.update { it.copy(statusBanner = "Failed to start AAudio Chirp Sonar engine") }
            return false
        }

        imuTracker.start()
        wireframeBuilder.reset(initialHeadingDeg = 0f, initialWalkM = 0f)
        recordedFrames.clear()
        recordedImuAll.clear()
        recentIrWindow.clear()
        recentPdpWindow.clear()
        lastPulseSeq = -1
        lastLocWalkM = 0f
        lastLocHeadingDeg = 0f

        _uiState.update {
            it.copy(
                isScanning = true,
                recordedFrameCount = 0,
                recordedImuCount = 0,
                wallCount = 1,
                statusBanner = "Scanning · Walk slowly along wall perimeter and pause briefly at corners",
            )
        }

        scanJob?.cancel()
        scanJob = viewModelScope.launch(Dispatchers.Default) {
            while (isActive) {
                val snap = AcousticCoreBridge.pollTelemetry(scratchTelemetry)
                val imuNow = imuTracker.latestPose
                val imuChunk = imuTracker.drainRecordedSamples()
                if (imuChunk.isNotEmpty()) {
                    recordedImuAll.addAll(imuChunk)
                }

                if (snap != null && snap.pulseSeq != lastPulseSeq) {
                    lastPulseSeq = snap.pulseSeq
                    AcousticCoreBridge.copyLatestChirpTrace48k(scratchIr48k, scratchRaw48k)

                    val cornerStatus = wireframeBuilder.pushPulse(
                        pulseSeq = snap.pulseSeq,
                        timestampNs = imuNow.latestTimestampNs.takeIf { it > 0L } ?: System.nanoTime(),
                        unwrappedHeadingDeg = imuNow.unwrappedHeadingDeg,
                        pitchDeg = imuNow.pitchDeg,
                        walkDistanceM = imuNow.walkDistanceM,
                        directPathSnrDb = snap.directPathSnrDb,
                        pdpBins = snap.pdpBins,
                        envelopeBins = snap.echoEnvelope,
                        topReflectors = snap.topReflectors,
                    )

                    pushElfSlidingWindow(scratchIr48k, snap.pdpBins)

                    val traj = wireframeBuilder.buildWireframe(_uiState.value.manualHeightOverrideM)
                    val curPos = traj.trajectory.lastOrNull()
                    if (_uiState.value.recordingEnabled && recordedFrames.size < 3600) {
                        recordedFrames.add(
                            RecordedSlamFrame(
                                pulseSeq = snap.pulseSeq,
                                timestampNs = imuNow.latestTimestampNs.takeIf { it > 0L } ?: System.nanoTime(),
                                wallSegmentIndex = cornerStatus.wallCount - 1,
                                headingDeg = imuNow.unwrappedHeadingDeg,
                                pitchDeg = imuNow.pitchDeg,
                                walkDistanceM = imuNow.walkDistanceM,
                                posX = curPos?.x ?: 0f,
                                posY = curPos?.y ?: 0f,
                                directPathSnrDb = snap.directPathSnrDb,
                                ir48k = scratchIr48k.copyOf(),
                                rawRx48k = scratchRaw48k.copyOf(),
                                pdpBins = snap.pdpBins.copyOf(),
                            ),
                        )
                    }

                    val locEst = if (_uiState.value.trajectoryLocalisationActive) {
                        runFilterStep(imuNow)
                    } else {
                        _uiState.value.latestLocalisation
                    }

                    _uiState.update {
                        it.copy(
                            imuPose = imuNow,
                            wallCount = cornerStatus.wallCount,
                            recordedFrameCount = recordedFrames.size,
                            recordedImuCount = recordedImuAll.size,
                            currentSnrDb = snap.directPathSnrDb,
                            headingDeltaInWallDeg = cornerStatus.headingDeltaInWallDeg,
                            wireframe = traj,
                            latestLocalisation = locEst,
                            statusBanner = if (cornerStatus.cornerJustTriggered) {
                                "Corner detected! Now mapping Wall ${cornerStatus.wallCount}"
                            } else {
                                it.statusBanner
                            },
                        )
                    }
                } else {
                    _uiState.update { it.copy(imuPose = imuNow, recordedImuCount = recordedImuAll.size) }
                }
                delay(40L)
            }
        }
        return true
    }

    fun stopLiveScan() {
        scanJob?.cancel()
        scanJob = null
        imuTracker.stop()
        AcousticCoreBridge.stopEngine()
        val finalWireframe = wireframeBuilder.buildWireframe(_uiState.value.manualHeightOverrideM)
        _uiState.update {
            it.copy(
                isScanning = false,
                wireframe = finalWireframe,
                statusBanner = "Scan complete · ${finalWireframe.wallSegments.size} walls, ${recordedFrames.size} pulses captured",
            )
        }
    }

    fun markCornerManual() {
        val st = wireframeBuilder.markCornerManual()
        val wf = wireframeBuilder.buildWireframe(_uiState.value.manualHeightOverrideM)
        _uiState.update {
            it.copy(
                wallCount = st.wallCount,
                wireframe = wf,
                statusBanner = "Marked corner · Wall ${st.wallCount} active",
            )
        }
    }

    fun setRecordingEnabled(enabled: Boolean) {
        _uiState.update { it.copy(recordingEnabled = enabled) }
    }

    fun setManualHeightOverride(heightM: Float?) {
        val wf = wireframeBuilder.buildWireframe(heightM)
        _uiState.update {
            it.copy(
                manualHeightOverrideM = heightM,
                wireframe = wf,
            )
        }
    }

    fun orbitCamera(deltaYawDeg: Float, deltaPitchDeg: Float) {
        _uiState.update {
            it.copy(
                orbitYawDeg = (it.orbitYawDeg + deltaYawDeg) % 360f,
                orbitPitchDeg = (it.orbitPitchDeg + deltaPitchDeg).coerceIn(-10f, 88f),
            )
        }
    }

    fun updateZoom(zoom: Float) {
        _uiState.update { it.copy(orbitZoom = zoom.coerceIn(0.45f, 2.5f)) }
    }

    fun resetCamera() {
        _uiState.update { it.copy(orbitYawDeg = 36f, orbitPitchDeg = 28f, orbitZoom = 1.0f) }
    }

    fun runDemoRoomWalk() {
        if (_uiState.value.isScanning) stopLiveScan()
        viewModelScope.launch(Dispatchers.Default) {
            wireframeBuilder.reset()
            recordedFrames.clear()
            recordedImuAll.clear()
            recentIrWindow.clear()
            recentPdpWindow.clear()

            val simPulses = SyntheticRoomSimulator.simulateRectangularRoomWalk(
                widthM = 4.6f,
                lengthM = 3.4f,
                heightM = 2.75f,
            )
            var lastPose = ImuPoseState()
            for ((seq, pose, pdp) in simPulses) {
                lastPose = pose
                val status = wireframeBuilder.pushPulse(
                    pulseSeq = seq,
                    timestampNs = pose.latestTimestampNs,
                    unwrappedHeadingDeg = pose.unwrappedHeadingDeg,
                    pitchDeg = pose.pitchDeg,
                    walkDistanceM = pose.walkDistanceM,
                    directPathSnrDb = 24.5f,
                    pdpBins = pdp,
                    envelopeBins = pdp,
                    topReflectors = listOf(ReflectorPeak(0.85f, 0.90f), ReflectorPeak(0.95f, 0.72f)),
                )
                val ir48 = synthesizeIr48kFromPdp(pdp)
                val trajPt = wireframeBuilder.latestTrajectoryPoint()
                recordedFrames.add(
                    RecordedSlamFrame(
                        pulseSeq = seq,
                        timestampNs = pose.latestTimestampNs,
                        wallSegmentIndex = status.wallCount - 1,
                        headingDeg = pose.unwrappedHeadingDeg,
                        pitchDeg = pose.pitchDeg,
                        walkDistanceM = pose.walkDistanceM,
                        posX = trajPt.x,
                        posY = trajPt.y,
                        directPathSnrDb = 24.5f,
                        ir48k = ir48,
                        rawRx48k = ir48,
                        pdpBins = pdp.copyOf(),
                    ),
                )
                recordedImuAll.add(
                    ImuSampleRecord(
                        timestampNs = pose.latestTimestampNs,
                        ax = 0.08f,
                        ay = -0.04f,
                        az = 9.81f,
                        gx = 0f,
                        gy = 0f,
                        gz = -(pose.yawRateDegPerSec * (PI / 180.0).toFloat()),
                        headingDeg = pose.unwrappedHeadingDeg,
                        pitchDeg = pose.pitchDeg,
                        walkDistanceM = pose.walkDistanceM,
                    ),
                )
                pushElfSlidingWindow(ir48, pdp)
            }
            val wf = wireframeBuilder.buildWireframe(_uiState.value.manualHeightOverrideM)
            _uiState.update {
                it.copy(
                    imuPose = lastPose,
                    wallCount = wf.wallSegments.size,
                    recordedFrameCount = recordedFrames.size,
                    recordedImuCount = recordedImuAll.size,
                    currentSnrDb = 24.5f,
                    wireframe = wf,
                    statusBanner = String.format(
                        Locale.US,
                        "Simulated loop built · %.2fm × %.2fm × %.2fm (${wf.wallSegments.size} walls, u-PDP FLR %.2fm + CLG %.2fm)",
                        wf.widthM,
                        wf.lengthM,
                        wf.heightM,
                        wf.uPdpFloorM,
                        wf.uPdpCeilingM,
                    ),
                )
            }
            buildCompactSpotMapFromScan()
        }
    }

    fun exportSession(onShareIntent: ((Intent) -> Unit)? = null) {
        if (recordedFrames.isEmpty()) {
            _uiState.update { it.copy(exportStatus = "No captured frames yet — run Live Scan or Demo Walk first") }
            return
        }
        val framesSnapshot = recordedFrames.toList()
        val imuSnapshot = recordedImuAll.toList()
        val wfSnapshot = wireframeBuilder.buildWireframe(_uiState.value.manualHeightOverrideM)

        viewModelScope.launch(Dispatchers.IO) {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val dir = File(getApplication<Application>().filesDir, "slam_exports")
            val result = SlamSessionExporter.exportToDirectory(
                exportDir = dir,
                sessionId = stamp,
                chirpLowHz = chirpLowHz,
                chirpHighHz = chirpHighHz,
                frames = framesSnapshot,
                imuSamples = imuSnapshot,
                wireframe = wfSnapshot,
            )
            _uiState.update {
                it.copy(
                    lastExport = result,
                    exportStatus = String.format(
                        Locale.US,
                        "Exported %d frames + %d IMU (%d KB) -> %s & %s",
                        result.frameCount,
                        result.imuSampleCount,
                        result.totalBytes / 1024L,
                        result.jsonFile.name,
                        result.binaryFile.name,
                    ),
                )
            }
            if (onShareIntent != null) {
                val intent = SlamSessionExporter.buildShareIntent(getApplication(), result)
                withContext(Dispatchers.Main) {
                    onShareIntent(intent)
                }
            }
        }
    }

    fun buildCompactSpotMapFromScan() {
        val framesSnapshot = recordedFrames.toList()
        if (framesSnapshot.isEmpty()) {
            _uiState.update { it.copy(statusBanner = "Capture or simulate a room scan before building a Spot Map") }
            return
        }
        val wf = wireframeBuilder.buildWireframe(_uiState.value.manualHeightOverrideM)
        viewModelScope.launch(Dispatchers.Default) {
            val anchors = framesSnapshot.mapIndexed { idx, f ->
                val irWin = listOf(f.ir48k)
                val pdpWin = listOf(f.pdpBins)
                val emb = elfRuntime.inferEmbedding(irWin, pdpWin)
                SpotAnchor(
                    id = idx,
                    wallIndex = f.wallSegmentIndex,
                    xM = f.posX.coerceIn(0f, wf.widthM),
                    yM = f.posY.coerceIn(0f, wf.lengthM),
                    yawDeg = f.headingDeg,
                    embedding = emb,
                )
            }
            val compactMap = CompactSpotMap(
                mapName = "Scan_${anchors.size}_Spots",
                widthM = wf.widthM,
                lengthM = wf.lengthM,
                heightM = wf.heightM,
                anchors = anchors,
            )
            val binBytes = compactMap.toCompactBinary()
            val dir = File(getApplication<Application>().filesDir, "slam_exports")
            if (!dir.exists()) dir.mkdirs()
            File(dir, "latest_room.esmp").writeBytes(binBytes)

            trajectoryFilter = ElfTrajectoryFilter(compactMap)
            val oneShot = if (recentPdpWindow.isNotEmpty()) {
                val qEmb = elfRuntime.inferEmbedding(recentIrWindow.toList(), recentPdpWindow.toList())
                compactMap.localizeOneShot(qEmb)
            } else {
                null
            }
            _uiState.update {
                it.copy(
                    spotMap = compactMap.copyWithSerializedBytes(binBytes.size),
                    latestLocalisation = oneShot,
                    lastInferenceMs = elfRuntime.lastInferenceMs,
                    statusBanner = String.format(
                        Locale.US,
                        "Built compact ELF Spot Map: %d anchors (%.1f KB / 4096 KB limit)",
                        anchors.size,
                        binBytes.size / 1024f,
                    ),
                )
            }
        }
    }

    fun loadModelFromUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val ctx = getApplication<Application>()
            val fileName = resolveFileName(ctx, uri)
            val bytes = runCatching {
                ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }.getOrNull()

            if (bytes == null || bytes.isEmpty()) {
                _uiState.update { it.copy(statusBanner = "Could not read model file '$fileName'") }
                return@launch
            }

            if (fileName.endsWith(".pte", ignoreCase = true)) {
                val res = ExecuTorchAdapter.validateAndInspectPte(bytes, fileName)
                res.onSuccess { meta ->
                    _uiState.update {
                        it.copy(
                            activeBackend = ElfRuntimeBackend.EXECUTORCH,
                            loadedModelName = meta.modelName,
                            loadedModelDetail = meta.inputDescription,
                        )
                    }
                }.onFailure { err ->
                    _uiState.update {
                        it.copy(
                            loadedModelDetail = err.message ?: "ExecuTorch validation error",
                            statusBanner = err.message ?: "ExecuTorch check failed",
                        )
                    }
                }
            } else {
                val res = OnnxElfLocalisationRuntime.loadFromBytes(bytes, fileName)
                res.onSuccess { newRt ->
                    val old = elfRuntime
                    elfRuntime = newRt
                    if (old !== newRt) old.close()
                    _uiState.update {
                        it.copy(
                            activeBackend = ElfRuntimeBackend.ONNX_RUNTIME,
                            loadedModelName = newRt.metadata.modelName,
                            loadedModelDetail = "${newRt.metadata.inputDescription} · ${bytes.size / 1024} KB",
                            statusBanner = "Loaded ONNX ELF model: ${newRt.metadata.modelName}",
                        )
                    }
                }.onFailure { err ->
                    _uiState.update {
                        it.copy(
                            statusBanner = "ONNX load failed: ${err.message}",
                        )
                    }
                }
            }
        }
    }

    fun loadSpotMapFromUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val ctx = getApplication<Application>()
            val fileName = resolveFileName(ctx, uri)
            val bytes = runCatching {
                ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }.getOrNull()
            if (bytes == null) {
                _uiState.update { it.copy(statusBanner = "Unable to open '$fileName'") }
                return@launch
            }
            CompactSpotMap.fromBytes(bytes).onSuccess { map ->
                trajectoryFilter = ElfTrajectoryFilter(map)
                _uiState.update {
                    it.copy(
                        spotMap = map,
                        statusBanner = String.format(
                            Locale.US,
                            "Loaded Spot Map '%s': %d anchors (%.1f KB)",
                            fileName,
                            map.anchors.size,
                            map.serializedSizeBytes / 1024f,
                        ),
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(statusBanner = "Spot Map error: ${err.message}") }
            }
        }
    }

    fun runOneShotLocalisation() {
        val map = _uiState.value.spotMap ?: run {
            _uiState.update { it.copy(statusBanner = "Build or load a Compact Spot Map (<4 MB) first") }
            return
        }
        val pdpList = if (recentPdpWindow.isNotEmpty()) recentPdpWindow.toList()
        else listOf(_uiState.value.wireframe.unifiedPdp)
        val irList = recentIrWindow.toList()

        viewModelScope.launch(Dispatchers.Default) {
            val emb = elfRuntime.inferEmbedding(irList, pdpList)
            val est = map.localizeOneShot(emb)
            _uiState.update {
                it.copy(
                    latestLocalisation = est,
                    lastInferenceMs = elfRuntime.lastInferenceMs,
                    trajectoryLocalisationActive = false,
                    statusBanner = est?.let { e ->
                        String.format(
                            Locale.US,
                            "One-Shot ELF: (%.2fm, %.2fm) · Wall %d · ±%.2fm conf %.0f%%",
                            e.estimatedXM,
                            e.estimatedYM,
                            e.matchedWallIndex + 1,
                            e.uncertaintyRadiusM,
                            e.confidence * 100f,
                        )
                    } ?: "Empty spot map",
                )
            }
        }
    }

    fun toggleTrajectoryLocalisation() {
        val next = !_uiState.value.trajectoryLocalisationActive
        if (next && _uiState.value.spotMap != null) {
            trajectoryFilter = ElfTrajectoryFilter(_uiState.value.spotMap!!)
            lastLocWalkM = _uiState.value.imuPose.walkDistanceM
            lastLocHeadingDeg = _uiState.value.imuPose.unwrappedHeadingDeg
        }
        val immediate = if (next) runFilterStep(_uiState.value.imuPose) else _uiState.value.latestLocalisation
        _uiState.update {
            it.copy(
                trajectoryLocalisationActive = next,
                latestLocalisation = immediate,
            )
        }
    }

    private fun runFilterStep(imuNow: ImuPoseState): LocalisationEstimate? {
        val filter = trajectoryFilter ?: return null
        val pdpWin = if (recentPdpWindow.isNotEmpty()) recentPdpWindow.toList()
        else listOf(_uiState.value.wireframe.unifiedPdp)
        val emb = elfRuntime.inferEmbedding(recentIrWindow.toList(), pdpWin)
        val ds = (imuNow.walkDistanceM - lastLocWalkM).coerceIn(0f, 1.5f)
        val dYaw = imuNow.unwrappedHeadingDeg - lastLocHeadingDeg
        lastLocWalkM = imuNow.walkDistanceM
        lastLocHeadingDeg = imuNow.unwrappedHeadingDeg
        return filter.update(emb, ds, dYaw, imuNow.unwrappedHeadingDeg)
    }

    private fun pushElfSlidingWindow(ir48k: FloatArray, pdpBins: FloatArray) {
        if (recentIrWindow.size >= 8) recentIrWindow.removeFirst()
        recentIrWindow.addLast(ir48k.copyOf())
        if (recentPdpWindow.size >= 8) recentPdpWindow.removeFirst()
        recentPdpWindow.addLast(pdpBins.copyOf())
    }

    private fun synthesizeIr48kFromPdp(pdp: FloatArray): FloatArray {
        val out = FloatArray(AcousticCoreBridge.TRACE_48K_LEN)
        out[0] = 1.0f
        for (i in 1 until out.size) {
            val d = i * 343.0f / (2f * 48_000f)
            val b = RoomWireframeBuilder.distanceMToBin(d)
            out[i] = pdp[b]
        }
        return out
    }

    private fun CompactSpotMap.copyWithSerializedBytes(bytes: Int): CompactSpotMap =
        CompactSpotMap(mapName, widthM, lengthM, heightM, anchors, bytes)

    private fun resolveFileName(ctx: Application, uri: Uri): String {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return c.getString(idx) ?: "model.bin"
            }
        }
        return uri.lastPathSegment ?: "model.bin"
    }

    override fun onCleared() {
        super.onCleared()
        stopLiveScan()
        elfRuntime.close()
    }
}
