package com.echosense.suite.ui.sleep

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.echosense.suite.data.NightHistoryRepository
import com.echosense.suite.data.NightSessionEntity
import com.echosense.suite.service.EchoSenseForegroundService
import com.echosense.suite.service.ForegroundSensingRole
import com.echosense.suite.sleep.NightActivitySummary
import com.echosense.suite.sleep.NightMotionEvent
import com.echosense.suite.sleep.NightMotionSimulator
import com.echosense.suite.sleep.NightMotionTracker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class NightCompanionUiState(
    val hasRecordPermission: Boolean = false,
    val isMonitoring: Boolean = false,
    val useCwMode: Boolean = false,
    val nightDimmerEnabled: Boolean = false,
    val liveMotionEnergy: Float = 0f,
    val grossMotionSpike: Boolean = false,
    val ambientDbSpl: Float = 32f,
    val nearestMotionDistanceM: Float = 1.0f,
    val motionEnergyHistory: List<Float> = emptyList(),
    val dbHistory: List<Float> = emptyList(),
    val timelineEvents: List<NightMotionEvent> = emptyList(),
    val summary: NightActivitySummary = NightActivitySummary(),
    val savedSessions: List<NightSessionEntity> = emptyList(),
    val selectedSession: NightSessionEntity? = null,
    val statusBanner: String = "Non-vital night motion & ambient sound timeline ready (0 vitals collected)",
)

class NightCompanionViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val MAX_SAMPLES = 160
    }

    private val repository = NightHistoryRepository(application)
    private val tracker = NightMotionTracker()

    private var sessionStartMs: Long = 0L
    private var lastSampleMs: Long = 0L
    private val motionHistory = ArrayDeque<Float>(MAX_SAMPLES)
    private val soundDbHistory = ArrayDeque<Float>(MAX_SAMPLES)
    private var monitoringStartedHere = false

    private val _uiState = MutableStateFlow(NightCompanionUiState())
    val uiState: StateFlow<NightCompanionUiState> = _uiState.asStateFlow()

    init {
        refreshPermission()

        viewModelScope.launch {
            repository.sessionsFlow.collectLatest { list ->
                _uiState.update { state ->
                    val keep = state.selectedSession?.let { sel -> list.any { it.id == sel.id } } ?: false
                    state.copy(
                        savedSessions = list,
                        selectedSession = if (keep) state.selectedSession else list.firstOrNull(),
                    )
                }
            }
        }

        viewModelScope.launch {
            EchoSenseForegroundService.serviceState.collectLatest { svc ->
                val active = svc.serviceRunning && svc.role == ForegroundSensingRole.NIGHT_MOTION
                if (active) {
                    val t = svc.nightTelemetry
                    val nowMs = System.currentTimeMillis()
                    if (sessionStartMs == 0L) sessionStartMs = nowMs
                    val elapsedSec = ((nowMs - sessionStartMs) / 1000f).coerceAtLeast(0f)

                    if (nowMs - lastSampleMs >= 60L) {
                        lastSampleMs = nowMs
                        if (motionHistory.size >= MAX_SAMPLES) motionHistory.removeFirst()
                        if (soundDbHistory.size >= MAX_SAMPLES) soundDbHistory.removeFirst()
                        motionHistory.addLast(t.nightMotionEnergy)
                        soundDbHistory.addLast(t.nightAmbientDbSpl)

                        tracker.addSample(
                            elapsedSec = elapsedSec,
                            grossMotionEnergy = t.nightMotionEnergy,
                            grossMotionSpike = t.nightMotionSpike,
                            ambientDbSpl = t.nightAmbientDbSpl,
                            motionEventCountTotal = t.nightMotionCount,
                            nocturnalBurstCountTotal = t.nightBurstCount,
                            nearestMotionDistanceM = t.nightMotionDistanceM,
                        )
                        val prevDur = _uiState.value.savedSessions.firstOrNull()?.durationSeconds
                        _uiState.update {
                            it.copy(
                                isMonitoring = true,
                                liveMotionEnergy = t.nightMotionEnergy,
                                grossMotionSpike = t.nightMotionSpike,
                                ambientDbSpl = t.nightAmbientDbSpl,
                                nearestMotionDistanceM = t.nightMotionDistanceM,
                                motionEnergyHistory = motionHistory.toList(),
                                dbHistory = soundDbHistory.toList(),
                                timelineEvents = tracker.events(),
                                summary = tracker.summary(prevDur),
                                statusBanner = svc.statusBanner,
                            )
                        }
                    }
                } else if (_uiState.value.isMonitoring && monitoringStartedHere) {
                    monitoringStartedHere = false
                    _uiState.update { it.copy(isMonitoring = false, grossMotionSpike = false) }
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
        if (_uiState.value.isMonitoring) startMonitoring()
    }

    fun toggleNightDimmer() {
        _uiState.update { it.copy(nightDimmerEnabled = !it.nightDimmerEnabled) }
    }

    fun toggleMonitoring() {
        if (_uiState.value.isMonitoring) stopAndSaveSession() else startMonitoring()
    }

    fun startMonitoring() {
        refreshPermission()
        if (!_uiState.value.hasRecordPermission) return

        tracker.reset()
        motionHistory.clear()
        soundDbHistory.clear()
        sessionStartMs = System.currentTimeMillis()
        lastSampleMs = 0L
        monitoringStartedHere = true

        val cw = _uiState.value.useCwMode
        EchoSenseForegroundService.startNightMotionMonitor(
            context = getApplication(),
            lowHz = 18_000f,
            highHz = 20_000f,
            useCwMode = cw,
        )
        _uiState.update {
            it.copy(
                isMonitoring = true,
                timelineEvents = emptyList(),
                motionEnergyHistory = emptyList(),
                dbHistory = emptyList(),
                statusBanner = if (cw) "20 kHz CW Non-Vital Night Motion Active" else "18–20 kHz FMCW Non-Vital Night Motion Active",
            )
        }
    }

    fun stopAndSaveSession() {
        monitoringStartedHere = false
        EchoSenseForegroundService.stopNightMotionMonitor(getApplication())
        val endMs = System.currentTimeMillis()
        val prevDur = _uiState.value.savedSessions.firstOrNull()?.durationSeconds
        val summary = tracker.summary(prevDur)

        _uiState.update {
            it.copy(
                isMonitoring = false,
                grossMotionSpike = false,
                summary = summary,
                timelineEvents = tracker.events(),
                statusBanner = "Saved night window (${summary.durationSeconds}s, ${summary.grossMotionCount} motions, ${summary.nocturnalBurstCount} bursts)",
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

    fun runSimulatedNightWindow() {
        if (_uiState.value.isMonitoring) stopAndSaveSession()
        viewModelScope.launch(Dispatchers.Default) {
            tracker.reset()
            motionHistory.clear()
            soundDbHistory.clear()
            val ticks = NightMotionSimulator.generateNightWindow(durationMinutes = 6)
            var lastDb = 32f
            var lastEnergy = 0f
            for (tk in ticks) {
                if (motionHistory.size >= MAX_SAMPLES) motionHistory.removeFirst()
                if (soundDbHistory.size >= MAX_SAMPLES) soundDbHistory.removeFirst()
                motionHistory.addLast(tk.motionEnergy)
                soundDbHistory.addLast(tk.ambientDbSpl)
                tracker.addSample(
                    elapsedSec = tk.elapsedSec,
                    grossMotionEnergy = tk.motionEnergy,
                    grossMotionSpike = tk.motionSpike,
                    ambientDbSpl = tk.ambientDbSpl,
                    motionEventCountTotal = tk.motionTotal,
                    nocturnalBurstCountTotal = tk.burstTotal,
                    nearestMotionDistanceM = tk.distanceM,
                )
                lastDb = tk.ambientDbSpl
                lastEnergy = tk.motionEnergy
            }
            val prevDur = _uiState.value.savedSessions.firstOrNull()?.durationSeconds
            val summary = tracker.summary(prevDur)
            val endMs = System.currentTimeMillis()
            val startMs = endMs - summary.durationSeconds * 1000L
            persistCurrentToRoom(startMs, endMs, summary)

            _uiState.update {
                it.copy(
                    liveMotionEnergy = lastEnergy,
                    ambientDbSpl = lastDb,
                    motionEnergyHistory = motionHistory.toList(),
                    dbHistory = soundDbHistory.toList(),
                    timelineEvents = tracker.events(),
                    summary = summary,
                    statusBanner = "Simulated 6-min non-vital night motion & sound burst log saved",
                )
            }
        }
    }

    fun selectSession(session: NightSessionEntity) {
        _uiState.update { it.copy(selectedSession = session) }
    }

    fun deleteSession(session: NightSessionEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.deleteSession(session.id)
        }
    }

    private fun persistCurrentToRoom(startMs: Long, endMs: Long, summary: NightActivitySummary) {
        val state = _uiState.value
        val entity = NightSessionEntity(
            startedEpochMs = startMs,
            endedEpochMs = endMs,
            durationSeconds = summary.durationSeconds.coerceAtLeast(1),
            acousticModeLabel = if (state.useCwMode) "20 kHz CW" else "18–20 kHz FMCW",
            meanAmbientDbSpl = summary.meanAmbientDbSpl,
            peakAmbientDbSpl = summary.peakAmbientDbSpl,
            grossMotionCount = summary.grossMotionCount,
            nocturnalBurstCount = summary.nocturnalBurstCount,
            consistencyScorePct = summary.sleepWindowConsistencyPct,
            eventsJson = tracker.encodeEventsJson(),
        )
        viewModelScope.launch(Dispatchers.IO) {
            repository.saveSession(entity)
        }
    }
}
