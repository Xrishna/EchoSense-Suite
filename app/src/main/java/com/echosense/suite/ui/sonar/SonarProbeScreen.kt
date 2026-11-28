package com.echosense.suite.ui.sonar

import android.Manifest
import android.graphics.Bitmap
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
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WarningAmber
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.echosense.suite.android16.MidAirZoomLoupeOverlay
import com.echosense.suite.nativebridge.AcousticCoreBridge
import com.echosense.suite.nativebridge.ReflectorPeak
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
import kotlin.math.roundToInt

@Composable
fun SonarProbeScreen(viewModel: SonarViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.onPermissionChanged(granted)
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(ZincCanvas)
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown) {
                    when (event.key) {
                        Key.Spacebar -> {
                            if (state.hasRecordPermission) {
                                viewModel.toggleSonar()
                            } else {
                                permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                            return@onPreviewKeyEvent true
                        }
                        Key.C -> {
                            if (!event.isCtrlPressed && !event.isMetaPressed && state.hasRecordPermission && state.nativeLibraryReady) {
                                viewModel.runCalibrationSweep()
                                return@onPreviewKeyEvent true
                            }
                        }
                    }
                }
                false
            },
    ) {
        val isWideLandscape = maxWidth >= 900.dp

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SonarHeaderBar(
                state = state,
                onRequestPermission = { permissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                onRefreshRoute = viewModel::refreshAudioRouting,
                onToggleSonar = viewModel::toggleSonar,
            )

            if (!state.hasRecordPermission) {
                PermissionWarningBanner(
                    onGrantClick = { permissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                )
            }

            if (!state.nativeLibraryReady) {
                NativeLibraryWarningBanner(errorText = state.nativeError)
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Workspace1Tab.entries.forEach { tab ->
                    FilterChip(
                        selected = state.activeTab == tab,
                        onClick = { viewModel.selectTab(tab) },
                        label = { Text(tab.label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = CyanAccent.copy(alpha = 0.18f),
                            selectedLabelColor = CyanAccent,
                        ),
                    )
                }
            }

            when (state.activeTab) {
                Workspace1Tab.CERTIAPT_SPECTROGRAMS -> {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState()),
                    ) {
                        CertiAptAndSpectrogramsPanel(
                            state = state,
                            onToggleStealth = viewModel::toggleCertiAptStealth,
                            onRunCertiApt = viewModel::runCertiApt3sCalibration,
                            onToggleDeepRoomPulse = viewModel::setDeepRoomPulseMode,
                            onTempChanged = viewModel::updateAmbientTemp,
                            onToggleZoomLoupe = viewModel::toggleZoomLoupe,
                        )
                    }
                }
                Workspace1Tab.ACOUSTICS_TRUTH -> {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState()),
                    ) {
                        HardwareTruthAndStudioPanel(
                            state = state,
                            onRunHwDiagnostic = viewModel::runFullHardwareTruthDiagnostic,
                            onRequestShizuku = viewModel::requestShizukuOrBind,
                            onPostLiveUpdate = viewModel::postSampleLiveUpdate,
                            onOpenPromoSettings = viewModel::openAndroid16PromotionSettings,
                            onToggleMiniPill = viewModel::toggleMiniPill,
                            onToggleHaptics = viewModel::toggleHaptics,
                            onRunSweep = viewModel::runDriverOrRoomSweep,
                            onToggleEq = viewModel::updateEqEnabled,
                            onEqBandChange = viewModel::updateEqBand,
                            onDialogueBoostChange = viewModel::updateDialogueBoost,
                            onAutoEq = viewModel::applyAutoEqFromRoomCurve,
                            onToggleCrossfeed = viewModel::toggleCrossfeed,
                            onToggleAutoDuck = viewModel::toggleAutoDuck,
                            onSelectMaskingKind = viewModel::setMaskingKind,
                            onToggleMaskingPlay = viewModel::toggleMaskingNoisePlayback,
                            onExportWav = viewModel::exportRoomIrWav,
                        )
                    }
                }
                Workspace1Tab.LIVE_SONAR -> {
                    if (isWideLandscape) {
                        var loupeX by remember { mutableFloatStateOf(0.35f) }
                        var loupeY by remember { mutableFloatStateOf(0.5f) }
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1.38f)
                                    .fillMaxHeight()
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                TelemetryStrip(state)
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .pointerInput(state.zoomLoupeEnabled) {
                                            if (state.zoomLoupeEnabled) {
                                                detectDragGestures { change, _ ->
                                                    change.consume()
                                                    loupeX = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                                    loupeY = (change.position.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                                }
                                            }
                                        }
                                        .pointerInput(state.zoomLoupeEnabled) {
                                            if (state.zoomLoupeEnabled) {
                                                detectTapGestures { offset ->
                                                    loupeX = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                                    loupeY = (offset.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                                }
                                            }
                                        },
                                ) {
                                    EchoEnvelopeCard(state)
                                    val binIdx = (loupeX * (state.telemetry.echoEnvelope.size - 1))
                                        .toInt()
                                        .coerceIn(0, (state.telemetry.echoEnvelope.size - 1).coerceAtLeast(0))
                                    val distM = loupeX * 4.0f
                                    val ampVal = state.telemetry.echoEnvelope.getOrElse(binIdx) { 0f }
                                    MidAirZoomLoupeOverlay(
                                        normalizedX = loupeX,
                                        normalizedY = loupeY,
                                        label = "${"%.2f".format(distM)} m",
                                        valueText = "${(ampVal * 100).toInt()}%",
                                        visible = state.zoomLoupeEnabled,
                                        modifier = Modifier.align(Alignment.TopEnd).padding(10.dp),
                                    )
                                }
                                PdpWaterfallCard(
                                    state = state,
                                    onTogglePause = viewModel::toggleWaterfallPause,
                                    onClear = viewModel::clearWaterfall,
                                )
                            }

                            Column(
                                modifier = Modifier
                                    .weight(1.0f)
                                    .fillMaxHeight()
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                SonarBandControlsCard(
                                    state = state,
                                    onSelectPreset = viewModel::selectBandPreset,
                                    onBandChanged = viewModel::updateChirpBand,
                                    onClutterChanged = viewModel::updateClutterThreshold,
                                    onEchoGainChanged = viewModel::updateEchoGain,
                                    onOutputGainChanged = viewModel::updateOutputGain,
                                )
                                UltrasonicCalibratorCard(
                                    state = state,
                                    onRunCalibration = viewModel::runCalibrationSweep,
                                    onCancelCalibration = viewModel::cancelCalibration,
                                    onApplyProfile = viewModel::applyCalibratedRecommendations,
                                )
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
                            TelemetryStrip(state)
                            EchoEnvelopeCard(state)
                            PdpWaterfallCard(
                                state = state,
                                onTogglePause = viewModel::toggleWaterfallPause,
                                onClear = viewModel::clearWaterfall,
                            )
                            SonarBandControlsCard(
                                state = state,
                                onSelectPreset = viewModel::selectBandPreset,
                                onBandChanged = viewModel::updateChirpBand,
                                onClutterChanged = viewModel::updateClutterThreshold,
                                onEchoGainChanged = viewModel::updateEchoGain,
                                onOutputGainChanged = viewModel::updateOutputGain,
                            )
                            UltrasonicCalibratorCard(
                                state = state,
                                onRunCalibration = viewModel::runCalibrationSweep,
                                onCancelCalibration = viewModel::cancelCalibration,
                                onApplyProfile = viewModel::applyCalibratedRecommendations,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SonarHeaderBar(
    state: SonarUiState,
    onRequestPermission: () -> Unit,
    onRefreshRoute: () -> Unit,
    onToggleSonar: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "Hardware Calibrator & Live Sonar Probe",
                style = MaterialTheme.typography.headlineMedium,
                color = ZincTextPrimary,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TelemetryPill(
                    label = if (state.isRunning) "CHIRP ACTIVE · 100 ms PRI" else "ENGINE STANDBY",
                    accent = if (state.isRunning) EmeraldAccent else AmberAccent,
                    active = state.isRunning,
                )
                TelemetryPill(
                    label = state.outputRouteLabel,
                    accent = if (state.externalAudioConnected) AmberAccent else CyanAccent,
                    active = true,
                )
                IconButton(
                    onClick = onRefreshRoute,
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Refresh audio route",
                        tint = ZincTextSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = {
                    if (state.hasRecordPermission) onToggleSonar() else onRequestPermission()
                },
                enabled = state.nativeLibraryReady || !state.hasRecordPermission,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (state.isRunning) RoseAlert else CyanAccent,
                    contentColor = ZincCanvas,
                ),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
                shape = RoundedCornerShape(10.dp),
            ) {
                Icon(
                    imageVector = if (state.isRunning) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = when {
                        !state.hasRecordPermission -> "Grant Mic Access"
                        state.isRunning -> "Stop Sonar (Space)"
                        else -> "Start Sonar (Space)"
                    },
                    style = MaterialTheme.typography.titleMedium,
                )
            }
        }
    }
}

@Composable
private fun PermissionWarningBanner(onGrantClick: () -> Unit) {
    ZincCard(elevated = true, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Mic,
                    contentDescription = null,
                    tint = AmberAccent,
                )
                Column {
                    Text(
                        text = "Unprocessed Microphone Access Required",
                        style = MaterialTheme.typography.titleMedium,
                        color = ZincTextPrimary,
                    )
                    Text(
                        text = "Android 16 requires RECORD_AUDIO to open AAudio InputPreset::Unprocessed at 48 kHz.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ZincTextSecondary,
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Button(
                onClick = onGrantClick,
                colors = ButtonDefaults.buttonColors(containerColor = AmberAccent, contentColor = ZincCanvas),
            ) {
                Text("Allow Mic")
            }
        }
    }
}

@Composable
private fun NativeLibraryWarningBanner(errorText: String?) {
    ZincCard(elevated = true, modifier = Modifier.fillMaxWidth()) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.WarningAmber,
                contentDescription = null,
                tint = RoseAlert,
            )
            Column {
                Text(
                    text = "Native DSP Engine (libacoustic_core.so) Not Loaded",
                    style = MaterialTheme.typography.titleMedium,
                    color = RoseAlert,
                )
                Text(
                    text = errorText ?: "Compile rust/ via cargo-ndk for arm64-v8a with 16 KB ELF alignment.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ZincTextSecondary,
                )
            }
        }
    }
}

@Composable
private fun TelemetryStrip(state: SonarUiState) {
    val t = state.telemetry
    val activeRate = if (state.isRunning) t.sampleRateHz else state.hardwareOutputSampleRateHz
    val snrColor = when {
        !state.isRunning -> ZincTextSecondary
        t.directPathSnrDb >= 20f -> EmeraldAccent
        t.directPathSnrDb >= 12f -> AmberAccent
        else -> RoseAlert
    }
    val topPeak = t.topReflectors.firstOrNull()

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        MetricTile(
            label = "Sample Rate",
            value = String.format(Locale.US, "%,d Hz", activeRate),
            subtitle = if (state.isRunning) {
                "${t.audioApiLabel} · ${t.sharingModeLabel}"
            } else {
                "HAL Burst ${state.hardwareFramesPerBurst} fr"
            },
            accent = CyanAccent,
            modifier = Modifier.weight(1f),
        )
        MetricTile(
            label = "Direct-Path SNR",
            value = if (state.isRunning) String.format(Locale.US, "%.1f dB", t.directPathSnrDb) else "-- dB",
            subtitle = String.format(Locale.US, "Noise %.4f", t.noiseFloorRms),
            accent = snrColor,
            modifier = Modifier.weight(1f),
        )
        MetricTile(
            label = "Primary Reflector",
            value = if (topPeak != null && state.isRunning) {
                String.format(Locale.US, "%.2f m", topPeak.distanceMeters)
            } else {
                "-- m"
            },
            subtitle = if (topPeak != null && state.isRunning) {
                String.format(Locale.US, "Amp %.2f · %d hits", topPeak.amplitude, t.topReflectors.size)
            } else {
                String.format(Locale.US, "Cutoff >= %.2f", state.profile.clutterThreshold)
            },
            accent = EmeraldAccent,
            modifier = Modifier.weight(1f),
        )
        MetricTile(
            label = "Sweep Band",
            value = String.format(
                Locale.US,
                "%.0f–%.0f kHz",
                state.profile.chirpLowHz / 1000f,
                state.profile.chirpHighHz / 1000f,
            ),
            subtitle = "XRuns in:${t.inputXruns} out:${t.outputXruns}",
            accent = AmberAccent,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun EchoEnvelopeCard(state: SonarUiState) {
    val t = state.telemetry
    val threshold = state.profile.clutterThreshold

    ZincCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(
                    text = "Live Analytic Echo Envelope (0.0 – 4.0 m)",
                    style = MaterialTheme.typography.titleLarge,
                    color = ZincTextPrimary,
                )
                Text(
                    text = "Hilbert analytic magnitude anchored to auto-locked t = 0 direct path",
                    style = MaterialTheme.typography.bodySmall,
                    color = ZincTextSecondary,
                )
            }
            TelemetryPill(
                label = String.format(Locale.US, "Threshold %.2f", threshold),
                accent = AmberAccent,
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        EchoEnvelopeChart(
            envelope = t.echoEnvelope,
            topReflectors = t.topReflectors,
            clutterThreshold = threshold,
            modifier = Modifier
                .fillMaxWidth()
                .height(210.dp),
        )

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (slot in 0 until 3) {
                val peak = t.topReflectors.getOrNull(slot)
                ReflectorSlotBadge(
                    rank = slot + 1,
                    peak = peak,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun ReflectorSlotBadge(
    rank: Int,
    peak: ReflectorPeak?,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(ZincSurfaceElevated)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "R#$rank",
            style = MaterialTheme.typography.labelMedium,
            color = if (peak != null) CyanAccent else ZincTextTertiary,
        )
        Text(
            text = if (peak != null) {
                String.format(Locale.US, "%.2f m (%.0f%%)", peak.distanceMeters, peak.amplitude * 100f)
            } else {
                "No target"
            },
            style = MaterialTheme.typography.labelMedium,
            color = if (peak != null) ZincTextPrimary else ZincTextTertiary,
        )
    }
}

@Composable
private fun EchoEnvelopeChart(
    envelope: FloatArray,
    topReflectors: List<ReflectorPeak>,
    clutterThreshold: Float,
    modifier: Modifier = Modifier,
) {
    val textMeasurer = rememberTextMeasurer()
    val axisStyle = remember {
        TextStyle(
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
            color = ZincTextTertiary,
        )
    }
    val calloutStyle = remember {
        TextStyle(
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
            color = EmeraldAccent,
        )
    }

    Canvas(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(ZincCanvas),
    ) {
        val leftPad = 36.dp.toPx()
        val rightPad = 14.dp.toPx()
        val topPad = 14.dp.toPx()
        val bottomPad = 24.dp.toPx()

        val chartW = (size.width - leftPad - rightPad).coerceAtLeast(1f)
        val chartH = (size.height - topPad - bottomPad).coerceAtLeast(1f)

        // Direct-path 0.0 - 0.25 m zone shading
        val deadZoneW = chartW * (0.25f / 4.0f)
        drawRect(
            color = ZincSurfaceElevated.copy(alpha = 0.55f),
            topLeft = Offset(leftPad, topPad),
            size = Size(deadZoneW, chartH),
        )

        // Vertical distance grid lines (0.0 .. 4.0 m step 0.5 m)
        for (step in 0..8) {
            val meters = step * 0.5f
            val x = leftPad + (meters / 4.0f) * chartW
            drawLine(
                color = ZincBorder,
                start = Offset(x, topPad),
                end = Offset(x, topPad + chartH),
                strokeWidth = 1f,
            )
            if (step % 2 == 0) {
                drawText(
                    textMeasurer = textMeasurer,
                    text = String.format(Locale.US, "%.0fm", meters),
                    topLeft = Offset((x - 8f).coerceAtLeast(0f), topPad + chartH + 4f),
                    style = axisStyle,
                )
            }
        }

        // Horizontal amplitude grid lines
        for (ampTick in listOf(0.25f, 0.5f, 0.75f, 1.0f)) {
            val y = topPad + chartH * (1f - ampTick)
            drawLine(
                color = ZincBorder.copy(alpha = 0.7f),
                start = Offset(leftPad, y),
                end = Offset(leftPad + chartW, y),
                strokeWidth = 1f,
            )
        }
        drawText(
            textMeasurer = textMeasurer,
            text = "1.0",
            topLeft = Offset(4f, topPad - 4f),
            style = axisStyle,
        )
        drawText(
            textMeasurer = textMeasurer,
            text = "0.0",
            topLeft = Offset(4f, topPad + chartH - 12f),
            style = axisStyle,
        )

        // 0.15 clutter threshold dashed Amber line
        val threshY = topPad + chartH * (1f - clutterThreshold.coerceIn(0f, 1f))
        drawLine(
            color = AmberAccent,
            start = Offset(leftPad, threshY),
            end = Offset(leftPad + chartW, threshY),
            strokeWidth = 1.6.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 7f), 0f),
        )
        drawText(
            textMeasurer = textMeasurer,
            text = String.format(Locale.US, "%.2f", clutterThreshold),
            topLeft = Offset(4f, (threshY - 7f).coerceIn(0f, topPad + chartH - 14f)),
            style = axisStyle.copy(color = AmberAccent),
        )

        // Envelope waveform curve + fill
        if (envelope.isNotEmpty()) {
            val strokePath = Path()
            val fillPath = Path()
            val n = envelope.size
            for (i in 0 until n) {
                val x = leftPad + (i.toFloat() / (n - 1).coerceAtLeast(1)) * chartW
                val v = envelope[i].coerceIn(0f, 1f)
                val y = topPad + chartH * (1f - v)
                if (i == 0) {
                    strokePath.moveTo(x, y)
                    fillPath.moveTo(x, topPad + chartH)
                    fillPath.lineTo(x, y)
                } else {
                    strokePath.lineTo(x, y)
                    fillPath.lineTo(x, y)
                }
            }
            fillPath.lineTo(leftPad + chartW, topPad + chartH)
            fillPath.close()

            drawPath(
                path = fillPath,
                brush = Brush.verticalGradient(
                    colors = listOf(CyanAccent.copy(alpha = 0.28f), CyanAccent.copy(alpha = 0.02f)),
                    startY = topPad,
                    endY = topPad + chartH,
                ),
            )
            drawPath(
                path = strokePath,
                color = CyanAccent,
                style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
            )
        }

        // Top 3 reflector pins
        for (peak in topReflectors) {
            val px = leftPad + (peak.distanceMeters / 4.0f).coerceIn(0f, 1f) * chartW
            val py = topPad + chartH * (1f - peak.amplitude.coerceIn(0f, 1f))
            drawCircle(
                color = EmeraldAccent,
                radius = 4.5.dp.toPx(),
                center = Offset(px, py),
            )
            drawText(
                textMeasurer = textMeasurer,
                text = String.format(Locale.US, "%.2fm", peak.distanceMeters),
                topLeft = Offset(
                    (px - 18f).coerceIn(leftPad, leftPad + chartW - 44f),
                    (py - 18f).coerceAtLeast(2f),
                ),
                style = calloutStyle,
            )
        }
    }
}

@Composable
private fun PdpWaterfallCard(
    state: SonarUiState,
    onTogglePause: () -> Unit,
    onClear: () -> Unit,
) {
    ZincCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(
                    text = "60-Pulse PDP Waterfall (0.25 – 4.0 m)",
                    style = MaterialTheme.typography.titleLarge,
                    color = ZincTextPrimary,
                )
                Text(
                    text = "Clutter-filtered Peak Distance Profile · ${state.waterfallHistory.size}/60 pulses",
                    style = MaterialTheme.typography.bodySmall,
                    color = ZincTextSecondary,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(
                    onClick = onTogglePause,
                    border = BorderStroke(1.dp, ZincBorder),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Icon(
                        imageVector = if (state.waterfallPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                        contentDescription = null,
                        tint = ZincTextPrimary,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = if (state.waterfallPaused) "Resume" else "Pause",
                        style = MaterialTheme.typography.labelMedium,
                        color = ZincTextPrimary,
                    )
                }
                OutlinedButton(
                    onClick = onClear,
                    border = BorderStroke(1.dp, ZincBorder),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteSweep,
                        contentDescription = "Clear waterfall",
                        tint = ZincTextSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        PdpWaterfallCanvas(
            history = state.waterfallHistory,
            modifier = Modifier
                .fillMaxWidth()
                .height(210.dp),
        )
    }
}

@Composable
private fun PdpWaterfallCanvas(
    history: List<FloatArray>,
    modifier: Modifier = Modifier,
) {
    val cols = AcousticCoreBridge.PDP_BINS
    val rows = SonarViewModel.MAX_WATERFALL_PULSES
    val bitmaps = remember { Array(2) { Bitmap.createBitmap(cols, rows, Bitmap.Config.ARGB_8888) } }
    val bitmapToggle = remember { intArrayOf(0) }
    val pixels = remember { IntArray(cols * rows) }
    val textMeasurer = rememberTextMeasurer()
    val axisStyle = remember {
        TextStyle(
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
            color = ZincTextTertiary,
        )
    }

    val imageBitmap = remember(history) {
        val bgPixel = 0xFF09090B.toInt()
        pixels.fill(bgPixel)
        val rowCount = history.size.coerceAtMost(rows)
        for (r in 0 until rowCount) {
            val rowBins = history[r]
            val rowOffset = r * cols
            val count = rowBins.size.coerceAtMost(cols)
            for (c in 0 until count) {
                pixels[rowOffset + c] = pdpColorArgb(rowBins[c])
            }
        }
        bitmapToggle[0] = 1 - bitmapToggle[0]
        val activeBitmap = bitmaps[bitmapToggle[0]]
        activeBitmap.setPixels(pixels, 0, cols, 0, 0, cols, rows)
        activeBitmap.asImageBitmap()
    }

    Canvas(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(ZincCanvas),
    ) {
        val leftPad = 36.dp.toPx()
        val rightPad = 14.dp.toPx()
        val topPad = 8.dp.toPx()
        val bottomPad = 24.dp.toPx()
        val plotW = (size.width - leftPad - rightPad).coerceAtLeast(1f)
        val plotH = (size.height - topPad - bottomPad).coerceAtLeast(1f)

        drawImage(
            image = imageBitmap,
            srcOffset = IntOffset.Zero,
            srcSize = IntSize(cols, rows),
            dstOffset = IntOffset(leftPad.roundToInt(), topPad.roundToInt()),
            dstSize = IntSize(plotW.roundToInt(), plotH.roundToInt()),
            filterQuality = FilterQuality.None,
        )

        val ticks = listOf(0.25f, 1.0f, 2.0f, 3.0f, 4.0f)
        for (m in ticks) {
            val norm = (m - 0.25f) / (4.0f - 0.25f)
            val x = leftPad + norm * plotW
            drawLine(
                color = ZincBorder.copy(alpha = 0.65f),
                start = Offset(x, topPad),
                end = Offset(x, topPad + plotH),
                strokeWidth = 1f,
            )
            drawText(
                textMeasurer = textMeasurer,
                text = String.format(Locale.US, "%.2gm", m),
                topLeft = Offset((x - 12f).coerceAtLeast(leftPad), topPad + plotH + 4f),
                style = axisStyle,
            )
        }
        drawText(textMeasurer, "t=0", Offset(4f, topPad + 2f), style = axisStyle)
        drawText(textMeasurer, "-6s", Offset(4f, topPad + plotH - 14f), style = axisStyle)
    }
}

private fun pdpColorArgb(value: Float): Int {
    val v = value.coerceIn(0f, 1f)
    if (v <= 0.001f) return 0xFF09090B.toInt()
    val (r, g, b) = when {
        v < 0.35f -> {
            val t = v / 0.35f
            Triple((9 + t * 5).toInt(), (9 + t * 107).toInt(), (11 + t * 133).toInt())
        }
        v < 0.70f -> {
            val t = (v - 0.35f) / 0.35f
            Triple((14 + t * 20).toInt(), (116 + t * 95).toInt(), (144 + t * 94).toInt())
        }
        else -> {
            val t = (v - 0.70f) / 0.30f
            Triple((34 + t * 217).toInt(), (211 - t * 20).toInt(), (238 - t * 202).toInt())
        }
    }
    return (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SonarBandControlsCard(
    state: SonarUiState,
    onSelectPreset: (Float, Float) -> Unit,
    onBandChanged: (Float, Float) -> Unit,
    onClutterChanged: (Float) -> Unit,
    onEchoGainChanged: (Float) -> Unit,
    onOutputGainChanged: (Float) -> Unit,
) {
    val p = state.profile

    ZincCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Tune,
                contentDescription = null,
                tint = CyanAccent,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = "Chirp Band & Clutter Controls",
                style = MaterialTheme.typography.titleLarge,
                color = ZincTextPrimary,
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val presets = listOf(
                Triple("15–20 kHz Ultrasonic", 15_000f, 20_000f),
                Triple("14–18 kHz Roll-off Safe", 14_000f, 18_000f),
                Triple("10–15 kHz Diagnostic", 10_000f, 15_000f),
            )
            presets.forEach { (label, lo, hi) ->
                val selected = kotlin.math.abs(p.chirpLowHz - lo) < 200f && kotlin.math.abs(p.chirpHighHz - hi) < 200f
                FilterChip(
                    selected = selected,
                    onClick = { onSelectPreset(lo, hi) },
                    label = { Text(label, style = MaterialTheme.typography.labelMedium) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = CyanAccent.copy(alpha = 0.16f),
                        selectedLabelColor = CyanAccent,
                        containerColor = ZincSurfaceElevated,
                        labelColor = ZincTextSecondary,
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = selected,
                        borderColor = ZincBorder,
                        selectedBorderColor = CyanAccent.copy(alpha = 0.5f),
                    ),
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        LabeledSlider(
            label = "Upper Cutoff",
            valueText = String.format(Locale.US, "%.1f kHz", p.chirpHighHz / 1000f),
            value = p.chirpHighHz,
            range = 14_000f..20_500f,
            accent = CyanAccent,
            onValueChange = { hi -> onBandChanged(p.chirpLowHz.coerceAtMost(hi - 1_500f), hi) },
        )

        LabeledSlider(
            label = "Clutter Threshold",
            valueText = String.format(Locale.US, "%.2f", p.clutterThreshold),
            value = p.clutterThreshold,
            range = 0.05f..0.35f,
            accent = AmberAccent,
            onValueChange = onClutterChanged,
        )

        LabeledSlider(
            label = "Echo TGC Gain",
            valueText = String.format(Locale.US, "%.2f", p.echoGain),
            value = p.echoGain,
            range = 0.05f..0.30f,
            accent = EmeraldAccent,
            onValueChange = onEchoGainChanged,
        )

        LabeledSlider(
            label = "TX Output Level",
            valueText = String.format(Locale.US, "%d%%", (p.outputGain * 100f).roundToInt()),
            value = p.outputGain,
            range = 0.10f..0.85f,
            accent = CyanAccent,
            onValueChange = onOutputGainChanged,
        )
    }
}

@Composable
private fun LabeledSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    accent: Color,
    onValueChange: (Float) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = ZincTextSecondary,
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelMedium,
                color = ZincTextPrimary,
            )
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = accent,
                activeTrackColor = accent,
                inactiveTrackColor = ZincMuted,
            ),
        )
    }
}

@Composable
private fun UltrasonicCalibratorCard(
    state: SonarUiState,
    onRunCalibration: () -> Unit,
    onCancelCalibration: () -> Unit,
    onApplyProfile: () -> Unit,
) {
    val t = state.telemetry
    val isSweeping = t.calibrationActive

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
                    imageVector = Icons.Rounded.AutoFixHigh,
                    contentDescription = null,
                    tint = AmberAccent,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "Guided Ultrasonic Band Calibrator",
                    style = MaterialTheme.typography.titleLarge,
                    color = ZincTextPrimary,
                )
            }
            TelemetryPill(
                label = if (isSweeping) "${(t.calibrationProgress * 100f).roundToInt()}%" else "14–20 kHz",
                accent = AmberAccent,
                active = isSweeping,
            )
        }

        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "Keep volume at 65–75% on open desk (30–60 cm to wall). Sweeps 14–20 kHz in 500 Hz steps to measure true speaker/mic roll-off and auto-tune Doppler sensitivity.",
            style = MaterialTheme.typography.bodySmall,
            color = ZincTextSecondary,
        )

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = if (isSweeping) onCancelCalibration else onRunCalibration,
                enabled = state.hasRecordPermission && state.nativeLibraryReady,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isSweeping) RoseAlert else AmberAccent,
                    contentColor = ZincCanvas,
                ),
                modifier = Modifier.weight(1f),
            ) {
                Text(if (isSweeping) "Cancel Sweep" else "Run 14–20 kHz Sweep (C)")
            }

            if (state.calibrationResultReady) {
                Button(
                    onClick = onApplyProfile,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = EmeraldAccent,
                        contentColor = ZincCanvas,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Apply & Save")
                }
            }
        }

        if (isSweeping) {
            Spacer(modifier = Modifier.height(10.dp))
            LinearProgressIndicator(
                progress = { t.calibrationProgress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(999.dp)),
                color = AmberAccent,
                trackColor = ZincMuted,
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        CalibrationResponseChart(
            snrDb = t.calibrationSnrDb,
            rolloffHz = t.calibrationRolloffHz,
            modifier = Modifier
                .fillMaxWidth()
                .height(145.dp),
        )

        Spacer(modifier = Modifier.height(10.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(ZincSurfaceElevated)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            CalibrationStatRow(
                label = "Detected Roll-Off Cutoff",
                value = String.format(Locale.US, "%.1f kHz", t.calibrationRolloffHz / 1000f),
                accent = CyanAccent,
            )
            CalibrationStatRow(
                label = "Recommended Chirp Band",
                value = String.format(
                    Locale.US,
                    "%.1f – %.1f kHz",
                    t.recommendedChirpLowHz / 1000f,
                    t.recommendedChirpHighHz / 1000f,
                ),
                accent = EmeraldAccent,
            )
            CalibrationStatRow(
                label = "Recommended Doppler Pair",
                value = String.format(
                    Locale.US,
                    "L %.1f / R %.1f kHz (%.2fx sens)",
                    t.recommendedDopplerLeftHz / 1000f,
                    t.recommendedDopplerRightHz / 1000f,
                    t.recommendedDopplerSensitivity,
                ),
                accent = AmberAccent,
            )
            state.calibrationAppliedNotice?.let { notice ->
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = notice,
                    style = MaterialTheme.typography.labelMedium,
                    color = EmeraldAccent,
                )
            }
        }
    }
}

@Composable
private fun CalibrationStatRow(label: String, value: String, accent: Color) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = ZincTextSecondary,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            color = accent,
        )
    }
}

@Composable
private fun CalibrationResponseChart(
    snrDb: FloatArray,
    rolloffHz: Float,
    modifier: Modifier = Modifier,
) {
    val textMeasurer = rememberTextMeasurer()
    val axisStyle = remember {
        TextStyle(
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
            color = ZincTextTertiary,
        )
    }

    Canvas(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(ZincCanvas),
    ) {
        val leftPad = 28.dp.toPx()
        val rightPad = 10.dp.toPx()
        val topPad = 10.dp.toPx()
        val bottomPad = 22.dp.toPx()
        val plotW = (size.width - leftPad - rightPad).coerceAtLeast(1f)
        val plotH = (size.height - topPad - bottomPad).coerceAtLeast(1f)

        val maxDb = 48f
        for (dbTick in listOf(12f, 24f, 36f)) {
            val y = topPad + plotH * (1f - dbTick / maxDb)
            drawLine(
                color = ZincBorder,
                start = Offset(leftPad, y),
                end = Offset(leftPad + plotW, y),
                strokeWidth = 1f,
            )
            drawText(
                textMeasurer = textMeasurer,
                text = "${dbTick.toInt()}",
                topLeft = Offset(4f, y - 6f),
                style = axisStyle,
            )
        }

        val count = snrDb.size.coerceAtLeast(1)
        val slotW = plotW / count
        val barW = slotW * 0.62f

        for (i in 0 until count) {
            val freq = 14_000f + i * 500f
            val snr = snrDb[i].coerceIn(0f, maxDb)
            val barH = (snr / maxDb) * plotH
            val x = leftPad + i * slotW + (slotW - barW) * 0.5f
            val y = topPad + plotH - barH

            val barColor = when {
                snr <= 0.1f -> ZincMuted.copy(alpha = 0.5f)
                freq > rolloffHz -> AmberAccent.copy(alpha = 0.65f)
                snr >= 22f -> EmeraldAccent
                else -> CyanAccent
            }
            drawRoundRect(
                color = barColor,
                topLeft = Offset(x, y),
                size = Size(barW, barH.coerceAtLeast(2f)),
                cornerRadius = CornerRadius(3f, 3f),
            )

            if (i % 2 == 0) {
                drawText(
                    textMeasurer = textMeasurer,
                    text = String.format(Locale.US, "%.0fk", freq / 1000f),
                    topLeft = Offset(x - 4f, topPad + plotH + 4f),
                    style = axisStyle,
                )
            }
        }

        // Detected roll-off cutoff vertical marker
        val cutoffStep = ((rolloffHz - 14_000f) / 500f).coerceIn(0f, (count - 1).toFloat())
        val cutoffX = leftPad + (cutoffStep + 0.5f) * slotW
        drawLine(
            color = AmberAccent,
            start = Offset(cutoffX, topPad),
            end = Offset(cutoffX, topPad + plotH),
            strokeWidth = 1.4.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 4f), 0f),
        )
    }
}
