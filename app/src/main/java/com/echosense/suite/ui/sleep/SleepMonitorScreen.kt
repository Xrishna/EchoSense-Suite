package com.echosense.suite.ui.sleep

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Brightness2
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Timeline
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.echosense.suite.data.SleepSessionEntity
import com.echosense.suite.sleep.MovementMarker
import com.echosense.suite.sleep.SleepEpoch
import com.echosense.suite.sleep.SleepStage
import com.echosense.suite.ui.components.MetricTile
import com.echosense.suite.ui.components.TelemetryPill
import com.echosense.suite.ui.components.ZincCard
import com.echosense.suite.ui.theme.AmberAccent
import com.echosense.suite.ui.theme.CyanAccent
import com.echosense.suite.ui.theme.EmeraldAccent
import com.echosense.suite.ui.theme.RoseAlert
import com.echosense.suite.ui.theme.ZincBorder
import com.echosense.suite.ui.theme.ZincCanvas
import com.echosense.suite.ui.theme.ZincSurface
import com.echosense.suite.ui.theme.ZincSurfaceElevated
import com.echosense.suite.ui.theme.ZincTextPrimary
import com.echosense.suite.ui.theme.ZincTextSecondary
import com.echosense.suite.ui.theme.ZincTextTertiary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SleepMonitorScreen(viewModel: SleepMonitorViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.onPermissionChanged(granted)
    }

    // Ultra-dim night-safe opacity filter for bedside OLED / dark room comfort.
    val surfaceAlpha = if (state.nightDimmerEnabled) 0.52f else 1.0f

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(if (state.nightDimmerEnabled) Color(0xFF030305) else ZincCanvas)
            .alpha(surfaceAlpha)
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && event.key == Key.Spacebar && state.hasRecordPermission) {
                    viewModel.toggleMonitoring()
                    true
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
                        .weight(0.57f)
                        .fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SleepHeaderCard(
                        state = state,
                        onRequestPermission = { permissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                        onToggleMonitoring = viewModel::toggleMonitoring,
                        onSelectCw = viewModel::setCwMode,
                        onToggleDimmer = viewModel::toggleNightDimmer,
                        onSimulateCycle = viewModel::runSimulatedSleepCycle,
                    )
                    SleepMetricsRow(state = state)
                    RespirationWaveCard(
                        waveSamples = state.waveSamples,
                        apneaAlert = state.apneaAlert,
                        modifier = Modifier.weight(1f),
                    )
                    LiveHypnogramCard(
                        epochs = state.epochs,
                        movements = state.movements,
                        durationSeconds = state.liveSummary.durationSeconds.coerceAtLeast(30),
                    )
                }

                Column(
                    modifier = Modifier
                        .weight(0.43f)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    MorningSummaryCard(session = state.selectedSession)
                    SleepHistoryListCard(
                        sessions = state.savedSessions,
                        selectedId = state.selectedSession?.id,
                        onSelect = viewModel::selectSession,
                        onDelete = viewModel::deleteSession,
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
                SleepHeaderCard(
                    state = state,
                    onRequestPermission = { permissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                    onToggleMonitoring = viewModel::toggleMonitoring,
                    onSelectCw = viewModel::setCwMode,
                    onToggleDimmer = viewModel::toggleNightDimmer,
                    onSimulateCycle = viewModel::runSimulatedSleepCycle,
                )
                SleepMetricsRow(state = state)
                RespirationWaveCard(
                    waveSamples = state.waveSamples,
                    apneaAlert = state.apneaAlert,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp),
                )
                LiveHypnogramCard(
                    epochs = state.epochs,
                    movements = state.movements,
                    durationSeconds = state.liveSummary.durationSeconds.coerceAtLeast(30),
                )
                MorningSummaryCard(session = state.selectedSession)
                SleepHistoryListCard(
                    sessions = state.savedSessions,
                    selectedId = state.selectedSession?.id,
                    onSelect = viewModel::selectSession,
                    onDelete = viewModel::deleteSession,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SleepHeaderCard(
    state: SleepMonitorUiState,
    onRequestPermission: () -> Unit,
    onToggleMonitoring: () -> Unit,
    onSelectCw: (Boolean) -> Unit,
    onToggleDimmer: () -> Unit,
    onSimulateCycle: () -> Unit,
) {
    ZincCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Contactless Bedside Sleep Monitor",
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
                label = if (state.isMonitoring) "SLEEP FGS · LIVE" else "STANDBY",
                accent = if (state.isMonitoring) EmeraldAccent else AmberAccent,
                active = state.isMonitoring,
            )
        }

        if (state.apneaAlert) {
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(RoseAlert.copy(alpha = 0.16f))
                    .border(1.dp, RoseAlert.copy(alpha = 0.65f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = RoseAlert)
                Text(
                    text = "APNEA / HYPOPNEA PAUSE ALERT (> 10 s flatline detected · MTI effort <22%)",
                    style = MaterialTheme.typography.labelLarge,
                    color = RoseAlert,
                )
            }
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
                    onClick = onToggleMonitoring,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (state.isMonitoring) RoseAlert else CyanAccent,
                        contentColor = ZincCanvas,
                    ),
                ) {
                    Icon(
                        imageVector = if (state.isMonitoring) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (state.isMonitoring) "Stop & Save Session" else "Start Overnight Monitor")
                }
            }

            FilterChip(
                selected = !state.useCwMode,
                onClick = { onSelectCw(false) },
                label = { Text("18–20 kHz FMCW") },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = ZincSurfaceElevated,
                    selectedLabelColor = CyanAccent,
                ),
            )
            FilterChip(
                selected = state.useCwMode,
                onClick = { onSelectCw(true) },
                label = { Text("20 kHz CW Tone") },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = ZincSurfaceElevated,
                    selectedLabelColor = CyanAccent,
                ),
            )
            FilterChip(
                selected = state.nightDimmerEnabled,
                onClick = onToggleDimmer,
                leadingIcon = { Icon(Icons.Rounded.Brightness2, contentDescription = null, modifier = Modifier.size(16.dp)) },
                label = { Text("Night Dimmer") },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = ZincSurfaceElevated,
                    selectedLabelColor = AmberAccent,
                ),
            )
            OutlinedButton(onClick = onSimulateCycle, shape = RoundedCornerShape(10.dp)) {
                Icon(Icons.Rounded.Timeline, contentDescription = null, modifier = Modifier.size(17.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Simulate 6m Cycle")
            }
        }
    }
}

@Composable
private fun SleepMetricsRow(state: SleepMonitorUiState) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        MetricTile(
            label = "Respiration",
            value = if (state.liveBpm > 1f) String.format(Locale.US, "%.1f BPM", state.liveBpm) else "-- BPM",
            subtitle = "Rolling MTI autocorr",
            accent = EmeraldAccent,
            modifier = Modifier.weight(1f),
        )
        MetricTile(
            label = "Stage Est.",
            value = state.currentStage.label,
            subtitle = "30 s epoch variability",
            accent = stageColor(state.currentStage),
            modifier = Modifier.weight(1f),
        )
        MetricTile(
            label = "Apnea / Toss",
            value = "${state.apneaCount} / ${state.movements.size}",
            subtitle = if (state.movementSpike) "Movement spike!" else "Pauses / Turn events",
            accent = if (state.apneaAlert || state.movementSpike) RoseAlert else AmberAccent,
            modifier = Modifier.weight(1f),
        )
        MetricTile(
            label = "Chest Range",
            value = String.format(Locale.US, "%.2f m", state.chestDistanceM),
            subtitle = "MTI locked range bin",
            accent = CyanAccent,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun RespirationWaveCard(
    waveSamples: List<Float>,
    apneaAlert: Boolean,
    modifier: Modifier = Modifier,
) {
    ZincCard(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Live Chest Displacement Wave (0.12–0.55 Hz)",
                style = MaterialTheme.typography.titleMedium,
                color = ZincTextPrimary,
            )
            Text(
                text = if (apneaAlert) "PAUSE >10s" else "25 Hz Sweep Envelope",
                style = MaterialTheme.typography.labelMedium,
                color = if (apneaAlert) RoseAlert else EmeraldAccent,
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(8.dp))
                .background(ZincCanvas)
                .border(1.dp, ZincBorder, RoundedCornerShape(8.dp)),
        ) {
            val midY = size.height * 0.5f
            drawLine(ZincBorder, Offset(0f, midY), Offset(size.width, midY), strokeWidth = 1f)
            if (waveSamples.size >= 2) {
                val maxAmp = waveSamples.maxOf { kotlin.math.abs(it) }.coerceAtLeast(0.02f)
                val path = Path()
                waveSamples.forEachIndexed { idx, v ->
                    val x = (idx.toFloat() / (waveSamples.size - 1).coerceAtLeast(1)) * size.width
                    val norm = (v / maxAmp).coerceIn(-1f, 1f)
                    val y = midY - norm * (size.height * 0.42f)
                    if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(
                    path = path,
                    color = if (apneaAlert) RoseAlert else EmeraldAccent,
                    style = Stroke(width = 2.6f, cap = StrokeCap.Round),
                )
            }
        }
    }
}

@Composable
private fun LiveHypnogramCard(
    epochs: List<SleepEpoch>,
    movements: List<MovementMarker>,
    durationSeconds: Int,
) {
    ZincCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Toss-and-Turn Timeline & Sleep Stages",
                style = MaterialTheme.typography.titleSmall,
                color = ZincTextPrimary,
            )
            Text(
                text = "${epochs.size} epochs · ${movements.size} tosses",
                style = MaterialTheme.typography.labelMedium,
                color = AmberAccent,
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        HypnogramCanvas(
            epochs = epochs,
            movements = movements,
            durationSeconds = durationSeconds,
            modifier = Modifier
                .fillMaxWidth()
                .height(92.dp),
        )
    }
}

@Composable
private fun MorningSummaryCard(session: SleepSessionEntity?) {
    ZincCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.Bedtime, contentDescription = null, tint = CyanAccent)
                Text(
                    text = "Morning Sleep Summary",
                    style = MaterialTheme.typography.titleMedium,
                    color = ZincTextPrimary,
                )
            }
            session?.let {
                TelemetryPill(label = "${it.sleepEfficiencyPct.toInt()}% Efficiency", accent = EmeraldAccent)
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        if (session == null) {
            Text(
                text = "Run an overnight session or tap 'Simulate 6m Cycle' to inspect morning stage breakdown & Room DB persistence.",
                style = MaterialTheme.typography.bodySmall,
                color = ZincTextTertiary,
            )
        } else {
            val epochs = session.decodeEpochs()
            val moves = session.decodeMovements()
            Text(
                text = String.format(
                    Locale.US,
                    "%s · %dm %02ds · Avg %.1f BPM · %d apneas · %d turns",
                    session.acousticModeLabel,
                    session.durationSeconds / 60,
                    session.durationSeconds % 60,
                    session.avgBpm,
                    session.apneaCount,
                    session.tossAndTurnCount,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = ZincTextSecondary,
            )
            Spacer(modifier = Modifier.height(8.dp))
            HypnogramCanvas(
                epochs = epochs,
                movements = moves,
                durationSeconds = session.durationSeconds.coerceAtLeast(30),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(96.dp),
            )
            Spacer(modifier = Modifier.height(8.dp))
            StageBreakdownBar(session)
        }
    }
}

@Composable
private fun StageBreakdownBar(session: SleepSessionEntity) {
    val total = (session.awakeSeconds + session.lightSeconds + session.deepSeconds + session.remSeconds).coerceAtLeast(1)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(10.dp)
                .clip(RoundedCornerShape(5.dp)),
        ) {
            if (session.deepSeconds > 0) Box(Modifier.weight(session.deepSeconds.toFloat()).fillMaxHeight().background(CyanAccent))
            if (session.remSeconds > 0) Box(Modifier.weight(session.remSeconds.toFloat()).fillMaxHeight().background(EmeraldAccent))
            if (session.lightSeconds > 0) Box(Modifier.weight(session.lightSeconds.toFloat()).fillMaxHeight().background(ZincTextSecondary))
            if (session.awakeSeconds > 0) Box(Modifier.weight(session.awakeSeconds.toFloat()).fillMaxHeight().background(AmberAccent))
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("Deep ${(session.deepSeconds * 100 / total)}%", style = MaterialTheme.typography.labelSmall, color = CyanAccent)
            Text("REM ${(session.remSeconds * 100 / total)}%", style = MaterialTheme.typography.labelSmall, color = EmeraldAccent)
            Text("Light ${(session.lightSeconds * 100 / total)}%", style = MaterialTheme.typography.labelSmall, color = ZincTextSecondary)
            Text("Awake ${(session.awakeSeconds * 100 / total)}%", style = MaterialTheme.typography.labelSmall, color = AmberAccent)
        }
    }
}

@Composable
private fun SleepHistoryListCard(
    sessions: List<SleepSessionEntity>,
    selectedId: Long?,
    onSelect: (SleepSessionEntity) -> Unit,
    onDelete: (SleepSessionEntity) -> Unit,
) {
    val fmt = SimpleDateFormat("MMM dd HH:mm", Locale.US)
    ZincCard {
        Text(
            text = "Room DB Session History (${sessions.size})",
            style = MaterialTheme.typography.titleMedium,
            color = ZincTextPrimary,
        )
        Spacer(modifier = Modifier.height(8.dp))
        if (sessions.isEmpty()) {
            Text(
                text = "No stored sessions yet.",
                style = MaterialTheme.typography.bodySmall,
                color = ZincTextTertiary,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                sessions.take(8).forEach { s ->
                    val isSel = s.id == selectedId
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isSel) ZincSurfaceElevated else ZincCanvas)
                            .border(1.dp, if (isSel) CyanAccent.copy(alpha = 0.55f) else ZincBorder, RoundedCornerShape(8.dp))
                            .clickable { onSelect(s) }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${fmt.format(Date(s.endedEpochMs))} · ${s.acousticModeLabel}",
                                style = MaterialTheme.typography.labelLarge,
                                color = ZincTextPrimary,
                            )
                            Text(
                                text = String.format(
                                    Locale.US,
                                    "%dm%02ds · Eff %.0f%% · %.1f BPM · %d apneas",
                                    s.durationSeconds / 60,
                                    s.durationSeconds % 60,
                                    s.sleepEfficiencyPct,
                                    s.avgBpm,
                                    s.apneaCount,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = ZincTextSecondary,
                            )
                        }
                        IconButton(onClick = { onDelete(s) }) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete session", tint = ZincTextTertiary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HypnogramCanvas(
    epochs: List<SleepEpoch>,
    movements: List<MovementMarker>,
    durationSeconds: Int,
    modifier: Modifier = Modifier,
) {
    Canvas(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(ZincCanvas)
            .border(1.dp, ZincBorder, RoundedCornerShape(8.dp)),
    ) {
        val totalSec = durationSeconds.coerceAtLeast(30).toFloat()
        val bandH = (size.height - 16f) / 4f
        if (epochs.isNotEmpty()) {
            val epochW = (size.width / epochs.size.toFloat()).coerceAtLeast(3f)
            epochs.forEachIndexed { idx, ep ->
                val row = when (ep.stage) {
                    SleepStage.AWAKE -> 0
                    SleepStage.REM -> 1
                    SleepStage.LIGHT -> 2
                    SleepStage.DEEP -> 3
                }
                val x = idx * epochW
                val y = row * bandH + 4f
                drawRoundRect(
                    color = stageColor(ep.stage),
                    topLeft = Offset(x, y),
                    size = Size((epochW - 1.5f).coerceAtLeast(2f), (bandH - 4f).coerceAtLeast(4f)),
                    cornerRadius = CornerRadius(3f, 3f),
                )
            }
        }
        // Bottom toss-and-turn tick bar
        val baseY = size.height - 8f
        drawLine(ZincBorder, Offset(0f, baseY), Offset(size.width, baseY), strokeWidth = 1.5f)
        movements.forEach { m ->
            val mx = ((m.offsetSeconds / totalSec).coerceIn(0f, 1f)) * size.width
            drawLine(RoseAlert, Offset(mx, baseY - 6f), Offset(mx, baseY + 4f), strokeWidth = 3f)
        }
    }
}

private fun stageColor(stage: SleepStage): Color = when (stage) {
    SleepStage.AWAKE -> AmberAccent
    SleepStage.REM -> EmeraldAccent
    SleepStage.LIGHT -> ZincTextSecondary
    SleepStage.DEEP -> CyanAccent
}
