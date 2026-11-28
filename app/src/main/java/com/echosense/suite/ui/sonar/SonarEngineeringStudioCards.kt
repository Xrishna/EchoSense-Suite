package com.echosense.suite.ui.sonar

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.echosense.suite.nativebridge.AcousticCoreBridge
import com.echosense.suite.shizuku.ShizukuCapabilityTier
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CertiAptAndSpectrogramsPanel(
    state: SonarUiState,
    onToggleStealth: () -> Unit,
    onRunCertiApt: () -> Unit,
    onToggleDeepRoomPulse: (Boolean) -> Unit,
    onTempChanged: (Float) -> Unit,
    onToggleZoomLoupe: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ZincCard(modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "CertiAPT 3 s White-Noise Profiler & Robustness Bound",
                        style = MaterialTheme.typography.titleMedium,
                        color = ZincTextPrimary,
                    )
                    Text(
                        text = "Transfer T_APT(x, a) = (exp(a) (*) F) (*) x · Bound psi(eps, eta) = sqrt(1 - exp(-eps^2 / 8*eta^2))",
                        style = MaterialTheme.typography.bodySmall,
                        color = ZincTextSecondary,
                    )
                }
                TelemetryPill(
                    label = if (state.lab.certiAptActive) "SAMPLING ${(state.lab.certiAptProgress * 100).toInt()}%" else "READY",
                    accent = if (state.lab.certiAptActive) AmberAccent else EmeraldAccent,
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onRunCertiApt,
                    enabled = state.hasRecordPermission && state.nativeLibraryReady && !state.lab.certiAptActive,
                    colors = ButtonDefaults.buttonColors(containerColor = CyanAccent, contentColor = ZincCanvas),
                ) {
                    Icon(Icons.Rounded.Science, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Run 3s CertiAPT FRC")
                }

                FilterChip(
                    selected = state.certiAptStealth20Pct,
                    onClick = onToggleStealth,
                    label = { Text(if (state.certiAptStealth20Pct) "Whisper-Stealth <=20% ON" else "Whisper-Stealth (Pet/Night Safe)") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = EmeraldAccent.copy(alpha = 0.2f),
                        selectedLabelColor = EmeraldAccent,
                    ),
                )

                FilterChip(
                    selected = state.useDeepRoom2msPulse,
                    onClick = { onToggleDeepRoomPulse(!state.useDeepRoom2msPulse) },
                    label = { Text(if (state.useDeepRoom2msPulse) "DeepRoom 2ms 20kHz Pulse" else "ELF 10ms Chirp") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = CyanAccent.copy(alpha = 0.2f),
                        selectedLabelColor = CyanAccent,
                    ),
                )

                FilterChip(
                    selected = state.zoomLoupeEnabled,
                    onClick = onToggleZoomLoupe,
                    label = { Text("Mid-Air Zoom-Loupe") },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = Color(0xFF00FF41).copy(alpha = 0.16f),
                        selectedLabelColor = Color(0xFF00FF41),
                    ),
                )
            }

            if (state.lab.certiAptActive) {
                Spacer(modifier = Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { state.lab.certiAptProgress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                    color = CyanAccent,
                    trackColor = ZincSurfaceElevated,
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                MetricTile(
                    label = "FRC Rolloff",
                    value = "${(state.lab.certiAptRolloffHz / 1000f).format1()} kHz",
                    subtitle = "-12 dB cutoff",
                    accent = CyanAccent,
                    modifier = Modifier.weight(1f),
                )
                MetricTile(
                    label = "W1 Shift eps",
                    value = String.format(Locale.US, "%.4f", state.lab.wassersteinEps),
                    subtitle = "vs baseline",
                    accent = AmberAccent,
                    modifier = Modifier.weight(1f),
                )
                MetricTile(
                    label = "psi(eps, eta)",
                    value = String.format(Locale.US, "%.3f", state.lab.psiGap),
                    subtitle = "Pinsker gap",
                    accent = RoseAlert,
                    modifier = Modifier.weight(1f),
                )
                MetricTile(
                    label = "Certified LB",
                    value = "${(state.lab.certifiedLowerBound * 100f).format1()}%",
                    subtitle = "eta=0.15",
                    accent = EmeraldAccent,
                    modifier = Modifier.weight(1f),
                )
                MetricTile(
                    label = "Mic Drift",
                    value = "${state.lab.micDriftDb.format1()} dB",
                    subtitle = "Occlusion",
                    accent = ZincTextPrimary,
                    modifier = Modifier.weight(1f),
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "Ambient Temp: ${state.ambientTempC.format1()} C -> c = ${state.hardwareTruth.speedOfSoundMps.format1()} m/s",
                style = MaterialTheme.typography.labelMedium,
                color = ZincTextSecondary,
            )
            Slider(
                value = state.ambientTempC,
                onValueChange = onTempChanged,
                valueRange = 5f..40f,
                colors = SliderDefaults.colors(thumbColor = CyanAccent, activeTrackColor = CyanAccent),
            )

            Spacer(modifier = Modifier.height(6.dp))
            Text("64-Band Log Hardware Transfer Function H(f) [100 Hz - 22 kHz]", style = MaterialTheme.typography.labelSmall, color = ZincTextTertiary)
            Spacer(modifier = Modifier.height(4.dp))
            FrequencyCurveCanvas(
                bandDb = state.lab.frcBandDb,
                strokeColor = CyanAccent,
                modifier = Modifier.fillMaxWidth().height(110.dp),
            )
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            ZincCard(modifier = Modifier.weight(1f)) {
                Text("DeepRoom 28x5 Feature Spectrogram", style = MaterialTheme.typography.titleSmall, color = ZincTextPrimary)
                Text("5-frame x 28-bin echo profile tensor input", style = MaterialTheme.typography.labelSmall, color = ZincTextSecondary)
                Spacer(modifier = Modifier.height(8.dp))
                HeatmapGridCanvas(
                    values = state.lab.deeproomSpec28x5,
                    rows = AcousticCoreBridge.DEEPROOM_FRAMES,
                    cols = AcousticCoreBridge.DEEPROOM_BINS,
                    baseColor = CyanAccent,
                    modifier = Modifier.fillMaxWidth().height(120.dp),
                )
            }
            ZincCard(modifier = Modifier.weight(1f)) {
                Text("ELF 12x48 STFT Ultrasonic Spectrogram", style = MaterialTheme.typography.titleSmall, color = ZincTextPrimary)
                Text("12 ultrasonic bands x 48 fast-time lag slices", style = MaterialTheme.typography.labelSmall, color = ZincTextSecondary)
                Spacer(modifier = Modifier.height(8.dp))
                HeatmapGridCanvas(
                    values = state.lab.elfSpec12x48,
                    rows = AcousticCoreBridge.ELF_SPEC_ROWS,
                    cols = AcousticCoreBridge.ELF_SPEC_COLS,
                    baseColor = Color(0xFF00FF41),
                    modifier = Modifier.fillMaxWidth().height(120.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HardwareTruthAndStudioPanel(
    state: SonarUiState,
    onRunHwDiagnostic: () -> Unit,
    onRequestShizuku: () -> Unit,
    onPostLiveUpdate: () -> Unit,
    onOpenPromoSettings: () -> Unit,
    onToggleMiniPill: () -> Unit,
    onToggleHaptics: () -> Unit,
    onRunSweep: (Int) -> Unit,
    onToggleEq: (Boolean) -> Unit,
    onEqBandChange: (Int, Float) -> Unit,
    onDialogueBoostChange: (Float) -> Unit,
    onAutoEq: () -> Unit,
    onToggleCrossfeed: () -> Unit,
    onToggleAutoDuck: () -> Unit,
    onSelectMaskingKind: (Int) -> Unit,
    onToggleMaskingPlay: () -> Unit,
    onExportWav: (Boolean) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // 1. Hardware Truth Report & Shizuku + Android 16 Status
        ZincCard(modifier = Modifier.fillMaxWidth()) {
            val truth = state.hardwareTruth
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Hardware Truth Report (Zero Faked Specs)", style = MaterialTheme.typography.titleMedium, color = ZincTextPrimary)
                    Text("${truth.buildModel} · ${truth.androidVersion}", style = MaterialTheme.typography.bodySmall, color = ZincTextSecondary)
                }
                Button(
                    onClick = onRunHwDiagnostic,
                    enabled = !truth.running && state.nativeLibraryReady,
                    colors = ButtonDefaults.buttonColors(containerColor = EmeraldAccent, contentColor = ZincCanvas),
                ) {
                    Text(if (truth.running) "Probing..." else "Probe Real HW")
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                MetricTile("48 / 96 / 192 kHz", "${yesNo(truth.caps.rate48kOk)} / ${yesNo(truth.caps.rate96kOk)} / ${yesNo(truth.caps.rate192kOk)}", "Oboe rates", CyanAccent, Modifier.weight(1f))
                MetricTile("AAudio Excl (I/O)", "${yesNo(truth.caps.exclusiveInOk)} / ${yesNo(truth.caps.exclusiveOutOk)}", "Low-lat API", EmeraldAccent, Modifier.weight(1f))
                MetricTile("Accel / Gyro / Mag", "${truth.accelMaxHz} / ${truth.gyroMaxHz} / ${truth.magMaxHz} Hz", "SensorManager", AmberAccent, Modifier.weight(1f))
                MetricTile("Stereo Mic Input", if (truth.caps.stereoMicInputOk) "2-Ch Direct" else "1-Ch Mono Primary", "TDoA support", ZincTextPrimary, Modifier.weight(1f))
            }

            Spacer(modifier = Modifier.height(10.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onRequestShizuku) {
                    Icon(Icons.Rounded.Security, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Shizuku: ${state.shizukuStatus.tier.name}")
                }
                OutlinedButton(onClick = onPostLiveUpdate) {
                    Icon(Icons.Rounded.NotificationsActive, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Test Android 16 Live Update")
                }
                OutlinedButton(onClick = onOpenPromoSettings) {
                    Text("Promotion Settings")
                }
                FilterChip(selected = state.miniPillEnabled, onClick = onToggleMiniPill, label = { Text("Mini-Telemetry Pill") })
                FilterChip(selected = state.hapticsEnabled, onClick = onToggleHaptics, label = { Text("Sonar Haptics") })
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Shizuku: ${state.shizukuStatus.statusDetail}",
                style = MaterialTheme.typography.bodySmall,
                color = if (state.shizukuStatus.tier == ShizukuCapabilityTier.UNSUPPORTED_ON_OEM) AmberAccent else ZincTextSecondary,
            )
            state.liveUpdateStatus?.let { lu ->
                Text(lu.statusMessage, style = MaterialTheme.typography.bodySmall, color = CyanAccent)
            }
            if (truth.micDescriptions.isNotEmpty() || truth.speakerDescriptions.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Mics: ${truth.micDescriptions.take(2).joinToString(" | ")} · Outputs: ${truth.speakerDescriptions.take(2).joinToString(" | ")}",
                    style = MaterialTheme.typography.labelSmall,
                    color = ZincTextTertiary,
                )
            }
        }

        // 2. Acoustic Engineering Studio: RT60, C50, C80, Hum & Coil Whine, Quad Driver Sweeper
        ZincCard(modifier = Modifier.fillMaxWidth()) {
            val lab = state.lab
            Text("Acoustic Engineering Studio (RT60 / C50 / Hum / Coil Whine / Pitch)", style = MaterialTheme.typography.titleMedium, color = ZincTextPrimary)
            Spacer(modifier = Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                MetricTile("RT60 (Schroeder)", "${String.format(Locale.US, "%.2f", lab.rt60Sec)} s", "R2=${String.format(Locale.US, "%.2f", lab.decayR2)}", CyanAccent, Modifier.weight(1f))
                MetricTile("Clarity C50 / C80", "${lab.c50Db.format1()} / ${lab.c80Db.format1()} dB", "Speech / Music", EmeraldAccent, Modifier.weight(1f))
                MetricTile(
                    label = "50/60 Hz Hum",
                    value = if (lab.humDetected) "HUM ${lab.hum50HzDb.format1()} dB" else "Clean",
                    subtitle = "${lab.hum50HzDb.format1()} dBFS",
                    accent = if (lab.humDetected) RoseAlert else EmeraldAccent,
                    modifier = Modifier.weight(1f),
                )
                MetricTile(
                    label = "8-22 kHz Coil Whine",
                    value = if (lab.coilWhineDetected) "${lab.coilWhineHz.toInt()} Hz" else "None",
                    subtitle = "+${lab.coilWhineSnrDb.format1()} dB SNR",
                    accent = if (lab.coilWhineDetected) AmberAccent else EmeraldAccent,
                    modifier = Modifier.weight(1f),
                )
                MetricTile(
                    label = "YIN Tuner / Howl",
                    value = if (lab.pitchConfidence > 0.55f) "${lab.pitchHz.toInt()} Hz" else "No Pitch",
                    subtitle = "Howl ${lab.howlNotchHz.toInt()} Hz",
                    accent = CyanAccent,
                    modifier = Modifier.weight(1f),
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            Text("L/R Full-Range & Quad Speaker Rattle Sweeper (FL/RL=Left endpoint, FR/RR=Right endpoint)", style = MaterialTheme.typography.labelMedium, color = ZincTextSecondary)
            Spacer(modifier = Modifier.height(6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(
                    0 to "20Hz-22k L/R Sweep",
                    1 to "FL Driver",
                    2 to "FR Driver",
                    3 to "RL Driver",
                    4 to "RR Driver",
                ).forEach { (code, label) ->
                    OutlinedButton(
                        onClick = { onRunSweep(code) },
                        enabled = state.hasRecordPermission && state.nativeLibraryReady && !lab.sweepActive,
                    ) {
                        Text(label)
                    }
                }
                Button(onClick = { onExportWav(false) }, colors = ButtonDefaults.buttonColors(containerColor = ZincSurfaceElevated, contentColor = CyanAccent)) {
                    Icon(Icons.Rounded.SaveAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Save IR .WAV")
                }
                OutlinedButton(onClick = { onExportWav(true) }) {
                    Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Share IR .WAV")
                }
            }
            state.irExportStatus?.let { status ->
                Spacer(modifier = Modifier.height(4.dp))
                Text(status, style = MaterialTheme.typography.labelSmall, color = EmeraldAccent)
            }
            state.driverSweeps[state.selectedSweepTarget]?.let { sweep ->
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "${sweep.targetLabel}: Rolloff ${(sweep.rolloffHz / 1000f).format1()} kHz · Rattle/THD Score ${(sweep.thdRattleRatio * 100f).format1()}%",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (sweep.thdRattleRatio > 0.15f) RoseAlert else EmeraldAccent,
                )
                Spacer(modifier = Modifier.height(4.dp))
                FrequencyCurveCanvas(
                    bandDb = sweep.bandDb,
                    strokeColor = EmeraldAccent,
                    modifier = Modifier.fillMaxWidth().height(90.dp),
                )
            }
        }

        // 3. Global 5-Band Room EQ, Dialogue Boost, Crossfeed & Masking Noise Synth
        ZincCard(modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("5-Band Room EQ · Dialogue Boost · Crossfeed · Masking Synth", style = MaterialTheme.typography.titleMedium, color = ZincTextPrimary)
                    Text(state.audioEffectNotice, style = MaterialTheme.typography.bodySmall, color = ZincTextSecondary)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onAutoEq) {
                        Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Auto-EQ")
                    }
                    Switch(
                        checked = state.eqEnabled,
                        onCheckedChange = onToggleEq,
                        colors = SwitchDefaults.colors(checkedThumbColor = ZincCanvas, checkedTrackColor = CyanAccent),
                    )
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            val labels = listOf("120Hz", "450Hz", "1.4k", "4.2k", "9.5k")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                state.eqBandsDb.forEachIndexed { idx, gain ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                        Text("${labels[idx]} ${gain.format1()}dB", style = MaterialTheme.typography.labelSmall, color = ZincTextSecondary)
                        Slider(
                            value = gain,
                            onValueChange = { onEqBandChange(idx, it) },
                            valueRange = -10f..10f,
                            colors = SliderDefaults.colors(thumbColor = CyanAccent, activeTrackColor = CyanAccent),
                        )
                    }
                }
            }
            Text("Adaptive Dialogue Boost (+${state.dialogueBoostDb.format1()} dB @ 1-4 kHz)", style = MaterialTheme.typography.labelMedium, color = ZincTextSecondary)
            Slider(
                value = state.dialogueBoostDb,
                onValueChange = onDialogueBoostChange,
                valueRange = 0f..9f,
                colors = SliderDefaults.colors(thumbColor = AmberAccent, activeTrackColor = AmberAccent),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = state.crossfeedEnabled, onClick = onToggleCrossfeed, label = { Text("Binaural Crossfeed") })
                FilterChip(selected = state.autoDuckEnabled, onClick = onToggleAutoDuck, label = { Text("VAD Auto-Ducking") })
                listOf(0 to "White", 1 to "Pink", 2 to "Brown", 3 to "Band-Mask").forEach { (kind, name) ->
                    FilterChip(
                        selected = state.maskingKind == kind,
                        onClick = { onSelectMaskingKind(kind) },
                        label = { Text(name) },
                    )
                }
                Button(
                    onClick = onToggleMaskingPlay,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (state.isPlayingMasking) RoseAlert else CyanAccent,
                        contentColor = ZincCanvas,
                    ),
                ) {
                    Icon(
                        if (state.isPlayingMasking) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (state.isPlayingMasking) "Stop Masking Audio" else "Play Masking Synth")
                }
            }
        }
    }
}

@Composable
private fun FrequencyCurveCanvas(
    bandDb: FloatArray,
    strokeColor: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(ZincCanvas)
            .border(1.dp, ZincBorder, RoundedCornerShape(8.dp)),
    ) {
        if (bandDb.isEmpty()) return@Canvas
        val path = Path()
        val midY = size.height * 0.45f
        for (i in bandDb.indices) {
            val x = (i.toFloat() / (bandDb.size - 1).coerceAtLeast(1)) * size.width
            val dbClamped = bandDb[i].coerceIn(-36f, 12f)
            val y = midY - (dbClamped / 36f) * (size.height * 0.72f)
            val yClamped = y.coerceIn(4f, size.height - 4f)
            if (i == 0) path.moveTo(x, yClamped) else path.lineTo(x, yClamped)
        }
        drawLine(ZincBorder, Offset(0f, midY), Offset(size.width, midY), strokeWidth = 1f)
        drawPath(path, strokeColor, style = Stroke(width = 2.4f))
    }
}

@Composable
private fun HeatmapGridCanvas(
    values: FloatArray,
    rows: Int,
    cols: Int,
    baseColor: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(ZincCanvas)
            .border(1.dp, ZincBorder, RoundedCornerShape(8.dp)),
    ) {
        if (rows <= 0 || cols <= 0 || values.size < rows * cols) return@Canvas
        val cellW = size.width / cols
        val cellH = size.height / rows
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val v = values[r * cols + c].coerceIn(0f, 1f)
                if (v > 0.03f) {
                    drawRect(
                        color = baseColor.copy(alpha = (0.12f + v * 0.88f).coerceIn(0f, 1f)),
                        topLeft = Offset(c * cellW, r * cellH),
                        size = Size(cellW + 0.5f, cellH + 0.5f),
                    )
                }
            }
        }
    }
}

private fun yesNo(b: Boolean): String = if (b) "OK" else "No"

private fun Float.format1(): String = String.format(Locale.US, "%.1f", this)
