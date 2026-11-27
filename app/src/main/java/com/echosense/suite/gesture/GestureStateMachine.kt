package com.echosense.suite.gesture

import com.echosense.suite.nativebridge.DopplerEvent
import java.util.Locale
import kotlin.math.abs

enum class ClutchPhase {
    DORMANT,
    ARMING,
    AWAKE,
    SCRUBBING,
    ADJUSTING_LEVEL,
}

enum class SensorModality {
    STANDBY,
    DOPPLER,
    VISION_ROI,
}

data class GestureInput(
    val timestampMs: Long,
    val modality: SensorModality,
    val isVideoSession: Boolean = false,
    val ringingCallOrAlarm: Boolean = false,
    val dopplerEvent: DopplerEvent = DopplerEvent.NONE,
    val dopplerEventSeq: Int = 0,
    val dopplerSlidePosition: Float = 0f,
    val dopplerSlideVelocity: Float = 0f,
    val dopplerEnergy: Float = 0f,
    val handDetected: Boolean = false,
    val isOpenPalm: Boolean = false,
    val isPinching: Boolean = false,
    val isFist: Boolean = false,
    val isSteadyPalmHold: Boolean = false,
    val palmX: Float = 0.5f,
    val palmY: Float = 0.5f,
    val visionSwipeLeft: Boolean = false,
    val visionSwipeRight: Boolean = false,
    val visionAirTap: Boolean = false,
)

sealed interface GestureAction {
    data object WakeActivated : GestureAction
    data object SleepTimeout : GestureAction
    data object PlayPause : GestureAction
    data object FistClench : GestureAction
    data object BackAction : GestureAction
    data object LongHoldHome : GestureAction
    data class PreviousOrSeekBack(val isVideo: Boolean) : GestureAction
    data class NextOrSeekForward(val isVideo: Boolean) : GestureAction
    data object SilenceRingerOrAlarm : GestureAction
    data class ContinuousSeekPreview(val deltaMs: Long) : GestureAction
    data class ContinuousSeekCommit(val deltaMs: Long) : GestureAction
    data class AdjustVerticalLevel(val deltaPercent: Int) : GestureAction
}

data class GestureStateSnapshot(
    val phase: ClutchPhase = ClutchPhase.DORMANT,
    val armingProgress: Float = 0f,
    val remainingAwakeFraction: Float = 0f,
    val hudLabel: String = "",
    val hudDetail: String = "",
    val scrubDeltaMs: Long = 0L,
)

class GestureStateMachine(
    private val wakeHoldMs: Long = 600L,
    private val inactivityTimeoutMs: Long = 4500L,
) {
    companion object {
        private const val DOPPLER_DOUBLE_WAKE_WINDOW_MS = 1200L
        private const val DISCRETE_COOLDOWN_MS = 450L
        private const val PINCH_DEADZONE = 0.035f
        private const val PINCH_FULL_RANGE = 0.32f
        private const val MAX_SCRUB_RANGE_MS = 90_000L
        private const val DOPPLER_SCRUB_HOLD_MS = 280L
    }

    var requireWakeClutch: Boolean = true
    var phase: ClutchPhase = ClutchPhase.DORMANT
        private set

    private var armingStartedMs: Long = 0L
    private var lastActivityMs: Long = 0L
    private var lastDiscreteActionMs: Long = 0L
    private var lastDopplerSeq: Int = -1
    private var firstDopplerWakeTapMs: Long = 0L

    // Continuous clutch tracking
    private var clutchAnchorX: Float = 0.5f
    private var clutchAnchorY: Float = 0.5f
    private var lastLevelEmittedStep: Int = 0
    private var currentScrubDeltaMs: Long = 0L
    private var pinchStartedMs: Long = 0L
    private var wasPinching: Boolean = false
    private var wasFist: Boolean = false
    private var awakeSteadyPalmStartMs: Long = 0L
    private var longHoldFired: Boolean = false
    private var dopplerSlideHoldStartMs: Long = 0L

    private var hudLabel: String = ""
    private var hudDetail: String = ""

    fun reset() {
        phase = ClutchPhase.DORMANT
        armingStartedMs = 0L
        lastActivityMs = 0L
        lastDiscreteActionMs = 0L
        firstDopplerWakeTapMs = 0L
        wasPinching = false
        wasFist = false
        awakeSteadyPalmStartMs = 0L
        longHoldFired = false
        currentScrubDeltaMs = 0L
        dopplerSlideHoldStartMs = 0L
        hudLabel = ""
        hudDetail = ""
    }

    fun updateHudFeedback(label: String, detail: String = "") {
        hudLabel = label
        hudDetail = detail
    }

    fun snapshot(nowMs: Long): GestureStateSnapshot {
        val armingProgress = if (phase == ClutchPhase.ARMING) {
            ((nowMs - armingStartedMs).toFloat() / wakeHoldMs).coerceIn(0f, 1f)
        } else if (phase != ClutchPhase.DORMANT) {
            1f
        } else {
            0f
        }
        val remFraction = if (phase == ClutchPhase.AWAKE || phase == ClutchPhase.SCRUBBING || phase == ClutchPhase.ADJUSTING_LEVEL) {
            (1f - (nowMs - lastActivityMs).toFloat() / inactivityTimeoutMs).coerceIn(0f, 1f)
        } else {
            0f
        }
        return GestureStateSnapshot(
            phase = phase,
            armingProgress = armingProgress,
            remainingAwakeFraction = remFraction,
            hudLabel = hudLabel,
            hudDetail = hudDetail,
            scrubDeltaMs = currentScrubDeltaMs,
        )
    }

    fun step(input: GestureInput): List<GestureAction> {
        val actions = mutableListOf<GestureAction>()
        val now = input.timestampMs

        val newDopplerEvent = if (
            input.dopplerEvent != DopplerEvent.NONE &&
            input.dopplerEventSeq != lastDopplerSeq
        ) {
            lastDopplerSeq = input.dopplerEventSeq
            input.dopplerEvent
        } else {
            DopplerEvent.NONE
        }

        // Priority 1: Rapid wave silences incoming call or ringing alarm even from DORMANT.
        if (input.ringingCallOrAlarm && newDopplerEvent == DopplerEvent.RAPID_WAVE) {
            wake(now, "SILENCED", "Alarm / Call muted")
            actions += GestureAction.SilenceRingerOrAlarm
            lastDiscreteActionMs = now
            return actions
        }

        // Handle inactivity timeout while awake.
        if (phase == ClutchPhase.AWAKE && (now - lastActivityMs) >= inactivityTimeoutMs) {
            phase = ClutchPhase.DORMANT
            hudLabel = ""
            hudDetail = ""
            currentScrubDeltaMs = 0L
            actions += GestureAction.SleepTimeout
            return actions
        }

        // State: DORMANT or ARMING -> Require wake clutch (unless bypassed).
        if (phase == ClutchPhase.DORMANT || phase == ClutchPhase.ARMING) {
            if (!requireWakeClutch) {
                val directTrigger = newDopplerEvent != DopplerEvent.NONE ||
                    input.visionSwipeLeft || input.visionSwipeRight || input.visionAirTap
                if (directTrigger) {
                    wake(now, "AWAKE", "Direct trigger")
                    actions += GestureAction.WakeActivated
                }
            } else {
                val woken = processWakeClutch(input, newDopplerEvent, now)
                if (woken) {
                    actions += GestureAction.WakeActivated
                    return actions
                }
                return actions
            }
        }

        // Continuous clutch handling (Vision Pinch OR Doppler 1D Proximity Slide).
        if (phase == ClutchPhase.AWAKE || phase == ClutchPhase.SCRUBBING || phase == ClutchPhase.ADJUSTING_LEVEL) {
            handleContinuousClutch(input, now, actions)
        }

        // Discrete gesture handling only when AWAKE (not mid-scrub or level drag).
        if (phase == ClutchPhase.AWAKE && (now - lastDiscreteActionMs) >= DISCRETE_COOLDOWN_MS) {
            val fistRisingEdge = input.handDetected && input.isFist && !wasFist
            wasFist = input.handDetected && input.isFist

            // Extended open-palm hold while AWAKE (1.2 s) -> LongHoldHome
            if (input.modality == SensorModality.VISION_ROI && input.handDetected && input.isOpenPalm && input.isSteadyPalmHold) {
                if (awakeSteadyPalmStartMs == 0L) {
                    awakeSteadyPalmStartMs = now
                } else if (!longHoldFired && (now - awakeSteadyPalmStartMs) >= 1200L) {
                    longHoldFired = true
                    lastDiscreteActionMs = now
                    lastActivityMs = now
                    hudLabel = "HOME"
                    hudDetail = "Long Hold"
                    actions += GestureAction.LongHoldHome
                    return actions
                }
            } else {
                awakeSteadyPalmStartMs = 0L
                longHoldFired = false
            }

            when {
                newDopplerEvent == DopplerEvent.SWIPE_LEFT || input.visionSwipeLeft -> {
                    lastDiscreteActionMs = now
                    lastActivityMs = now
                    hudLabel = if (input.isVideoSession) "-10s" else "PREV"
                    hudDetail = input.modality.name
                    actions += GestureAction.PreviousOrSeekBack(input.isVideoSession)
                }
                newDopplerEvent == DopplerEvent.SWIPE_RIGHT || input.visionSwipeRight -> {
                    lastDiscreteActionMs = now
                    lastActivityMs = now
                    hudLabel = if (input.isVideoSession) "+10s" else "NEXT"
                    hudDetail = input.modality.name
                    actions += GestureAction.NextOrSeekForward(input.isVideoSession)
                }
                fistRisingEdge -> {
                    lastDiscreteActionMs = now
                    lastActivityMs = now
                    hudLabel = "SELECT"
                    hudDetail = "Fist Clench"
                    actions += GestureAction.FistClench
                }
                newDopplerEvent == DopplerEvent.AIR_TAP || input.visionAirTap -> {
                    lastDiscreteActionMs = now
                    lastActivityMs = now
                    hudLabel = "PLAY / PAUSE"
                    hudDetail = input.modality.name
                    actions += GestureAction.PlayPause
                }
                input.modality == SensorModality.DOPPLER &&
                    !input.isVideoSession &&
                    input.dopplerSlidePosition < -0.55f &&
                    input.dopplerSlideVelocity < -0.25f -> {
                    lastDiscreteActionMs = now
                    lastActivityMs = now
                    hudLabel = "BACK"
                    hudDetail = "Pull-Back"
                    actions += GestureAction.BackAction
                }
                newDopplerEvent == DopplerEvent.RAPID_WAVE -> {
                    lastDiscreteActionMs = now
                    lastActivityMs = now
                    hudLabel = "SILENCED"
                    hudDetail = "Rapid Wave"
                    actions += GestureAction.SilenceRingerOrAlarm
                }
            }
        } else {
            wasFist = input.handDetected && input.isFist
        }

        return actions
    }

    private fun processWakeClutch(
        input: GestureInput,
        newDopplerEvent: DopplerEvent,
        now: Long,
    ): Boolean {
        // Vision wake: steady open palm hold for ~0.6 s.
        if (input.modality == SensorModality.VISION_ROI) {
            if (input.handDetected && input.isOpenPalm && input.isSteadyPalmHold) {
                if (phase == ClutchPhase.DORMANT) {
                    phase = ClutchPhase.ARMING
                    armingStartedMs = now
                    hudLabel = "ARMING..."
                    hudDetail = "Hold open palm"
                } else if ((now - armingStartedMs) >= wakeHoldMs) {
                    wake(now, "AWAKE", "Palm Clutch")
                    return true
                }
            } else {
                if (phase == ClutchPhase.ARMING) {
                    phase = ClutchPhase.DORMANT
                    hudLabel = ""
                    hudDetail = ""
                }
            }
        }

        // Doppler wake: RapidWave OR two active Doppler events inside 1.0 s (~0.6 s double-wave).
        if (newDopplerEvent == DopplerEvent.RAPID_WAVE) {
            wake(now, "AWAKE", "Wave Clutch")
            return true
        }
        if (newDopplerEvent != DopplerEvent.NONE) {
            if (firstDopplerWakeTapMs > 0L && (now - firstDopplerWakeTapMs) in 150L..DOPPLER_DOUBLE_WAKE_WINDOW_MS) {
                firstDopplerWakeTapMs = 0L
                wake(now, "AWAKE", "Double-Wave Clutch")
                return true
            } else {
                firstDopplerWakeTapMs = now
                phase = ClutchPhase.ARMING
                armingStartedMs = now
                hudLabel = "ARMING..."
                hudDetail = "Wave again to wake"
            }
        } else if (phase == ClutchPhase.ARMING && input.modality == SensorModality.DOPPLER) {
            if ((now - armingStartedMs) > DOPPLER_DOUBLE_WAKE_WINDOW_MS) {
                phase = ClutchPhase.DORMANT
                firstDopplerWakeTapMs = 0L
                hudLabel = ""
                hudDetail = ""
            }
        }
        return false
    }

    private fun handleContinuousClutch(
        input: GestureInput,
        now: Long,
        actions: MutableList<GestureAction>,
    ) {
        if (input.modality == SensorModality.VISION_ROI) {
            val pinchingNow = input.handDetected && input.isPinching
            if (pinchingNow && !wasPinching) {
                wasPinching = true
                pinchStartedMs = now
                clutchAnchorX = input.palmX
                clutchAnchorY = input.palmY
                lastLevelEmittedStep = 0
                currentScrubDeltaMs = 0L
            } else if (pinchingNow && wasPinching) {
                val dx = input.palmX - clutchAnchorX
                val dy = input.palmY - clutchAnchorY

                if (phase == ClutchPhase.AWAKE) {
                    if (abs(dx) >= PINCH_DEADZONE && abs(dx) >= abs(dy)) {
                        phase = ClutchPhase.SCRUBBING
                    } else if (abs(dy) >= PINCH_DEADZONE * 1.2f && abs(dy) > abs(dx)) {
                        phase = ClutchPhase.ADJUSTING_LEVEL
                    }
                }

                if (phase == ClutchPhase.SCRUBBING) {
                    lastActivityMs = now
                    val norm = (dx / PINCH_FULL_RANGE).coerceIn(-1f, 1f)
                    val deltaMs = (norm * MAX_SCRUB_RANGE_MS).toLong()
                    currentScrubDeltaMs = deltaMs
                    hudLabel = formatScrubHud(deltaMs)
                    hudDetail = "Pinch Scrub"
                    actions += GestureAction.ContinuousSeekPreview(deltaMs)
                } else if (phase == ClutchPhase.ADJUSTING_LEVEL) {
                    lastActivityMs = now
                    // Moving hand UP (smaller Y) increases level.
                    val step = ((-dy / 0.04f)).toInt()
                    val deltaStep = step - lastLevelEmittedStep
                    if (deltaStep != 0) {
                        lastLevelEmittedStep = step
                        actions += GestureAction.AdjustVerticalLevel(deltaStep * 5)
                    }
                }
            } else if (!pinchingNow && wasPinching) {
                val holdElapsed = now - pinchStartedMs
                val previousPhase = phase
                wasPinching = false

                if (previousPhase == ClutchPhase.SCRUBBING) {
                    lastActivityMs = now
                    lastDiscreteActionMs = now
                    phase = ClutchPhase.AWAKE
                    actions += GestureAction.ContinuousSeekCommit(currentScrubDeltaMs)
                    hudLabel = "AWAKE"
                    hudDetail = "Seek applied"
                    currentScrubDeltaMs = 0L
                } else if (previousPhase == ClutchPhase.ADJUSTING_LEVEL) {
                    lastActivityMs = now
                    lastDiscreteActionMs = now
                    phase = ClutchPhase.AWAKE
                    hudLabel = "AWAKE"
                    hudDetail = ""
                } else if (holdElapsed < 320L && (now - lastDiscreteActionMs) >= DISCRETE_COOLDOWN_MS) {
                    // Quick pinch tap (< 320 ms without drag) acts as Play/Pause!
                    lastDiscreteActionMs = now
                    lastActivityMs = now
                    hudLabel = "PLAY / PAUSE"
                    hudDetail = "Pinch Tap"
                    actions += GestureAction.PlayPause
                }
            }
            return
        }

        // Doppler 1D Hand Proximity Slide continuous scrub when video is active and hand sustains push/pull.
        if (input.modality == SensorModality.DOPPLER && input.isVideoSession) {
            val activeSlide = abs(input.dopplerSlidePosition) > 0.28f && abs(input.dopplerSlideVelocity) > 0.12f
            if (activeSlide) {
                if (dopplerSlideHoldStartMs == 0L) {
                    dopplerSlideHoldStartMs = now
                } else if ((now - dopplerSlideHoldStartMs) >= DOPPLER_SCRUB_HOLD_MS) {
                    phase = ClutchPhase.SCRUBBING
                    lastActivityMs = now
                    val deltaMs = (input.dopplerSlidePosition.coerceIn(-1f, 1f) * 60_000f).toLong()
                    currentScrubDeltaMs = deltaMs
                    hudLabel = formatScrubHud(deltaMs)
                    hudDetail = "Doppler Proximity"
                    actions += GestureAction.ContinuousSeekPreview(deltaMs)
                }
            } else {
                dopplerSlideHoldStartMs = 0L
                if (phase == ClutchPhase.SCRUBBING) {
                    phase = ClutchPhase.AWAKE
                    lastActivityMs = now
                    actions += GestureAction.ContinuousSeekCommit(currentScrubDeltaMs)
                    hudLabel = "AWAKE"
                    currentScrubDeltaMs = 0L
                }
            }
        }
    }

    private fun wake(now: Long, label: String, detail: String) {
        phase = ClutchPhase.AWAKE
        lastActivityMs = now
        hudLabel = label
        hudDetail = detail
        currentScrubDeltaMs = 0L
    }

    private fun formatScrubHud(deltaMs: Long): String {
        val sign = if (deltaMs >= 0L) "+" else "-"
        val totalSec = abs(deltaMs) / 1000L
        val mins = totalSec / 60L
        val secs = totalSec % 60L
        return String.format(Locale.US, "SCRUB %s%d:%02d", sign, mins, secs)
    }
}
