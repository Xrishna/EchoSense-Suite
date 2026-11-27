package com.echosense.suite.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.tvHubDataStore by preferencesDataStore(name = "echosense_tv_hub")

enum class TvTransportType {
    ATV_REMOTE_V2,
    WIRELESS_ADB,
}

enum class TvControlMode {
    BROWSE_MENU,
    VIDEO_PLAYBACK,
}

@Serializable
data class SavedTvDevice(
    val id: String,
    val name: String,
    val host: String,
    val remotePort: Int = 6466,
    val pairingPort: Int = 6467,
    val adbPort: Int = 5555,
    val transport: TvTransportType = TvTransportType.ATV_REMOTE_V2,
    val paired: Boolean = false,
)

data class TvHubPrefsState(
    val savedDevices: List<SavedTvDevice> = emptyList(),
    val activeDeviceId: String? = null,
    val controlMode: TvControlMode = TvControlMode.BROWSE_MENU,
    val tabletopGesturesEnabled: Boolean = false,
)

class TvHubRepository(private val context: Context) {
    private val json = Json { ignoreUnknownKeys = true }

    private object Keys {
        val DEVICES_JSON = stringPreferencesKey("saved_devices_json")
        val ACTIVE_ID = stringPreferencesKey("active_device_id")
        val CONTROL_MODE = stringPreferencesKey("control_mode")
        val TABLETOP_ENABLED = stringPreferencesKey("tabletop_enabled")
    }

    val stateFlow: Flow<TvHubPrefsState> = context.tvHubDataStore.data.map { prefs ->
        val rawDevices = prefs[Keys.DEVICES_JSON]
        val devices = if (rawDevices.isNullOrBlank()) {
            emptyList()
        } else {
            runCatching { json.decodeFromString<List<SavedTvDevice>>(rawDevices) }
                .getOrDefault(emptyList())
        }
        val mode = prefs[Keys.CONTROL_MODE]?.let { name ->
            TvControlMode.entries.firstOrNull { it.name == name }
        } ?: TvControlMode.BROWSE_MENU

        TvHubPrefsState(
            savedDevices = devices,
            activeDeviceId = prefs[Keys.ACTIVE_ID],
            controlMode = mode,
            tabletopGesturesEnabled = prefs[Keys.TABLETOP_ENABLED] == "true",
        )
    }

    suspend fun upsertDevice(device: SavedTvDevice, setActive: Boolean = true) {
        context.tvHubDataStore.edit { prefs ->
            val current = prefs[Keys.DEVICES_JSON]?.let {
                runCatching { json.decodeFromString<List<SavedTvDevice>>(it) }.getOrDefault(emptyList())
            }.orEmpty()
            val updated = (listOf(device) + current.filterNot { it.id == device.id || (it.host == device.host && it.transport == device.transport) }).take(10)
            prefs[Keys.DEVICES_JSON] = json.encodeToString(updated)
            if (setActive) {
                prefs[Keys.ACTIVE_ID] = device.id
            }
        }
    }

    suspend fun removeDevice(deviceId: String) {
        context.tvHubDataStore.edit { prefs ->
            val current = prefs[Keys.DEVICES_JSON]?.let {
                runCatching { json.decodeFromString<List<SavedTvDevice>>(it) }.getOrDefault(emptyList())
            }.orEmpty()
            val updated = current.filterNot { it.id == deviceId }
            prefs[Keys.DEVICES_JSON] = json.encodeToString(updated)
            if (prefs[Keys.ACTIVE_ID] == deviceId) {
                updated.firstOrNull()?.let { prefs[Keys.ACTIVE_ID] = it.id } ?: prefs.remove(Keys.ACTIVE_ID)
            }
        }
    }

    suspend fun setControlMode(mode: TvControlMode) {
        context.tvHubDataStore.edit { prefs ->
            prefs[Keys.CONTROL_MODE] = mode.name
        }
    }

    suspend fun setTabletopEnabled(enabled: Boolean) {
        context.tvHubDataStore.edit { prefs ->
            prefs[Keys.TABLETOP_ENABLED] = if (enabled) "true" else "false"
        }
    }
}
