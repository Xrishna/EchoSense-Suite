package com.echosense.suite.android16

import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.echosense.suite.ui.theme.AmberAccent
import com.echosense.suite.ui.theme.CyanAccent
import com.echosense.suite.ui.theme.EmeraldAccent
import com.echosense.suite.ui.theme.ZincCanvas
import com.echosense.suite.ui.theme.ZincSurface
import com.echosense.suite.ui.theme.ZincTextPrimary
import com.echosense.suite.ui.theme.ZincTextSecondary
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

enum class BlockedEdgeSide {
    NONE,
    LEFT,
    RIGHT,
    BOTH,
}

/**
 * Detects flush physical obstructions near left/right acoustic paths and auto-docks controls away.
 */
fun detectBlockedEdge(leftEnergyOrNearDistM: Float, rightEnergyOrNearDistM: Float, thresholdM: Float = 0.14f): BlockedEdgeSide {
    val leftBlocked = leftEnergyOrNearDistM in 0.01f..thresholdM
    val rightBlocked = rightEnergyOrNearDistM in 0.01f..thresholdM
    return when {
        leftBlocked && rightBlocked -> BlockedEdgeSide.BOTH
        leftBlocked -> BlockedEdgeSide.LEFT
        rightBlocked -> BlockedEdgeSide.RIGHT
        else -> BlockedEdgeSide.NONE
    }
}

private const val MATRIX_GLASS_AGSL = """
uniform float2 uRes;
uniform float uTime;
uniform float uPulse;
half4 main(float2 fragCoord) {
    float2 uv = fragCoord / max(uRes, float2(1.0, 1.0));
    float scan = 0.5 + 0.5 * sin(uv.y * 42.0 - uTime * 2.8);
    float edge = smoothstep(0.0, 0.06, uv.x) * smoothstep(1.0, 0.94, uv.x) *
                 smoothstep(0.0, 0.06, uv.y) * smoothstep(1.0, 0.94, uv.y);
    float rim = 1.0 - edge;
    float sheen = exp(-pow((uv.x + uv.y * 0.45) - fract(uTime * 0.22), 2.0) * 28.0);
    half3 matrixGreen = half3(0.0, 0.95, 0.35);
    half3 cyan = half3(0.13, 0.83, 0.93);
    half3 col = mix(cyan, matrixGreen, scan * 0.55) * (rim * (0.22 + 0.15 * uPulse) + sheen * 0.14);
    float alpha = clamp(rim * 0.42 + sheen * 0.18 + scan * 0.03, 0.0, 0.65);
    return half4(col, alpha);
}
"""

/**
 * Android 13–16 AGSL RuntimeShader edge sheen + translucent matrix glass surface modifier.
 */
@Composable
fun Modifier.matrixLiquidGlassBorder(pulse: Float = 0.5f): Modifier {
    var timeSec by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(50L)
            timeSec += 0.05f
        }
    }
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val shader = remember { RuntimeShader(MATRIX_GLASS_AGSL) }
        this.drawWithCache {
            shader.setFloatUniform("uRes", size.width.coerceAtLeast(1f), size.height.coerceAtLeast(1f))
            shader.setFloatUniform("uTime", timeSec)
            shader.setFloatUniform("uPulse", pulse.coerceIn(0f, 1f))
            val brush = ShaderBrush(shader)
            onDrawWithContent {
                drawContent()
                drawRect(brush = brush)
            }
        }
    } else {
        this.border(1.dp, CyanAccent.copy(alpha = 0.32f), RoundedCornerShape(14.dp))
    }
}

/**
 * Mid-Air AGSL Zoom-Loupe Magnifier inspecting waterfall/FFT regions with crisp crosshair metrics.
 */
@Composable
fun MidAirZoomLoupeOverlay(
    normalizedX: Float,
    normalizedY: Float,
    label: String,
    valueText: String,
    visible: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!visible) return
    Box(
        modifier = modifier
            .size(116.dp)
            .clip(CircleShape)
            .background(
                Brush.radialGradient(
                    colors = listOf(
                        CyanAccent.copy(alpha = 0.18f),
                        ZincCanvas.copy(alpha = 0.88f),
                    ),
                ),
            )
            .border(1.5.dp, CyanAccent.copy(alpha = 0.78f), CircleShape)
            .padding(8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val c = Offset(size.width * 0.5f, size.height * 0.5f)
            drawCircle(color = Color(0xFF00FF41).copy(alpha = 0.35f), radius = size.minDimension * 0.38f, style = Stroke(1.2f))
            drawLine(CyanAccent.copy(alpha = 0.45f), Offset(0f, c.y), Offset(size.width, c.y), strokeWidth = 1f)
            drawLine(CyanAccent.copy(alpha = 0.45f), Offset(c.x, 0f), Offset(c.x, size.height), strokeWidth = 1f)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = CyanAccent)
            Text(valueText, style = MaterialTheme.typography.titleMedium, color = ZincTextPrimary)
            Text(
                "${(normalizedX * 100).toInt()}% · ${(normalizedY * 100).toInt()}%",
                style = MaterialTheme.typography.labelSmall,
                color = ZincTextSecondary,
            )
        }
    }
}

/**
 * Auto-docking Blocked-Edge UI Bumper indicator showing whether flush surfaces block L/R acoustic cones.
 */
@Composable
fun BlockedEdgeBumperBanner(
    side: BlockedEdgeSide,
    modifier: Modifier = Modifier,
) {
    if (side == BlockedEdgeSide.NONE) return
    val text = when (side) {
        BlockedEdgeSide.LEFT -> "Left Edge Flush (<14 cm) · HUD Auto-Docked Right"
        BlockedEdgeSide.RIGHT -> "Right Edge Flush (<14 cm) · HUD Auto-Docked Left"
        BlockedEdgeSide.BOTH -> "Both Edges Occluded (<14 cm) · Vision/Top-Mic Preferred"
        BlockedEdgeSide.NONE -> ""
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(AmberAccent.copy(alpha = 0.14f))
            .border(1.dp, AmberAccent.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(AmberAccent),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, color = AmberAccent)
    }
}

/**
 * Draggable AGSL Mini-Telemetry Pill rendered cleanly inside the tablet shell overlay.
 */
@Composable
fun DraggableMiniTelemetryPill(
    visible: Boolean,
    snrDb: Float,
    nearestM: Float,
    rateHz: Int,
    statusLabel: String,
    modifier: Modifier = Modifier,
) {
    if (!visible) return
    var offsetX by remember { mutableFloatStateOf(24f) }
    var offsetY by remember { mutableFloatStateOf(24f) }
    var pinned by remember { mutableStateOf(true) }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier
            .offset { IntOffset(offsetX.roundToInt(), offsetY.roundToInt()) }
            .pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    offsetX += dragAmount.x
                    offsetY += dragAmount.y
                    pinned = false
                }
            }
            .clip(RoundedCornerShape(999.dp))
            .background(ZincSurface.copy(alpha = 0.92f))
            .matrixLiquidGlassBorder(pulse = (snrDb / 40f).coerceIn(0.1f, 1f))
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(if (pinned) EmeraldAccent else CyanAccent),
        )
        Text(statusLabel, style = MaterialTheme.typography.labelMedium, color = CyanAccent)
        Text("SNR ${"%.1f".format(snrDb)} dB", style = MaterialTheme.typography.labelMedium, color = ZincTextPrimary)
        Text("Peak ${"%.2f".format(nearestM)} m", style = MaterialTheme.typography.labelMedium, color = EmeraldAccent)
        Text("${rateHz / 1000} kHz", style = MaterialTheme.typography.labelSmall, color = ZincTextSecondary)
    }
}
