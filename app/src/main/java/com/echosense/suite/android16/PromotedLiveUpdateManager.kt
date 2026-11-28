package com.echosense.suite.android16

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import com.echosense.suite.MainActivity

data class LiveUpdateEligibilityStatus(
    val apiLevel: Int,
    val supportsAndroid16Promoted: Boolean,
    val canPostPromoted: Boolean,
    val lastHasPromotableCharacteristics: Boolean,
    val statusMessage: String,
)

/**
 * Android 16 (API 36) Promoted Live Update notifications using NotificationCompat.ProgressStyle
 * with strict compliance checks (ongoing, non-colorized, standard/progress style, no RemoteViews,
 * shortCriticalText <= 7 chars, importance >= DEFAULT).
 */
class PromotedLiveUpdateManager(context: Context) {

    companion object {
        const val LIVE_CHANNEL_ID = "echosense_live_updates"
        const val LIVE_NOTIFICATION_ID = 3072
    }

    private val appContext = context.applicationContext
    private val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    init {
        ensureChannel()
    }

    private fun ensureChannel() {
        val channel = NotificationChannel(
            LIVE_CHANNEL_ID,
            "EchoSense Live Lab Progress",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "Live progress chips for CertiAPT calibration, room scans, and acoustic sweeps"
            setSound(null, null)
            enableVibration(false)
        }
        nm.createNotificationChannel(channel)
    }

    fun getStatus(): LiveUpdateEligibilityStatus {
        val isApi36 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA
        val canPost = if (isApi36) {
            runCatching { nm.canPostPromotedNotifications() }.getOrDefault(false)
        } else {
            false
        }
        val msg = when {
            !isApi36 -> "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · Standard Progress notification fallback"
            canPost -> "Android 16 Promoted Live Updates permitted by system"
            else -> "Android 16 Live Update toggle disabled in system notification settings"
        }
        return LiveUpdateEligibilityStatus(
            apiLevel = Build.VERSION.SDK_INT,
            supportsAndroid16Promoted = isApi36,
            canPostPromoted = canPost,
            lastHasPromotableCharacteristics = isApi36,
            statusMessage = msg,
        )
    }

    fun buildPromotionSettingsIntent(): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, appContext.packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, appContext.packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    fun postLabProgress(
        title: String,
        subtitle: String,
        shortChipText: String,
        progress01: Float,
    ): LiveUpdateEligibilityStatus {
        val pct = (progress01.coerceIn(0f, 1f) * 100f).toInt().coerceIn(0, 100)
        val remaining = (100 - pct).coerceAtLeast(0)
        val segments = buildList {
            if (pct > 0) {
                add(NotificationCompat.ProgressStyle.Segment(pct).setColor(0xFF22D3EE.toInt()))
            }
            if (remaining > 0) {
                add(NotificationCompat.ProgressStyle.Segment(remaining).setColor(0xFF27272A.toInt()))
            }
        }
        val style = NotificationCompat.ProgressStyle()
            .setProgress(pct)
            .setProgressSegments(segments)

        val tapIntent = PendingIntent.getActivity(
            appContext,
            101,
            Intent(appContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification: Notification = NotificationCompat.Builder(appContext, LIVE_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setShortCriticalText(shortChipText.take(7))
            .setOngoing(true)
            .setColorized(false)
            .setGroupSummary(false)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setStyle(style)
            .setContentIntent(tapIntent)
            .setRequestPromotedOngoing(true)
            .build()

        nm.notify(LIVE_NOTIFICATION_ID, notification)

        val isApi36 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA
        val hasChars = if (isApi36) {
            runCatching { notification.hasPromotableCharacteristics() }.getOrDefault(false)
        } else {
            false
        }
        val canPost = if (isApi36) {
            runCatching { nm.canPostPromotedNotifications() }.getOrDefault(false)
        } else {
            false
        }
        return LiveUpdateEligibilityStatus(
            apiLevel = Build.VERSION.SDK_INT,
            supportsAndroid16Promoted = isApi36,
            canPostPromoted = canPost,
            lastHasPromotableCharacteristics = hasChars,
            statusMessage = if (isApi36) {
                "Posted Live Update '$shortChipText' ($pct%) · promotable=$hasChars · systemAllowed=$canPost"
            } else {
                "Posted Progress Notification '$shortChipText' ($pct%) · API ${Build.VERSION.SDK_INT}"
            },
        )
    }

    fun cancelLiveUpdate() {
        nm.cancel(LIVE_NOTIFICATION_ID)
    }
}
