package com.echosense.suite.ui.sleep

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.rounded.Brightness2
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Timeline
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
import androidx.compose.ui.geometry.Offset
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
import com.echosense.suite.data.NightSessionEntity
import com.echosense.suite.sleep.NightEventKind
import com.echosense.suite.sleep.NightMotionEvent
import com.echosense.suite.ui.components.MetricTile
import com.echosense.suite.ui.components.TelemetryPill
import com.echosense.suite.ui.components.ZincCard
import com.echosense.suite.ui.theme.AmberAccent
import com.echosense.suite.ui.theme.CyanAccent
import com.echosense.suite.ui.theme.EmeraldAccent
import com.echosense.suite.ui.theme.RoseAlert
import com.echosense.suite.ui.theme.ZincBorder
import com.echosense.suite.ui.theme.ZincCanvas
import com.echosense.suite.ui.theme.ZincSurfaceElevated
import com.echosense.suite.ui.theme.ZincTextPrimary
import com.echosense.suite.ui.theme.ZincTextSecondary
import com.echosense.suite.ui.theme.ZincTextTertiary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun NightCompanionScreen(viewModel: NightCompanionViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.onPermissionChanged(granted)
    }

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
                    NightHeaderCard(
                        state = state,
                        onRequestPermission = { permissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                        onToggleMonitoring = viewModel::toggleMonitoring,
                        onSelectCw = viewModel::setCwMode,
                        onToggleDimmer = viewModel::toggleNightDimmer,
                        onSimulateCycle = viewModel::runSimulatedNightWindow,
                    )
                    NightMetricsRow(state = state)
                    MotionAndDbStripCard(
                        motionHistory = state.motionEnergyHistory,
                        dbHistory = state.dbHistory,
                        motionSpike = state.grossMotionSpike,
                        modifier = Modifier.weight(1f),
                    )
                    EventTimelineCard(
                        events = state.timelineEvents,
                        durationSeconds = state.summary.durationSeconds.coerceAtLeast(30),
                    )
                }

                Column(
                    modifier = Modifier
                        .weight(0.43f)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    WindowSummaryCard(session = state.selectedSession)
                    NightHistoryListCard(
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
                NightHeaderCard(
                    state = state,
                    onRequestPermission = { permissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                    onToggleMonitoring = viewModel::toggleMonitoring,
                    onSelectCw = viewModel::setCwMode,
                    onToggleDimmer = viewModel::toggleNightDimmer,
                    onSimulateCycle = viewModel::runSimulatedNightWindow,
                )
                NightMetricsRow(state = state)
                MotionAndDbStripCard(
                    motionHistory = state.motionEnergyHistory,
                    dbHistory = state.dbHistory,
                    motionSpike = state.grossMotionSpike,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp),
                )
                EventTimelineCard(
                    events = state.timelineEvents,
                    durationSeconds = state.summary.durationSeconds.coerceAtLeast(30),
                )
                WindowSummaryCard(session = state.selectedSession)
                NightHistoryListCard(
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
private fun NightHeaderCard(
    state: NightCompanionUiState,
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
                    text = "Non-Vital Night Motion, Ambient dB & Ergonomics",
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
                label = if (state.isMonitoring) "NIGHT FGS · 0 VITALS" else "STANDBY · 0 VITALS",
                accent = if (state.isMonitoring) EmeraldAccent else CyanAccent,
                active = state.isMonitoring,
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
                    Text(if (state.isMonitoring) "Stop & Save Window" else "Start Night Motion Log")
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
                label = { Text("20 kHz CW") },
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
                Text("Simulate 6m Window")
            }
        }
    }
}

@Composable
private fun NightMetricsRow(state: NightCompanionUiState) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        MetricTile(
            label = "Ambient dB",
            value = String.format(Locale.US, "%.1f dB", state.ambientDbSpl),
            subtitle = "Audible 120–4.5k Hz",
            accent = CyanAccent,
            modifier = Modifier.weight(1f),
        )
        MetricTile(
            label = "Gross Motion",
            value = "${state.summary.grossMotionCount}",
            subtitle = if (state.grossMotionSpike) "Movement burst!" else "Range ${String.format(Locale.US, "%.2fm", state.nearestMotionDistanceM)}",
            accent = if (state.grossMotionSpike) RoseAlert else EmeraldAccent,
            modifier = Modifier.weight(1f),
        )
        MetricTile(
            label = "Sound Bursts",
            value = "${state.summary.nocturnalBurstCount}",
            subtitle = "Snore/Cough/Bruxism",
            accent = AmberAccent,
            modifier = Modifier.weight(1f),
        )
        MetricTile(
            label = "Window Sync",
            value = "${state.summary.sleepWindowConsistencyPct.toInt()}%",
            subtitle = "Quiet ${state.summary.quietMinutesPct.toInt()}%",
            accent = EmeraldAccent,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun MotionAndDbStripCard(
    motionHistory: List<Float>,
    dbHistory: List<Float>,
    motionSpike: Boolean,
    modifier: Modifier = Modifier,
) {
    ZincCard(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Gross Motion MTI Energy (Emerald) & Ambient dB SPL (Cyan)",
                style = MaterialTheme.typography.titleMedium,
                color = ZincTextPrimary,
            )
            Text(
                text = if (motionSpike) "MOTION SPIKE" else "NON-VITAL STREAM",
                style = MaterialTheme.typography.labelMedium,
                color = if (motionSpike) RoseAlert else EmeraldAccent,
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
            if (dbHistory.size >= 2) {
                val dbPath = Path()
                dbHistory.forEachIndexed { idx, db ->
                    val x = (idx.toFloat() / (dbHistory.size - 1).coerceAtLeast(1)) * size.width
                    val normDb = ((db - 22f) / 70f).coerceIn(0f, 1f)
                    val y = size.height - normDb * (size.height * 0.85f) - 6f
                    if (idx == 0) dbPath.moveTo(x, y) else dbPath.lineTo(x, y)
                }
                drawPath(dbPath, CyanAccent.copy(alpha = 0.75f), style = Stroke(width = 2.0f, cap = StrokeCap.Round))
            }
            if (motionHistory.size >= 2) {
                val maxE = motionHistory.maxOrNull()?.coerceAtLeast(0.08f) ?: 0.2f
                val mPath = Path()
                motionHistory.forEachIndexed { idx, e ->
                    val x = (idx.toFloat() / (motionHistory.size - 1).coerceAtLeast(1)) * size.width
                    val normE = (e / maxE).coerceIn(0f, 1f)
                    val y = size.height - normE * (size.height * 0.85f) - 6f
                    if (idx == 0) mPath.moveTo(x, y) else mPath.lineTo(x, y)
                }
                drawPath(
                    mPath,
                    if (motionSpike) RoseAlert else EmeraldAccent,
                    style = Stroke(width = 2.6f, cap = StrokeCap.Round),
                )
            }
        }
    }
}

@Composable
private fun EventTimelineCard(
    events: List<NightMotionEvent>,
    durationSeconds: Int,
) {
    ZincCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Non-Vital Event Timeline (Motion & Acoustic Bursts)",
                style = MaterialTheme.typography.titleSmall,
                color = ZincTextPrimary,
            )
            Text(
                text = "${events.size} events",
                style = MaterialTheme.typography.labelMedium,
                color = AmberAccent,
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        NightTimelineCanvas(
            events = events,
            durationSeconds = durationSeconds,
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp),
        )
    }
}

@Composable
private fun NightTimelineCanvas(
    events: List<NightMotionEvent>,
    durationSeconds: Int,
    modifier: Modifier = Modifier,
) {
    Canvas(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(ZincCanvas)
            .border(1.dp, ZincBorder, RoundedCornerShape(8.dp)),
    ) {
        val total = durationSeconds.coerceAtLeast(30).toFloat()
        val midY = size.height * 0.5f
        drawLine(ZincBorder, Offset(0f, midY), Offset(size.width, midY), strokeWidth = 1.5f)
        events.forEach { ev ->
            val x = ((ev.offsetSeconds / total).coerceIn(0f, 1f)) * size.width
            val col = if (ev.kind == NightEventKind.ACOUSTIC_BURST) AmberAccent else EmeraldAccent
            drawLine(col, Offset(x, 8f), Offset(x, size.height - 8f), strokeWidth = 4f, cap = StrokeCap.Round)
        }
    }
}

@Composable
private fun WindowSummaryCard(session: NightSessionEntity?) {
    ZincCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.NightsStay, contentDescription = null, tint = CyanAccent)
                Text(
                    text = "Night Window Summary",
                    style = MaterialTheme.typography.titleMedium,
                    color = ZincTextPrimary,
                )
            }
            session?.let {
                TelemetryPill(label = "${it.consistencyScorePct.toInt()}% Consistent", accent = EmeraldAccent)
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        if (session == null) {
            Text(
                text = "Run a night window or tap 'Simulate 6m Window' to log non-vital room motion & dB bursts to Room DB.",
                style = MaterialTheme.typography.bodySmall,
                color = ZincTextTertiary,
            )
        } else {
            val evs = session.decodeEvents()
            Text(
                text = String.format(
                    Locale.US,
                    "%s · %dm %02ds · Mean %.1f dB (Peak %.1f dB) · %d motions · %d bursts",
                    session.acousticModeLabel,
                    session.durationSeconds / 60,
                    session.durationSeconds % 60,
                    session.meanAmbientDbSpl,
                    session.peakAmbientDbSpl,
                    session.grossMotionCount,
                    session.nocturnalBurstCount,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = ZincTextSecondary,
            )
            Spacer(modifier = Modifier.height(8.dp))
            NightTimelineCanvas(
                events = evs,
                durationSeconds = session.durationSeconds.coerceAtLeast(30),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp),
            )
        }
    }
}

@Composable
private fun NightHistoryListCard(
    sessions: List<NightSessionEntity>,
    selectedId: Long?,
    onSelect: (NightSessionEntity) -> Unit,
    onDelete: (NightSessionEntity) -> Unit,
) {
    val fmt = SimpleDateFormat("MMM dd HH:mm", Locale.US)
    ZincCard {
        Text(
            text = "Room DB Night Activity Log (${sessions.size})",
            style = MaterialTheme.typography.titleMedium,
            color = ZincTextPrimary,
        )
        Spacer(modifier = Modifier.height(8.dp))
        if (sessions.isEmpty()) {
            Text(
                text = "No stored windows yet.",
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
                                    "%dm%02ds · %.1f dB · %d motions · %d bursts",
                                    s.durationSeconds / 60,
                                    s.durationSeconds % 60,
                                    s.meanAmbientDbSpl,
                                    s.grossMotionCount,
                                    s.nocturnalBurstCount,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = ZincTextSecondary,
                            )
                        }
                        IconButton(onClick = { onDelete(s) }) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete window", tint = ZincTextTertiary)
                        }
                    }
                }
            }
        }
    }
}
