package com.echosense.suite.ui.gestures

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.echosense.suite.data.GestureSettings
import com.echosense.suite.data.GestureSettingsRepository
import com.echosense.suite.data.VerticalControlMode
import com.echosense.suite.service.EchoSenseForegroundService
import com.echosense.suite.service.GestureAccessibilityService
import com.echosense.suite.service.GestureServiceState
import com.echosense.suite.service.MediaNotificationListener
import com.echosense.suite.vision.HandModelManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ReadinessChecklist(
    val hasMicPermission: Boolean = false,
    val hasCameraPermission: Boolean = false,
    val hasNotificationPermission: Boolean = false,
    val hasOverlayPermission: Boolean = false,
    val notificationListenerEnabled: Boolean = false,
    val accessibilityServiceEnabled: Boolean = false,
    val handModelAvailable: Boolean = false,
)

data class AirGesturesUiState(
    val settings: GestureSettings = GestureSettings(),
    val serviceState: GestureServiceState = GestureServiceState(),
    val readiness: ReadinessChecklist = ReadinessChecklist(),
    val isDownloadingModel: Boolean = false,
    val modelDownloadProgress: Float = 0f,
    val modelDownloadError: String? = null,
)

class AirGesturesViewModel(application: Application) : AndroidViewModel(application) {

    private val settingsRepo = GestureSettingsRepository(application)
    private val modelManager = HandModelManager(application)

    private val _uiState = MutableStateFlow(AirGesturesUiState())
    val uiState: StateFlow<AirGesturesUiState> = _uiState.asStateFlow()

    init {
        refreshSystemReadiness()

        viewModelScope.launch {
            combine(
                settingsRepo.settingsFlow,
                EchoSenseForegroundService.serviceState,
                MediaNotificationListener.listenerConnected,
                GestureAccessibilityService.enabled,
            ) { settings, serviceState, notifConnected, accEnabled ->
                Triple(settings, serviceState, notifConnected to accEnabled)
            }.collect { (settings, serviceState, services) ->
                _uiState.update { current ->
                    current.copy(
                        settings = settings,
                        serviceState = serviceState,
                        readiness = current.readiness.copy(
                            notificationListenerEnabled = services.first,
                            accessibilityServiceEnabled = services.second,
                        ),
                    )
                }
            }
        }
    }

    fun refreshSystemReadiness() {
        val ctx = getApplication<Application>()
        val hasMic = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val hasCam = ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        val hasPostNotif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val hasOverlay = Settings.canDrawOverlays(ctx)
        val modelReady = modelManager.isModelAvailable()

        _uiState.update {
            it.copy(
                readiness = it.readiness.copy(
                    hasMicPermission = hasMic,
                    hasCameraPermission = hasCam,
                    hasNotificationPermission = hasPostNotif,
                    hasOverlayPermission = hasOverlay,
                    notificationListenerEnabled = MediaNotificationListener.listenerConnected.value,
                    accessibilityServiceEnabled = GestureAccessibilityService.enabled.value,
                    handModelAvailable = modelReady,
                ),
            )
        }
    }

    fun toggleService() {
        val ctx = getApplication<Application>()
        if (_uiState.value.serviceState.serviceRunning) {
            EchoSenseForegroundService.stop(ctx)
        } else {
            EchoSenseForegroundService.start(ctx)
        }
    }

    fun previewHud() {
        EchoSenseForegroundService.previewHud(getApplication())
    }

    fun setPrecisionPinch(enabled: Boolean) {
        updateSettings { it.copy(precisionPinchEnabled = enabled) }
    }

    fun setRequireWakeClutch(enabled: Boolean) {
        updateSettings { it.copy(requireWakeClutch = enabled) }
    }

    fun setAutoSleepWhenIdle(enabled: Boolean) {
        updateSettings { it.copy(autoSleepWhenMediaIdle = enabled) }
    }

    fun setAccessibilityFallback(enabled: Boolean) {
        updateSettings { it.copy(accessibilityFallbackEnabled = enabled) }
    }

    fun setVerticalMode(mode: VerticalControlMode) {
        updateSettings { it.copy(verticalControlMode = mode) }
    }

    fun downloadHandModel() {
        if (_uiState.value.isDownloadingModel) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isDownloadingModel = true,
                    modelDownloadProgress = 0f,
                    modelDownloadError = null,
                )
            }
            val res = modelManager.downloadModel { progress ->
                _uiState.update { it.copy(modelDownloadProgress = progress) }
            }
            res.onSuccess {
                _uiState.update {
                    it.copy(
                        isDownloadingModel = false,
                        modelDownloadProgress = 1f,
                        readiness = it.readiness.copy(handModelAvailable = true),
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isDownloadingModel = false,
                        modelDownloadError = err.message ?: "Download failed",
                    )
                }
            }
        }
    }

    private fun updateSettings(transform: (GestureSettings) -> GestureSettings) {
        val next = transform(_uiState.value.settings)
        _uiState.update { it.copy(settings = next) }
        viewModelScope.launch(Dispatchers.IO) {
            settingsRepo.save(next)
        }
    }
}
