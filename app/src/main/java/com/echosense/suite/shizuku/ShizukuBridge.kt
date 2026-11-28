package com.echosense.suite.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import android.os.IBinder
import com.echosense.suite.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.lsposed.hiddenapibypass.HiddenApiBypass
import rikka.shizuku.Shizuku

enum class ShizukuCapabilityTier {
    UNAVAILABLE,
    WAITING_PERMISSION,
    ADB_SHELL_CONNECTED,
    ROOT_CONNECTED,
    UNSUPPORTED_ON_OEM,
}

data class ShizukuStatusSnapshot(
    val binderAlive: Boolean = false,
    val permissionGranted: Boolean = false,
    val serviceBound: Boolean = false,
    val tier: ShizukuCapabilityTier = ShizukuCapabilityTier.UNAVAILABLE,
    val uid: Int = -1,
    val splitAudioSupported: Boolean = false,
    val inputInjectionSupported: Boolean = false,
    val globalAudioEffectAttached: Boolean = false,
    val thermalSummary: String = "Standby",
    val statusDetail: String = "Shizuku not active (Tier A stock mode)",
)

/**
 * Manages optional Shizuku UserService connection + standard Android AudioEffect EQ/Dialogue fallback.
 */
class ShizukuBridge private constructor(context: Context) {

    companion object {
        private const val REQ_CODE = 1042

        @Volatile
        private var instance: ShizukuBridge? = null

        fun getInstance(context: Context): ShizukuBridge {
            return instance ?: synchronized(this) {
                instance ?: ShizukuBridge(context.applicationContext).also { instance = it }
            }
        }
    }

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var privilegedService: IShizukuPrivilegedService? = null
    private var equalizer: Equalizer? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null

    private val _status = MutableStateFlow(ShizukuStatusSnapshot())
    val status: StateFlow<ShizukuStatusSnapshot> = _status.asStateFlow()

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(appContext, ShizukuPrivilegedUserService::class.java),
        )
            .daemon(false)
            .processNameSuffix("shizuku_priv")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            privilegedService = IShizukuPrivilegedService.Stub.asInterface(service)
            probePrivilegedCapabilities()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            privilegedService = null
            _status.update {
                it.copy(
                    serviceBound = false,
                    tier = if (it.binderAlive) ShizukuCapabilityTier.WAITING_PERMISSION else ShizukuCapabilityTier.UNAVAILABLE,
                    statusDetail = "Shizuku UserService disconnected",
                )
            }
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        refreshState()
        if (_status.value.permissionGranted) {
            bindUserService()
        }
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        privilegedService = null
        _status.update {
            it.copy(
                binderAlive = false,
                serviceBound = false,
                tier = ShizukuCapabilityTier.UNAVAILABLE,
                statusDetail = "Shizuku binder offline",
            )
        }
    }

    private val permissionResultListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == REQ_CODE) {
            val granted = grantResult == PackageManager.PERMISSION_GRANTED
            _status.update {
                it.copy(
                    permissionGranted = granted,
                    tier = if (granted) ShizukuCapabilityTier.ADB_SHELL_CONNECTED else ShizukuCapabilityTier.WAITING_PERMISSION,
                    statusDetail = if (granted) "Shizuku permission granted" else "Shizuku permission denied",
                )
            }
            if (granted) {
                bindUserService()
            }
        }
    }

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { HiddenApiBypass.addHiddenApiExemptions("L") }
        }
        runCatching {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
            Shizuku.addRequestPermissionResultListener(permissionResultListener)
        }
        refreshState()
    }

    fun refreshState() {
        val alive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!alive) {
            _status.update {
                it.copy(
                    binderAlive = false,
                    permissionGranted = false,
                    serviceBound = false,
                    tier = ShizukuCapabilityTier.UNAVAILABLE,
                    statusDetail = "Shizuku daemon not running · Tier A Stock Mode active",
                )
            }
            return
        }
        val granted = runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        _status.update {
            it.copy(
                binderAlive = true,
                permissionGranted = granted,
                tier = when {
                    !granted -> ShizukuCapabilityTier.WAITING_PERMISSION
                    privilegedService != null -> it.tier
                    else -> ShizukuCapabilityTier.ADB_SHELL_CONNECTED
                },
                statusDetail = if (granted) "Shizuku binder ready" else "Tap 'Grant Shizuku' to bind Tier S helper",
            )
        }
        if (granted && privilegedService == null) {
            bindUserService()
        }
    }

    fun requestPermissionOrBind() {
        val alive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!alive) {
            _status.update {
                it.copy(
                    binderAlive = false,
                    tier = ShizukuCapabilityTier.UNAVAILABLE,
                    statusDetail = "Shizuku app/daemon not started on this tablet",
                )
            }
            return
        }
        val granted = runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (!granted) {
            runCatching { Shizuku.requestPermission(REQ_CODE) }
                .onFailure { err ->
                    _status.update {
                        it.copy(
                            tier = ShizukuCapabilityTier.UNSUPPORTED_ON_OEM,
                            statusDetail = "UNSUPPORTED_ON_OEM: ${err.message}",
                        )
                    }
                }
        } else {
            bindUserService()
        }
    }

    fun bindUserService() {
        runCatching {
            Shizuku.bindUserService(userServiceArgs, serviceConnection)
        }.onFailure { err ->
            _status.update {
                it.copy(
                    serviceBound = false,
                    tier = ShizukuCapabilityTier.UNSUPPORTED_ON_OEM,
                    statusDetail = "UNSUPPORTED_ON_OEM bind error: ${err.message}",
                )
            }
        }
    }

    fun probePrivilegedCapabilities() {
        val svc = privilegedService ?: return
        runCatching {
            val probe = svc.capabilityProbeJson
            val thermal = svc.queryThermalAndCpuStats().lines().take(3).joinToString(" | ")
            val isRoot = probe.contains("\"isRoot\":true")
            val dumpsysAudio = probe.contains("\"dumpsysAudio\":true")
            val inputOk = probe.contains("\"inputBinder\":true")
            val uid = Regex("\"uid\":(-?\\d+)").find(probe)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: -1
            _status.update {
                it.copy(
                    binderAlive = true,
                    permissionGranted = true,
                    serviceBound = true,
                    uid = uid,
                    tier = if (isRoot) ShizukuCapabilityTier.ROOT_CONNECTED else ShizukuCapabilityTier.ADB_SHELL_CONNECTED,
                    splitAudioSupported = dumpsysAudio,
                    inputInjectionSupported = inputOk,
                    thermalSummary = thermal.ifBlank { "Thermal probe OK" },
                    statusDetail = "Shizuku Bound (uid=$uid, splitAudio=$dumpsysAudio, input=$inputOk)",
                )
            }
        }.onFailure { err ->
            _status.update {
                it.copy(
                    tier = ShizukuCapabilityTier.UNSUPPORTED_ON_OEM,
                    statusDetail = "UNSUPPORTED_ON_OEM probe: ${err.message}",
                )
            }
        }
    }

    fun queryActiveAudioMixDump(): String {
        val svc = privilegedService ?: return "UNSUPPORTED_ON_OEM: Shizuku UserService not bound"
        return runCatching { svc.queryAudioPlaybackDump() }
            .getOrElse { "UNSUPPORTED_ON_OEM: ${it.message}" }
    }

    fun injectKeyViaShizuku(keyCode: Int): Result<Unit> {
        val svc = privilegedService
            ?: return Result.failure(IllegalStateException("UNSUPPORTED_ON_OEM: Shizuku not bound"))
        val downOk = runCatching { svc.injectInputKeyEvent(keyCode, android.view.KeyEvent.ACTION_DOWN) }.getOrDefault(false)
        val upOk = runCatching { svc.injectInputKeyEvent(keyCode, android.view.KeyEvent.ACTION_UP) }.getOrDefault(false)
        return if (downOk && upOk) {
            Result.success(Unit)
        } else {
            Result.failure(IllegalStateException("UNSUPPORTED_ON_OEM: OEM blocked INJECT_EVENTS on keyCode=$keyCode"))
        }
    }

    /**
     * Attaches Android Equalizer + LoudnessEnhancer (Dialogue Boost) on output mix session 0
     * (with explicit fallback notice if HyperOS blocks global session-0 effects).
     */
    fun applyGlobalAudioEffectProfile(
        enabled: Boolean,
        bandGainsDb: FloatArray,
        dialogueBoostDb: Float,
    ): String {
        if (!enabled && dialogueBoostDb <= 0.2f) {
            runCatching { equalizer?.enabled = false }
            runCatching { loudnessEnhancer?.enabled = false }
            _status.update { it.copy(globalAudioEffectAttached = false) }
            return "AudioEffect bypass (flat)"
        }
        return runCatching {
            val eq = equalizer ?: Equalizer(0, 0).also { equalizer = it }
            eq.enabled = enabled
            if (enabled) {
                val nBands = eq.numberOfBands.toInt().coerceAtLeast(1)
                val range = eq.bandLevelRange
                val minMb = range[0].toInt()
                val maxMb = range[1].toInt()
                for (b in 0 until nBands) {
                    val mappedIdx = ((b.toFloat() / (nBands - 1).coerceAtLeast(1)) * (bandGainsDb.size - 1))
                        .toInt()
                        .coerceIn(0, bandGainsDb.lastIndex)
                    val targetMb = (bandGainsDb[mappedIdx] * 100f).toInt().coerceIn(minMb, maxMb)
                    eq.setBandLevel(b.toShort(), targetMb.toShort())
                }
            }
            val le = loudnessEnhancer ?: LoudnessEnhancer(0).also { loudnessEnhancer = it }
            val boostMb = (dialogueBoostDb * 100f).toInt().coerceIn(0, 1200)
            le.setTargetGain(boostMb)
            le.enabled = dialogueBoostDb > 0.2f
            _status.update { it.copy(globalAudioEffectAttached = true) }
            "Global Session-0 AudioEffect active (${eq.numberOfBands} bands, +${dialogueBoostDb} dB dialogue)"
        }.getOrElse { err ->
            _status.update { it.copy(globalAudioEffectAttached = false) }
            "UNSUPPORTED_ON_OEM: Global session-0 AudioEffect blocked (${err.message}); Rust preview DSP still active"
        }
    }

    fun getMediaVolumeSteps(): Pair<Int, Int> {
        val cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        return cur to max
    }

    fun release() {
        runCatching { Shizuku.unbindUserService(userServiceArgs, serviceConnection, true) }
        runCatching { Shizuku.removeBinderReceivedListener(binderReceivedListener) }
        runCatching { Shizuku.removeBinderDeadListener(binderDeadListener) }
        runCatching { Shizuku.removeRequestPermissionResultListener(permissionResultListener) }
        runCatching { equalizer?.release() }
        runCatching { loudnessEnhancer?.release() }
        equalizer = null
        loudnessEnhancer = null
    }
}
