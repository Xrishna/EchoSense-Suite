package com.echosense.suite.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.hardware.camera2.CaptureRequest
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Range
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class NormalizedRoi(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0.01f)
    val height: Float get() = (bottom - top).coerceAtLeast(0.01f)
}

data class VisionFrameTelemetry(
    val active: Boolean = false,
    val modelReady: Boolean = false,
    val usingGpuDelegate: Boolean = false,
    val handDetected: Boolean = false,
    val isOpenPalm: Boolean = false,
    val isPinching: Boolean = false,
    val isFist: Boolean = false,
    val isSteadyPalmHold: Boolean = false,
    val palmX: Float = 0.5f,
    val palmY: Float = 0.5f,
    val palmScale: Float = 0.2f,
    val visionSwipeLeft: Boolean = false,
    val visionSwipeRight: Boolean = false,
    val roiBox: NormalizedRoi? = null,
    val landmarks: List<Pair<Float, Float>> = emptyList(),
    val fullWidth: Int = 320,
    val fullHeight: Int = 240,
    val cropWidth: Int = 320,
    val cropHeight: Int = 240,
    val inferenceMs: Float = 0f,
    val fps: Float = 0f,
    val statusNote: String = "Standby",
)

data class HandPoseAnalysis(
    val palmX: Float,
    val palmY: Float,
    val palmScale: Float,
    val isOpenPalm: Boolean,
    val isPinching: Boolean,
    val isFist: Boolean,
    val roiSuggestion: NormalizedRoi,
)

object HandLandmarkGeometry {
    private val PALM_ANCHOR_INDICES = intArrayOf(0, 5, 9, 13, 17)
    private val FINGER_PAIRS = arrayOf(
        8 to 6,   // Index tip / PIP
        12 to 10, // Middle tip / PIP
        16 to 14, // Ring tip / PIP
        20 to 18, // Pinky tip / PIP
    )

    fun analyze(points: List<Pair<Float, Float>>): HandPoseAnalysis? {
        if (points.size < 21) return null

        var sumX = 0f
        var sumY = 0f
        var minX = 1f
        var minY = 1f
        var maxX = 0f
        var maxY = 0f
        for (p in points) {
            minX = min(minX, p.first)
            minY = min(minY, p.second)
            maxX = max(maxX, p.first)
            maxY = max(maxY, p.second)
        }
        for (idx in PALM_ANCHOR_INDICES) {
            sumX += points[idx].first
            sumY += points[idx].second
        }
        val palmX = (sumX / PALM_ANCHOR_INDICES.size).coerceIn(0f, 1f)
        val palmY = (sumY / PALM_ANCHOR_INDICES.size).coerceIn(0f, 1f)

        val wrist = points[0]
        val middleMcp = points[9]
        val palmScale = hypot(middleMcp.first - wrist.first, middleMcp.second - wrist.second)
            .coerceAtLeast(0.04f)

        val thumbTip = points[4]
        val indexTip = points[8]
        val pinchRatio = hypot(thumbTip.first - indexTip.first, thumbTip.second - indexTip.second) / palmScale
        val isPinching = pinchRatio < 0.36f

        var extendedCount = 0
        for ((tipIdx, pipIdx) in FINGER_PAIRS) {
            val tipDist = hypot(points[tipIdx].first - wrist.first, points[tipIdx].second - wrist.second)
            val pipDist = hypot(points[pipIdx].first - wrist.first, points[pipIdx].second - wrist.second)
            if (tipDist > pipDist * 1.12f) {
                extendedCount++
            }
        }
        val isOpenPalm = extendedCount >= 4 && !isPinching
        val isFist = extendedCount == 0 && !isPinching

        val span = max(maxX - minX, maxY - minY)
        val halfBox = (span * 0.85f).coerceIn(0.16f, 0.42f)
        val left = (palmX - halfBox).coerceIn(0f, 1f - halfBox * 1.2f)
        val top = (palmY - halfBox).coerceIn(0f, 1f - halfBox * 1.2f)
        val right = (palmX + halfBox).coerceAtMost(1f).coerceAtLeast(left + 0.18f)
        val bottom = (palmY + halfBox).coerceAtMost(1f).coerceAtLeast(top + 0.18f)

        return HandPoseAnalysis(
            palmX = palmX,
            palmY = palmY,
            palmScale = palmScale,
            isOpenPalm = isOpenPalm,
            isPinching = isPinching,
            isFist = isFist,
            roiSuggestion = NormalizedRoi(left, top, right, bottom),
        )
    }
}

class RoiHandTracker(
    private val context: Context,
    private val modelManager: HandModelManager = HandModelManager(context),
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var cameraExecutor: ExecutorService? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var handLandmarker: HandLandmarker? = null

    private var lastRoi: NormalizedRoi? = null
    private var roiMissCount = 0
    private var lastDetectTimestampMs = 0L
    private var lastFpsTickMs = 0L
    private var frameCounter = 0
    private var currentFps = 0f

    private var prevPalmX = 0.5f
    private var prevPalmY = 0.5f
    private val motionHistory = ArrayDeque<Pair<Long, Float>>(12)
    private var lastSwipeEmittedMs = 0L

    private val _telemetry = MutableStateFlow(
        VisionFrameTelemetry(modelReady = modelManager.isModelAvailable()),
    )
    val telemetry: StateFlow<VisionFrameTelemetry> = _telemetry.asStateFlow()

    @Volatile
    private var running = false

    fun start(lifecycleOwner: LifecycleOwner) {
        if (running) return
        running = true

        val modelReady = modelManager.isModelAvailable()
        if (!modelReady) {
            _telemetry.value = VisionFrameTelemetry(
                active = true,
                modelReady = false,
                statusNote = "Missing hand_landmarker.task model",
            )
            running = false
            return
        }

        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "EchoSense-VisionROI")
        }
        cameraExecutor = executor

        executor.execute {
            initHandLandmarker()
            mainHandler.post {
                if (running) {
                    bindCamera(lifecycleOwner, executor)
                }
            }
        }
    }

    fun stop() {
        running = false
        lastRoi = null
        roiMissCount = 0
        motionHistory.clear()

        mainHandler.post {
            runCatching { cameraProvider?.unbindAll() }
            cameraProvider = null
        }

        val exec = cameraExecutor
        cameraExecutor = null
        exec?.execute {
            runCatching { handLandmarker?.close() }
            handLandmarker = null
        }
        exec?.shutdown()

        _telemetry.value = VisionFrameTelemetry(
            active = false,
            modelReady = modelManager.isModelAvailable(),
            statusNote = "Standby",
        )
    }

    private fun initHandLandmarker() {
        val modelBuffer = modelManager.loadDirectModelBuffer() ?: run {
            _telemetry.value = VisionFrameTelemetry(
                active = false,
                modelReady = false,
                statusNote = "Model read failed",
            )
            return
        }

        val gpuResult = runCatching {
            val base = BaseOptions.builder()
                .setModelAssetBuffer(modelBuffer)
                .setDelegate(Delegate.GPU)
                .build()
            val opts = HandLandmarker.HandLandmarkerOptions.builder()
                .setBaseOptions(base)
                .setRunningMode(RunningMode.VIDEO)
                .setNumHands(1)
                .setMinHandDetectionConfidence(0.55f)
                .setMinHandPresenceConfidence(0.55f)
                .setMinTrackingConfidence(0.50f)
                .build()
            HandLandmarker.createFromOptions(context, opts) to true
        }.getOrElse {
            modelBuffer.rewind()
            val baseCpu = BaseOptions.builder()
                .setModelAssetBuffer(modelBuffer)
                .setDelegate(Delegate.CPU)
                .build()
            val optsCpu = HandLandmarker.HandLandmarkerOptions.builder()
                .setBaseOptions(baseCpu)
                .setRunningMode(RunningMode.VIDEO)
                .setNumHands(1)
                .setMinHandDetectionConfidence(0.55f)
                .setMinHandPresenceConfidence(0.55f)
                .setMinTrackingConfidence(0.50f)
                .build()
            HandLandmarker.createFromOptions(context, optsCpu) to false
        }

        handLandmarker = gpuResult.first
        _telemetry.value = _telemetry.value.copy(
            active = true,
            modelReady = true,
            usingGpuDelegate = gpuResult.second,
            statusNote = if (gpuResult.second) "ROI Tracker (GPU)" else "ROI Tracker (CPU)",
        )
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun bindCamera(lifecycleOwner: LifecycleOwner, executor: ExecutorService) {
        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener(
            {
                if (!running) return@addListener
                val provider = runCatching { providerFuture.get() }.getOrNull() ?: return@addListener
                cameraProvider = provider

                val resolutionSelector = ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(320, 240),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                        ),
                    )
                    .build()

                val analysisBuilder = ImageAnalysis.Builder()
                    .setResolutionSelector(resolutionSelector)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)

                Camera2Interop.Extender(analysisBuilder).setCaptureRequestOption(
                    CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                    Range(15, 15),
                )

                val analysis = analysisBuilder.build().apply {
                    setAnalyzer(executor) { imageProxy ->
                        analyzeFrame(imageProxy)
                    }
                }

                val selector = if (provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)) {
                    CameraSelector.DEFAULT_FRONT_CAMERA
                } else {
                    CameraSelector.DEFAULT_BACK_CAMERA
                }

                runCatching {
                    provider.unbindAll()
                    provider.bindToLifecycle(lifecycleOwner, selector, analysis)
                }.onFailure { err ->
                    _telemetry.value = _telemetry.value.copy(
                        active = false,
                        statusNote = "Camera bind error: ${err.message}",
                    )
                }
            },
            ContextCompat.getMainExecutor(context),
        )
    }

    private fun analyzeFrame(imageProxy: ImageProxy) {
        try {
            val landmarker = handLandmarker ?: return
            if (!running) return

            val rawBitmap = imageProxy.toBitmap()
            val w = rawBitmap.width
            val h = rawBitmap.height

            // Orient to upright user-mirrored selfie coordinates.
            val rotation = imageProxy.imageInfo.rotationDegrees.toFloat()
            val matrix = Matrix().apply {
                if (rotation != 0f) postRotate(rotation)
                postScale(-1f, 1f)
            }
            val upright = Bitmap.createBitmap(rawBitmap, 0, 0, w, h, matrix, false)
            if (upright !== rawBitmap) {
                rawBitmap.recycle()
            }
            val fullW = upright.width
            val fullH = upright.height

            val activeRoi = lastRoi
            val (inputBitmap, cropX, cropY, cropW, cropH) = if (activeRoi != null && fullW >= 64 && fullH >= 64) {
                val maxX0 = (fullW - 64).coerceAtLeast(0)
                val maxY0 = (fullH - 64).coerceAtLeast(0)
                val x0 = (activeRoi.left * fullW).roundToInt().coerceIn(0, maxX0)
                val y0 = (activeRoi.top * fullH).roundToInt().coerceIn(0, maxY0)
                val cw = (activeRoi.width * fullW).roundToInt().coerceIn(64, fullW - x0)
                val ch = (activeRoi.height * fullH).roundToInt().coerceIn(64, fullH - y0)
                val cropped = Bitmap.createBitmap(upright, x0, y0, cw, ch)
                CroppedFrame(cropped, x0, y0, cw, ch)
            } else {
                CroppedFrame(upright, 0, 0, fullW, fullH)
            }

            val tsMs = max(SystemClock.uptimeMillis(), lastDetectTimestampMs + 1L)
            lastDetectTimestampMs = tsMs

            val t0 = SystemClock.elapsedRealtimeNanos()
            val mpImage = BitmapImageBuilder(inputBitmap).build()
            val result = landmarker.detectForVideo(mpImage, tsMs)
            val inferMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f

            if (inputBitmap !== upright) {
                inputBitmap.recycle()
            }
            upright.recycle()

            frameCounter++
            if (lastFpsTickMs == 0L) lastFpsTickMs = tsMs
            val fpsElapsed = tsMs - lastFpsTickMs
            if (fpsElapsed >= 500L) {
                currentFps = frameCounter * 1000f / fpsElapsed
                frameCounter = 0
                lastFpsTickMs = tsMs
            }

            val rawLandmarks = result.landmarks().firstOrNull()
            if (rawLandmarks == null || rawLandmarks.size < 21) {
                if (activeRoi != null) {
                    roiMissCount++
                    if (roiMissCount >= 2) {
                        lastRoi = null
                        roiMissCount = 0
                    }
                }
                motionHistory.clear()
                _telemetry.value = _telemetry.value.copy(
                    active = true,
                    handDetected = false,
                    isOpenPalm = false,
                    isPinching = false,
                    isFist = false,
                    isSteadyPalmHold = false,
                    visionSwipeLeft = false,
                    visionSwipeRight = false,
                    roiBox = lastRoi,
                    landmarks = emptyList(),
                    fullWidth = fullW,
                    fullHeight = fullH,
                    cropWidth = cropW,
                    cropHeight = cropH,
                    inferenceMs = inferMs,
                    fps = currentFps,
                )
                return
            }

            roiMissCount = 0
            // Map ROI landmarks back to normalized [0, 1] full-frame space.
            val fullPoints = rawLandmarks.map { lm ->
                val fx = ((cropX + lm.x() * cropW) / fullW.toFloat()).coerceIn(0f, 1f)
                val fy = ((cropY + lm.y() * cropH) / fullH.toFloat()).coerceIn(0f, 1f)
                fx to fy
            }

            val pose = HandLandmarkGeometry.analyze(fullPoints) ?: return
            lastRoi = smoothRoi(lastRoi, pose.roiSuggestion)

            val steadyHold = hypot(pose.palmX - prevPalmX, pose.palmY - prevPalmY) < 0.036f
            prevPalmX = pose.palmX
            prevPalmY = pose.palmY

            // Detect directional horizontal swipe when hand is open/moving (not pinching).
            var swipeLeft = false
            var swipeRight = false
            if (!pose.isPinching) {
                motionHistory.addLast(tsMs to pose.palmX)
                while (motionHistory.isNotEmpty() && (tsMs - motionHistory.first().first) > 360L) {
                    motionHistory.removeFirst()
                }
                val oldest = motionHistory.firstOrNull()
                if (oldest != null && (tsMs - oldest.first) >= 110L && (tsMs - lastSwipeEmittedMs) > 550L) {
                    val dx = pose.palmX - oldest.second
                    if (abs(dx) > 0.24f) {
                        if (dx > 0f) swipeRight = true else swipeLeft = true
                        lastSwipeEmittedMs = tsMs
                        motionHistory.clear()
                    }
                }
            } else {
                motionHistory.clear()
            }

            _telemetry.value = _telemetry.value.copy(
                active = true,
                handDetected = true,
                isOpenPalm = pose.isOpenPalm,
                isPinching = pose.isPinching,
                isFist = pose.isFist,
                isSteadyPalmHold = steadyHold,
                palmX = pose.palmX,
                palmY = pose.palmY,
                palmScale = pose.palmScale,
                visionSwipeLeft = swipeLeft,
                visionSwipeRight = swipeRight,
                roiBox = lastRoi,
                landmarks = fullPoints,
                fullWidth = fullW,
                fullHeight = fullH,
                cropWidth = cropW,
                cropHeight = cropH,
                inferenceMs = inferMs,
                fps = currentFps,
            )
        } finally {
            imageProxy.close()
        }
    }

    private fun smoothRoi(prev: NormalizedRoi?, next: NormalizedRoi): NormalizedRoi {
        if (prev == null) return next
        val alpha = 0.45f
        fun lerp(a: Float, b: Float) = a + (b - a) * alpha
        return NormalizedRoi(
            left = lerp(prev.left, next.left),
            top = lerp(prev.top, next.top),
            right = lerp(prev.right, next.right),
            bottom = lerp(prev.bottom, next.bottom),
        )
    }

    private data class CroppedFrame(
        val bitmap: Bitmap,
        val cropX: Int,
        val cropY: Int,
        val cropW: Int,
        val cropH: Int,
    )
}
