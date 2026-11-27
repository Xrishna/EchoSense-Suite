package com.echosense.suite.ui.slam

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.echosense.suite.slam.CompactSpotMap
import com.echosense.suite.slam.ImuPoseState
import com.echosense.suite.slam.LocalisationEstimate
import com.echosense.suite.slam.RoomWireframe3D
import com.echosense.suite.slam.RoomWireframeBuilder
import com.echosense.suite.ui.theme.AmberAccent
import com.echosense.suite.ui.theme.CyanAccent
import com.echosense.suite.ui.theme.EmeraldAccent
import com.echosense.suite.ui.theme.RoseAlert
import com.echosense.suite.ui.theme.ZincBorder
import com.echosense.suite.ui.theme.ZincCanvas
import com.echosense.suite.ui.theme.ZincTextPrimary
import com.echosense.suite.ui.theme.ZincTextSecondary
import com.echosense.suite.ui.theme.ZincTextTertiary
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

private data class ProjectedPoint(val x: Float, val y: Float, val depth: Float)

@Composable
fun RoomWireframeCanvas(
    wireframe: RoomWireframe3D,
    imuPose: ImuPoseState,
    spotMap: CompactSpotMap?,
    localisation: LocalisationEstimate?,
    yawDeg: Float,
    pitchDeg: Float,
    zoom: Float,
    onOrbitDrag: (deltaYawDeg: Float, deltaPitchDeg: Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val textMeasurer = rememberTextMeasurer()
    val dimTextStyle = TextStyle(
        color = ZincTextPrimary,
        fontSize = 10.sp,
        fontFamily = FontFamily.Monospace,
    )
    val subTextStyle = TextStyle(
        color = ZincTextSecondary,
        fontSize = 9.sp,
        fontFamily = FontFamily.Monospace,
    )

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(ZincCanvas)
            .border(1.dp, ZincBorder, RoundedCornerShape(10.dp))
            .pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    onOrbitDrag(dragAmount.x * 0.40f, dragAmount.y * 0.35f)
                }
            },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            if (w <= 4f || h <= 4f) return@Canvas

            val floorVerts = wireframe.floorVertices
            val cx = if (floorVerts.isNotEmpty()) {
                (floorVerts.minOf { it.x } + floorVerts.maxOf { it.x }) * 0.5f
            } else {
                0f
            }
            val cy = if (floorVerts.isNotEmpty()) {
                (floorVerts.minOf { it.y } + floorVerts.maxOf { it.y }) * 0.5f
            } else {
                0f
            }
            val cz = wireframe.heightM * 0.5f

            val maxSpan = max(max(wireframe.widthM, wireframe.lengthM), wireframe.heightM).coerceAtLeast(2.2f)
            val baseScale = (minOf(w, h) * 0.68f / maxSpan) * zoom.coerceIn(0.45f, 2.6f)

            val yawRad = yawDeg * (PI / 180.0).toFloat()
            val pitchRad = pitchDeg * (PI / 180.0).toFloat()
            val cosY = cos(yawRad)
            val sinY = sin(yawRad)
            val cosP = cos(pitchRad)
            val sinP = sin(pitchRad)

            fun project(px: Float, py: Float, pz: Float): ProjectedPoint {
                val dx = px - cx
                val dy = py - cy
                val dz = pz - cz
                // Orbit around vertical Z axis cleanly: map room (x, y, z) -> screen cam (x1, y1, z1)
                val rx = dx * cosY - dy * sinY
                val ry = dx * sinY + dy * cosY
                val rz = dz
                val camY = rz * cosP - ry * sinP
                val camDepth = rz * sinP + ry * cosP
                val persp = 1f / (1f + (-camDepth / (maxSpan * 2.5f)).coerceIn(-0.45f, 0.85f))
                return ProjectedPoint(
                    x = w * 0.5f + rx * baseScale * persp,
                    y = h * 0.54f - camY * baseScale * persp,
                    depth = camDepth,
                )
            }

            // 1. Subtle 0.5 m floor reference grid inside room bounding box
            val minX = floorVerts.minOfOrNull { it.x } ?: 0f
            val maxX = floorVerts.maxOfOrNull { it.x } ?: wireframe.widthM
            val minY = floorVerts.minOfOrNull { it.y } ?: 0f
            val maxY = floorVerts.maxOfOrNull { it.y } ?: wireframe.lengthM
            var gx = minX
            while (gx <= maxX + 0.05f) {
                val p0 = project(gx, minY, 0f)
                val p1 = project(gx, maxY, 0f)
                drawLine(ZincBorder.copy(alpha = 0.45f), Offset(p0.x, p0.y), Offset(p1.x, p1.y), strokeWidth = 1f)
                gx += 0.5f
            }
            var gy = minY
            while (gy <= maxY + 0.05f) {
                val p0 = project(minX, gy, 0f)
                val p1 = project(maxX, gy, 0f)
                drawLine(ZincBorder.copy(alpha = 0.45f), Offset(p0.x, p0.y), Offset(p1.x, p1.y), strokeWidth = 1f)
                gy += 0.5f
            }

            // 2. Floor polygon fill + wireframe, Ceiling wireframe, and Vertical corner pillars
            if (floorVerts.size >= 3) {
                val floorProj = floorVerts.map { project(it.x, it.y, 0f) }
                val ceilProj = floorVerts.map { project(it.x, it.y, wireframe.ceilingZ) }

                val floorPath = Path().apply {
                    moveTo(floorProj[0].x, floorProj[0].y)
                    for (i in 1 until floorProj.size) lineTo(floorProj[i].x, floorProj[i].y)
                    close()
                }
                drawPath(floorPath, color = EmeraldAccent.copy(alpha = 0.08f))

                for (i in floorVerts.indices) {
                    val j = (i + 1) % floorVerts.size
                    // Vertical pillar
                    drawLine(
                        color = ZincTextTertiary.copy(alpha = 0.7f),
                        start = Offset(floorProj[i].x, floorProj[i].y),
                        end = Offset(ceilProj[i].x, ceilProj[i].y),
                        strokeWidth = 1.6f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 5f)),
                    )
                    // Floor edge
                    drawLine(
                        color = EmeraldAccent,
                        start = Offset(floorProj[i].x, floorProj[i].y),
                        end = Offset(floorProj[j].x, floorProj[j].y),
                        strokeWidth = 2.4f,
                        cap = StrokeCap.Round,
                    )
                    // Ceiling edge
                    drawLine(
                        color = CyanAccent,
                        start = Offset(ceilProj[i].x, ceilProj[i].y),
                        end = Offset(ceilProj[j].x, ceilProj[j].y),
                        strokeWidth = 2.2f,
                        cap = StrokeCap.Round,
                    )

                    // Wall length dimension label along each floor edge
                    val va = floorVerts[i]
                    val vb = floorVerts[j]
                    val edgeLenM = sqrt((vb.x - va.x) * (vb.x - va.x) + (vb.y - va.y) * (vb.y - va.y))
                    val midX = (floorProj[i].x + floorProj[j].x) * 0.5f
                    val midY = (floorProj[i].y + floorProj[j].y) * 0.5f
                    val edgeLabel = String.format(Locale.US, "W%d %.2fm", i + 1, edgeLenM)
                    val measured = textMeasurer.measure(edgeLabel, subTextStyle)
                    drawText(
                        textMeasurer = textMeasurer,
                        text = edgeLabel,
                        style = subTextStyle,
                        topLeft = Offset(
                            (midX - measured.size.width * 0.5f).coerceIn(4f, w - measured.size.width - 4f),
                            (midY + 4f).coerceIn(4f, h - measured.size.height - 4f),
                        ),
                    )
                }

                // Height callout along first corner pillar
                val f0 = floorProj[0]
                val c0 = ceilProj[0]
                val hLabel = String.format(Locale.US, "H %.2fm", wireframe.heightM)
                val hMeasured = textMeasurer.measure(hLabel, dimTextStyle.copy(color = CyanAccent))
                drawText(
                    textMeasurer = textMeasurer,
                    text = hLabel,
                    style = dimTextStyle.copy(color = CyanAccent),
                    topLeft = Offset(
                        ((f0.x + c0.x) * 0.5f + 6f).coerceIn(4f, w - hMeasured.size.width - 4f),
                        ((f0.y + c0.y) * 0.5f).coerceIn(4f, h - hMeasured.size.height - 4f),
                    ),
                )
            }

            // 3. Spot Map anchors on floor plane (if present)
            spotMap?.anchors?.forEach { anchor ->
                val clamped = project(
                    anchor.xM.coerceIn(minX, maxX),
                    anchor.yM.coerceIn(minY, maxY),
                    0.04f,
                )
                drawCircle(
                    color = CyanAccent.copy(alpha = 0.55f),
                    radius = 4f,
                    center = Offset(clamped.x, clamped.y),
                )
            }

            // 4. Walked trajectory breadcrumbs inside room
            if (wireframe.trajectory.size >= 2) {
                val trajMinX = wireframe.trajectory.minOf { it.x }
                val trajMinY = wireframe.trajectory.minOf { it.y }
                val offsetX = (minX + maxX) * 0.5f - (trajMinX + wireframe.trajectory.maxOf { it.x }) * 0.5f
                val offsetY = (minY + maxY) * 0.5f - (trajMinY + wireframe.trajectory.maxOf { it.y }) * 0.5f

                val path = Path()
                wireframe.trajectory.forEachIndexed { idx, pt ->
                    val proj = project(pt.x + offsetX, pt.y + offsetY, wireframe.uPdpFloorM.coerceIn(0.4f, 1.3f))
                    if (idx == 0) path.moveTo(proj.x, proj.y) else path.lineTo(proj.x, proj.y)
                }
                drawPath(
                    path = path,
                    color = AmberAccent,
                    style = Stroke(width = 2.6f, cap = StrokeCap.Round),
                )

                val curPt = wireframe.trajectory.last()
                val curProj = project(curPt.x + offsetX, curPt.y + offsetY, wireframe.uPdpFloorM.coerceIn(0.4f, 1.3f))
                drawCircle(color = AmberAccent, radius = 6.5f, center = Offset(curProj.x, curProj.y))
                drawCircle(
                    color = AmberAccent.copy(alpha = 0.30f),
                    radius = 15f,
                    center = Offset(curProj.x, curProj.y),
                )
            }

            // 5. ELF Localisation predicted pose & uncertainty radius on floor
            localisation?.let { est ->
                val lx = est.estimatedXM.coerceIn(minX, maxX)
                val ly = est.estimatedYM.coerceIn(minY, maxY)
                val estProj = project(lx, ly, 0.1f)
                val radPx = (est.uncertaintyRadiusM * baseScale * 0.55f).coerceIn(10f, 70f)
                drawCircle(
                    color = RoseAlert.copy(alpha = 0.20f),
                    radius = radPx,
                    center = Offset(estProj.x, estProj.y),
                )
                drawCircle(
                    color = RoseAlert,
                    radius = radPx,
                    center = Offset(estProj.x, estProj.y),
                    style = Stroke(width = 1.8f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 4f))),
                )
                drawCircle(color = RoseAlert, radius = 6.5f, center = Offset(estProj.x, estProj.y))
                val locTag = String.format(
                    Locale.US,
                    "ELF (%.2f, %.2f)m",
                    est.estimatedXM,
                    est.estimatedYM,
                )
                val locMeas = textMeasurer.measure(locTag, dimTextStyle.copy(color = RoseAlert))
                drawText(
                    textMeasurer = textMeasurer,
                    text = locTag,
                    style = dimTextStyle.copy(color = RoseAlert),
                    topLeft = Offset(
                        (estProj.x + 8f).coerceIn(4f, w - locMeas.size.width - 4f),
                        (estProj.y - locMeas.size.height - 4f).coerceIn(4f, h - locMeas.size.height - 4f),
                    ),
                )
            }

            // 6. Summary corner overlay inside canvas
            val summary = String.format(
                Locale.US,
                "W %.2fm × L %.2fm × H %.2fm  |  HDG %03d°",
                wireframe.widthM,
                wireframe.lengthM,
                wireframe.heightM,
                imuPose.wrappedHeadingDeg.toInt(),
            )
            drawText(
                textMeasurer = textMeasurer,
                text = summary,
                style = dimTextStyle,
                topLeft = Offset(12f, 10f),
            )
        }
    }
}

@Composable
fun UnifiedPdpCanvas(
    unifiedPdp: FloatArray,
    floorDistM: Float,
    ceilingDistM: Float,
    modifier: Modifier = Modifier,
) {
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = TextStyle(
        color = ZincTextSecondary,
        fontSize = 10.sp,
        fontFamily = FontFamily.Monospace,
    )

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(132.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(ZincCanvas)
            .border(1.dp, ZincBorder, RoundedCornerShape(10.dp)),
    ) {
        val leftPad = 12f
        val rightPad = 12f
        val topPad = 24f
        val bottomPad = 20f
        val plotW = (size.width - leftPad - rightPad).coerceAtLeast(1f)
        val plotH = (size.height - topPad - bottomPad).coerceAtLeast(1f)

        // Distance grid lines (1m, 2m, 3m, 4m)
        for (m in 1..4) {
            val frac = ((m.toFloat() - RoomWireframeBuilder.PDP_MIN_M) /
                (RoomWireframeBuilder.PDP_MAX_M - RoomWireframeBuilder.PDP_MIN_M)).coerceIn(0f, 1f)
            val x = leftPad + frac * plotW
            drawLine(ZincBorder, Offset(x, topPad), Offset(x, topPad + plotH), strokeWidth = 1f)
            drawText(
                textMeasurer = textMeasurer,
                text = "${m}m",
                style = labelStyle,
                topLeft = Offset((x - 10f).coerceIn(4f, size.width - 28f), size.height - 16f),
            )
        }

        // u-PDP waveform
        if (unifiedPdp.isNotEmpty()) {
            val linePath = Path()
            val fillPath = Path()
            fillPath.moveTo(leftPad, topPad + plotH)
            for (i in unifiedPdp.indices) {
                val x = leftPad + (i.toFloat() / (unifiedPdp.size - 1).coerceAtLeast(1)) * plotW
                val y = topPad + plotH * (1f - unifiedPdp[i].coerceIn(0f, 1f))
                if (i == 0) linePath.moveTo(x, y) else linePath.lineTo(x, y)
                fillPath.lineTo(x, y)
            }
            fillPath.lineTo(leftPad + plotW, topPad + plotH)
            fillPath.close()
            drawPath(fillPath, color = CyanAccent.copy(alpha = 0.16f))
            drawPath(linePath, color = CyanAccent, style = Stroke(width = 2.2f))
        }

        // Floor & Ceiling isolated vertical markers
        fun drawMarker(distM: Float, label: String, color: Color) {
            val frac = ((distM - RoomWireframeBuilder.PDP_MIN_M) /
                (RoomWireframeBuilder.PDP_MAX_M - RoomWireframeBuilder.PDP_MIN_M)).coerceIn(0f, 1f)
            val x = leftPad + frac * plotW
            drawLine(
                color = color,
                start = Offset(x, topPad - 4f),
                end = Offset(x, topPad + plotH),
                strokeWidth = 2f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 4f)),
            )
            val t = "$label ${String.format(Locale.US, "%.2f", distM)}m"
            val m = textMeasurer.measure(t, labelStyle.copy(color = color))
            drawText(
                textMeasurer = textMeasurer,
                text = t,
                style = labelStyle.copy(color = color),
                topLeft = Offset((x - m.size.width * 0.5f).coerceIn(6f, size.width - m.size.width - 6f), 4f),
            )
        }

        drawMarker(floorDistM, "FLR", EmeraldAccent)
        drawMarker(ceilingDistM, "CLG", AmberAccent)
    }
}
