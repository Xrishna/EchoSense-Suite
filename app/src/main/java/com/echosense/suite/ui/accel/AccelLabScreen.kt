package com.echosense.suite.ui.accel

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun AccelLabScreen(viewModel: AccelLabViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(ZincCanvas),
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
                    AccelHeaderCard(
                        state = state,
                        onSelectSubMode = viewModel::selectSubMode,
                        onToggleStream = viewModel::toggleStreaming,
                        onInjectVibration = viewModel::injectVibrationBenchmark,
                    )
                    AccelMetricsRow(state = state)
                    VibrationSpectrumCard(spectrum = state.spectrum, maxFreqHz = state.hardwareInfo.measuredRateHz.takeIf { it > 40f } ?: 200f)
                    VibrationWaterfallCard(
                        history = state.waterfallHistory,
                        paused = state.waterfallPaused,
                        onTogglePause = viewModel::toggleWaterfallPause,
                        onClear = viewModel::clearWaterfall,
                        modifier = Modifier.weight(1f),
                    )
                }

                Column(
                    modifier = Modifier
                        .weight(0.42f)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    HardwareRateDetailsCard(state = state)
                    SpeechRestorerCard(
                        state = state,
                        onToggleCapture = viewModel::toggleSpeechCapture,
                        onSpeedChanged = viewModel::updateSpeedFactor,
                        onInjectTest = viewModel::injectSlowedSpeechBenchmark,
                        onReconstruct = viewModel::reconstructSpeech,
                        onPlay = viewModel::playRestoredAudio,
                        onExportWav = { share ->
                            viewModel.exportAndShareWav(
                                if (share) { intent -> context.startActivity(intent) } else null,
                            )
                        },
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
                AccelHeaderCard(
                    state = state,
                    onSelectSubMode = viewModel::selectSubMode,
                    onToggleStream = viewModel::toggleStreaming,
                    onInjectVibration = viewModel::injectVibrationBenchmark,
                )
                AccelMetricsRow(state = state)
                VibrationSpectrumCard(spectrum = state.spectrum, maxFreqHz = state.hardwareInfo.measuredRateHz.takeIf { it > 40f } ?: 200f)
                VibrationWaterfallCard(
                    history = state.waterfallHistory,
                    paused = state.waterfallPaused,
                    onTogglePause = viewModel::toggleWaterfallPause,
                    onClear = viewModel::clearWaterfall,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp),
                )
                HardwareRateDetailsCard(state = state)
                SpeechRestorerCard(
                    state = state,
                    onToggleCapture = viewModel::toggleSpeechCapture,
                    onSpeedChanged = viewModel::updateSpeedFactor,
                    onInjectTest = viewModel::injectSlowedSpeechBenchmark,
                    onReconstruct = viewModel::reconstructSpeech,
                    onPlay = viewModel::playRestoredAudio,
                    onExportWav = { share ->
                        viewModel.exportAndShareWav(
                            if (share) { intent -> context.startActivity(intent) } else null,
                        )
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccelHeaderCard(
    state: AccelLabUiState,
    onSelectSubMode: (AccelLabSubMode) -> Unit,
    onToggleStream: () -> Unit,
    onInjectVibration: () -> Unit,
) {
    ZincCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Accelerometer Vibration & Acoustic Lab",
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
                label = if (state.hardwareInfo.highRateUnlocked) "HIGH-RATE >200Hz" else "SENSOR STANDARD",
                accent = if (state.hardwareInfo.highRateUnlocked) EmeraldAccent else AmberAccent,
                active = state.hardwareInfo.isAvailable,
            )
        }
        Spacer(modifier = Modifier.height(10.dp))

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onToggleStream,
                enabled = state.hardwareInfo.isAvailable && state.nativeLibraryReady,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (state.isStreaming) RoseAlert else CyanAccent,
                    contentColor = ZincCanvas,
                ),
            ) {
                Icon(
                    imageVector = if (state.isStreaming) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (state.isStreaming) "Stop Sensor Stream" else "Start High-Rate Stream")
            }

            AccelLabSubMode.entries.forEach { mode ->
                FilterChip(
                    selected = state.subMode == mode,
                    onClick = { onSelectSubMode(mode) },
                    label = { Text(mode.label) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = ZincSurfaceElevated,
                        selectedLabelColor = CyanAccent,
                    ),
                )
            }

            OutlinedButton(onClick = onInjectVibration, shape = RoundedCornerShape(10.dp)) {
                Icon(Icons.Rounded.GraphicEq, contentDescription = null, modifier = Modifier.size(17.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Inject 54Hz Test")
            }
        }
    }
}

@Composable
private fun AccelMetricsRow(state: AccelLabUiState) {
    val hw = state.hardwareInfo
    val fsText = when {
        hw.measuredRateHz > 1f -> "${hw.measuredRateHz.roundToInt()} Hz"
        hw.theoreticalMaxHz > 1f -> "${hw.theoreticalMaxHz.roundToInt()} Hz (cap)"
        else -> "N/A"
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        MetricTile(
            label = "Sample Rate",
            value = fsText,
            subtitle = "minDelay ${hw.minDelayUs} µs",
            accent = if (hw.highRateUnlocked) EmeraldAccent else AmberAccent,
            modifier = Modifier.weight(1f),
        )
        MetricTile(
            label = "Peak Freq",
            value = if (state.peakFreqHz > 1f) String.format(Locale.US, "%.1f Hz", state.peakFreqHz) else "-- Hz",
            subtitle = String.format(Locale.US, "2x %.0f · 3x %.0f Hz", state.peakFreqHz * 2f, state.peakFreqHz * 3f),
            accent = CyanAccent,
            modifier = Modifier.weight(1f),
        )
        MetricTile(
            label = "RMS Vib",
            value = String.format(Locale.US, "%.3f m/s²", state.rmsMps2),
            subtitle = String.format(Locale.US, "%.4f g", state.rmsMps2 / 9.80665f),
            accent = AmberAccent,
            modifier = Modifier.weight(1f),
        )
        MetricTile(
            label = "Captured",
            value = "${state.capturedSamplesCount}",
            subtitle = "Triaxial frames",
            accent = EmeraldAccent,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun VibrationSpectrumCard(
    spectrum: FloatArray,
    maxFreqHz: Float,
) {
    ZincCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "10–200 Hz Mechanical Vibration Spectrum (FFT-512)",
                style = MaterialTheme.typography.titleSmall,
                color = ZincTextPrimary,
            )
            Text(
                text = "Nyquist ${String.format(Locale.US, "%.0f", maxFreqHz * 0.5f)} Hz",
                style = MaterialTheme.typography.labelMedium,
                color = CyanAccent,
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(110.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(ZincCanvas)
                .border(1.dp, ZincBorder, RoundedCornerShape(8.dp)),
        ) {
            if (spectrum.isNotEmpty()) {
                val maxMag = spectrum.maxOrNull()?.coerceAtLeast(0.05f) ?: 1f
                val path = Path()
                spectrum.forEachIndexed { idx, v ->
                    val x = (idx.toFloat() / (spectrum.size - 1).coerceAtLeast(1)) * size.width
                    val norm = (v / maxMag).coerceIn(0f, 1f)
                    val y = size.height - norm * (size.height - 12f) - 4f
                    if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path, CyanAccent, style = Stroke(width = 2.4f, cap = StrokeCap.Round))
            }
        }
    }
}

@Composable
private fun VibrationWaterfallCard(
    history: List<FloatArray>,
    paused: Boolean,
    onTogglePause: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cols = 128
    val rows = AccelLabViewModel.MAX_WATERFALL_SLICES
    val bitmap = remember { Bitmap.createBitmap(cols, rows, Bitmap.Config.ARGB_8888) }
    val pixels = remember { IntArray(cols * rows) }

    ZincCard(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "60-Slice Vibration Spectrogram Waterfall",
                style = MaterialTheme.typography.titleMedium,
                color = ZincTextPrimary,
            )
            Row {
                IconButton(onClick = onTogglePause) {
                    Icon(
                        imageVector = if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                        contentDescription = "Pause waterfall",
                        tint = CyanAccent,
                    )
                }
                IconButton(onClick = onClear) {
                    Icon(Icons.Rounded.DeleteSweep, contentDescription = "Clear waterfall", tint = ZincTextSecondary)
                }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(8.dp))
                .background(ZincCanvas)
                .border(1.dp, ZincBorder, RoundedCornerShape(8.dp)),
        ) {
            val peakRef = history.flatMap { it.take(cols) }.maxOrNull()?.coerceAtLeast(0.05f) ?: 1f
            for (r in 0 until rows) {
                val slice = history.getOrNull(history.size - 1 - r)
                val rowOff = r * cols
                for (c in 0 until cols) {
                    val v = if (slice != null) (slice.getOrElse(c) { 0f } / peakRef).coerceIn(0f, 1f) else 0f
                    pixels[rowOff + c] = heatArgb(v)
                }
            }
            bitmap.setPixels(pixels, 0, cols, 0, 0, cols, rows)
            drawImage(
                image = bitmap.asImageBitmap(),
                dstOffset = IntOffset.Zero,
                dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                filterQuality = FilterQuality.None,
            )
        }
    }
}

@Composable
private fun HardwareRateDetailsCard(state: AccelLabUiState) {
    val hw = state.hardwareInfo
    ZincCard {
        Text(
            text = "Sensor Hardware Telemetry (HIGH_SAMPLING_RATE_SENSORS)",
            style = MaterialTheme.typography.titleSmall,
            color = ZincTextPrimary,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "Sensor: ${hw.sensorName} (${hw.vendor})",
            style = MaterialTheme.typography.bodySmall,
            color = ZincTextSecondary,
        )
        Text(
            text = String.format(
                Locale.US,
                "Reported Max: %.0f Hz · Live Measured: %.1f Hz · Range: ±%.1f m/s²",
                hw.theoreticalMaxHz,
                hw.measuredRateHz,
                hw.maxRangeMps2,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = ZincTextTertiary,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpeechRestorerCard(
    state: AccelLabUiState,
    onToggleCapture: () -> Unit,
    onSpeedChanged: (Float) -> Unit,
    onInjectTest: () -> Unit,
    onReconstruct: () -> Unit,
    onPlay: () -> Unit,
    onExportWav: (Boolean) -> Unit,
) {
    ZincCard {
        Text(
            text = "Sub-mode B: Acoustic Side-Channel Restorer",
            style = MaterialTheme.typography.titleMedium,
            color = ZincTextPrimary,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "Captures speaker/chassis vibrations slowed 16×–40× and restores intelligible 16 kHz PCM speech in Rust.",
            style = MaterialTheme.typography.bodySmall,
            color = ZincTextSecondary,
        )
        Spacer(modifier = Modifier.height(10.dp))

        Text(
            text = "Playback Slowdown Compensation: ${state.speedFactor.toInt()}×",
            style = MaterialTheme.typography.labelLarge,
            color = CyanAccent,
        )
        Slider(
            value = state.speedFactor,
            onValueChange = onSpeedChanged,
            valueRange = 16f..40f,
            colors = SliderDefaults.colors(thumbColor = CyanAccent, activeTrackColor = CyanAccent),
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            listOf(16f, 20f, 24f, 32f, 40f).forEach { factor ->
                FilterChip(
                    selected = kotlin.math.abs(state.speedFactor - factor) < 0.8f,
                    onClick = { onSpeedChanged(factor) },
                    label = { Text("${factor.toInt()}×") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = ZincSurfaceElevated,
                        selectedLabelColor = CyanAccent,
                    ),
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onToggleCapture,
                enabled = state.hardwareInfo.isAvailable,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (state.isCapturingSpeech) RoseAlert else CyanAccent,
                    contentColor = ZincCanvas,
                ),
            ) {
                Text(if (state.isCapturingSpeech) "Stop Capture (${state.capturedSamplesCount})" else "Capture Vibration")
            }
            OutlinedButton(onClick = onInjectTest) {
                Text("Inject 20× Test")
            }
            Button(
                onClick = onReconstruct,
                enabled = state.capturedSamplesCount >= 16,
                colors = ButtonDefaults.buttonColors(containerColor = EmeraldAccent, contentColor = ZincCanvas),
            ) {
                Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Restore Speech")
            }
        }

        if (state.restoredAudio.isNotEmpty()) {
            Spacer(modifier = Modifier.height(10.dp))
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(ZincCanvas)
                    .border(1.dp, ZincBorder, RoundedCornerShape(8.dp)),
            ) {
                val midY = size.height * 0.5f
                val step = (state.restoredAudio.size / 180).coerceAtLeast(1)
                val pts = (0 until state.restoredAudio.size step step).toList()
                if (pts.size >= 2) {
                    val path = Path()
                    pts.forEachIndexed { idx, sIdx ->
                        val x = (idx.toFloat() / (pts.size - 1)) * size.width
                        val y = midY - state.restoredAudio[sIdx].coerceIn(-1f, 1f) * (size.height * 0.42f)
                        if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    drawPath(path, EmeraldAccent, style = Stroke(width = 2f))
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onPlay,
                    colors = ButtonDefaults.buttonColors(containerColor = AmberAccent, contentColor = ZincCanvas),
                ) {
                    Icon(Icons.AutoMirrored.Rounded.VolumeUp, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (state.isPlayingAudio) "Playing..." else "Play Audio")
                }
                OutlinedButton(onClick = { onExportWav(false) }) {
                    Icon(Icons.Rounded.SaveAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Save WAV")
                }
                OutlinedButton(onClick = { onExportWav(true) }) {
                    Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Share WAV")
                }
            }
        }
    }
}

private fun heatArgb(v: Float): Int {
    val x = v.coerceIn(0f, 1f)
    val r: Int
    val g: Int
    val b: Int
    when {
        x < 0.05f -> { r = 9; g = 9; b = 11 }
        x < 0.45f -> {
            val t = (x - 0.05f) / 0.40f
            r = (9 + t * 25).toInt()
            g = (9 + t * 202).toInt()
            b = (11 + t * 227).toInt()
        }
        x < 0.80f -> {
            val t = (x - 0.45f) / 0.35f
            r = (34 + t * 217).toInt()
            g = (211 - t * 20).toInt()
            b = (238 - t * 202).toInt()
        }
        else -> {
            val t = (x - 0.80f) / 0.20f
            r = (251 - t * 7).toInt()
            g = (191 - t * 128).toInt()
            b = (36 + t * 58).toInt()
        }
    }
    return (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
}
