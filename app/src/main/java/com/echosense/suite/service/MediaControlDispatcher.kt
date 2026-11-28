package com.echosense.suite.service

import android.content.Context
import android.media.AudioManager
import android.media.session.PlaybackState
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import com.echosense.suite.data.VerticalControlMode
import com.echosense.suite.gesture.GestureAction
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

class MediaControlDispatcher(private val context: Context) {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private var scrubAnchorPosMs: Long? = null
    private var lastLiveSeekSentMs: Long = 0L

    fun execute(
        action: GestureAction,
        verticalMode: VerticalControlMode,
        accessibilityFallbackEnabled: Boolean,
    ): String? {
        val controller = MediaNotificationListener.activeController
        val playbackState = controller?.playbackState
        val controls = controller?.transportControls

        return when (action) {
            is GestureAction.FistClench,
            is GestureAction.PlayPause -> {
                if (controls != null && playbackState != null) {
                    if (playbackState.state == PlaybackState.STATE_PLAYING) {
                        controls.pause()
                        "PAUSED"
                    } else {
                        controls.play()
                        "PLAYING"
                    }
                } else {
                    dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                    "PLAY / PAUSE"
                }
            }

            is GestureAction.PreviousOrSeekBack -> {
                if (action.isVideo) {
                    val state = playbackState
                    val supportsSeek = state != null &&
                        (state.actions and PlaybackState.ACTION_SEEK_TO) != 0L
                    if (controls != null && supportsSeek && state != null) {
                        val target = (state.position - 10_000L).coerceAtLeast(0L)
                        controls.seekTo(target)
                        "-10s"
                    } else if (accessibilityFallbackEnabled &&
                        GestureAccessibilityService.instance?.dispatchDoubleTapSeek(forward = false) == true
                    ) {
                        "-10s (TAP)"
                    } else {
                        controls?.skipToPrevious() ?: dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                        "PREV"
                    }
                } else {
                    controls?.skipToPrevious() ?: dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                    "PREV"
                }
            }

            is GestureAction.NextOrSeekForward -> {
                if (action.isVideo) {
                    val state = playbackState
                    val supportsSeek = state != null &&
                        (state.actions and PlaybackState.ACTION_SEEK_TO) != 0L
                    if (controls != null && supportsSeek && state != null) {
                        val duration = MediaNotificationListener.mediaState.value.durationMs
                        val rawTarget = state.position + 10_000L
                        val target = if (duration > 0L) rawTarget.coerceAtMost(duration) else rawTarget
                        controls.seekTo(target)
                        "+10s"
                    } else if (accessibilityFallbackEnabled &&
                        GestureAccessibilityService.instance?.dispatchDoubleTapSeek(forward = true) == true
                    ) {
                        "+10s (TAP)"
                    } else {
                        controls?.skipToNext() ?: dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
                        "NEXT"
                    }
                } else {
                    controls?.skipToNext() ?: dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
                    "NEXT"
                }
            }

            is GestureAction.SilenceRingerOrAlarm -> {
                runCatching {
                    audioManager.adjustStreamVolume(AudioManager.STREAM_ALARM, AudioManager.ADJUST_MUTE, 0)
                    audioManager.adjustStreamVolume(AudioManager.STREAM_RING, AudioManager.ADJUST_MUTE, 0)
                }
                if (playbackState?.state == PlaybackState.STATE_PLAYING) {
                    controls?.pause()
                }
                "SILENCED"
            }

            is GestureAction.ContinuousSeekPreview -> {
                val anchor = scrubAnchorPosMs ?: (playbackState?.position ?: 0L).also {
                    scrubAnchorPosMs = it
                }
                val now = SystemClock.uptimeMillis()
                if (controls != null && (now - lastLiveSeekSentMs) >= 160L) {
                    lastLiveSeekSentMs = now
                    val duration = MediaNotificationListener.mediaState.value.durationMs
                    val target = (anchor + action.deltaMs).let {
                        if (duration > 0L) it.coerceIn(0L, duration) else it.coerceAtLeast(0L)
                    }
                    controls.seekTo(target)
                }
                formatScrubLabel(action.deltaMs)
            }

            is GestureAction.ContinuousSeekCommit -> {
                val anchor = scrubAnchorPosMs ?: (playbackState?.position ?: 0L)
                scrubAnchorPosMs = null
                val duration = MediaNotificationListener.mediaState.value.durationMs
                val target = (anchor + action.deltaMs).let {
                    if (duration > 0L) it.coerceIn(0L, duration) else it.coerceAtLeast(0L)
                }
                if (controls != null &&
                    playbackState != null &&
                    (playbackState.actions and PlaybackState.ACTION_SEEK_TO) != 0L
                ) {
                    controls.seekTo(target)
                } else if (accessibilityFallbackEnabled && abs(action.deltaMs) >= 5_000L) {
                    GestureAccessibilityService.instance?.dispatchDoubleTapSeek(forward = action.deltaMs > 0L)
                }
                "AWAKE"
            }

            is GestureAction.AdjustVerticalLevel -> {
                when (verticalMode) {
                    VerticalControlMode.VOLUME -> adjustMusicVolume(action.deltaPercent)
                    VerticalControlMode.BRIGHTNESS -> adjustBrightness(action.deltaPercent)
                }
            }

            GestureAction.WakeActivated -> "AWAKE"
            GestureAction.BackAction,
            GestureAction.LongHoldHome,
            GestureAction.SleepTimeout -> null
        }
    }

    private fun dispatchMediaKey(keyCode: Int) {
        val down = KeyEvent(KeyEvent.ACTION_DOWN, keyCode)
        val up = KeyEvent(KeyEvent.ACTION_UP, keyCode)
        audioManager.dispatchMediaKeyEvent(down)
        audioManager.dispatchMediaKeyEvent(up)
    }

    private fun adjustMusicVolume(deltaPercent: Int): String {
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val curPct = ((curVol.toFloat() / maxVol) * 100f).roundToInt()
        val nextPct = (curPct + deltaPercent).coerceIn(0, 100)
        val nextStep = ((nextPct / 100f) * maxVol).roundToInt().coerceIn(0, maxVol)
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, nextStep, 0)
        val actualPct = ((nextStep.toFloat() / maxVol) * 100f).roundToInt()
        return "VOL $actualPct%"
    }

    private fun adjustBrightness(deltaPercent: Int): String {
        val resolver = context.contentResolver
        val cur = runCatching {
            Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, 128)
        }.getOrDefault(128)
        val curPct = ((cur / 255f) * 100f).roundToInt()
        val nextPct = (curPct + deltaPercent).coerceIn(5, 100)
        val nextVal = ((nextPct / 100f) * 255f).roundToInt().coerceIn(12, 255)
        if (Settings.System.canWrite(context)) {
            runCatching {
                Settings.System.putInt(
                    resolver,
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
                )
                Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, nextVal)
            }
            return "BRT $nextPct%"
        }
        return "BRT (NO PERM)"
    }

    private fun formatScrubLabel(deltaMs: Long): String {
        val sign = if (deltaMs >= 0L) "+" else "-"
        val totalSec = abs(deltaMs) / 1000L
        val mins = totalSec / 60L
        val secs = totalSec % 60L
        return String.format(Locale.US, "SCRUB %s%d:%02d", sign, mins, secs)
    }
}
