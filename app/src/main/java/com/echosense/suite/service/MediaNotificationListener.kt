package com.echosense.suite.service

import android.app.Notification
import android.content.ComponentName
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ActiveMediaState(
    val packageName: String = "",
    val title: String = "No active media",
    val isPlaying: Boolean = false,
    val isVideo: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val supportsSeek: Boolean = false,
    val ringingCallOrAlarm: Boolean = false,
) {
    val isMediaOrAlertActive: Boolean
        get() = isPlaying || ringingCallOrAlarm
}

class MediaNotificationListener : NotificationListenerService() {

    companion object {
        private val VIDEO_PACKAGE_HINTS = listOf(
            "youtube", "vlc", "mxtech", "mpv", "lumaxr", "netflix", "amazon.avod",
            "disney", "twitch", "plex", "jellyfin", "kodi", "chrome", "firefox",
            "bilibili", "dailymotion", "tiktok", "instagram", "exoplayer", "video",
        )
        private val AUDIO_PACKAGE_HINTS = listOf(
            "spotify", "music", "pandora", "tidal", "soundcloud", "audible",
            "pocketcasts", "bandcamp", "podcast", "deezer", "poweramp",
        )

        private val _listenerConnected = MutableStateFlow(false)
        val listenerConnected: StateFlow<Boolean> = _listenerConnected.asStateFlow()

        private val _mediaState = MutableStateFlow(ActiveMediaState())
        val mediaState: StateFlow<ActiveMediaState> = _mediaState.asStateFlow()

        @Volatile
        var activeController: MediaController? = null
            private set

        fun refreshFromFallback(audioManager: AudioManager, selfOutputActive: Boolean = false) {
            if (_listenerConnected.value) return
            val mediaStreamCount = audioManager.activePlaybackConfigurations.count { cfg ->
                val usage = cfg.audioAttributes.usage
                usage == AudioAttributes.USAGE_MEDIA || usage == AudioAttributes.USAGE_GAME
            }
            val externalMusicActive = if (selfOutputActive) {
                mediaStreamCount >= 2
            } else {
                mediaStreamCount >= 1 || audioManager.isMusicActive
            }
            val ringerActive = audioManager.mode == AudioManager.MODE_RINGTONE
            _mediaState.value = _mediaState.value.copy(
                title = if (externalMusicActive) "System Audio Active" else "No active media",
                isPlaying = externalMusicActive,
                ringingCallOrAlarm = ringerActive,
            )
        }
    }

    private var sessionManager: MediaSessionManager? = null
    private var observedController: MediaController? = null

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        updateActiveController(controllers.orEmpty())
    }

    private val controllerCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            publishControllerState(observedController)
        }

        override fun onMetadataChanged(metadata: MediaMetadata?) {
            publishControllerState(observedController)
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        _listenerConnected.value = true
        sessionManager = getSystemService(MediaSessionManager::class.java)
        val component = ComponentName(this, MediaNotificationListener::class.java)
        runCatching {
            sessionManager?.addOnActiveSessionsChangedListener(sessionsListener, component)
            val controllers = sessionManager?.getActiveSessions(component).orEmpty()
            updateActiveController(controllers)
        }
        evaluateActiveNotifications()
    }

    override fun onListenerDisconnected() {
        _listenerConnected.value = false
        runCatching { sessionManager?.removeOnActiveSessionsChangedListener(sessionsListener) }
        observedController?.unregisterCallback(controllerCallback)
        observedController = null
        activeController = null
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        evaluateActiveNotifications()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        evaluateActiveNotifications()
    }

    private fun updateActiveController(controllers: List<MediaController>) {
        val preferred = controllers.firstOrNull {
            it.playbackState?.state == PlaybackState.STATE_PLAYING
        } ?: controllers.firstOrNull()

        if (observedController?.sessionToken != preferred?.sessionToken) {
            observedController?.unregisterCallback(controllerCallback)
            observedController = preferred
            activeController = preferred
            observedController?.registerCallback(controllerCallback)
        }
        publishControllerState(preferred)
    }

    private fun publishControllerState(controller: MediaController?) {
        if (controller == null) {
            _mediaState.value = ActiveMediaState(ringingCallOrAlarm = _mediaState.value.ringingCallOrAlarm)
            return
        }
        val pb = controller.playbackState
        val meta = controller.metadata
        val playing = pb?.state == PlaybackState.STATE_PLAYING || pb?.state == PlaybackState.STATE_BUFFERING
        val duration = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: controller.packageName
        val actions = pb?.actions ?: 0L
        val supportsSeek = (actions and PlaybackState.ACTION_SEEK_TO) != 0L

        _mediaState.value = _mediaState.value.copy(
            packageName = controller.packageName,
            title = title,
            isPlaying = playing,
            isVideo = inferIsVideo(controller.packageName, meta, duration),
            positionMs = pb?.position ?: 0L,
            durationMs = duration,
            supportsSeek = supportsSeek,
        )
    }

    private fun inferIsVideo(pkg: String, meta: MediaMetadata?, durationMs: Long): Boolean {
        val lower = pkg.lowercase()
        if (VIDEO_PACKAGE_HINTS.any { lower.contains(it) }) return true
        if (AUDIO_PACKAGE_HINTS.any { lower.contains(it) }) return false
        val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
        val album = meta?.getString(MediaMetadata.METADATA_KEY_ALBUM)
        return artist.isNullOrBlank() && album.isNullOrBlank() && durationMs > 0L
    }

    private fun evaluateActiveNotifications() {
        val active = runCatching { activeNotifications }.getOrNull().orEmpty()
        val alerting = active.any { sbn ->
            val n = sbn.notification
            val isCallOrAlarm = n.category == Notification.CATEGORY_CALL ||
                n.category == Notification.CATEGORY_ALARM
            val isInsistent = (n.flags and Notification.FLAG_INSISTENT) != 0
            val pkg = sbn.packageName.lowercase()
            val isClockOrDialer = (pkg.contains("deskclock") || pkg.contains("clock") || pkg.contains("telecom")) &&
                n.fullScreenIntent != null
            isCallOrAlarm || isInsistent || isClockOrDialer
        }
        _mediaState.value = _mediaState.value.copy(ringingCallOrAlarm = alerting)
    }
}
