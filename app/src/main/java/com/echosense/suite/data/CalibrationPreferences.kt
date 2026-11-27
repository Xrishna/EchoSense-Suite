package com.echosense.suite.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.calibrationDataStore by preferencesDataStore(name = "echosense_calibration")

data class AcousticCalibrationProfile(
    val chirpLowHz: Float = 15_000f,
    val chirpHighHz: Float = 20_000f,
    val clutterThreshold: Float = 0.15f,
    val echoGain: Float = 0.12f,
    val outputGain: Float = 0.40f,
    val dopplerLeftHz: Float = 18_500f,
    val dopplerRightHz: Float = 19_800f,
    val dopplerSensitivity: Float = 1.0f,
    val measuredRolloffHz: Float = 20_000f,
    val lastCalibratedEpochMs: Long = 0L,
)

class CalibrationRepository(private val context: Context) {
    private object Keys {
        val CHIRP_LOW_HZ = floatPreferencesKey("chirp_low_hz")
        val CHIRP_HIGH_HZ = floatPreferencesKey("chirp_high_hz")
        val CLUTTER_THRESHOLD = floatPreferencesKey("clutter_threshold")
        val ECHO_GAIN = floatPreferencesKey("echo_gain")
        val OUTPUT_GAIN = floatPreferencesKey("output_gain")
        val DOPPLER_LEFT_HZ = floatPreferencesKey("doppler_left_hz")
        val DOPPLER_RIGHT_HZ = floatPreferencesKey("doppler_right_hz")
        val DOPPLER_SENSITIVITY = floatPreferencesKey("doppler_sensitivity")
        val MEASURED_ROLLOFF_HZ = floatPreferencesKey("measured_rolloff_hz")
        val LAST_CALIBRATED_MS = longPreferencesKey("last_calibrated_ms")
    }

    val profileFlow: Flow<AcousticCalibrationProfile> = context.calibrationDataStore.data.map { prefs ->
        AcousticCalibrationProfile(
            chirpLowHz = prefs[Keys.CHIRP_LOW_HZ] ?: 15_000f,
            chirpHighHz = prefs[Keys.CHIRP_HIGH_HZ] ?: 20_000f,
            clutterThreshold = prefs[Keys.CLUTTER_THRESHOLD] ?: 0.15f,
            echoGain = prefs[Keys.ECHO_GAIN] ?: 0.12f,
            outputGain = prefs[Keys.OUTPUT_GAIN] ?: 0.40f,
            dopplerLeftHz = prefs[Keys.DOPPLER_LEFT_HZ] ?: 18_500f,
            dopplerRightHz = prefs[Keys.DOPPLER_RIGHT_HZ] ?: 19_800f,
            dopplerSensitivity = prefs[Keys.DOPPLER_SENSITIVITY] ?: 1.0f,
            measuredRolloffHz = prefs[Keys.MEASURED_ROLLOFF_HZ] ?: 20_000f,
            lastCalibratedEpochMs = prefs[Keys.LAST_CALIBRATED_MS] ?: 0L,
        )
    }

    suspend fun saveProfile(profile: AcousticCalibrationProfile) {
        context.calibrationDataStore.edit { prefs ->
            prefs[Keys.CHIRP_LOW_HZ] = profile.chirpLowHz
            prefs[Keys.CHIRP_HIGH_HZ] = profile.chirpHighHz
            prefs[Keys.CLUTTER_THRESHOLD] = profile.clutterThreshold
            prefs[Keys.ECHO_GAIN] = profile.echoGain
            prefs[Keys.OUTPUT_GAIN] = profile.outputGain
            prefs[Keys.DOPPLER_LEFT_HZ] = profile.dopplerLeftHz
            prefs[Keys.DOPPLER_RIGHT_HZ] = profile.dopplerRightHz
            prefs[Keys.DOPPLER_SENSITIVITY] = profile.dopplerSensitivity
            prefs[Keys.MEASURED_ROLLOFF_HZ] = profile.measuredRolloffHz
            prefs[Keys.LAST_CALIBRATED_MS] = profile.lastCalibratedEpochMs
        }
    }
}
