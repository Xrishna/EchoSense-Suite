package com.echosense.suite.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.echosense.suite.MainActivity
import com.echosense.suite.data.AcousticCalibrationProfile
import com.echosense.suite.data.CalibrationRepository
import com.echosense.suite.data.GestureSettings
import com.echosense.suite.data.GestureSettingsRepository
import com.echosense.suite.gesture.ClutchPhase
import com.echosense.suite.gesture.GestureAction
import com.echosense.suite.gesture.GestureInput
import com.echosense.suite.gesture.GestureStateMachine
import com.echosense.suite.gesture.GestureStateSnapshot
import com.echosense.suite.gesture.SensorModality
import com.echosense.suite.nativebridge.AcousticCoreBridge
import com.echosense.suite.nativebridge.EngineMode
import com.echosense.suite.nativebridge.TelemetrySnapshot
import com.echosense.suite.tv.TvHubController
import com.echosense.suite.vision.HandModelManager
import com.echosense.suite.vision.RoiHandTracker
import com.echosense.suite.vision.VisionFrameTelemetry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class ForegroundSensingRole {
    IDLE,
    AIR_GESTURES,
    NIGHT_MOTION,
}

data class GestureEventLog(
    val timestampMs: Long,
    val modality: SensorModality,
    val label: String,
    val detail: String,
)

data class GestureServiceState(
    val serviceRunning: Boolean = false,
    val role: ForegroundSensingRole = ForegroundSensingRole.IDLE,
    val activeModality: SensorModality = SensorModality.STANDBY,
    val externalAudioConnected: Boolean = false,
    val displayRotation: Int = 0,
    val clutchSnapshot: GestureStateSnapshot = GestureStateSnapshot(),
    val mediaState: ActiveMediaState = ActiveMediaState(),
    val visionTelemetry: VisionFrameTelemetry = VisionFrameTelemetry(),
    val dopplerTelemetry: TelemetrySnapshot = TelemetrySnapshot(),
    val nightTelemetry: TelemetrySnapshot = TelemetrySnapshot(),
    val recentEvents: List<GestureEventLog> = emptyList(),
    val statusBanner: String = "Idle",
)

class EchoSenseForegroundService : LifecycleService() {

    companion object {
        const val ACTION_START = "com.echosense.suite.action.START_GESTURES"
        const val ACTION_STOP = "com.echosense.suite.action.STOP_GESTURES"
        const val ACTION_START_NIGHT_MOTION = "com.echosense.suite.action.START_NIGHT_MOTION"
        const val ACTION_STOP_NIGHT_MOTION = "com.echosense.suite.action.STOP_NIGHT_MOTION"
        const val EXTRA_NIGHT_USE_CW = "extra_night_use_cw"
        const val EXTRA_NIGHT_LOW_HZ = "extra_night_low_hz"
        const val EXTRA_NIGHT_HIGH_HZ = "extra_night_high_hz"
        const val ACTION_TEST_HUD = "com.echosense.suite.action.TEST_HUD"

        private const val CHANNEL_ID = "echosense_sensing_channel"
        private const val NOTIFICATION_ID = 2048

        private val _serviceState = MutableStateFlow(GestureServiceState())
        val serviceState: StateFlow<GestureServiceState> = _serviceState.asStateFlow()

        fun start(context: Context) {
            val intent = Intent(context, EchoSenseForegroundService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, EchoSenseForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        fun startNightMotionMonitor(
            context: Context,
            lowHz: Float = 18_000f,
            highHz: Float = 20_000f,
            useCwMode: Boolean = false,
        ) {
            val intent = Intent(context, EchoSenseForegroundService::class.java).apply {
                action = ACTION_START_NIGHT_MOTION
                putExtra(EXTRA_NIGHT_LOW_HZ, lowHz)
                putExtra(EXTRA_NIGHT_HIGH_HZ, highHz)
                putExtra(EXTRA_NIGHT_USE_CW, useCwMode)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stopNightMotionMonitor(context: Context) {
            val intent = Intent(context, EchoSenseForegroundService::class.java).apply {
                action = ACTION_STOP_NIGHT_MOTION
            }
            context.startService(intent)
        }

        fun previewHud(context: Context) {
            val intent = Intent(context, EchoSenseForegroundService::class.java).apply {
                action = ACTION_TEST_HUD
            }
            if (_serviceState.value.serviceRunning) {
                context.startService(intent)
            }
        }
    }

    private lateinit var audioManager: AudioManager
    private lateinit var displayManager: DisplayManager
    private lateinit var notificationManager: NotificationManager
    private lateinit var settingsRepo: GestureSettingsRepository
    private lateinit var calibrationRepo: CalibrationRepository
    private lateinit var mediaDispatcher: MediaControlDispatcher
    private lateinit var hudOverlay: FloatingHudOverlay
    private lateinit var modelManager: HandModelManager
    private lateinit var roiHandTracker: RoiHandTracker
    private lateinit var tvHubController: TvHubController

    private val stateMachine = GestureStateMachine()
    private val scratchTelemetry = FloatArray(AcousticCoreBridge.TELEMETRY_BUFFER_SIZE)
    private val modalityLock = Any()

    private var currentSettings = GestureSettings()
    private var currentCalibration = AcousticCalibrationProfile()
    @Volatile
    private var currentRole = ForegroundSensingRole.IDLE
    @Volatile
    private var currentModality = SensorModality.STANDBY
    private var loopJob: Job? = null
    private var nightMotionJob: Job? = null
    private var lastDisplayRotation = -1

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            refreshExternalAudioRouting()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            refreshExternalAudioRouting()
        }
    }

    override fun onCreate() {
        super.onCreate()
        AcousticCoreBridge.ensureInitialized(this)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        displayManager = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        settingsRepo = GestureSettingsRepository(this)
        calibrationRepo = CalibrationRepository(this)
        mediaDispatcher = MediaControlDispatcher(this)
        hudOverlay = FloatingHudOverlay(this)
        modelManager = HandModelManager(this)
        roiHandTracker = RoiHandTracker(this, modelManager)
        tvHubController = TvHubController.getInstance(this)

        ensureNotificationChannel()
        audioManager.registerAudioDeviceCallback(audioDeviceCallback, Handler(Looper.getMainLooper()))
        refreshExternalAudioRouting()

        lifecycleScope.launch {
            settingsRepo.settingsFlow.collectLatest { s ->
                currentSettings = s
                stateMachine.requireWakeClutch = s.requireWakeClutch
                evaluateModalityTransition()
            }
        }
        lifecycleScope.launch {
            calibrationRepo.profileFlow.collectLatest { profile ->
                currentCalibration = profile
                pushDopplerConfig()
            }
        }
        lifecycleScope.launch {
            MediaNotificationListener.mediaState.collectLatest { media ->
                _serviceState.update { it.copy(mediaState = media) }
                evaluateModalityTransition()
            }
        }
        lifecycleScope.launch {
            roiHandTracker.telemetry.collectLatest { vision ->
                _serviceState.update { it.copy(visionTelemetry = vision) }
            }
        }
        lifecycleScope.launch {
            tvHubController.snapshot.collectLatest {
                evaluateModalityTransition()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_STOP, ACTION_STOP_NIGHT_MOTION -> {
                shutdownSensing()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START_NIGHT_MOTION -> {
                val lowHz = intent.getFloatExtra(EXTRA_NIGHT_LOW_HZ, 18_000f)
                val highHz = intent.getFloatExtra(EXTRA_NIGHT_HIGH_HZ, 20_000f)
                val useCw = intent.getBooleanExtra(EXTRA_NIGHT_USE_CW, false)
                if (!promoteToForeground(micOnly = true)) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                startNightMotionSensing(lowHz, highHz, useCw)
            }
            ACTION_TEST_HUD -> {
                hudOverlay.show("SCRUB +0:35", "HUD Preview", ClutchPhase.SCRUBBING)
                lifecycleScope.launch {
                    delay(2200L)
                    if (stateMachine.phase == ClutchPhase.DORMANT) {
                        hudOverlay.hide()
                    }
                }
                return START_STICKY
            }
            else -> {
                if (!promoteToForeground(micOnly = false)) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                stopNightMotionLoopOnly()
                currentRole = ForegroundSensingRole.AIR_GESTURES
                _serviceState.update { it.copy(serviceRunning = true, role = ForegroundSensingRole.AIR_GESTURES) }
                startFusionLoop()
                evaluateModalityTransition()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        shutdownSensing()
        hudOverlay.destroy()
        runCatching { audioManager.unregisterAudioDeviceCallback(audioDeviceCallback) }
        super.onDestroy()
    }

    private fun promoteToForeground(micOnly: Boolean = false): Boolean {
        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val hasCam = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

        var fgType = 0
        if (hasMic) fgType = fgType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        if (!micOnly && hasCam) fgType = fgType or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA

        if (fgType == 0) {
            _serviceState.update {
                it.copy(
                    serviceRunning = false,
                    statusBanner = "Missing RECORD_AUDIO and CAMERA permissions",
                )
            }
            return false
        }

        val notification = buildNotification(
            if (micOnly) "Nighttime Motion Companion active..." else "Initializing dual-sensor air gestures...",
        )
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, fgType)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        }.getOrElse { err ->
            _serviceState.update {
                it.copy(
                    serviceRunning = false,
                    statusBanner = "Foreground start blocked: ${err.message}",
                )
            }
            false
        }
    }

    private fun stopNightMotionLoopOnly() {
        nightMotionJob?.cancel()
        nightMotionJob = null
    }

    private fun startNightMotionSensing(lowHz: Float, highHz: Float, useCw: Boolean) {
        synchronized(modalityLock) {
            loopJob?.cancel()
            loopJob = null
            nightMotionJob?.cancel()
            roiHandTracker.stop()
            hudOverlay.hide()
            stateMachine.reset()
            currentModality = SensorModality.STANDBY
            currentRole = ForegroundSensingRole.NIGHT_MOTION

            AcousticCoreBridge.configureNightMotion(
                lowHz = lowHz,
                highHz = highHz,
                useCwMode = useCw,
                sweepMs = 40f,
            )
            val rate = audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)
                ?.toIntOrNull()
                ?.coerceIn(16_000, 96_000)
                ?: 48_000
            AcousticCoreBridge.startEngine(
                mode = EngineMode.NIGHT_MOTION,
                sampleRateHz = rate,
                outputGain = currentCalibration.outputGain.coerceAtMost(0.45f),
            )
            val label = if (useCw) "20 kHz CW Night Motion" else "18–20 kHz FMCW Night Motion"
            _serviceState.update {
                it.copy(
                    serviceRunning = true,
                    role = ForegroundSensingRole.NIGHT_MOTION,
                    activeModality = SensorModality.STANDBY,
                    statusBanner = "$label running in background (no vitals)",
                )
            }
            notificationManager.notify(NOTIFICATION_ID, buildNotification(label))

            nightMotionJob = lifecycleScope.launch(Dispatchers.Default) {
                while (isActive && currentRole == ForegroundSensingRole.NIGHT_MOTION) {
                    val snap = AcousticCoreBridge.pollTelemetry(scratchTelemetry)
                    if (snap != null) {
                        _serviceState.update { it.copy(nightTelemetry = snap) }
                    }
                    delay(40L)
                }
            }
        }
    }

    private fun startFusionLoop() {
        if (loopJob?.isActive == true) return
        loopJob = lifecycleScope.launch(Dispatchers.Default) {
            var tick = 0
            while (isActive) {
                tick++
                if (tick % 10 == 0) {
                    MediaNotificationListener.refreshFromFallback(
                        audioManager = audioManager,
                        selfOutputActive = currentModality == SensorModality.DOPPLER,
                    )
                    evaluateModalityTransition()
                }
                syncDisplayRotation()

                val now = SystemClock.uptimeMillis()
                val media = MediaNotificationListener.mediaState.value
                val vision = roiHandTracker.telemetry.value

                val dopplerSnap = if (currentModality == SensorModality.DOPPLER) {
                    AcousticCoreBridge.pollTelemetry(scratchTelemetry)
                        ?: _serviceState.value.dopplerTelemetry
                } else {
                    _serviceState.value.dopplerTelemetry
                }

                val input = GestureInput(
                    timestampMs = now,
                    modality = currentModality,
                    isVideoSession = media.isVideo,
                    ringingCallOrAlarm = media.ringingCallOrAlarm,
                    dopplerEvent = dopplerSnap.dopplerEvent,
                    dopplerEventSeq = dopplerSnap.dopplerEventSeq,
                    dopplerSlidePosition = dopplerSnap.dopplerSlidePosition,
                    dopplerSlideVelocity = dopplerSnap.dopplerSlideVelocity,
                    dopplerEnergy = dopplerSnap.dopplerLeftEnergy + dopplerSnap.dopplerRightEnergy,
                    handDetected = vision.handDetected,
                    isOpenPalm = vision.isOpenPalm,
                    isPinching = vision.isPinching,
                    isFist = vision.isFist,
                    isSteadyPalmHold = vision.isSteadyPalmHold,
                    palmX = vision.palmX,
                    palmY = vision.palmY,
                    visionSwipeLeft = vision.visionSwipeLeft,
                    visionSwipeRight = vision.visionSwipeRight,
                    visionAirTap = false,
                )

                val actions = if (currentModality != SensorModality.STANDBY) {
                    stateMachine.step(input)
                } else {
                    emptyList()
                }

                val tabletopTv = tvHubController.isTabletopSessionActive()
                val newLogs = mutableListOf<GestureEventLog>()
                for (action in actions) {
                    val feedback = if (tabletopTv) {
                        tvHubController.dispatchGestureAction(action)
                    } else {
                        mediaDispatcher.execute(
                            action = action,
                            verticalMode = currentSettings.verticalControlMode,
                            accessibilityFallbackEnabled = currentSettings.accessibilityFallbackEnabled,
                        )
                    }
                    if (feedback != null) {
                        stateMachine.updateHudFeedback(feedback, if (tabletopTv) "TV HUB" else currentModality.name)
                    }
                    if (action !is GestureAction.ContinuousSeekPreview) {
                        newLogs += GestureEventLog(
                            timestampMs = System.currentTimeMillis(),
                            modality = currentModality,
                            label = feedback ?: action::class.simpleName.orEmpty(),
                            detail = if (tabletopTv) "TV Hub" else media.title,
                        )
                    }
                }

                val snap = stateMachine.snapshot(now)
                if (snap.phase == ClutchPhase.DORMANT || currentModality == SensorModality.STANDBY) {
                    hudOverlay.hide()
                } else if (snap.hudLabel.isNotBlank()) {
                    hudOverlay.show(snap.hudLabel, snap.hudDetail, snap.phase)
                }

                _serviceState.update { prev ->
                    val mergedLogs = if (newLogs.isEmpty()) {
                        prev.recentEvents
                    } else {
                        (newLogs + prev.recentEvents).take(14)
                    }
                    prev.copy(
                        clutchSnapshot = snap,
                        dopplerTelemetry = dopplerSnap,
                        mediaState = media,
                        recentEvents = mergedLogs,
                    )
                }

                delay(24L)
            }
        }
    }

    private fun refreshExternalAudioRouting() {
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val external = outputs.any { dev ->
            dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                dev.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                dev.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                dev.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }
        _serviceState.update { it.copy(externalAudioConnected = external) }
        evaluateModalityTransition()
    }

    private fun syncDisplayRotation() {
        val rot = displayManager.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: 0
        if (rot != lastDisplayRotation) {
            lastDisplayRotation = rot
            _serviceState.update { it.copy(displayRotation = rot) }
            pushDopplerConfig()
        }
    }

    private fun pushDopplerConfig() {
        val rot = if (lastDisplayRotation >= 0) lastDisplayRotation else 0
        AcousticCoreBridge.configureDoppler(
            leftHz = currentCalibration.dopplerLeftHz,
            rightHz = currentCalibration.dopplerRightHz,
            sensitivity = currentCalibration.dopplerSensitivity,
            displayRotation = rot,
        )
    }

    private fun evaluateModalityTransition() = synchronized(modalityLock) {
        if (!_serviceState.value.serviceRunning || currentRole != ForegroundSensingRole.AIR_GESTURES) {
            return@synchronized
        }

        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val hasCam = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        val modelReady = modelManager.isModelAvailable()
        val mediaActive = _serviceState.value.mediaState.isMediaOrAlertActive || tvHubController.isTabletopSessionActive()
        val externalAudio = _serviceState.value.externalAudioConnected

        val desired = when {
            currentSettings.autoSleepWhenMediaIdle && !mediaActive -> SensorModality.STANDBY
            (currentSettings.precisionPinchEnabled || externalAudio) && hasCam && modelReady ->
                SensorModality.VISION_ROI
            hasMic && AcousticCoreBridge.isAvailable() -> SensorModality.DOPPLER
            hasCam && modelReady -> SensorModality.VISION_ROI
            else -> SensorModality.STANDBY
        }

        if (desired == currentModality) return@synchronized
        currentModality = desired
        stateMachine.reset()
        hudOverlay.hide()

        when (desired) {
            SensorModality.DOPPLER -> {
                roiHandTracker.stop()
                pushDopplerConfig()
                val rate = audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)
                    ?.toIntOrNull()
                    ?.coerceIn(16_000, 96_000)
                    ?: 48_000
                AcousticCoreBridge.startEngine(
                    mode = EngineMode.DUAL_DOPPLER,
                    sampleRateHz = rate,
                    outputGain = currentCalibration.outputGain,
                )
                updateBannerAndNotification("Doppler Ultrasonic Active (18.5 / 19.8 kHz)")
            }
            SensorModality.VISION_ROI -> {
                AcousticCoreBridge.stopEngine()
                promoteToForeground()
                roiHandTracker.start(this)
                val reason = if (externalAudio) "Headset Connected" else "Precision Pinch Mode"
                updateBannerAndNotification("Vision ROI Fallback Active ($reason)")
            }
            SensorModality.STANDBY -> {
                AcousticCoreBridge.stopEngine()
                roiHandTracker.stop()
                updateBannerAndNotification("Standby · Auto-sleeping until media or call")
            }
        }

        _serviceState.update { it.copy(activeModality = desired) }
    }

    private fun updateBannerAndNotification(banner: String) {
        _serviceState.update { it.copy(statusBanner = banner) }
        notificationManager.notify(NOTIFICATION_ID, buildNotification(banner))
    }

    private fun shutdownSensing() {
        loopJob?.cancel()
        loopJob = null
        nightMotionJob?.cancel()
        nightMotionJob = null
        currentRole = ForegroundSensingRole.IDLE
        currentModality = SensorModality.STANDBY
        stateMachine.reset()
        hudOverlay.hide()
        AcousticCoreBridge.stopEngine()
        roiHandTracker.stop()
        _serviceState.update {
            it.copy(
                serviceRunning = false,
                role = ForegroundSensingRole.IDLE,
                activeModality = SensorModality.STANDBY,
                statusBanner = "Idle",
            )
        }
    }

    private fun ensureNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "EchoSense Background Sensing",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Keeps ultrasonic Doppler or Vision ROI air gesture sensing active"
        }
        notificationManager.createNotificationChannel(channel)
    }

    private fun buildNotification(statusText: String): Notification {
        val launchIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("EchoSense Air Gestures")
            .setContentText(statusText)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(pendingIntent)
            .build()
    }
}
