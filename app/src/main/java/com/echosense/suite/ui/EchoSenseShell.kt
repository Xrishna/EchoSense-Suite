package com.echosense.suite.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.CellTower
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.PanTool
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Splitscreen
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.ViewInAr
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.echosense.suite.android16.BlockedEdgeBumperBanner
import com.echosense.suite.android16.BlockedEdgeSide
import com.echosense.suite.android16.DraggableMiniTelemetryPill
import com.echosense.suite.android16.detectBlockedEdge
import com.echosense.suite.ui.accel.AccelLabScreen
import com.echosense.suite.ui.accel.AccelLabViewModel
import com.echosense.suite.ui.components.TelemetryPill
import com.echosense.suite.ui.components.ZincCard
import com.echosense.suite.ui.gestures.AirGesturesScreen
import com.echosense.suite.ui.gestures.AirGesturesViewModel
import com.echosense.suite.ui.slam.RoomSlamScreen
import com.echosense.suite.ui.slam.RoomSlamViewModel
import com.echosense.suite.ui.sleep.NightCompanionScreen
import com.echosense.suite.ui.sleep.NightCompanionViewModel
import com.echosense.suite.ui.sonar.SonarProbeScreen
import com.echosense.suite.ui.sonar.SonarViewModel
import com.echosense.suite.ui.theme.AmberAccent
import com.echosense.suite.ui.theme.CyanAccent
import com.echosense.suite.ui.theme.EmeraldAccent
import com.echosense.suite.ui.theme.ZincBorder
import com.echosense.suite.ui.theme.ZincCanvas
import com.echosense.suite.ui.theme.ZincSurface
import com.echosense.suite.ui.theme.ZincSurfaceElevated
import com.echosense.suite.ui.theme.ZincTextPrimary
import com.echosense.suite.ui.theme.ZincTextSecondary
import com.echosense.suite.ui.theme.ZincTextTertiary
import com.echosense.suite.ui.tv.TvHubScreen
import com.echosense.suite.ui.tv.TvHubViewModel

enum class WorkspaceGroup(val id: String, val label: String, val shortLabel: String) {
    GROUP_A("A", "Spatial & Environment", "SPATIAL"),
    GROUP_B("B", "3D, Vib & Discovery", "3D / MAP"),
    GROUP_C("C", "Control & TV Hub", "CONTROL"),
    GROUP_D("D", "Night, Security & AI", "SEC / AI"),
}

enum class EchoWorkspace(
    val wsNumber: Int,
    val group: WorkspaceGroup,
    val title: String,
    val shortLabel: String,
    val icon: ImageVector,
    val phaseLabel: String,
    val summary: String,
    val liveImplemented: Boolean,
) {
    SONAR_PROBE(
        wsNumber = 1,
        group = WorkspaceGroup.GROUP_A,
        title = "Sonar Probe & Acoustic Engineering Studio",
        shortLabel = "Sonar Lab",
        icon = Icons.Rounded.Radar,
        phaseLabel = "Phase 1 · Live",
        summary = "Hardware Truth Report, 3 s CertiAPT FRC profiler, Whisper-Stealth, DeepRoom 28x5 & ELF 12x48 spectrograms, RT60/C50/C80, quad driver sweeper, 50 Hz/coil-whine sniffers, EQ & WAV IR export.",
        liveImplemented = true,
    ),
    ECHOLOC_RADAR(
        wsNumber = 2,
        group = WorkspaceGroup.GROUP_A,
        title = "EchoLoc Radar & 3D-EMR Utility Finder",
        shortLabel = "EchoLoc",
        icon = Icons.Rounded.Sensors,
        phaseLabel = "Phase 2 · Planned",
        summary = "14-20 kHz EchoLoc 2D/3D target range & angle tracker, Sound-Source Compass, Acoustic Radar Heatmap, 3D-EMR 50/60 Hz pipe/wire tracer, and Smart Ambient Mode.",
        liveImplemented = false,
    ),
    GRID_FINGERPRINT(
        wsNumber = 3,
        group = WorkspaceGroup.GROUP_A,
        title = "3D-EMR Grid Mapper & Mesh Sonar",
        shortLabel = "Grid/Mesh",
        icon = Icons.Rounded.GridView,
        phaseLabel = "Phase 3 · Planned",
        summary = "SE(3) electromagnetic floorplan fingerprinting, BeepBeep multi-device acoustic time sync & clock drift calibrator, and Pimped Beep TDoA localization.",
        liveImplemented = false,
    ),
    SIGNAL_ATLAS(
        wsNumber = 4,
        group = WorkspaceGroup.GROUP_A,
        title = "3D RF/Cellular & Audio Signal Atlas",
        shortLabel = "Signal 3D",
        icon = Icons.Rounded.CellTower,
        phaseLabel = "Phase 4 · Planned",
        summary = "3D Wi-Fi RSSI/SNR, 5G SA/NSA RSRP/RSRQ cellular, magnetic distortion, and ambient dB voxel atlas overlaid in Filament 3D.",
        liveImplemented = false,
    ),
    ACCEL_LAB(
        wsNumber = 5,
        group = WorkspaceGroup.GROUP_B,
        title = "Accelerometer Vibration & Surface Lab",
        shortLabel = "Accel Lab",
        icon = Icons.Rounded.GraphicEq,
        phaseLabel = "Phase 1+5 · Live",
        summary = "High-rate 10-200 Hz vibration FFT analyzer, slowed-speech WAV reconstruction, and upcoming VibraPing / LIMU-BERT / PIML-AIoT tools.",
        liveImplemented = true,
    ),
    ROOM_SLAM(
        wsNumber = 6,
        group = WorkspaceGroup.GROUP_B,
        title = "ELF-SLAM & DeepRoom 3D Scanner",
        shortLabel = "Room 3D",
        icon = Icons.Rounded.ViewInAr,
        phaseLabel = "Phase 1+4 · Live",
        summary = "IMU corner segmentation, unified PDP 3D room wireframe builder, ELF compact <4 MB spot maps, upgrading to Filament 1.81.0 PBR + Matrix wireframe shaders in Phase 5.",
        liveImplemented = true,
    ),
    MARAUDERS_MAP(
        wsNumber = 12,
        group = WorkspaceGroup.GROUP_B,
        title = "Spatial Marauder's Map & Acoustic/BLE Finder",
        shortLabel = "Marauder",
        icon = Icons.Rounded.BluetoothSearching,
        phaseLabel = "Phase 11 · Planned",
        summary = "3D lost-earbuds / mouse / tracker spatial radar, Acoustic-BLE Beep-Finder, Android 16 RangingManager UWB/CS/BLE distance fusion, and Anti-Stalking tracker sweeper.",
        liveImplemented = false,
    ),
    AIR_GESTURES(
        wsNumber = 7,
        group = WorkspaceGroup.GROUP_C,
        title = "System-Wide Air Gestures & Telesonar",
        shortLabel = "Gestures",
        icon = Icons.Rounded.PanTool,
        phaseLabel = "Phase 1+6 · Live",
        summary = "Dual-tone Doppler + CameraX/MediaPipe ROI fusion, wake-clutch state machine, floating HUD pill, upgrading with Telesonar anti-spoofing in Phase 6.",
        liveImplemented = true,
    ),
    TV_HUB(
        wsNumber = 8,
        group = WorkspaceGroup.GROUP_C,
        title = "Tabletop Android TV & Projector Hub",
        shortLabel = "TV Hub",
        icon = Icons.Rounded.Tv,
        phaseLabel = "Phase 1+6 · Live",
        summary = "mDNS discovery, Android TV Remote v2 TLS pairing, Wireless ADB fallback, and Browse vs. Playback gesture mapping.",
        liveImplemented = true,
    ),
    NIGHT_COMPANION(
        wsNumber = 9,
        group = WorkspaceGroup.GROUP_D,
        title = "Nighttime Motion Companion (Zero Vitals)",
        shortLabel = "Night Log",
        icon = Icons.Rounded.NightsStay,
        phaseLabel = "Phase 1 · Live",
        summary = "Strictly non-vital FMCW/CW gross-motion spikes, audible burst/snore transient log, sleep-window consistency %, and Room history.",
        liveImplemented = true,
    ),
    PRIVACY_IDENTITY(
        wsNumber = 10,
        group = WorkspaceGroup.GROUP_D,
        title = "Acoustic Identity, TouchKey & Anti-Covert",
        shortLabel = "Security",
        icon = Icons.Rounded.Shield,
        phaseLabel = "Phase 9 · Planned",
        summary = "SoundFace hand-geometry unlock, TouchAuth/TouchKey, Zero-Latency Privacy Curtain, and Acoustic Covert-Channel / Jammer firewall.",
        liveImplemented = false,
    ),
    MESH_AI_LAB(
        wsNumber = 11,
        group = WorkspaceGroup.GROUP_D,
        title = "FedCFC, NNFacet Mesh & Local MCP Agent",
        shortLabel = "Mesh & AI",
        icon = Icons.Rounded.Hub,
        phaseLabel = "Phase 10 · Planned",
        summary = "Continuous-Time FedCFC personalizer, NNFacet distributed ONNX mesh, PriMask cloud filter, TimelyNet early-exit, and local MCP/WebSocket bridge.",
        liveImplemented = false,
    ),
}

@Composable
fun EchoSenseShell(
    sonarViewModel: SonarViewModel,
    roomSlamViewModel: RoomSlamViewModel,
    nightCompanionViewModel: NightCompanionViewModel,
    airGesturesViewModel: AirGesturesViewModel,
    tvHubViewModel: TvHubViewModel,
    accelLabViewModel: AccelLabViewModel,
) {
    var selectedWorkspace by rememberSaveable { mutableStateOf(EchoWorkspace.SONAR_PROBE) }
    var splitSecondaryWorkspace by rememberSaveable { mutableStateOf<EchoWorkspace?>(null) }
    var splitFraction by remember { mutableFloatStateOf(0.56f) }
    var railExpanded by rememberSaveable { mutableStateOf(true) }
    val expandedGroups = remember {
        mutableStateMapOf(
            WorkspaceGroup.GROUP_A to true,
            WorkspaceGroup.GROUP_B to true,
            WorkspaceGroup.GROUP_C to true,
            WorkspaceGroup.GROUP_D to true,
        )
    }

    val sonarState by sonarViewModel.uiState.collectAsStateWithLifecycle()
    val gestureUiState by airGesturesViewModel.uiState.collectAsStateWithLifecycle()
    val blockedEdgeSide = remember(sonarState.telemetry, gestureUiState.serviceState.dopplerTelemetry) {
        val leftProxy = sonarState.telemetry.topReflectors.firstOrNull()?.distanceMeters ?: 9.9f
        val dopplerRightProxy = if (gestureUiState.serviceState.dopplerTelemetry.dopplerRightEnergy > 0.85f) 0.10f else 9.9f
        detectBlockedEdge(leftProxy, dopplerRightProxy)
    }

    Scaffold(
        containerColor = ZincCanvas,
        modifier = Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && event.isAltPressed) {
                    val target = when (event.key) {
                        Key.One -> EchoWorkspace.SONAR_PROBE
                        Key.Two -> EchoWorkspace.ECHOLOC_RADAR
                        Key.Three -> EchoWorkspace.GRID_FINGERPRINT
                        Key.Four -> EchoWorkspace.SIGNAL_ATLAS
                        Key.Five -> EchoWorkspace.ACCEL_LAB
                        Key.Six -> EchoWorkspace.ROOM_SLAM
                        Key.Seven -> EchoWorkspace.AIR_GESTURES
                        Key.Eight -> EchoWorkspace.TV_HUB
                        Key.Nine -> EchoWorkspace.NIGHT_COMPANION
                        Key.Zero -> EchoWorkspace.PRIVACY_IDENTITY
                        Key.Minus -> EchoWorkspace.MESH_AI_LAB
                        Key.Equals -> EchoWorkspace.MARAUDERS_MAP
                        else -> null
                    }
                    if (target != null) {
                        selectedWorkspace = target
                        return@onPreviewKeyEvent true
                    }
                }
                false
            },
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(ZincCanvas),
        ) {
            val canSplit = maxWidth >= 1100.dp

            Row(modifier = Modifier.fillMaxSize()) {
                val railWidth = if (railExpanded) 186.dp else 72.dp
                Column(
                    modifier = Modifier
                        .width(railWidth)
                        .fillMaxHeight()
                        .background(ZincSurface)
                        .padding(vertical = 10.dp, horizontal = 8.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(ZincSurfaceElevated)
                                    .border(1.dp, CyanAccent.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                                    .padding(horizontal = 8.dp, vertical = 5.dp),
                            ) {
                                Text("ES2", style = MaterialTheme.typography.titleSmall, color = CyanAccent)
                            }
                            if (railExpanded) {
                                Spacer(modifier = Modifier.width(8.dp))
                                Column {
                                    Text("ECHOSENSE", style = MaterialTheme.typography.labelLarge, color = ZincTextPrimary)
                                    Text("v2.1 · 12 WS", style = MaterialTheme.typography.labelSmall, color = Color(0xFF00FF41))
                                }
                            }
                        }
                        IconButton(
                            onClick = { railExpanded = !railExpanded },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                imageVector = if (railExpanded) {
                                    Icons.AutoMirrored.Rounded.KeyboardArrowLeft
                                } else {
                                    Icons.AutoMirrored.Rounded.KeyboardArrowRight
                                },
                                contentDescription = "Toggle Rail",
                                tint = ZincTextSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    if (canSplit && railExpanded) {
                        Surface(
                            onClick = {
                                splitSecondaryWorkspace = if (splitSecondaryWorkspace == null) {
                                    EchoWorkspace.ROOM_SLAM
                                } else {
                                    null
                                }
                            },
                            color = if (splitSecondaryWorkspace != null) CyanAccent.copy(alpha = 0.14f) else ZincSurfaceElevated,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, if (splitSecondaryWorkspace != null) CyanAccent else ZincBorder),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.Splitscreen,
                                    contentDescription = null,
                                    tint = if (splitSecondaryWorkspace != null) CyanAccent else ZincTextSecondary,
                                    modifier = Modifier.size(14.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    if (splitSecondaryWorkspace != null) "Close Split-Pane" else "Dual Split-Pane",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (splitSecondaryWorkspace != null) CyanAccent else ZincTextSecondary,
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                    }

                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        WorkspaceGroup.entries.forEach { group ->
                            val isOpen = expandedGroups[group] ?: true
                            val items = EchoWorkspace.entries.filter { it.group == group }
                            if (railExpanded) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable { expandedGroups[group] = !isOpen }
                                        .padding(horizontal = 6.dp, vertical = 4.dp),
                                ) {
                                    Text(
                                        text = "${group.id} · ${group.shortLabel}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = ZincTextTertiary,
                                    )
                                    Icon(
                                        imageVector = if (isOpen) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                        contentDescription = null,
                                        tint = ZincTextTertiary,
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                            }
                            AnimatedVisibility(visible = isOpen || !railExpanded) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    items.forEach { ws ->
                                        val selected = ws == selectedWorkspace
                                        val splitPinned = ws == splitSecondaryWorkspace
                                        Surface(
                                            onClick = { selectedWorkspace = ws },
                                            color = when {
                                                selected -> CyanAccent.copy(alpha = 0.16f)
                                                splitPinned -> EmeraldAccent.copy(alpha = 0.12f)
                                                else -> Color.Transparent
                                            },
                                            shape = RoundedCornerShape(10.dp),
                                            border = when {
                                                selected -> BorderStroke(1.dp, CyanAccent.copy(alpha = 0.65f))
                                                splitPinned -> BorderStroke(1.dp, EmeraldAccent.copy(alpha = 0.45f))
                                                else -> null
                                            },
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = if (railExpanded) Arrangement.Start else Arrangement.Center,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp),
                                            ) {
                                                Icon(
                                                    imageVector = ws.icon,
                                                    contentDescription = ws.title,
                                                    tint = when {
                                                        selected -> CyanAccent
                                                        ws.liveImplemented -> ZincTextPrimary
                                                        else -> ZincTextTertiary
                                                    },
                                                    modifier = Modifier.size(18.dp),
                                                )
                                                if (railExpanded) {
                                                    Spacer(modifier = Modifier.width(8.dp))
                                                    Column(modifier = Modifier.weight(1f)) {
                                                        Text(
                                                            text = "WS${ws.wsNumber} ${ws.shortLabel}",
                                                            style = MaterialTheme.typography.labelMedium,
                                                            color = if (selected) ZincTextPrimary else ZincTextSecondary,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                        )
                                                    }
                                                    if (!ws.liveImplemented) {
                                                        Box(
                                                            modifier = Modifier
                                                                .size(6.dp)
                                                                .clip(RoundedCornerShape(3.dp))
                                                                .background(AmberAccent.copy(alpha = 0.6f)),
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(ZincBorder),
                )

                val secondary = if (canSplit) splitSecondaryWorkspace else null
                if (secondary != null) {
                    Box(
                        modifier = Modifier
                            .weight(splitFraction.coerceIn(0.32f, 0.72f))
                            .fillMaxHeight(),
                    ) {
                        RenderWorkspaceContent(
                            workspace = selectedWorkspace,
                            sonarViewModel = sonarViewModel,
                            roomSlamViewModel = roomSlamViewModel,
                            nightCompanionViewModel = nightCompanionViewModel,
                            airGesturesViewModel = airGesturesViewModel,
                            tvHubViewModel = tvHubViewModel,
                            accelLabViewModel = accelLabViewModel,
                            onSwitchTo = { selectedWorkspace = it },
                        )
                    }
                    Box(
                        modifier = Modifier
                            .width(8.dp)
                            .fillMaxHeight()
                            .background(ZincSurface)
                            .pointerInput(Unit) {
                                detectHorizontalDragGestures { change, dragAmount ->
                                    change.consume()
                                    val delta = dragAmount / 1200f
                                    splitFraction = (splitFraction + delta).coerceIn(0.32f, 0.72f)
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .width(2.dp)
                                .height(48.dp)
                                .background(CyanAccent.copy(alpha = 0.6f)),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight((1f - splitFraction).coerceIn(0.28f, 0.68f))
                            .fillMaxHeight(),
                    ) {
                        RenderWorkspaceContent(
                            workspace = secondary,
                            sonarViewModel = sonarViewModel,
                            roomSlamViewModel = roomSlamViewModel,
                            nightCompanionViewModel = nightCompanionViewModel,
                            airGesturesViewModel = airGesturesViewModel,
                            tvHubViewModel = tvHubViewModel,
                            accelLabViewModel = accelLabViewModel,
                            onSwitchTo = { selectedWorkspace = it },
                        )
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    ) {
                        RenderWorkspaceContent(
                            workspace = selectedWorkspace,
                            sonarViewModel = sonarViewModel,
                            roomSlamViewModel = roomSlamViewModel,
                            nightCompanionViewModel = nightCompanionViewModel,
                            airGesturesViewModel = airGesturesViewModel,
                            tvHubViewModel = tvHubViewModel,
                            accelLabViewModel = accelLabViewModel,
                            onSwitchTo = { selectedWorkspace = it },
                        )
                    }
                }
            }

            if (blockedEdgeSide != BlockedEdgeSide.NONE) {
                BlockedEdgeBumperBanner(
                    side = blockedEdgeSide,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(12.dp),
                )
            }

            DraggableMiniTelemetryPill(
                visible = sonarState.miniPillEnabled,
                snrDb = sonarState.telemetry.directPathSnrDb,
                nearestM = sonarState.telemetry.topReflectors.firstOrNull()?.distanceMeters ?: 0f,
                rateHz = sonarState.telemetry.sampleRateHz,
                statusLabel = "WS${selectedWorkspace.wsNumber}",
                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
            )
        }
    }
}

@Composable
private fun RenderWorkspaceContent(
    workspace: EchoWorkspace,
    sonarViewModel: SonarViewModel,
    roomSlamViewModel: RoomSlamViewModel,
    nightCompanionViewModel: NightCompanionViewModel,
    airGesturesViewModel: AirGesturesViewModel,
    tvHubViewModel: TvHubViewModel,
    accelLabViewModel: AccelLabViewModel,
    onSwitchTo: (EchoWorkspace) -> Unit,
) {
    when (workspace) {
        EchoWorkspace.SONAR_PROBE -> SonarProbeScreen(viewModel = sonarViewModel)
        EchoWorkspace.ROOM_SLAM -> RoomSlamScreen(viewModel = roomSlamViewModel)
        EchoWorkspace.NIGHT_COMPANION -> NightCompanionScreen(viewModel = nightCompanionViewModel)
        EchoWorkspace.AIR_GESTURES -> AirGesturesScreen(viewModel = airGesturesViewModel)
        EchoWorkspace.TV_HUB -> TvHubScreen(viewModel = tvHubViewModel)
        EchoWorkspace.ACCEL_LAB -> AccelLabScreen(viewModel = accelLabViewModel)
        else -> PlannedPhaseWorkspaceCard(workspace = workspace, onJumpToSonar = { onSwitchTo(EchoWorkspace.SONAR_PROBE) })
    }
}

@Composable
private fun PlannedPhaseWorkspaceCard(
    workspace: EchoWorkspace,
    onJumpToSonar: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ZincCanvas)
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        ZincCard(modifier = Modifier.fillMaxWidth(0.75f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(workspace.icon, contentDescription = null, tint = CyanAccent, modifier = Modifier.size(28.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("Workspace ${workspace.wsNumber} · ${workspace.title}", style = MaterialTheme.typography.titleLarge, color = ZincTextPrimary)
                    Text("Group ${workspace.group.id} (${workspace.group.label})", style = MaterialTheme.typography.labelMedium, color = ZincTextSecondary)
                }
                TelemetryPill(workspace.phaseLabel, AmberAccent)
            }
            Spacer(modifier = Modifier.height(12.dp))
            Text(workspace.summary, style = MaterialTheme.typography.bodyMedium, color = ZincTextSecondary)
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "This workspace is scheduled cleanly in the 13-phase build plan with zero fake/stubbed metrics in the meantime. Core Rust DSP, CertiAPT calibration, and Acoustic Studio are active now in WS1.",
                style = MaterialTheme.typography.bodySmall,
                color = ZincTextTertiary,
            )
            Spacer(modifier = Modifier.height(12.dp))
            Surface(
                onClick = onJumpToSonar,
                color = CyanAccent.copy(alpha = 0.16f),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, CyanAccent),
            ) {
                Text(
                    text = "Open WS1 Sonar & Acoustics Lab",
                    style = MaterialTheme.typography.labelLarge,
                    color = CyanAccent,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }
}
