package com.echosense.suite.tv

import android.content.Context
import android.os.SystemClock
import com.echosense.suite.data.SavedTvDevice
import com.echosense.suite.data.TvControlMode
import com.echosense.suite.data.TvHubPrefsState
import com.echosense.suite.data.TvHubRepository
import com.echosense.suite.data.TvTransportType
import com.echosense.suite.gesture.GestureAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.abs

data class TvCommandLog(
    val timestampMs: Long,
    val keyLabel: String,
    val transport: TvTransportType,
    val mode: TvControlMode,
)

data class TvHubSnapshot(
    val prefs: TvHubPrefsState = TvHubPrefsState(),
    val activeDevice: SavedTvDevice? = null,
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val awaitingAdbAuthPrompt: Boolean = false,
    val latencyMs: Long = 0L,
    val currentApp: String = "",
    val volumeLevel: Int = 0,
    val volumeMax: Int = 100,
    val pairingState: TvPairingState = TvPairingState.Idle,
    val discoveredDevices: List<DiscoveredTvDevice> = emptyList(),
    val isScanning: Boolean = false,
    val connectionError: String? = null,
    val recentCommands: List<TvCommandLog> = emptyList(),
)

class TvHubController private constructor(context: Context) {

    companion object {
        @Volatile
        private var instance: TvHubController? = null

        fun getInstance(context: Context): TvHubController =
            instance ?: synchronized(this) {
                instance ?: TvHubController(context.applicationContext).also { instance = it }
            }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val repository = TvHubRepository(context)
    private val certStore = TvCertificateStore(context)
    private val atvClient = AndroidTvRemoteClient(certStore)
    private val adbClient = WirelessAdbClient(context)
    private val discoveryManager = TvDiscoveryManager(context)

    private val _snapshot = MutableStateFlow(TvHubSnapshot())
    val snapshot: StateFlow<TvHubSnapshot> = _snapshot.asStateFlow()

    @Volatile
    private var activeTransport: TvTransportType? = null
    private var lastContinuousSeekPulseMs = 0L

    init {
        scope.launch {
            combine(
                repository.stateFlow,
                atvClient.connectionState,
                adbClient.state,
                atvClient.pairingState,
                discoveryManager.devices,
            ) { prefs, atv, adb, pairing, discovered ->
                val activeDevice = prefs.savedDevices.firstOrNull { it.id == prefs.activeDeviceId }
                    ?: prefs.savedDevices.firstOrNull()
                val useAdb = activeTransport == TvTransportType.WIRELESS_ADB ||
                    (activeTransport == null && activeDevice?.transport == TvTransportType.WIRELESS_ADB)

                val connected = if (useAdb) adb.connected else atv.connected
                val connecting = if (useAdb) adb.connecting else atv.connecting
                val latency = if (useAdb) adb.latencyMs else atv.latencyMs
                val err = if (useAdb) adb.error else atv.error

                _snapshot.value.copy(
                    prefs = prefs,
                    activeDevice = activeDevice,
                    connected = connected,
                    connecting = connecting,
                    awaitingAdbAuthPrompt = useAdb && adb.awaitingAuthPrompt,
                    latencyMs = latency,
                    currentApp = if (!useAdb) atv.currentApp else "Wireless ADB Shell",
                    volumeLevel = atv.volumeLevel,
                    volumeMax = atv.volumeMax,
                    pairingState = pairing,
                    discoveredDevices = discovered,
                    isScanning = discoveryManager.isScanning.value,
                    connectionError = err,
                )
            }.collect { updated ->
                _snapshot.value = updated
            }
        }
        scope.launch {
            discoveryManager.isScanning.collect { scanning ->
                _snapshot.update { it.copy(isScanning = scanning) }
            }
        }
    }

    fun isTabletopSessionActive(): Boolean {
        val s = _snapshot.value
        return s.prefs.tabletopGesturesEnabled && s.connected
    }

    fun startLanScan() = discoveryManager.startDiscovery()
    fun stopLanScan() = discoveryManager.stopDiscovery()

    fun startAtvPairing(host: String, pairingPort: Int = 6467) {
        scope.launch {
            atvClient.startPairing(host.trim(), pairingPort)
        }
    }

    fun submitAtvPin(pinHex: String, deviceNameHint: String? = null, remotePort: Int = 6466, pairingPort: Int = 6467) {
        scope.launch {
            val pairState = atvClient.pairingState.value
            val host = when (pairState) {
                is TvPairingState.AwaitingPin -> pairState.host
                else -> return@launch
            }
            val result = atvClient.submitPairingPin(pinHex)
            result.onSuccess { serverName ->
                val name = deviceNameHint?.takeIf { it.isNotBlank() } ?: serverName
                val device = SavedTvDevice(
                    id = "ATV_${host}:$remotePort",
                    name = name,
                    host = host,
                    remotePort = remotePort,
                    pairingPort = pairingPort,
                    transport = TvTransportType.ATV_REMOTE_V2,
                    paired = true,
                )
                repository.upsertDevice(device, setActive = true)
                connectDevice(device)
            }
        }
    }

    fun cancelAtvPairing() = atvClient.cancelPairing()

    fun connectManualAdb(host: String, port: Int = 5555, name: String? = null) {
        val cleanHost = host.trim()
        if (cleanHost.isEmpty()) return
        val device = SavedTvDevice(
            id = "ADB_${cleanHost}:$port",
            name = name?.takeIf { it.isNotBlank() } ?: "ADB Projector ($cleanHost)",
            host = cleanHost,
            adbPort = port,
            transport = TvTransportType.WIRELESS_ADB,
            paired = true,
        )
        scope.launch {
            repository.upsertDevice(device, setActive = true)
            connectDevice(device)
        }
    }

    fun connectDevice(device: SavedTvDevice) {
        disconnect()
        activeTransport = device.transport
        scope.launch { repository.upsertDevice(device, setActive = true) }
        when (device.transport) {
            TvTransportType.ATV_REMOTE_V2 -> atvClient.connect(device.host, device.remotePort, device.name)
            TvTransportType.WIRELESS_ADB -> adbClient.connect(device.host, device.adbPort)
        }
    }

    fun disconnect() {
        atvClient.disconnect()
        adbClient.disconnect()
    }

    fun forgetDevice(deviceId: String) {
        if (_snapshot.value.activeDevice?.id == deviceId) {
            disconnect()
        }
        scope.launch { repository.removeDevice(deviceId) }
    }

    fun setControlMode(mode: TvControlMode) {
        scope.launch { repository.setControlMode(mode) }
    }

    fun toggleControlMode() {
        val next = if (_snapshot.value.prefs.controlMode == TvControlMode.BROWSE_MENU) {
            TvControlMode.VIDEO_PLAYBACK
        } else {
            TvControlMode.BROWSE_MENU
        }
        setControlMode(next)
    }

    fun setTabletopGesturesEnabled(enabled: Boolean) {
        scope.launch { repository.setTabletopEnabled(enabled) }
    }

    fun sendKey(keyCode: Int, label: String): Boolean {
        val transport = activeTransport ?: _snapshot.value.activeDevice?.transport ?: return false
        val ok = when (transport) {
            TvTransportType.ATV_REMOTE_V2 -> atvClient.sendKey(keyCode)
            TvTransportType.WIRELESS_ADB -> adbClient.sendKey(keyCode)
        }
        if (ok) {
            val mode = _snapshot.value.prefs.controlMode
            val entry = TvCommandLog(
                timestampMs = System.currentTimeMillis(),
                keyLabel = label,
                transport = transport,
                mode = mode,
            )
            _snapshot.update { prev ->
                prev.copy(recentCommands = (listOf(entry) + prev.recentCommands).take(16))
            }
        }
        return ok
    }

    fun dispatchGestureAction(action: GestureAction): String? {
        val mode = _snapshot.value.prefs.controlMode
        return when (mode) {
            TvControlMode.BROWSE_MENU -> dispatchBrowseAction(action)
            TvControlMode.VIDEO_PLAYBACK -> dispatchPlaybackAction(action)
        }
    }

    private fun dispatchBrowseAction(action: GestureAction): String? = when (action) {
        is GestureAction.PreviousOrSeekBack -> {
            sendKey(TvKeyCodes.DPAD_LEFT, "DPAD_LEFT")
            "TV · LEFT"
        }
        is GestureAction.NextOrSeekForward -> {
            sendKey(TvKeyCodes.DPAD_RIGHT, "DPAD_RIGHT")
            "TV · RIGHT"
        }
        is GestureAction.FistClench,
        is GestureAction.PlayPause -> {
            sendKey(TvKeyCodes.DPAD_CENTER, "DPAD_CENTER (OK)")
            "TV · OK"
        }
        is GestureAction.BackAction -> {
            sendKey(TvKeyCodes.BACK, "BACK")
            "TV · BACK"
        }
        is GestureAction.LongHoldHome -> {
            sendKey(TvKeyCodes.HOME, "HOME")
            "TV · HOME"
        }
        is GestureAction.AdjustVerticalLevel -> {
            if (action.deltaPercent > 0) {
                sendKey(TvKeyCodes.DPAD_UP, "DPAD_UP")
                "TV · UP"
            } else {
                sendKey(TvKeyCodes.DPAD_DOWN, "DPAD_DOWN")
                "TV · DOWN"
            }
        }
        is GestureAction.ContinuousSeekPreview -> {
            val now = SystemClock.uptimeMillis()
            if (abs(action.deltaMs) >= 8_000L && (now - lastContinuousSeekPulseMs) >= 240L) {
                lastContinuousSeekPulseMs = now
                if (action.deltaMs > 0) sendKey(TvKeyCodes.DPAD_RIGHT, "DPAD_RIGHT")
                else sendKey(TvKeyCodes.DPAD_LEFT, "DPAD_LEFT")
            }
            if (action.deltaMs >= 0) "TV · STEP ->" else "TV · <- STEP"
        }
        GestureAction.WakeActivated -> "TV · AWAKE"
        GestureAction.SilenceRingerOrAlarm -> {
            sendKey(TvKeyCodes.VOLUME_MUTE, "MUTE")
            "TV · MUTE"
        }
        else -> null
    }

    private fun dispatchPlaybackAction(action: GestureAction): String? = when (action) {
        is GestureAction.PreviousOrSeekBack -> {
            sendKey(TvKeyCodes.MEDIA_REWIND, "-10s REWIND")
            "TV · -10s"
        }
        is GestureAction.NextOrSeekForward -> {
            sendKey(TvKeyCodes.MEDIA_FAST_FORWARD, "+10s FORWARD")
            "TV · +10s"
        }
        is GestureAction.PlayPause,
        is GestureAction.FistClench -> {
            sendKey(TvKeyCodes.MEDIA_PLAY_PAUSE, "PLAY/PAUSE")
            "TV · PLAY/PAUSE"
        }
        is GestureAction.BackAction -> {
            sendKey(TvKeyCodes.BACK, "BACK")
            "TV · BACK"
        }
        is GestureAction.LongHoldHome -> {
            sendKey(TvKeyCodes.HOME, "HOME")
            "TV · HOME"
        }
        is GestureAction.AdjustVerticalLevel -> {
            if (action.deltaPercent > 0) {
                sendKey(TvKeyCodes.VOLUME_UP, "VOL +")
                "TV · VOL +"
            } else {
                sendKey(TvKeyCodes.VOLUME_DOWN, "VOL -")
                "TV · VOL -"
            }
        }
        is GestureAction.ContinuousSeekPreview -> {
            val now = SystemClock.uptimeMillis()
            if (abs(action.deltaMs) >= 6_000L && (now - lastContinuousSeekPulseMs) >= 200L) {
                lastContinuousSeekPulseMs = now
                if (action.deltaMs > 0) sendKey(TvKeyCodes.MEDIA_FAST_FORWARD, "SEEK >>")
                else sendKey(TvKeyCodes.MEDIA_REWIND, "SEEK <<")
            }
            val sec = action.deltaMs / 1000L
            if (sec >= 0) "TV · SEEK +${sec}s" else "TV · SEEK ${sec}s"
        }
        GestureAction.WakeActivated -> "TV · AWAKE"
        GestureAction.SilenceRingerOrAlarm -> {
            sendKey(TvKeyCodes.VOLUME_MUTE, "MUTE")
            "TV · MUTE"
        }
        else -> null
    }
}
