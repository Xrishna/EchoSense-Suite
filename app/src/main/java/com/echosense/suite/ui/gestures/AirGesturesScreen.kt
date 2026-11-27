package com.echosense.suite.ui.gestures

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PanTool
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Preview
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.echosense.suite.data.VerticalControlMode
import com.echosense.suite.gesture.ClutchPhase
import com.echosense.suite.gesture.SensorModality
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
import com.echosense.suite.vision.VisionFrameTelemetry
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

private val HAND_BONE_CONNECTIONS = listOf(
    0 to 1, 1 to 2, 2 to 3, 3 to 4,
    0 to 5, 5 to 6, 6 to 7, 7 to 8,
    5 to 9, 9 to 10, 10 to 11, 11 to 12,
    9 to 13, 13 to 14, 14 to 15, 15 to 16,
    13 to 17, 17 to 18, 18 to 19, 19 to 20,
    0 to 17,
)

@Composable
fun AirGesturesScreen(viewModel: AirGesturesViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val permissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        viewModel.refreshSystemReadiness()
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshSystemReadiness()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val requestCorePermissions = {
        val perms = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            add(Manifest.permission.CAMERA)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }.toTypedArray()
        permissionsLauncher.launch(perms)
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(ZincCanvas),
    ) {
        val isWideLandscape = maxWidth >= 900.dp

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            GestureHeaderBar(
                state = state,
                onRefresh = viewModel::refreshSystemReadiness,
                onRequestPermissions = requestCorePermissions,
                onPreviewHud = viewModel::previewHud,
                onToggleService = viewModel::toggleService,
            )

            if (isWideLandscape) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1.05f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        ReadinessCard(
                            state = state,
                            onRequestPermissions = requestCorePermissions,
                            onOpenOverlaySettings = {
                                val intent = Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:${context.packageName}"),
                                )
                                context.startActivity(intent)
                            },
                            onOpenNotificationAccess = {
                                context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                            },
                            onOpenAccessibility = {
                                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            },
                            onDownloadModel = viewModel::downloadHandModel,
                        )
                        FusionControlsCard(state = state, viewModel = viewModel)
                    }

                    Column(
                        modifier = Modifier
                            .weight(1.30f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        ClutchHudPreviewCard(state = state)
                        SensorTelemetryCard(state = state)
                        ActiveMediaAndLogCard(state = state)
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ClutchHudPreviewCard(state = state)
                    SensorTelemetryCard(state = state)
                    ReadinessCard(
                        state = state,
                        onRequestPermissions = requestCorePermissions,
                        onOpenOverlaySettings = {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:${context.packageName}"),
                                ),
                            )
                        },
                        onOpenNotificationAccess = {
                            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                        },
                        onOpenAccessibility = {
                            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        },
                        onDownloadModel = viewModel::downloadHandModel,
                    )
                    FusionControlsCard(state = state, viewModel = viewModel)
                    ActiveMediaAndLogCard(state = state)
                }
            }
        }
    }
}

@Composable
private fun GestureHeaderBar(
    state: AirGesturesUiState,
    onRefresh: () -> Unit,
    onRequestPermissions: () -> Unit,
    onPreviewHud: () -> Unit,
    onToggleService: () -> Unit,
) {
    val svc = state.serviceState
    val modalityColor = when (svc.activeModality) {
        SensorModality.DOPPLER -> CyanAccent
        SensorModality.VISION_ROI -> EmeraldAccent
        SensorModality.STANDBY -> AmberAccent
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "System-Wide Air Gestures & Active Seeking",
                style = MaterialTheme.typography.headlineMedium,
                color = ZincTextPrimary,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TelemetryPill(
                    label = if (svc.serviceRunning) svc.statusBanner else "SERVICE STOPPED",
                    accent = if (svc.serviceRunning) modalityColor else ZincTextTertiary,
                    active = svc.serviceRunning,
                )
                if (svc.externalAudioConnected) {
                    TelemetryPill(
                        label = "Headset · Vision Auto-Fallback",
                        accent = EmeraldAccent,
                        active = true,
                    )
                }
                IconButton(onClick = onRefresh, modifier = Modifier.size(28.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Refresh permissions",
                        tint = ZincTextSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (svc.serviceRunning) {
                OutlinedButton(
                    onClick = onPreviewHud,
                    border = BorderStroke(1.dp, ZincBorder),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Preview,
                        contentDescription = null,
                        tint = CyanAccent,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Test HUD Pill", color = ZincTextPrimary)
                }
            }

            val canStart = state.readiness.hasMicPermission || state.readiness.hasCameraPermission
            Button(
                onClick = { if (canStart) onToggleService() else onRequestPermissions() },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (svc.serviceRunning) RoseAlert else CyanAccent,
                    contentColor = ZincCanvas,
                ),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
                shape = RoundedCornerShape(10.dp),
            ) {
                Icon(
                    imageVector = if (svc.serviceRunning) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = when {
                        !canStart -> "Grant Sensor Access"
                        svc.serviceRunning -> "Stop Service"
                        else -> "Start Air Gestures"
                    },
                    style = MaterialTheme.typography.titleMedium,
                )
            }
        }
    }
}

@Composable
private fun ReadinessCard(
    state: AirGesturesUiState,
    onRequestPermissions: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenNotificationAccess: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onDownloadModel: () -> Unit,
) {
    val r = state.readiness
    ZincCard(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "Android 16 Permissions & Service Hooks",
            style = MaterialTheme.typography.titleLarge,
            color = ZincTextPrimary,
        )
        Spacer(modifier = Modifier.height(10.dp))

        ReadinessRow(
            icon = Icons.Rounded.Mic,
            title = "Mic & Camera & Notifications",
            subtitle = "FGS Microphone + Camera runtime grants",
            ready = r.hasMicPermission && r.hasCameraPermission && r.hasNotificationPermission,
            actionLabel = "Grant",
            onAction = onRequestPermissions,
        )
        ReadinessRow(
            icon = Icons.Rounded.Layers,
            title = "Floating HUD Overlay",
            subtitle = "SYSTEM_ALERT_WINDOW translucent pill",
            ready = r.hasOverlayPermission,
            actionLabel = "Enable",
            onAction = onOpenOverlaySettings,
        )
        ReadinessRow(
            icon = Icons.Rounded.NotificationsActive,
            title = "MediaSession & Call/Alarm Watcher",
            subtitle = "Auto-sleep when idle + Video/Audio detection",
            ready = r.notificationListenerEnabled,
            actionLabel = "Allow",
            onAction = onOpenNotificationAccess,
        )
        ReadinessRow(
            icon = Icons.Rounded.AccessibilityNew,
            title = "Accessibility Seek Fallback",
            subtitle = "Double-tap seek zones for non-MediaSession apps",
            ready = r.accessibilityServiceEnabled,
            actionLabel = "Enable",
            onAction = onOpenAccessibility,
        )
        ReadinessRow(
            icon = Icons.Rounded.CloudDownload,
            title = "MediaPipe Hand Landmarker (7.5 MB)",
            subtitle = if (r.handModelAvailable) "Ready for 320×240 GPU ROI tracking" else "Required for CameraX Vision Fallback",
            ready = r.handModelAvailable,
            actionLabel = if (state.isDownloadingModel) "Downloading..." else "Download",
            actionEnabled = !state.isDownloadingModel,
            onAction = onDownloadModel,
        )

        if (state.isDownloadingModel) {
            Spacer(modifier = Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { state.modelDownloadProgress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(RoundedCornerShape(999.dp)),
                color = CyanAccent,
                trackColor = ZincMuted,
            )
        }
        state.modelDownloadError?.let { err ->
            Spacer(modifier = Modifier.height(4.dp))
            Text(text = err, style = MaterialTheme.typography.bodySmall, color = RoseAlert)
        }
    }
}

@Composable
private fun ReadinessRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    ready: Boolean,
    actionLabel: String,
    actionEnabled: Boolean = true,
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (ready) Icons.Rounded.CheckCircle else icon,
                contentDescription = null,
                tint = if (ready) EmeraldAccent else AmberAccent,
                modifier = Modifier.size(18.dp),
            )
            Column {
                Text(text = title, style = MaterialTheme.typography.bodyMedium, color = ZincTextPrimary)
                Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = ZincTextSecondary)
            }
        }
        if (!ready) {
            OutlinedButton(
                onClick = onAction,
                enabled = actionEnabled,
                border = BorderStroke(1.dp, ZincBorder),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(actionLabel, style = MaterialTheme.typography.labelMedium, color = CyanAccent)
            }
        } else {
            Text("READY", style = MaterialTheme.typography.labelMedium, color = EmeraldAccent)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FusionControlsCard(
    state: AirGesturesUiState,
    viewModel: AirGesturesViewModel,
) {
    val s = state.settings
    ZincCard(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "Dual-Sensor Fusion & Clutch Rules",
            style = MaterialTheme.typography.titleLarge,
            color = ZincTextPrimary,
        )
        Spacer(modifier = Modifier.height(8.dp))

        ToggleSettingRow(
            title = "Precision Pinch Scrubbing",
            subtitle = "Forces 320×240 CameraX + MediaPipe closed-loop ROI hand tracking",
            checked = s.precisionPinchEnabled,
            onCheckedChange = viewModel::setPrecisionPinch,
        )
        ToggleSettingRow(
            title = "Require 0.6s Wake Clutch",
            subtitle = "Ignores accidental swipes until open-palm hold or double-wave",
            checked = s.requireWakeClutch,
            onCheckedChange = viewModel::setRequireWakeClutch,
        )
        ToggleSettingRow(
            title = "Auto-Sleep When Media Idle",
            subtitle = "Suspends ultrasonic/camera sensing unless media, call, or alarm is active",
            checked = s.autoSleepWhenMediaIdle,
            onCheckedChange = viewModel::setAutoSleepWhenIdle,
        )
        ToggleSettingRow(
            title = "Accessibility Double-Tap Fallback",
            subtitle = "Dispatches screen seek taps if app ignores MediaController.seekTo()",
            checked = s.accessibilityFallbackEnabled,
            onCheckedChange = viewModel::setAccessibilityFallback,
        )

        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Vertical Clutch Slide Axis",
            style = MaterialTheme.typography.bodySmall,
            color = ZincTextSecondary,
        )
        Spacer(modifier = Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VerticalControlMode.entries.forEach { mode ->
                val selected = s.verticalControlMode == mode
                FilterChip(
                    selected = selected,
                    onClick = { viewModel.setVerticalMode(mode) },
                    label = {
                        Text(
                            text = if (mode == VerticalControlMode.VOLUME) "Media Volume" else "Screen Brightness",
                            style = MaterialTheme.typography.labelMedium,
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = CyanAccent.copy(alpha = 0.16f),
                        selectedLabelColor = CyanAccent,
                        containerColor = ZincSurfaceElevated,
                        labelColor = ZincTextSecondary,
                    ),
                )
            }
        }
    }
}

@Composable
private fun ToggleSettingRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium, color = ZincTextPrimary)
            Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = ZincTextSecondary)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = ZincCanvas,
                checkedTrackColor = CyanAccent,
                uncheckedTrackColor = ZincMuted,
            ),
        )
    }
}

@Composable
private fun ClutchHudPreviewCard(state: AirGesturesUiState) {
    val svc = state.serviceState
    val snap = svc.clutchSnapshot
    val phaseAccent = when (snap.phase) {
        ClutchPhase.DORMANT -> ZincTextTertiary
        ClutchPhase.ARMING -> AmberAccent
        ClutchPhase.AWAKE -> CyanAccent
        ClutchPhase.SCRUBBING -> AmberAccent
        ClutchPhase.ADJUSTING_LEVEL -> EmeraldAccent
    }

    ZincCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.PanTool,
                    contentDescription = null,
                    tint = phaseAccent,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "Wake-Clutch State & HUD Pill",
                    style = MaterialTheme.typography.titleLarge,
                    color = ZincTextPrimary,
                )
            }
            TelemetryPill(
                label = snap.phase.name,
                accent = phaseAccent,
                active = snap.phase != ClutchPhase.DORMANT,
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Translucent glassmorphic HUD pill mirror
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(ZincCanvas)
                .padding(vertical = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(24.dp))
                    .background(ZincSurfaceElevated.copy(alpha = 0.92f))
                    .padding(horizontal = 18.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(phaseAccent),
                )
                Text(
                    text = snap.hudLabel.ifBlank { "DORMANT · READY FOR CLUTCH" },
                    style = MaterialTheme.typography.labelMedium,
                    color = if (snap.hudLabel.isBlank()) ZincTextSecondary else ZincTextPrimary,
                )
                if (snap.hudDetail.isNotBlank()) {
                    Text(
                        text = snap.hudDetail,
                        style = MaterialTheme.typography.bodySmall,
                        color = ZincTextSecondary,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        val progressValue = when (snap.phase) {
            ClutchPhase.ARMING -> snap.armingProgress
            ClutchPhase.DORMANT -> 0f
            else -> snap.remainingAwakeFraction
        }
        val progressLabel = when (snap.phase) {
            ClutchPhase.ARMING -> "Wake Clutch Hold (0.6 s)"
            ClutchPhase.DORMANT -> "Dormant (Hold open palm or double-wave)"
            else -> "Auto-Sleep Window (4.5 s inactivity)"
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(text = progressLabel, style = MaterialTheme.typography.bodySmall, color = ZincTextSecondary)
            Text(
                text = "${(progressValue * 100f).toInt()}%",
                style = MaterialTheme.typography.labelMedium,
                color = phaseAccent,
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        LinearProgressIndicator(
            progress = { progressValue },
            modifier = Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clip(RoundedCornerShape(999.dp)),
            color = phaseAccent,
            trackColor = ZincMuted,
        )
    }
}

@Composable
private fun SensorTelemetryCard(state: AirGesturesUiState) {
    val svc = state.serviceState
    val dop = svc.dopplerTelemetry
    val vis = svc.visionTelemetry

    ZincCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = if (svc.activeModality == SensorModality.VISION_ROI) {
                        Icons.Rounded.CameraAlt
                    } else {
                        Icons.Rounded.Headphones
                    },
                    contentDescription = null,
                    tint = CyanAccent,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = if (svc.activeModality == SensorModality.VISION_ROI) {
                        "CameraX 320×240 Closed-Loop ROI Hand Tracker"
                    } else {
                        "Dual-Tone Stereo Doppler Telemetry (18.5 / 19.8 kHz)"
                    },
                    style = MaterialTheme.typography.titleLarge,
                    color = ZincTextPrimary,
                )
            }
            TelemetryPill(
                label = "Rot ${svc.displayRotation * 90}°",
                accent = CyanAccent,
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (svc.activeModality == SensorModality.VISION_ROI || vis.active) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                VisionRoiSkeletonCanvas(
                    telemetry = vis,
                    modifier = Modifier
                        .weight(1.1f)
                        .aspectRatio(4f / 3f),
                )
                Column(
                    modifier = Modifier.weight(0.9f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MetricTile(
                        label = "ROI Crop Window",
                        value = "${vis.cropWidth}×${vis.cropHeight}",
                        subtitle = "Source ${vis.fullWidth}×${vis.fullHeight}",
                        accent = CyanAccent,
                    )
                    MetricTile(
                        label = "Pipeline Speed",
                        value = String.format(Locale.US, "%.1f fps", vis.fps),
                        subtitle = String.format(
                            Locale.US,
                            "%.1f ms · %s",
                            vis.inferenceMs,
                            if (vis.usingGpuDelegate) "GPU" else "CPU",
                        ),
                        accent = EmeraldAccent,
                    )
                    TelemetryPill(
                        label = when {
                            !vis.handDetected -> "Scanning Full Frame"
                            vis.isPinching -> "PINCH CLUTCH"
                            vis.isOpenPalm -> "OPEN PALM"
                            else -> "HAND LOCKED"
                        },
                        accent = if (vis.isPinching) AmberAccent else EmeraldAccent,
                        active = vis.handDetected,
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MetricTile(
                    label = "Left 18.5 kHz",
                    value = String.format(Locale.US, "%.3f", dop.dopplerLeftEnergy),
                    subtitle = "Sideband energy",
                    accent = CyanAccent,
                    modifier = Modifier.weight(1f),
                )
                MetricTile(
                    label = "Right 19.8 kHz",
                    value = String.format(Locale.US, "%.3f", dop.dopplerRightEnergy),
                    subtitle = "Sideband energy",
                    accent = EmeraldAccent,
                    modifier = Modifier.weight(1f),
                )
                MetricTile(
                    label = "Music Guard RMS",
                    value = String.format(Locale.US, "%.3f", dop.dopplerLowerBandRms),
                    subtitle = "120 Hz–12 kHz",
                    accent = AmberAccent,
                    modifier = Modifier.weight(1f),
                )
                MetricTile(
                    label = "1D Proximity",
                    value = String.format(Locale.US, "%+.2f", dop.dopplerSlidePosition),
                    subtitle = String.format(Locale.US, "Vel %+.2f", dop.dopplerSlideVelocity),
                    accent = CyanAccent,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun VisionRoiSkeletonCanvas(
    telemetry: VisionFrameTelemetry,
    modifier: Modifier = Modifier,
) {
    Canvas(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(ZincCanvas),
    ) {
        val w = size.width
        val h = size.height

        // Subtle grid
        for (i in 1..3) {
            drawLine(ZincBorder, Offset(w * i / 4f, 0f), Offset(w * i / 4f, h), strokeWidth = 1f)
            drawLine(ZincBorder, Offset(0f, h * i / 4f), Offset(w, h * i / 4f), strokeWidth = 1f)
        }

        telemetry.roiBox?.let { roi ->
            drawRect(
                color = CyanAccent,
                topLeft = Offset(roi.left * w, roi.top * h),
                size = Size(roi.width * w, roi.height * h),
                style = Stroke(
                    width = 2.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f),
                ),
            )
        }

        val pts = telemetry.landmarks
        if (pts.size >= 21) {
            for ((a, b) in HAND_BONE_CONNECTIONS) {
                val pa = pts[a]
                val pb = pts[b]
                drawLine(
                    color = if (telemetry.isPinching) AmberAccent else EmeraldAccent,
                    start = Offset(pa.first * w, pa.second * h),
                    end = Offset(pb.first * w, pb.second * h),
                    strokeWidth = 2.dp.toPx(),
                )
            }
            for ((idx, pt) in pts.withIndex()) {
                val color = if (idx == 4 || idx == 8) AmberAccent else ZincTextPrimary
                drawCircle(
                    color = color,
                    radius = if (idx == 0) 4.dp.toPx() else 2.8.dp.toPx(),
                    center = Offset(pt.first * w, pt.second * h),
                )
            }
            drawCircle(
                color = CyanAccent,
                radius = 5.dp.toPx(),
                center = Offset(telemetry.palmX * w, telemetry.palmY * h),
            )
        }
    }
}

@Composable
private fun ActiveMediaAndLogCard(state: AirGesturesUiState) {
    val svc = state.serviceState
    val media = svc.mediaState
    val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    ZincCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = media.title,
                    style = MaterialTheme.typography.titleLarge,
                    color = ZincTextPrimary,
                )
                Text(
                    text = if (media.packageName.isBlank()) "Waiting for active media or call" else media.packageName,
                    style = MaterialTheme.typography.bodySmall,
                    color = ZincTextSecondary,
                )
            }
            TelemetryPill(
                label = when {
                    media.ringingCallOrAlarm -> "RINGING ALERT"
                    media.isVideo && media.isPlaying -> "VIDEO SEEK MODE"
                    media.isPlaying -> "AUDIO TRACK MODE"
                    else -> "IDLE"
                },
                accent = when {
                    media.ringingCallOrAlarm -> RoseAlert
                    media.isPlaying -> EmeraldAccent
                    else -> ZincTextTertiary
                },
                active = media.isMediaOrAlertActive,
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        val deltaMs = svc.clutchSnapshot.scrubDeltaMs
        if (abs(deltaMs) > 0L) {
            Text(
                text = "Live Timeline Delta: ${deltaMs / 1000L} s",
                style = MaterialTheme.typography.labelMedium,
                color = AmberAccent,
            )
            Spacer(modifier = Modifier.height(6.dp))
        }

        Text(
            text = "Recent Gesture Dispatch Log",
            style = MaterialTheme.typography.titleMedium,
            color = ZincTextSecondary,
        )
        Spacer(modifier = Modifier.height(6.dp))

        if (svc.recentEvents.isEmpty()) {
            Text(
                text = "Hold open palm (Vision) or double-wave (Doppler) for 0.6s to wake clutch.",
                style = MaterialTheme.typography.bodySmall,
                color = ZincTextTertiary,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                svc.recentEvents.take(6).forEach { log ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(ZincSurfaceElevated)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "${fmt.format(Date(log.timestampMs))} · ${log.label}",
                            style = MaterialTheme.typography.labelMedium,
                            color = CyanAccent,
                        )
                        Text(
                            text = "${log.modality.name} · ${log.detail}",
                            style = MaterialTheme.typography.bodySmall,
                            color = ZincTextSecondary,
                        )
                    }
                }
            }
        }
    }
}
