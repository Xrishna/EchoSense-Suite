package com.echosense.suite.gesture

import com.echosense.suite.nativebridge.DopplerEvent
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class GestureStateMachineTest {

    @Test
    fun dormantIgnoresSwipesUntilWakeClutchCompletes() {
        val sm = GestureStateMachine(wakeHoldMs = 600L, inactivityTimeoutMs = 4500L)

        // Single stray swipe while dormant must NOT trigger media action.
        val stray = sm.step(
            GestureInput(
                timestampMs = 100L,
                modality = SensorModality.DOPPLER,
                dopplerEvent = DopplerEvent.SWIPE_RIGHT,
                dopplerEventSeq = 1,
            ),
        )
        assertThat(stray).isEmpty()
        assertThat(sm.phase).isEqualTo(ClutchPhase.ARMING)

        // Second wave inside window completes wake clutch.
        val woke = sm.step(
            GestureInput(
                timestampMs = 650L,
                modality = SensorModality.DOPPLER,
                dopplerEvent = DopplerEvent.SWIPE_RIGHT,
                dopplerEventSeq = 2,
            ),
        )
        assertThat(woke).containsExactly(GestureAction.WakeActivated)
        assertThat(sm.phase).isEqualTo(ClutchPhase.AWAKE)

        // Next swipe after cooldown triggers NextOrSeekForward.
        val next = sm.step(
            GestureInput(
                timestampMs = 1200L,
                modality = SensorModality.DOPPLER,
                isVideoSession = true,
                dopplerEvent = DopplerEvent.SWIPE_RIGHT,
                dopplerEventSeq = 3,
            ),
        )
        assertThat(next).containsExactly(GestureAction.NextOrSeekForward(isVideo = true))

        // Auto-sleeps after 4500 ms inactivity.
        val slept = sm.step(
            GestureInput(
                timestampMs = 5750L,
                modality = SensorModality.DOPPLER,
            ),
        )
        assertThat(slept).containsExactly(GestureAction.SleepTimeout)
        assertThat(sm.phase).isEqualTo(ClutchPhase.DORMANT)
    }

    @Test
    fun visionOpenPalmWakeAndPinchContinuousScrub() {
        val sm = GestureStateMachine(wakeHoldMs = 600L, inactivityTimeoutMs = 4500L)

        // Hold open palm 0..620 ms.
        sm.step(
            GestureInput(
                timestampMs = 0L,
                modality = SensorModality.VISION_ROI,
                handDetected = true,
                isOpenPalm = true,
                isSteadyPalmHold = true,
            ),
        )
        assertThat(sm.phase).isEqualTo(ClutchPhase.ARMING)

        val woke = sm.step(
            GestureInput(
                timestampMs = 620L,
                modality = SensorModality.VISION_ROI,
                handDetected = true,
                isOpenPalm = true,
                isSteadyPalmHold = true,
            ),
        )
        assertThat(woke).containsExactly(GestureAction.WakeActivated)
        assertThat(sm.phase).isEqualTo(ClutchPhase.AWAKE)

        // Start pinch at x=0.40, then slide right to x=0.56 (+0.16 = +45s scrub preview).
        sm.step(
            GestureInput(
                timestampMs = 800L,
                modality = SensorModality.VISION_ROI,
                isVideoSession = true,
                handDetected = true,
                isPinching = true,
                palmX = 0.40f,
                palmY = 0.50f,
            ),
        )
        val preview = sm.step(
            GestureInput(
                timestampMs = 950L,
                modality = SensorModality.VISION_ROI,
                isVideoSession = true,
                handDetected = true,
                isPinching = true,
                palmX = 0.56f,
                palmY = 0.50f,
            ),
        )
        assertThat(sm.phase).isEqualTo(ClutchPhase.SCRUBBING)
        val previewAction = preview.filterIsInstance<GestureAction.ContinuousSeekPreview>().single()
        assertThat(previewAction.deltaMs).isGreaterThan(40_000L)
        assertThat(sm.snapshot(950L).hudLabel).startsWith("SCRUB +")

        // Release pinch -> commits seek.
        val commit = sm.step(
            GestureInput(
                timestampMs = 1100L,
                modality = SensorModality.VISION_ROI,
                isVideoSession = true,
                handDetected = true,
                isPinching = false,
                palmX = 0.56f,
                palmY = 0.50f,
            ),
        )
        assertThat(commit.filterIsInstance<GestureAction.ContinuousSeekCommit>()).hasSize(1)
        assertThat(sm.phase).isEqualTo(ClutchPhase.AWAKE)
    }

    @Test
    fun rapidWaveSilencesRingingCallEvenWhenDormant() {
        val sm = GestureStateMachine()
        val actions = sm.step(
            GestureInput(
                timestampMs = 250L,
                modality = SensorModality.DOPPLER,
                ringingCallOrAlarm = true,
                dopplerEvent = DopplerEvent.RAPID_WAVE,
                dopplerEventSeq = 7,
            ),
        )
        assertThat(actions).containsExactly(GestureAction.SilenceRingerOrAlarm)
    }

    @Test
    fun fistClenchAndLongHoldEmitTvActionsWhenAwake() {
        val sm = GestureStateMachine(wakeHoldMs = 600L, inactivityTimeoutMs = 4500L)
        sm.step(
            GestureInput(
                timestampMs = 0L,
                modality = SensorModality.VISION_ROI,
                handDetected = true,
                isOpenPalm = true,
                isSteadyPalmHold = true,
            ),
        )
        sm.step(
            GestureInput(
                timestampMs = 650L,
                modality = SensorModality.VISION_ROI,
                handDetected = true,
                isOpenPalm = true,
                isSteadyPalmHold = true,
            ),
        )
        assertThat(sm.phase).isEqualTo(ClutchPhase.AWAKE)

        val clench = sm.step(
            GestureInput(
                timestampMs = 1200L,
                modality = SensorModality.VISION_ROI,
                handDetected = true,
                isFist = true,
            ),
        )
        assertThat(clench).containsExactly(GestureAction.FistClench)
    }
}
