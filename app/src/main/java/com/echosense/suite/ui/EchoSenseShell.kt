package com.echosense.suite.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.PanTool
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.ViewInAr
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.echosense.suite.ui.components.TelemetryPill
import com.echosense.suite.ui.components.ZincCard
import com.echosense.suite.ui.gestures.AirGesturesScreen
import com.echosense.suite.ui.gestures.AirGesturesViewModel
import com.echosense.suite.ui.slam.RoomSlamScreen
import com.echosense.suite.ui.slam.RoomSlamViewModel
import com.echosense.suite.ui.sonar.SonarProbeScreen
import com.echosense.suite.ui.sonar.SonarViewModel
import com.echosense.suite.ui.tv.TvHubScreen
import com.echosense.suite.ui.tv.TvHubViewModel
import com.echosense.suite.ui.theme.AmberAccent
import com.echosense.suite.ui.theme.CyanAccent
import com.echosense.suite.ui.theme.ZincBorder
import com.echosense.suite.ui.theme.ZincCanvas
import com.echosense.suite.ui.theme.ZincSurface
import com.echosense.suite.ui.theme.ZincSurfaceElevated
import com.echosense.suite.ui.theme.ZincTextPrimary
import com.echosense.suite.ui.theme.ZincTextSecondary
import com.echosense.suite.ui.theme.ZincTextTertiary

enum class EchoWorkspace(
    val title: String,
    val shortLabel: String,
    val icon: ImageVector,
    val phaseLabel: String,
    val summary: String,
) {
    SONAR_PROBE(
        title = "Hardware Calibrator & Live Sonar Probe",
        shortLabel = "Sonar",
        icon = Icons.Rounded.Radar,
        phaseLabel = "Phase 1 · Live",
        summary = "15–20 kHz chirp sonar, Hilbert analytic envelope, 60-pulse PDP waterfall, and 14–20 kHz roll-off calibrator.",
    ),
    ROOM_SLAM(
        title = "ELF-SLAM 3D Room Scanner",
        shortLabel = "Room 3D",
        icon = Icons.Rounded.ViewInAr,
        phaseLabel = "Phase 4 · Live",
        summary = "IMU corner segmentation, unified PDP 3D room wireframe builder, and ONNX / ExecuTorch ELF localisation hooks.",
    ),
    SLEEP_MONITOR(
        title = "Contactless Sleep Monitor",
        shortLabel = "Sleep",
        icon = Icons.Rounded.Bedtime,
        phaseLabel = "Phase 5",
        summary = "Bedside 18–20 kHz FMCW MTI respiration monitor, apnea pause detector (>10 s), and Room DB sleep history.",
    ),
    AIR_GESTURES(
        title = "System-Wide Air Gestures & Seeking",
        shortLabel = "Gestures",
        icon = Icons.Rounded.PanTool,
        phaseLabel = "Phase 2 · Live",
        summary = "Dual-tone Doppler + CameraX/MediaPipe ROI fusion, wake-clutch state machine, floating HUD pill, and continuous seeking.",
    ),
    TV_HUB(
        title = "Tabletop Android TV & Projector Hub",
        shortLabel = "TV Hub",
        icon = Icons.Rounded.Tv,
        phaseLabel = "Phase 3 · Live",
        summary = "mDNS discovery, Android TV Remote v2 TLS pairing, Wireless ADB fallback, and Browse vs. Playback gesture mapping.",
    ),
    ACCEL_LAB(
        title = "Accelerometer Vibration & Acoustic Lab",
        shortLabel = "Accel Lab",
        icon = Icons.Rounded.GraphicEq,
        phaseLabel = "Phase 5",
        summary = "High-rate 10–200 Hz vibration FFT analyzer and 16x–40x slowed-speech accelerometer WAV reconstruction.",
    ),
}

@Composable
fun EchoSenseShell(
    sonarViewModel: SonarViewModel,
    roomSlamViewModel: RoomSlamViewModel,
    airGesturesViewModel: AirGesturesViewModel,
    tvHubViewModel: TvHubViewModel,
) {
    var selectedWorkspace by rememberSaveable { mutableStateOf(EchoWorkspace.SONAR_PROBE) }

    Scaffold(
        containerColor = ZincCanvas,
        modifier = Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && event.isAltPressed) {
                    val target = when (event.key) {
                        Key.One -> EchoWorkspace.SONAR_PROBE
                        Key.Two -> EchoWorkspace.ROOM_SLAM
                        Key.Three -> EchoWorkspace.SLEEP_MONITOR
                        Key.Four -> EchoWorkspace.AIR_GESTURES
                        Key.Five -> EchoWorkspace.TV_HUB
                        Key.Six -> EchoWorkspace.ACCEL_LAB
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
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(ZincCanvas),
        ) {
            NavigationRail(
                containerColor = ZincSurface,
                contentColor = ZincTextPrimary,
                modifier = Modifier
                    .fillMaxHeight()
                    .width(92.dp),
                header = {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(top = 14.dp, bottom = 10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(ZincSurfaceElevated)
                                .border(1.dp, CyanAccent.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = "ES",
                                style = MaterialTheme.typography.titleMedium,
                                color = CyanAccent,
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "SUITE",
                            style = MaterialTheme.typography.labelMedium,
                            color = ZincTextTertiary,
                        )
                    }
                },
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(horizontal = 6.dp),
                ) {
                    EchoWorkspace.entries.forEach { workspace ->
                        val selected = workspace == selectedWorkspace
                        NavigationRailItem(
                            selected = selected,
                            onClick = { selectedWorkspace = workspace },
                            icon = {
                                Icon(
                                    imageVector = workspace.icon,
                                    contentDescription = workspace.title,
                                )
                            },
                            label = {
                                Text(
                                    text = workspace.shortLabel,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            },
                            colors = NavigationRailItemDefaults.colors(
                                selectedIconColor = CyanAccent,
                                selectedTextColor = ZincTextPrimary,
                                indicatorColor = ZincSurfaceElevated,
                                unselectedIconColor = ZincTextSecondary,
                                unselectedTextColor = ZincTextTertiary,
                            ),
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .width(1.dp)
                    .fillMaxHeight()
                    .background(ZincBorder),
            )

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .background(ZincCanvas),
            ) {
                when (selectedWorkspace) {
                    EchoWorkspace.SONAR_PROBE -> SonarProbeScreen(viewModel = sonarViewModel)
                    EchoWorkspace.ROOM_SLAM -> RoomSlamScreen(viewModel = roomSlamViewModel)
                    EchoWorkspace.AIR_GESTURES -> AirGesturesScreen(viewModel = airGesturesViewModel)
                    EchoWorkspace.TV_HUB -> TvHubScreen(viewModel = tvHubViewModel)
                    else -> PlannedWorkspacePane(workspace = selectedWorkspace)
                }
            }
        }
    }
}

@Composable
private fun PlannedWorkspacePane(workspace: EchoWorkspace) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        ZincCard(modifier = Modifier.width(560.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = workspace.icon,
                    contentDescription = null,
                    tint = AmberAccent,
                )
                Text(
                    text = workspace.title,
                    style = MaterialTheme.typography.headlineMedium,
                    color = ZincTextPrimary,
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            TelemetryPill(
                label = "Scheduled in ${workspace.phaseLabel} · Native Rust DSP Ready",
                accent = AmberAccent,
            )
            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = workspace.summary,
                style = MaterialTheme.typography.bodyMedium,
                color = ZincTextSecondary,
            )
        }
    }
}
