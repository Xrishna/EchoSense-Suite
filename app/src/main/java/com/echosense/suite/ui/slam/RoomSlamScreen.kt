package com.echosense.suite.ui.slam

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddLocationAlt
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Timeline
import androidx.compose.material.icons.rounded.TurnRight
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.echosense.suite.slam.ElfRuntimeBackend
import com.echosense.suite.ui.components.MetricTile
import com.echosense.suite.ui.components.TelemetryPill
import com.echosense.suite.ui.components.ZincCard
import com.echosense.suite.ui.theme.AmberAccent
import com.echosense.suite.ui.theme.CyanAccent
import com.echosense.suite.ui.theme.EmeraldAccent
import com.echosense.suite.ui.theme.RoseAlert
import com.echosense.suite.ui.theme.ZincBorder
import com.echosense.suite.ui.theme.ZincCanvas
import com.echosense.suite.ui.theme.ZincMuted
import com.echosense.suite.ui.theme.ZincSurfaceElevated
import com.echosense.suite.ui.theme.ZincTextPrimary
import com.echosense.suite.ui.theme.ZincTextSecondary
import com.echosense.suite.ui.theme.ZincTextTertiary
import java.util.Locale

@Composable
fun RoomSlamScreen(viewModel: RoomSlamViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.onPermissionChanged(granted)
    }

    val modelPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) viewModel.loadModelFromUri(uri)
    }

    val spotMapPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) viewModel.loadSpotMapFromUri(uri)
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(ZincCanvas)
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown) {
                    when (event.key) {
                        Key.Spacebar -> {
                            if (state.hasRecordPermission) viewModel.toggleLiveScan()
                            true
                        }
                        Key.C -> {
                            viewModel.markCornerManual()
                            true
                        }
                        else -> false
                    }
                } else {
                    false
                }
            },
    ) {
        val isWide = maxWidth >= 840.dp
        if (isWide) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Column(
                    modifier = Modifier
                        .weight(0.58f)
                        .fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SlamHeaderBar(
                        state = state,
                        onRequestPermission = { permissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                        onToggleScan = viewModel::toggleLiveScan,
                        onMarkCorner = viewModel::markCornerManual,
                        onRunDemoWalk = viewModel::runDemoRoomWalk,
                    )
                    SlamMetricsRow(state = state)
                    RoomWireframeSection(
                        state = state,
                        onOrbit = viewModel::orbitCamera,
                        onZoom = viewModel::updateZoom,
                        onResetCamera = viewModel::resetCamera,
                        modifier = Modifier.weight(1f),
                    )
                    UnifiedPdpSection(state = state)
                }

                Column(
                    modifier = Modifier
                        .weight(0.42f)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    WallSegmentationCard(
                        state = state,
                        onHeightOverride = viewModel::setManualHeightOverride,
                    )
                    SessionRecorderCard(
                        state = state,
                        onToggleRecording = viewModel::setRecordingEnabled,
                        onExport = { share ->
                            viewModel.exportSession(
                                if (share) { intent -> context.startActivity(intent) } else null,
                            )
                        },
                    )
                    ElfLocalisationCard(
                        state = state,
                        onPickModel = { modelPickerLauncher.launch(arrayOf("*/*")) },
                        onPickSpotMap = { spotMapPickerLauncher.launch(arrayOf("*/*")) },
                        onBuildSpotMap = viewModel::buildCompactSpotMapFromScan,
                        onOneShot = viewModel::runOneShotLocalisation,
                        onToggleTrajectory = viewModel::toggleTrajectoryLocalisation,
                    )
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SlamHeaderBar(
                    state = state,
                    onRequestPermission = { permissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                    onToggleScan = viewModel::toggleLiveScan,
                    onMarkCorner = viewModel::markCornerManual,
                    onRunDemoWalk = viewModel::runDemoRoomWalk,
                )
                SlamMetricsRow(state = state)
                RoomWireframeSection(
                    state = state,
                    onOrbit = viewModel::orbitCamera,
                    onZoom = viewModel::updateZoom,
                    onResetCamera = viewModel::resetCamera,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(340.dp),
                )
                UnifiedPdpSection(state = state)
                WallSegmentationCard(state = state, onHeightOverride = viewModel::setManualHeightOverride)
                SessionRecorderCard(
                    state = state,
                    onToggleRecording = viewModel::setRecordingEnabled,
                    onExport = { share ->
                        viewModel.exportSession(
                            if (share) { intent -> context.startActivity(intent) } else null,
                        )
                    },
                )
                ElfLocalisationCard(
                    state = state,
                    onPickModel = { modelPickerLauncher.launch(arrayOf("*/*")) },
                    onPickSpotMap = { spotMapPickerLauncher.launch(arrayOf("*/*")) },
                    onBuildSpotMap = viewModel::buildCompactSpotMapFromScan,
                    onOneShot = viewModel::runOneShotLocalisation,
                    onToggleTrajectory = viewModel::toggleTrajectoryLocalisation,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SlamHeaderBar(
    state: RoomSlamUiState,
    onRequestPermission: () -> Unit,
    onToggleScan: () -> Unit,
    onMarkCorner: () -> Unit,
    onRunDemoWalk: () -> Unit,
) {
    ZincCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "ELF-SLAM 3D Room Scanner & Localisation",
                    style = MaterialTheme.typography.headlineMedium,
                    color = ZincTextPrimary,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = state.statusBanner,
                    style = MaterialTheme.typography.bodySmall,
                    color = ZincTextSecondary,
                )
            }
            TelemetryPill(
                label = if (state.isScanning) "SCANNING · IMU+PDP" else "STANDBY",
                accent = if (state.isScanning) EmeraldAccent else AmberAccent,
                active = state.isScanning,
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!state.hasRecordPermission) {
                Button(
                    onClick = onRequestPermission,
                    colors = ButtonDefaults.buttonColors(containerColor = AmberAccent, contentColor = ZincCanvas),
                ) {
                    Text("Grant Mic Permission")
                }
            } else {
                Button(
                    onClick = onToggleScan,
                    enabled = state.nativeLibraryReady,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (state.isScanning) RoseAlert else CyanAccent,
                        contentColor = ZincCanvas,
                    ),
                ) {
                    Icon(
                        imageVector = if (state.isScanning) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (state.isScanning) "Stop Loop Scan" else "Start 3D Walk Scan")
                }
            }

            OutlinedButton(
                onClick = onMarkCorner,
                shape = RoundedCornerShape(10.dp),
            ) {
                Icon(Icons.Rounded.TurnRight, contentDescription = null, modifier = Modifier.size(17.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Mark Corner (C)")
            }

            OutlinedButton(
                onClick = onRunDemoWalk,
                shape = RoundedCornerShape(10.dp),
            ) {
                Icon(Icons.Rounded.Explore, contentDescription = null, modifier = Modifier.size(17.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Simulate 4.6×3.4m Room")
            }
        }
    }
}

@Composable
private fun SlamMetricsRow(state: RoomSlamUiState) {
    val wf = state.wireframe
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        MetricTile(
            label = "Dimensions",
            value = String.format(Locale.US, "%.1f×%.1f×%.1fm", wf.widthM, wf.lengthM, wf.heightM),
            subtitle = String.format(Locale.US, "Area %.1f m² · %.1f m³", wf.floorAreaM2, wf.volumeM3),
            accent = CyanAccent,
            modifier = Modifier.weight(1f),
        )
        MetricTile(
            label = "u-PDP Vert",
            value = String.format(Locale.US, "%.2fm / %.2fm", wf.uPdpFloorM, wf.uPdpCeilingM),
            subtitle = if (state.manualHeightOverrideM != null) "Manual H lock" else "Auto Floor + Ceil",
            accent = EmeraldAccent,
            modifier = Modifier.weight(1f),
        )
        MetricTile(
            label = "Loop / Walls",
            value = "${wf.wallSegments.size} walls",
            subtitle = String.format(Locale.US, "Closure err %.2f m", wf.loopClosureErrorM),
            accent = AmberAccent,
            modifier = Modifier.weight(1f),
        )
        MetricTile(
            label = "IMU Heading",
            value = String.format(Locale.US, "%03d° · %.1fm", state.imuPose.wrappedHeadingDeg.toInt(), state.imuPose.walkDistanceM),
            subtitle = String.format(Locale.US, "Pitch %.0f° · SNR %.0fdB", state.imuPose.pitchDeg, state.currentSnrDb),
            accent = CyanAccent,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun RoomWireframeSection(
    state: RoomSlamUiState,
    onOrbit: (Float, Float) -> Unit,
    onZoom: (Float) -> Unit,
    onResetCamera: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ZincCard(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(
                    text = "Interactive 3D Polyhedron Wireframe (Zero-ML)",
                    style = MaterialTheme.typography.titleMedium,
                    color = ZincTextPrimary,
                )
                Text(
                    text = "Drag to orbit · Emerald floor, Cyan ceiling, Amber walk loop, Rose ELF target",
                    style = MaterialTheme.typography.bodySmall,
                    color = ZincTextTertiary,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = String.format(Locale.US, "%.1fx", state.orbitZoom),
                    style = MaterialTheme.typography.labelMedium,
                    color = ZincTextSecondary,
                )
                Slider(
                    value = state.orbitZoom,
                    onValueChange = onZoom,
                    valueRange = 0.5f..2.2f,
                    modifier = Modifier.width(100.dp),
                    colors = SliderDefaults.colors(thumbColor = CyanAccent, activeTrackColor = CyanAccent),
                )
                IconButton(onClick = onResetCamera) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Reset View", tint = ZincTextSecondary)
                }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        RoomWireframeCanvas(
            wireframe = state.wireframe,
            imuPose = state.imuPose,
            spotMap = state.spotMap,
            localisation = state.latestLocalisation,
            yawDeg = state.orbitYawDeg,
            pitchDeg = state.orbitPitchDeg,
            zoom = state.orbitZoom,
            onOrbitDrag = onOrbit,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        )
    }
}

@Composable
private fun UnifiedPdpSection(state: RoomSlamUiState) {
    ZincCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Unified PDP (u-PDP · Pose-Invariant Height Isolator)",
                style = MaterialTheme.typography.titleSmall,
                color = ZincTextPrimary,
            )
            Text(
                text = String.format(
                    Locale.US,
                    "Perimeter %.2f m",
                    state.wireframe.perimeterM,
                ),
                style = MaterialTheme.typography.labelMedium,
                color = CyanAccent,
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        UnifiedPdpCanvas(
            unifiedPdp = state.wireframe.unifiedPdp,
            floorDistM = state.wireframe.uPdpFloorM,
            ceilingDistM = state.wireframe.uPdpCeilingM,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WallSegmentationCard(
    state: RoomSlamUiState,
    onHeightOverride: (Float?) -> Unit,
) {
    ZincCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Corner Segmentation & Height",
                style = MaterialTheme.typography.titleMedium,
                color = ZincTextPrimary,
            )
            TelemetryPill(
                label = if (state.imuPose.hasGyroscope) "GYRO+ACC OK" else "IMU FALLBACK",
                accent = if (state.imuPose.hasGyroscope) EmeraldAccent else AmberAccent,
                active = state.imuPose.hasGyroscope,
            )
        }
        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = if (state.manualHeightOverrideM != null) {
                    String.format(Locale.US, "Room Height Lock: %.2f m", state.manualHeightOverrideM)
                } else {
                    String.format(Locale.US, "Auto u-PDP Height: %.2f m", state.wireframe.heightM)
                },
                style = MaterialTheme.typography.bodySmall,
                color = ZincTextSecondary,
            )
            FilterChip(
                selected = state.manualHeightOverrideM != null,
                onClick = {
                    onHeightOverride(if (state.manualHeightOverrideM == null) 2.75f else null)
                },
                label = { Text(if (state.manualHeightOverrideM != null) "Use Auto u-PDP" else "Lock 2.75m") },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = ZincSurfaceElevated,
                    selectedLabelColor = CyanAccent,
                ),
            )
        }
        if (state.manualHeightOverrideM != null) {
            Slider(
                value = state.manualHeightOverrideM,
                onValueChange = { onHeightOverride(it) },
                valueRange = 2.0f..4.0f,
                colors = SliderDefaults.colors(thumbColor = CyanAccent, activeTrackColor = CyanAccent),
            )
        }

        Spacer(modifier = Modifier.height(6.dp))
        if (state.wireframe.wallSegments.isEmpty()) {
            Text(
                text = "Walk along walls with turns >= 56° (or press Mark Corner) to populate segments.",
                style = MaterialTheme.typography.bodySmall,
                color = ZincTextTertiary,
            )
        } else {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                state.wireframe.wallSegments.forEach { seg ->
                    TelemetryPill(
                        label = String.format(
                            Locale.US,
                            "W%d · %.0f° · d=%.2fm · L=%.2fm (%d)",
                            seg.wallIndex + 1,
                            ((seg.meanHeadingDeg % 360f) + 360f) % 360f,
                            seg.medianNormalDistanceM,
                            seg.walkedLengthM,
                            seg.pulseCount,
                        ),
                        accent = CyanAccent,
                        active = true,
                    )
                }
            }
        }
    }
}

@Composable
private fun SessionRecorderCard(
    state: RoomSlamUiState,
    onToggleRecording: (Boolean) -> Unit,
    onExport: (Boolean) -> Unit,
) {
    ZincCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "48 kHz Session Recorder (ELF-SLAM)",
                    style = MaterialTheme.typography.titleMedium,
                    color = ZincTextPrimary,
                )
                Text(
                    text = "Exports timestamped 48 kHz IR+RX binary + JSON for pyroomacoustics, ResNet-18 MLP, DBSCAN/RANSAC & g2o.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ZincTextSecondary,
                )
            }
            Switch(
                checked = state.recordingEnabled,
                onCheckedChange = onToggleRecording,
                colors = SwitchDefaults.colors(checkedThumbColor = EmeraldAccent, checkedTrackColor = ZincSurfaceElevated),
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Buffered: ${state.recordedFrameCount} pulses (1120@48kHz) · ${state.recordedImuCount} IMU samples",
            style = MaterialTheme.typography.labelMedium,
            color = CyanAccent,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { onExport(false) },
                enabled = state.recordedFrameCount > 0,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = EmeraldAccent, contentColor = ZincCanvas),
            ) {
                Icon(Icons.Rounded.AddLocationAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Save JSON + .bin")
            }
            OutlinedButton(
                onClick = { onExport(true) },
                enabled = state.recordedFrameCount > 0,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Share Bundle")
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = state.exportStatus,
            style = MaterialTheme.typography.bodySmall,
            color = ZincTextTertiary,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ElfLocalisationCard(
    state: RoomSlamUiState,
    onPickModel: () -> Unit,
    onPickSpotMap: () -> Unit,
    onBuildSpotMap: () -> Unit,
    onOneShot: () -> Unit,
    onToggleTrajectory: () -> Unit,
) {
    ZincCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "On-Device ELF Localisation Runtime",
                    style = MaterialTheme.typography.titleMedium,
                    color = ZincTextPrimary,
                )
                Text(
                    text = "${state.loadedModelName} · ${String.format(Locale.US, "%.2f", state.lastInferenceMs)} ms",
                    style = MaterialTheme.typography.bodySmall,
                    color = CyanAccent,
                )
            }
            TelemetryPill(
                label = state.activeBackend.label,
                accent = if (state.activeBackend == ElfRuntimeBackend.ONNX_RUNTIME) EmeraldAccent else AmberAccent,
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = state.loadedModelDetail,
            style = MaterialTheme.typography.bodySmall,
            color = ZincTextTertiary,
        )
        Spacer(modifier = Modifier.height(10.dp))

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onPickModel,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Icon(Icons.Rounded.Hub, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Load .onnx / .pte")
            }
            Button(
                onClick = onBuildSpotMap,
                enabled = state.recordedFrameCount > 0,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = CyanAccent, contentColor = ZincCanvas),
            ) {
                Icon(Icons.Rounded.Map, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Build Spot Map (<4 MB)")
            }
            OutlinedButton(
                onClick = onPickSpotMap,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Icon(Icons.Rounded.FileUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Load .esmp/.json")
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        state.spotMap?.let { map ->
            Text(
                text = String.format(
                    Locale.US,
                    "Active Map: %s · %d ELF spots · %.1f KB / 4096 KB",
                    map.mapName,
                    map.anchors.size,
                    map.serializedSizeBytes / 1024f,
                ),
                style = MaterialTheme.typography.labelMedium,
                color = EmeraldAccent,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onOneShot,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = EmeraldAccent, contentColor = ZincCanvas),
                ) {
                    Icon(Icons.Rounded.CenterFocusStrong, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("One-Shot Localise")
                }
                OutlinedButton(
                    onClick = onToggleTrajectory,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.Rounded.Timeline, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (state.trajectoryLocalisationActive) "Stop Trajectory" else "Trajectory Filter")
                }
            }
        }

        state.latestLocalisation?.let { loc ->
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = String.format(
                    Locale.US,
                    "%s Pose: (%.2f m, %.2f m) · Yaw %03d° · Wall %d · ±%.2f m",
                    if (loc.isTrajectoryMode) "Trajectory" else "One-Shot",
                    loc.estimatedXM,
                    loc.estimatedYM,
                    ((loc.estimatedYawDeg.toInt() % 360) + 360) % 360,
                    loc.matchedWallIndex + 1,
                    loc.uncertaintyRadiusM,
                ),
                style = MaterialTheme.typography.titleSmall,
                color = RoseAlert,
            )
            Spacer(modifier = Modifier.height(4.dp))
            LinearProgressIndicator(
                progress = { loc.confidence.coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp),
                color = EmeraldAccent,
                trackColor = ZincMuted,
            )
        }
    }
}
