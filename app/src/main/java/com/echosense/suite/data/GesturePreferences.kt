package com.echosense.suite.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.gestureDataStore by preferencesDataStore(name = "echosense_gestures")

enum class VerticalControlMode {
    VOLUME,
    BRIGHTNESS;

    companion object {
        fun fromName(name: String?): VerticalControlMode =
            entries.firstOrNull { it.name == name } ?: VOLUME
    }
}

data class GestureSettings(
    val precisionPinchEnabled: Boolean = false,
    val requireWakeClutch: Boolean = true,
    val autoSleepWhenMediaIdle: Boolean = true,
    val accessibilityFallbackEnabled: Boolean = true,
    val verticalControlMode: VerticalControlMode = VerticalControlMode.VOLUME,
)

class GestureSettingsRepository(private val context: Context) {
    private object Keys {
        val PRECISION_PINCH = booleanPreferencesKey("precision_pinch")
        val REQUIRE_WAKE_CLUTCH = booleanPreferencesKey("require_wake_clutch")
        val AUTO_SLEEP_IDLE = booleanPreferencesKey("auto_sleep_idle")
        val ACCESSIBILITY_FALLBACK = booleanPreferencesKey("accessibility_fallback")
        val VERTICAL_MODE = stringPreferencesKey("vertical_mode")
    }

    val settingsFlow: Flow<GestureSettings> = context.gestureDataStore.data.map { prefs ->
        GestureSettings(
            precisionPinchEnabled = prefs[Keys.PRECISION_PINCH] ?: false,
            requireWakeClutch = prefs[Keys.REQUIRE_WAKE_CLUTCH] ?: true,
            autoSleepWhenMediaIdle = prefs[Keys.AUTO_SLEEP_IDLE] ?: true,
            accessibilityFallbackEnabled = prefs[Keys.ACCESSIBILITY_FALLBACK] ?: true,
            verticalControlMode = VerticalControlMode.fromName(prefs[Keys.VERTICAL_MODE]),
        )
    }

    suspend fun save(settings: GestureSettings) {
        context.gestureDataStore.edit { prefs ->
            prefs[Keys.PRECISION_PINCH] = settings.precisionPinchEnabled
            prefs[Keys.REQUIRE_WAKE_CLUTCH] = settings.requireWakeClutch
            prefs[Keys.AUTO_SLEEP_IDLE] = settings.autoSleepWhenMediaIdle
            prefs[Keys.ACCESSIBILITY_FALLBACK] = settings.accessibilityFallbackEnabled
            prefs[Keys.VERTICAL_MODE] = settings.verticalControlMode.name
        }
    }
}
