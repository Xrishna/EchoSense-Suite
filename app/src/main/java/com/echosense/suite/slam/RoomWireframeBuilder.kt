package com.echosense.suite.slam

import com.echosense.suite.nativebridge.AcousticCoreBridge
import com.echosense.suite.nativebridge.ReflectorPeak
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class ChirpImuFrame(
    val pulseSeq: Int,
    val timestampNs: Long,
    val unwrappedHeadingDeg: Float,
    val pitchDeg: Float,
    val walkDistanceM: Float,
    val directPathSnrDb: Float,
    val pdpBins: FloatArray,
    val envelopeBins: FloatArray,
    val topReflectors: List<ReflectorPeak>,
    val wallSegmentIndex: Int,
)

data class WallSegmentSummary(
    val wallIndex: Int,
    val pulseCount: Int,
    val startHeadingDeg: Float,
    val meanHeadingDeg: Float,
    val walkedLengthM: Float,
    val medianNormalDistanceM: Float,
    val confidence: Float,
    val meanPdp: FloatArray,
)

data class Point2M(
    val x: Float,
    val y: Float,
)

data class RoomWireframe3D(
    val floorVertices: List<Point2M>,
    val floorZ: Float = 0f,
    val ceilingZ: Float,
    val widthM: Float,
    val lengthM: Float,
    val heightM: Float,
    val floorAreaM2: Float,
    val volumeM3: Float,
    val perimeterM: Float,
    val loopClosureErrorM: Float,
    val isLoopClosed: Boolean,
    val wallSegments: List<WallSegmentSummary>,
    val unifiedPdp: FloatArray,
    val uPdpFloorM: Float,
    val uPdpCeilingM: Float,
    val trajectory: List<Point2M>,
)

data class CornerDetectionStatus(
    val wallCount: Int = 1,
    val totalPulses: Int = 0,
    val activeSegmentPulses: Int = 0,
    val headingDeltaInWallDeg: Float = 0f,
    val cornerJustTriggered: Boolean = false,
)

/**
 * Zero-ML 3D Room Wireframe Builder.
 * Synchronizes 200-bin PDP sweeps with IMU gyro/stride odometry, segments walked wall traces on
 * sharp corner turns (~58-125 deg), builds a pose-invariant Unified PDP (u-PDP) to isolate floor,
 * ceiling, room height, and wall standoffs, and closes the 3D polyhedron loop.
 */
class RoomWireframeBuilder {
    companion object {
        const val PDP_BINS = AcousticCoreBridge.PDP_BINS
        const val PDP_MIN_M = 0.25f
        const val PDP_MAX_M = 4.0f
        const val CORNER_TURN_THRESHOLD_DEG = 56f
        const val MIN_PULSES_PER_WALL = 5
        const val MIN_SETTLED_RATE_DEG_PER_PULSE = 4.0f
        private const val DEG_TO_RAD = (PI / 180.0).toFloat()

        fun binToDistanceM(bin: Int): Float =
            PDP_MIN_M + ((bin + 0.5f) / PDP_BINS.toFloat()) * (PDP_MAX_M - PDP_MIN_M)

        fun distanceMToBin(distanceM: Float): Int {
            val frac = ((distanceM - PDP_MIN_M) / (PDP_MAX_M - PDP_MIN_M)).coerceIn(0f, 0.9999f)
            return (frac * PDP_BINS).toInt().coerceIn(0, PDP_BINS - 1)
        }
    }

    private val frames = mutableListOf<ChirpImuFrame>()
    private val segmentBreakPulseIndices = mutableListOf(0)
    private val trajectory = mutableListOf(Point2M(0f, 0f))

    private var activeSegmentAnchorHeadingDeg = 0f
    private var prevHeadingDeg = 0f
    private var prevWalkM = 0f
    private var settledPulses = 0
    private var turningActive = false

    fun reset(initialHeadingDeg: Float = 0f, initialWalkM: Float = 0f) {
        frames.clear()
        segmentBreakPulseIndices.clear()
        segmentBreakPulseIndices.add(0)
        trajectory.clear()
        trajectory.add(Point2M(0f, 0f))
        activeSegmentAnchorHeadingDeg = initialHeadingDeg
        prevHeadingDeg = initialHeadingDeg
        prevWalkM = initialWalkM
        settledPulses = 0
        turningActive = false
    }

    fun pushPulse(
        pulseSeq: Int,
        timestampNs: Long,
        unwrappedHeadingDeg: Float,
        pitchDeg: Float,
        walkDistanceM: Float,
        directPathSnrDb: Float,
        pdpBins: FloatArray,
        envelopeBins: FloatArray,
        topReflectors: List<ReflectorPeak>,
    ): CornerDetectionStatus {
        val pulseIdx = frames.size
        if (pulseIdx == 0) {
            activeSegmentAnchorHeadingDeg = unwrappedHeadingDeg
            prevHeadingDeg = unwrappedHeadingDeg
            prevWalkM = walkDistanceM
        }

        val ds = (walkDistanceM - prevWalkM).coerceIn(0f, 1.5f)
        val rad = unwrappedHeadingDeg * DEG_TO_RAD
        val lastPos = trajectory.last()
        trajectory.add(Point2M(lastPos.x + ds * cos(rad), lastPos.y + ds * sin(rad)))
        prevWalkM = walkDistanceM

        val deltaStepDeg = abs(unwrappedHeadingDeg - prevHeadingDeg)
        prevHeadingDeg = unwrappedHeadingDeg
        val currentStart = segmentBreakPulseIndices.last()
        val activePulses = pulseIdx - currentStart

        val headingDeltaFromAnchor = unwrappedHeadingDeg - activeSegmentAnchorHeadingDeg
        if (abs(headingDeltaFromAnchor) >= CORNER_TURN_THRESHOLD_DEG) {
            turningActive = true
        }
        settledPulses = if (deltaStepDeg <= MIN_SETTLED_RATE_DEG_PER_PULSE) {
            settledPulses + 1
        } else {
            0
        }

        var cornerTriggered = false
        if (turningActive && activePulses >= MIN_PULSES_PER_WALL && settledPulses >= 3) {
            val breakIdx = max(currentStart + 3, pulseIdx - (settledPulses - 1))
            segmentBreakPulseIndices.add(breakIdx)
            val newWallIdx = segmentBreakPulseIndices.size - 1
            for (k in breakIdx until frames.size) {
                frames[k] = frames[k].copy(wallSegmentIndex = newWallIdx)
            }
            activeSegmentAnchorHeadingDeg = unwrappedHeadingDeg
            turningActive = false
            settledPulses = 0
            cornerTriggered = true
        }

        val wallIdx = segmentBreakPulseIndices.size - 1
        frames.add(
            ChirpImuFrame(
                pulseSeq = pulseSeq,
                timestampNs = timestampNs,
                unwrappedHeadingDeg = unwrappedHeadingDeg,
                pitchDeg = pitchDeg,
                walkDistanceM = walkDistanceM,
                directPathSnrDb = directPathSnrDb,
                pdpBins = pdpBins.copyOf(),
                envelopeBins = envelopeBins.copyOf(),
                topReflectors = topReflectors,
                wallSegmentIndex = wallIdx,
            ),
        )

        return CornerDetectionStatus(
            wallCount = segmentBreakPulseIndices.size,
            totalPulses = frames.size,
            activeSegmentPulses = frames.size - segmentBreakPulseIndices.last(),
            headingDeltaInWallDeg = unwrappedHeadingDeg - activeSegmentAnchorHeadingDeg,
            cornerJustTriggered = cornerTriggered,
        )
    }

    fun markCornerManual(): CornerDetectionStatus {
        val currentIdx = frames.size
        val lastBreak = segmentBreakPulseIndices.last()
        if (currentIdx - lastBreak >= 3) {
            segmentBreakPulseIndices.add(currentIdx)
            activeSegmentAnchorHeadingDeg = frames.lastOrNull()?.unwrappedHeadingDeg ?: prevHeadingDeg
            turningActive = false
            settledPulses = 0
        }
        return CornerDetectionStatus(
            wallCount = segmentBreakPulseIndices.size,
            totalPulses = frames.size,
            activeSegmentPulses = frames.size - segmentBreakPulseIndices.last(),
            headingDeltaInWallDeg = 0f,
            cornerJustTriggered = true,
        )
    }

    fun allFrames(): List<ChirpImuFrame> = frames.toList()

    fun latestTrajectoryPoint(): Point2M = trajectory.lastOrNull() ?: Point2M(0f, 0f)

    fun buildWireframe(manualCeilingHeightM: Float? = null): RoomWireframe3D {
        if (frames.isEmpty()) {
            return RoomWireframe3D(
                floorVertices = listOf(
                    Point2M(0f, 0f),
                    Point2M(3.8f, 0f),
                    Point2M(3.8f, 3.0f),
                    Point2M(0f, 3.0f),
                ),
                ceilingZ = manualCeilingHeightM ?: 2.65f,
                widthM = 3.8f,
                lengthM = 3.0f,
                heightM = manualCeilingHeightM ?: 2.65f,
                floorAreaM2 = 11.4f,
                volumeM3 = 11.4f * (manualCeilingHeightM ?: 2.65f),
                perimeterM = 13.6f,
                loopClosureErrorM = 0f,
                isLoopClosed = false,
                wallSegments = emptyList(),
                unifiedPdp = FloatArray(PDP_BINS),
                uPdpFloorM = 0.95f,
                uPdpCeilingM = 1.70f,
                trajectory = emptyList(),
            )
        }

        val rawSegments = buildRawWallSegments()
        val (unifiedPdp, floorDistM, ceilDistM) = computeUnifiedPdp(rawSegments)
        val resolvedHeight = (manualCeilingHeightM ?: (floorDistM + ceilDistM)).coerceIn(2.0f, 4.4f)

        // Exclude stationary/persistent floor & ceiling bins when finding each wall's side standoff.
        val floorBin = distanceMToBin(floorDistM)
        val ceilBin = distanceMToBin(ceilDistM)
        val segments = rawSegments.map { seg ->
            val normalDist = estimateWallNormalDistance(seg, floorBin, ceilBin)
            seg.copy(medianNormalDistanceM = normalDist)
        }

        val (closedFloor, closureErrM) = reconstructClosedLoopVertices(segments)
        val bounds = computeExtents(closedFloor)
        val area = abs(signedPolygonArea(closedFloor))
        val perimeter = computePerimeter(closedFloor)

        return RoomWireframe3D(
            floorVertices = closedFloor,
            floorZ = 0f,
            ceilingZ = resolvedHeight,
            widthM = bounds.first,
            lengthM = bounds.second,
            heightM = resolvedHeight,
            floorAreaM2 = area,
            volumeM3 = area * resolvedHeight,
            perimeterM = perimeter,
            loopClosureErrorM = closureErrM,
            isLoopClosed = segments.size >= 3,
            wallSegments = segments,
            unifiedPdp = unifiedPdp,
            uPdpFloorM = floorDistM,
            uPdpCeilingM = ceilDistM,
            trajectory = trajectory.toList(),
        )
    }

    private fun buildRawWallSegments(): List<WallSegmentSummary> {
        val breaks = segmentBreakPulseIndices + frames.size
        val segments = mutableListOf<WallSegmentSummary>()
        for (i in 0 until breaks.size - 1) {
            val start = breaks[i]
            val end = breaks[i + 1]
            if (end <= start) continue
            val slice = frames.subList(start, end)
            val sortedHeadings = slice.map { it.unwrappedHeadingDeg }.sorted()
            val medianHeading = sortedHeadings[sortedHeadings.size / 2]
            val steadyFrames = slice.filter {
                abs(it.unwrappedHeadingDeg - medianHeading) <= 15f
            }.ifEmpty { slice }

            val meanPdp = FloatArray(PDP_BINS)
            var snrSum = 0f
            for (f in steadyFrames) {
                snrSum += f.directPathSnrDb
                for (b in 0 until PDP_BINS) {
                    meanPdp[b] += f.pdpBins.getOrElse(b) { 0f }
                }
            }
            val invCount = 1f / steadyFrames.size.toFloat()
            for (b in 0 until PDP_BINS) {
                meanPdp[b] *= invCount
            }

            val unwrappedMean = unwrapClusterHeading(steadyFrames)
            val baseWalkM = if (start > 0) frames[start - 1].walkDistanceM else 0f
            val walkedLen = (slice.last().walkDistanceM - baseWalkM).coerceAtLeast(0f)
            val meanSnr = snrSum * invCount
            val conf = (meanSnr / 24f).coerceIn(0.2f, 1.0f)

            segments.add(
                WallSegmentSummary(
                    wallIndex = segments.size,
                    pulseCount = slice.size,
                    startHeadingDeg = steadyFrames.first().unwrappedHeadingDeg,
                    meanHeadingDeg = unwrappedMean,
                    walkedLengthM = walkedLen,
                    medianNormalDistanceM = 1.0f,
                    confidence = conf,
                    meanPdp = meanPdp,
                ),
            )
        }
        return segments
    }

    private fun unwrapClusterHeading(slice: List<ChirpImuFrame>): Float {
        if (slice.isEmpty()) return 0f
        var sum = 0f
        for (f in slice) sum += f.unwrappedHeadingDeg
        return sum / slice.size.toFloat()
    }

    /**
     * Builds the Unified PDP (u-PDP): bins persisting across multiple walked walls correspond
     * to pose-invariant boundaries (floor clearance & ceiling clearance), separating them cleanly
     * from wall reflections that shift as the listener turns around corners.
     */
    private fun computeUnifiedPdp(segments: List<WallSegmentSummary>): Triple<FloatArray, Float, Float> {
        val uPdp = FloatArray(PDP_BINS)
        if (segments.isEmpty()) return Triple(uPdp, 0.95f, 1.70f)

        val globalMean = FloatArray(PDP_BINS)
        val pitchWeightedFloor = FloatArray(PDP_BINS)
        for (f in frames) {
            val absPitch = abs(f.pitchDeg)
            val verticalWeight = if (absPitch in 0f..35f) 1.35f else 1.0f
            for (b in 0 until PDP_BINS) {
                val v = f.pdpBins.getOrElse(b) { 0f }
                globalMean[b] += v
                pitchWeightedFloor[b] += v * verticalWeight
            }
        }
        val invFrames = 1f / frames.size.coerceAtLeast(1).toFloat()
        for (b in 0 until PDP_BINS) {
            globalMean[b] *= invFrames
            pitchWeightedFloor[b] *= invFrames
        }

        val wallCount = segments.size.toFloat()
        var maxU = 1e-5f
        for (b in 0 until PDP_BINS) {
            var presentWalls = 0
            for (seg in segments) {
                val lo = max(0, b - 3)
                val hi = min(PDP_BINS - 1, b + 3)
                var peakInNeighborhood = 0f
                for (k in lo..hi) {
                    if (seg.meanPdp[k] > peakInNeighborhood) peakInNeighborhood = seg.meanPdp[k]
                }
                if (peakInNeighborhood >= 0.14f) {
                    presentWalls += 1
                }
            }
            val persistence = presentWalls.toFloat() / wallCount
            val score = pitchWeightedFloor[b] * (0.25f + 0.75f * persistence * persistence)
            uPdp[b] = score
            if (score > maxU) maxU = score
        }

        val invMax = 1f / maxU
        for (b in 0 until PDP_BINS) {
            uPdp[b] = (uPdp[b] * invMax).coerceIn(0f, 1f)
        }

        // Handheld chest/waist floor clearance typically lies in 0.85..1.35 m; widen to 0.45 m if empty.
        val primaryFloorStart = distanceMToBin(0.85f)
        val floorBinEnd = distanceMToBin(1.35f)
        var bestFloorBin = distanceMToBin(1.00f)
        var bestFloorScore = 0.08f
        for (b in primaryFloorStart..floorBinEnd) {
            if (uPdp[b] > bestFloorScore) {
                bestFloorScore = uPdp[b]
                bestFloorBin = b
            }
        }
        if (bestFloorScore <= 0.08f) {
            val fallbackStart = distanceMToBin(0.45f)
            for (b in fallbackStart until primaryFloorStart) {
                if (uPdp[b] > bestFloorScore) {
                    bestFloorScore = uPdp[b]
                    bestFloorBin = b
                }
            }
        }
        val floorM = if (bestFloorScore > 0.08f) binToDistanceM(bestFloorBin) else 1.00f

        val ceilStart = distanceMToBin(max(1.35f, floorM + 0.50f))
        val ceilEnd = distanceMToBin(3.50f)
        var bestCeilBin = distanceMToBin(1.65f)
        var bestCeilScore = 0.06f
        for (b in ceilStart..ceilEnd) {
            if (uPdp[b] > bestCeilScore) {
                bestCeilScore = uPdp[b]
                bestCeilBin = b
            }
        }
        val ceilM = if (bestCeilScore > 0.06f) binToDistanceM(bestCeilBin) else 1.65f

        return Triple(uPdp, floorM, ceilM)
    }

    private fun estimateWallNormalDistance(
        seg: WallSegmentSummary,
        floorBin: Int,
        ceilBin: Int,
    ): Float {
        var bestBin = -1
        var bestAmp = 0.10f
        for (b in 0 until PDP_BINS) {
            if (abs(b - floorBin) <= 2 || abs(b - ceilBin) <= 2) continue
            val amp = seg.meanPdp[b]
            if (amp > bestAmp) {
                bestAmp = amp
                bestBin = b
            }
        }
        return if (bestBin >= 0) binToDistanceM(bestBin) else 1.0f
    }

    private fun reconstructClosedLoopVertices(
        segments: List<WallSegmentSummary>,
    ): Pair<List<Point2M>, Float> {
        if (segments.isEmpty()) {
            return listOf(Point2M(0f, 0f), Point2M(3f, 0f), Point2M(3f, 3f), Point2M(0f, 3f)) to 0f
        }

        // Determine whether user walked steps or rotated from a compact spot; fill fallback edge lengths
        // from opposing/orthogonal acoustic wall reflections if stride was tiny (<0.4 m per wall).
        val effectiveLengths = FloatArray(segments.size) { i ->
            val seg = segments[i]
            if (seg.walkedLengthM >= 0.45f) {
                seg.walkedLengthM
            } else {
                val opp = segments[(i + segments.size / 2) % segments.size]
                val adj = segments[(i + 1) % segments.size]
                max(seg.medianNormalDistanceM + opp.medianNormalDistanceM, adj.medianNormalDistanceM * 2f)
                    .coerceIn(1.8f, 6.5f)
            }
        }

        val rawVertices = mutableListOf(Point2M(0f, 0f))
        for (i in segments.indices) {
            val prev = rawVertices.last()
            val len = effectiveLengths[i]
            val angle = segments[i].meanHeadingDeg * DEG_TO_RAD
            rawVertices.add(Point2M(prev.x + len * cos(angle), prev.y + len * sin(angle)))
        }

        if (segments.size < 3) {
            val first = rawVertices.first()
            val second = rawVertices[1]
            val dx = second.x - first.x
            val dy = second.y - first.y
            val len = sqrt(dx * dx + dy * dy).coerceAtLeast(2.2f)
            val ux = dx / len
            val uy = dy / len
            val nx = -uy
            val ny = ux
            val depth = max(segments.maxOf { it.medianNormalDistanceM } * 2f, 2.6f)
            return listOf(
                first,
                Point2M(first.x + ux * len, first.y + uy * len),
                Point2M(first.x + ux * len + nx * depth, first.y + uy * len + ny * depth),
                Point2M(first.x + nx * depth, first.y + ny * depth),
            ) to 0f
        }

        val endPt = rawVertices.last()
        val closureErrX = endPt.x - rawVertices.first().x
        val closureErrY = endPt.y - rawVertices.first().y
        val closureErrM = sqrt(closureErrX * closureErrX + closureErrY * closureErrY)

        val n = segments.size
        val closedInner = mutableListOf<Point2M>()
        for (k in 0 until n) {
            val frac = k.toFloat() / n.toFloat()
            val v = rawVertices[k]
            closedInner.add(Point2M(v.x - closureErrX * frac, v.y - closureErrY * frac))
        }

        // Offset each walked wall edge outward along its normal by measured sonar wall standoff so
        // reconstructed bounds represent the room walls rather than the inner walking path.
        val ccwSign = if (signedPolygonArea(closedInner) >= 0f) 1f else -1f
        data class OffsetLine(val px: Float, val py: Float, val dx: Float, val dy: Float)
        val offsetLines = ArrayList<OffsetLine>(n)
        for (i in 0 until n) {
            val a = closedInner[i]
            val b = closedInner[(i + 1) % n]
            val vx = b.x - a.x
            val vy = b.y - a.y
            val edgeLen = sqrt(vx * vx + vy * vy).coerceAtLeast(1e-3f)
            val ux = vx / edgeLen
            val uy = vy / edgeLen
            // Right-hand outward normal for CCW loop is (+uy, -ux); invert if CW.
            val nx = uy * ccwSign
            val ny = -ux * ccwSign
            val standoff = segments[i].medianNormalDistanceM.coerceIn(0.25f, 1.85f)
            offsetLines.add(OffsetLine(a.x + nx * standoff, a.y + ny * standoff, ux, uy))
        }

        val outerVertices = ArrayList<Point2M>(n)
        for (i in 0 until n) {
            val prevLine = offsetLines[(i - 1 + n) % n]
            val curLine = offsetLines[i]
            val det = prevLine.dx * curLine.dy - prevLine.dy * curLine.dx
            if (abs(det) > 0.22f) {
                val rx = curLine.px - prevLine.px
                val ry = curLine.py - prevLine.py
                val t = (rx * curLine.dy - ry * curLine.dx) / det
                outerVertices.add(Point2M(prevLine.px + t * prevLine.dx, prevLine.py + t * prevLine.dy))
            } else {
                outerVertices.add(curLine.px.let { Point2M(it, curLine.py) })
            }
        }

        val minX = outerVertices.minOf { it.x }
        val minY = outerVertices.minOf { it.y }
        val shifted = outerVertices.map { Point2M(it.x - minX, it.y - minY) }
        return shifted to closureErrM
    }

    private fun computeExtents(vertices: List<Point2M>): Pair<Float, Float> {
        if (vertices.isEmpty()) return 0f to 0f
        val minX = vertices.minOf { it.x }
        val maxX = vertices.maxOf { it.x }
        val minY = vertices.minOf { it.y }
        val maxY = vertices.maxOf { it.y }
        return (maxX - minX) to (maxY - minY)
    }

    private fun signedPolygonArea(vertices: List<Point2M>): Float {
        if (vertices.size < 3) return 0f
        var sum = 0f
        for (i in vertices.indices) {
            val a = vertices[i]
            val b = vertices[(i + 1) % vertices.size]
            sum += (a.x * b.y - b.x * a.y)
        }
        return 0.5f * sum
    }

    private fun computePerimeter(vertices: List<Point2M>): Float {
        if (vertices.size < 2) return 0f
        var sum = 0f
        for (i in vertices.indices) {
            val a = vertices[i]
            val b = vertices[(i + 1) % vertices.size]
            val dx = b.x - a.x
            val dy = b.y - a.y
            sum += sqrt(dx * dx + dy * dy)
        }
        return sum
    }
}

/**
 * Generates a physically grounded synthetic 4-wall room walkthrough (PDP echoes from side walls,
 * persistent floor/ceiling boundaries, corner gyro turns, and step displacement) for testing & demo.
 */
object SyntheticRoomSimulator {
    fun simulateRectangularRoomWalk(
        widthM: Float = 4.6f,
        lengthM: Float = 3.4f,
        heightM: Float = 2.75f,
        floorClearanceM: Float = 1.05f,
        wallStandoffM: Float = 0.72f,
    ): List<Triple<Int, ImuPoseState, FloatArray>> {
        val ceilingClearanceM = (heightM - floorClearanceM).coerceIn(1.3f, 3.2f)
        val walkLeg1 = (widthM - 2f * wallStandoffM).coerceAtLeast(1.2f)
        val walkLeg2 = (lengthM - 2f * wallStandoffM).coerceAtLeast(1.2f)
        val legLengths = listOf(walkLeg1, walkLeg2, walkLeg1, walkLeg2)
        val pulsesPerMeter = 10

        val out = mutableListOf<Triple<Int, ImuPoseState, FloatArray>>()
        var pulseSeq = 1
        var heading = 0f
        var totalWalk = 0f

        for ((legIdx, legLen) in legLengths.withIndex()) {
            val nPulses = (legLen * pulsesPerMeter).roundToInt().coerceAtLeast(12)
            val ds = legLen / nPulses.toFloat()
            for (p in 0 until nPulses) {
                totalWalk += ds
                val oppWallM = ((if (legIdx % 2 == 0) lengthM else widthM) - wallStandoffM).coerceIn(0.4f, 3.8f)
                val endWallM = (legLen - p * ds + wallStandoffM).coerceIn(0.4f, 3.8f)
                val pdp = synthesizePdp(
                    floorM = floorClearanceM,
                    ceilingM = ceilingClearanceM,
                    nearWallM = wallStandoffM,
                    oppWallM = oppWallM,
                    aheadWallM = endWallM,
                )
                val pose = ImuPoseState(
                    unwrappedHeadingDeg = heading,
                    wrappedHeadingDeg = ((heading % 360f) + 360f) % 360f,
                    pitchDeg = 12f,
                    yawRateDegPerSec = 0f,
                    walkDistanceM = totalWalk,
                    stepCount = (totalWalk / 0.62f).toInt(),
                    hasGyroscope = true,
                    hasAccelerometer = true,
                    latestTimestampNs = pulseSeq * 100_000_000L,
                )
                out.add(Triple(pulseSeq++, pose, pdp))
            }

            // Smooth 90-degree corner turn over 6 pulses
            if (legIdx < legLengths.size - 1) {
                for (t in 1..6) {
                    val cornerHeading = heading + (90f * t / 6f)
                    val pdp = synthesizePdp(
                        floorM = floorClearanceM,
                        ceilingM = ceilingClearanceM,
                        nearWallM = wallStandoffM,
                        oppWallM = 2.6f,
                        aheadWallM = wallStandoffM + 0.35f,
                    )
                    val pose = ImuPoseState(
                        unwrappedHeadingDeg = cornerHeading,
                        wrappedHeadingDeg = ((cornerHeading % 360f) + 360f) % 360f,
                        pitchDeg = 14f,
                        yawRateDegPerSec = 150f,
                        walkDistanceM = totalWalk,
                        stepCount = (totalWalk / 0.62f).toInt(),
                        hasGyroscope = true,
                        hasAccelerometer = true,
                        latestTimestampNs = pulseSeq * 100_000_000L,
                    )
                    out.add(Triple(pulseSeq++, pose, pdp))
                }
                heading += 90f
            }
        }
        // Final 5 settled pulses after last leg
        repeat(5) {
            val pdp = synthesizePdp(floorClearanceM, ceilingClearanceM, wallStandoffM, 2.5f, wallStandoffM)
            val pose = ImuPoseState(
                unwrappedHeadingDeg = heading,
                wrappedHeadingDeg = ((heading % 360f) + 360f) % 360f,
                pitchDeg = 12f,
                yawRateDegPerSec = 0f,
                walkDistanceM = totalWalk,
                stepCount = (totalWalk / 0.62f).toInt(),
                hasGyroscope = true,
                hasAccelerometer = true,
                latestTimestampNs = pulseSeq * 100_000_000L,
            )
            out.add(Triple(pulseSeq++, pose, pdp))
        }
        return out
    }

    private fun synthesizePdp(
        floorM: Float,
        ceilingM: Float,
        nearWallM: Float,
        oppWallM: Float,
        aheadWallM: Float,
    ): FloatArray {
        val pdp = FloatArray(RoomWireframeBuilder.PDP_BINS)
        addGaussianPeak(pdp, nearWallM, 0.90f, 0.06f)
        addGaussianPeak(pdp, floorM, 0.72f, 0.05f)
        addGaussianPeak(pdp, ceilingM, 0.56f, 0.07f)
        addGaussianPeak(pdp, oppWallM, 0.44f, 0.08f)
        addGaussianPeak(pdp, aheadWallM, 0.36f, 0.07f)
        for (i in pdp.indices) {
            if (pdp[i] < 0.15f) pdp[i] = 0f
        }
        return pdp
    }

    private fun addGaussianPeak(dst: FloatArray, centerM: Float, amp: Float, sigmaM: Float) {
        if (centerM < RoomWireframeBuilder.PDP_MIN_M || centerM > RoomWireframeBuilder.PDP_MAX_M) return
        val inv2Sig2 = 1f / (2f * sigmaM * sigmaM)
        for (b in dst.indices) {
            val d = RoomWireframeBuilder.binToDistanceM(b)
            val diff = d - centerM
            val valAdd = amp * kotlin.math.exp((-diff * diff * inv2Sig2).toDouble()).toFloat()
            dst[b] = min(1.0f, dst[b] + valAdd)
        }
    }
}
