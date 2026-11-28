package com.echosense.suite.ui.sleep

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.echosense.suite.data.SleepHistoryRepository
import com.echosense.suite.data.SleepSessionEntity
import com.echosense.suite.service.EchoSenseForegroundService
import com.echosense.suite.service.ForegroundSensingRole
import com.echosense.suite.sleep.MovementMarker
import com.echosense.suite.sleep.SleepEpoch
import com.echosense.suite.sleep.SleepSessionSimulator
import com.echosense.suite.sleep.SleepStage
import com.echosense.suite.sleep.SleepStageClassifier
import com.echosense.suite.sleep.SleepSummaryMetrics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SleepMonitorUiState(
    val hasRecordPermission: Boolean = false,
    val isMonitoring: Boolean = false,
    val useCwMode: Boolean = false,
    val nightDimmerEnabled: Boolean = false,
    val currentStage: SleepStage = SleepStage.AWAKE,
    val liveBpm: Float = 0f,
    val chestDistanceM: Float = 0.65f,
    val apneaAlert: Boolean = false,
    val apneaCount: Int = 0,
    val movementSpike: Boolean = false,
    val waveSamples: List<Float> = emptyList(),
    val epochs: List<SleepEpoch> = emptyList(),
    val movements: List<MovementMarker> = emptyList(),
    val liveSummary: SleepSummaryMetrics = SleepSummaryMetrics(),
    val savedSessions: List<SleepSessionEntity> = emptyList(),
    val selectedSession: SleepSessionEntity? = null,
    val statusBanner: String = "Bedside ready · Place tablet 0.3–1.2 m angled toward chest",
)

class SleepMonitorViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val MAX_WAVE_POINTS = 180 // ~7.2 s at 25 Hz
    }

    private val repository = SleepHistoryRepository(application)
    private val classifier = SleepStageClassifier(epochDurationSeconds = 30)

    private var sessionStartMs: Long = 0L
    private var lastSampleSeqTimeMs: Long = 0L
    private val waveHistory = ArrayDeque<Float>(MAX_WAVE_POINTS)
    private var monitoringStartedHere = false

    private val _uiState = MutableStateFlow(SleepMonitorUiState())
    val uiState: StateFlow<SleepMonitorUiState> = _uiState.asStateFlow()

    init {
        refreshPermission()

        viewModelScope.launch {
            repository.sessionsFlow.collectLatest { list ->
                _uiState.update { state ->
                    val stillExists = state.selectedSession?.let { sel -> list.any { it.id == sel.id } } ?: false
                    state.copy(
                        savedSessions = list,
                        selectedSession = if (stillExists) state.selectedSession else list.firstOrNull(),
                    )
                }
            }
        }

        viewModelScope.launch {
            EchoSenseForegroundService.serviceState.collectLatest { svc ->
                val sleepActive = svc.serviceRunning && svc.role == ForegroundSensingRole.SLEEP_MONITOR
                if (sleepActive) {
                    val t = svc.sleepTelemetry
                    val nowMs = System.currentTimeMillis()
                    if (sessionStartMs == 0L) sessionStartMs = nowMs
                    val elapsedSec = ((nowMs - sessionStartMs) / 1000f).coerceAtLeast(0f)

                    if (nowMs - lastSampleSeqTimeMs >= 32L) {
                        lastSampleSeqTimeMs = nowMs
                        if (waveHistory.size >= MAX_WAVE_POINTS) waveHistory.removeFirst()
                        waveHistory.addLast(t.sleepRespirationWave)

                        val stage = classifier.addSample(
                            elapsedSec = elapsedSec,
                            respirationWave = t.sleepRespirationWave,
                            bpm = t.sleepBpm,
                            apneaCountTotal = t.sleepApneaCount,
                            movementSpike = t.sleepMovementSpike,
                        )
                        _uiState.update {
                            it.copy(
                                isMonitoring = true,
                                currentStage = stage,
                                liveBpm = t.sleepBpm,
                                chestDistanceM = t.sleepChestDistanceM,
                                apneaAlert = t.sleepApneaAlert,
                                apneaCount = t.sleepApneaCount,
                                movementSpike = t.sleepMovementSpike,
                                waveSamples = waveHistory.toList(),
                                epochs = classifier.getEpochs(),
                                movements = classifier.getMovements(),
                                liveSummary = classifier.computeSummary(includePending = true),
                                statusBanner = svc.statusBanner,
                            )
                        }
                    }
                } else if (_uiState.value.isMonitoring && monitoringStartedHere) {
                    monitoringStartedHere = false
                    _uiState.update { it.copy(isMonitoring = false, apneaAlert = false) }
                }
            }
        }
    }

    fun refreshPermission() {
        val granted = ContextCompat.checkSelfPermission(
            getApplication(),
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        _uiState.update { it.copy(hasRecordPermission = granted) }
    }

    fun onPermissionChanged(granted: Boolean) {
        _uiState.update { it.copy(hasRecordPermission = granted) }
    }

    fun setCwMode(useCw: Boolean) {
        _uiState.update { it.copy(useCwMode = useCw) }
        if (_uiState.value.isMonitoring) {
            startMonitoring()
        }
    }

    fun toggleNightDimmer() {
        _uiState.update { it.copy(nightDimmerEnabled = !it.nightDimmerEnabled) }
    }

    fun toggleMonitoring() {
        if (_uiState.value.isMonitoring) {
            stopAndSaveSession()
        } else {
            startMonitoring()
        }
    }

    fun startMonitoring() {
        refreshPermission()
        if (!_uiState.value.hasRecordPermission) return

        classifier.reset()
        waveHistory.clear()
        sessionStartMs = System.currentTimeMillis()
        lastSampleSeqTimeMs = 0L
        monitoringStartedHere = true

        val cw = _uiState.value.useCwMode
        EchoSenseForegroundService.startSleepMonitor(
            context = getApplication(),
            lowHz = 18_000f,
            highHz = 20_000f,
            useCwMode = cw,
        )
        _uiState.update {
            it.copy(
                isMonitoring = true,
                apneaAlert = false,
                apneaCount = 0,
                currentStage = SleepStage.AWAKE,
                epochs = emptyList(),
                movements = emptyList(),
                waveSamples = emptyList(),
                statusBanner = if (cw) "20 kHz CW Sleep Sensing Started (Background FGS)" else "18–20 kHz FMCW Sleep Sensing Started (Background FGS)",
            )
        }
    }

    fun stopAndSaveSession() {
        monitoringStartedHere = false
        EchoSenseForegroundService.stopSleepMonitor(getApplication())
        val endMs = System.currentTimeMillis()
        classifier.finalizePendingEpoch()
        val summary = classifier.computeSummary(includePending = false)

        _uiState.update {
            it.copy(
                isMonitoring = false,
                apneaAlert = false,
                epochs = classifier.getEpochs(),
                movements = classifier.getMovements(),
                liveSummary = summary,
                statusBanner = "Session saved (${summary.durationSeconds}s, ${summary.tossAndTurnCount} movements, ${summary.totalApneaCount} apneas)",
            )
        }

        if (summary.durationSeconds >= 5) {
            persistCurrentToRoom(
                startMs = if (sessionStartMs > 0L) sessionStartMs else endMs - summary.durationSeconds * 1000L,
                endMs = endMs,
                summary = summary,
            )
        }
    }

    fun runSimulatedSleepCycle() {
        if (_uiState.value.isMonitoring) stopAndSaveSession()

        viewModelScope.launch(Dispatchers.Default) {
            classifier.reset()
            waveHistory.clear()
            val simFrames = SleepSessionSimulator.generateCycle(durationMinutes = 6)
            var lastWave = 0f
            var lastBpm = 0f
            var lastDist = 0.68f
            var lastApneaCount = 0
            var lastStage = SleepStage.AWAKE

            for (f in simFrames) {
                if (waveHistory.size >= MAX_WAVE_POINTS) waveHistory.removeFirst()
                waveHistory.addLast(f.wave)
                lastStage = classifier.addSample(
                    elapsedSec = f.elapsedSec,
                    respirationWave = f.wave,
                    bpm = f.bpm,
                    apneaCountTotal = f.apneaCountTotal,
                    movementSpike = f.movementSpike,
                )
                lastWave = f.wave
                lastBpm = f.bpm
                lastDist = f.chestDistanceM
                lastApneaCount = f.apneaCountTotal
            }
            classifier.finalizePendingEpoch()
            val summary = classifier.computeSummary(includePending = false)
            val endMs = System.currentTimeMillis()
            val startMs = endMs - summary.durationSeconds * 1000L

            persistCurrentToRoom(startMs, endMs, summary)

            val _unused = lastWave
            _uiState.update {
                it.copy(
                    currentStage = lastStage,
                    liveBpm = lastBpm,
                    chestDistanceM = lastDist,
                    apneaAlert = false,
                    apneaCount = lastApneaCount,
                    waveSamples = waveHistory.toList(),
                    epochs = classifier.getEpochs(),
                    movements = classifier.getMovements(),
                    liveSummary = summary,
                    statusBanner = "Simulated 6-min overnight cycle & saved to Room DB (${summary.sleepEfficiencyPct.toInt()}% eff.)",
                )
            }
        }
    }

    fun selectSession(session: SleepSessionEntity) {
        _uiState.update { it.copy(selectedSession = session) }
    }

    fun deleteSession(session: SleepSessionEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.deleteSession(session.id)
        }
    }

    private fun persistCurrentToRoom(startMs: Long, endMs: Long, summary: SleepSummaryMetrics) {
        val state = _uiState.value
        val entity = SleepSessionEntity(
            startedEpochMs = startMs,
            endedEpochMs = endMs,
            durationSeconds = summary.durationSeconds.coerceAtLeast(1),
            acousticModeLabel = if (state.useCwMode) "20 kHz CW" else "18–20 kHz FMCW",
            chestDistanceM = state.chestDistanceM,
            avgBpm = summary.avgBpm,
            apneaCount = summary.totalApneaCount,
            tossAndTurnCount = summary.tossAndTurnCount,
            sleepEfficiencyPct = summary.sleepEfficiencyPct,
            awakeSeconds = summary.awakeSeconds,
            lightSeconds = summary.lightSeconds,
            deepSeconds = summary.deepSeconds,
            remSeconds = summary.remSeconds,
            epochsJson = classifier.encodeEpochsJson(),
            movementsJson = classifier.encodeMovementsJson(),
        )
        viewModelScope.launch(Dispatchers.IO) {
            repository.saveSession(entity)
        }
    }
}
