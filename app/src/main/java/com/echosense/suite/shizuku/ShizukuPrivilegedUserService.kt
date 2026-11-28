package com.echosense.suite.shizuku

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.IBinder
import android.os.Process
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.annotation.Keep
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlin.system.exitProcess

/**
 * Runs inside Shizuku's privileged process (ADB shell UID 2000 or root UID 0).
 * Every privileged operation returns explicit diagnostic or UNSUPPORTED_ON_OEM markers
 * rather than faking results when HyperOS / SELinux enforces restrictions.
 */
@Keep
class ShizukuPrivilegedUserService() : IShizukuPrivilegedService.Stub() {

    private var appContext: Context? = null

    @Keep
    @Suppress("unused")
    constructor(context: Context) : this() {
        appContext = context
        initHiddenApis()
    }

    init {
        initHiddenApis()
    }

    private fun initHiddenApis() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { HiddenApiBypass.addHiddenApiExemptions("L") }
        }
    }

    override fun destroy() {
        exitProcess(0)
    }

    override fun getCapabilityProbeJson(): String {
        val uid = Process.myUid()
        val inputServiceOk = runCatching {
            val sm = Class.forName("android.os.ServiceManager")
            val getService = sm.getMethod("getService", String::class.java)
            getService.invoke(null, "input") != null
        }.getOrDefault(false)
        val audioServiceOk = runCatching {
            val sm = Class.forName("android.os.ServiceManager")
            val getService = sm.getMethod("getService", String::class.java)
            getService.invoke(null, "audio") != null
        }.getOrDefault(false)
        val audioDump = runShellCommand("dumpsys audio | head -n 4")
        val splitAudioHint = !audioDump.startsWith("UNSUPPORTED_ON_OEM")
        return buildString {
            append("{")
            append("\"uid\":").append(uid).append(",")
            append("\"isRoot\":").append(uid == 0).append(",")
            append("\"inputBinder\":").append(inputServiceOk).append(",")
            append("\"audioBinder\":").append(audioServiceOk).append(",")
            append("\"dumpsysAudio\":").append(splitAudioHint)
            append("}")
        }
    }

    override fun queryAudioPlaybackDump(): String {
        return runShellCommand("dumpsys audio | grep -E 'Playback|AudioMix|Focus|usage=' | head -n 32")
    }

    override fun queryThermalAndCpuStats(): String {
        return runShellCommand("dumpsys thermalservice | head -n 28")
    }

    override fun runShellCommand(command: String): String {
        return runCatching {
            val proc = Runtime.getRuntime().exec(arrayOf("sh", "-c", command))
            val stdout = BufferedReader(InputStreamReader(proc.inputStream)).use { it.readText() }
            val stderr = BufferedReader(InputStreamReader(proc.errorStream)).use { it.readText() }
            val code = proc.waitFor()
            if (code != 0 && stdout.isBlank()) {
                "UNSUPPORTED_ON_OEM: exit=$code ${stderr.trim().take(180)}"
            } else {
                stdout.ifBlank { stderr }.take(4096)
            }
        }.getOrElse { err ->
            "UNSUPPORTED_ON_OEM: ${err.message ?: err::class.java.simpleName}"
        }
    }

    @SuppressLint("PrivateApi")
    override fun injectInputKeyEvent(keyCode: Int, action: Int): Boolean {
        val now = SystemClock.uptimeMillis()
        val ev = KeyEvent(
            now,
            now,
            action,
            keyCode,
            0,
            0,
            KeyCharacterMap.VIRTUAL_KEYBOARD,
            0,
            0,
            InputDevice.SOURCE_KEYBOARD,
        )
        return injectEventViaBinder(ev) || run {
            val res = runShellCommand("input keyevent $keyCode")
            !res.startsWith("UNSUPPORTED_ON_OEM")
        }
    }

    @SuppressLint("PrivateApi")
    override fun injectMotionTap(x: Float, y: Float): Boolean {
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        val up = MotionEvent.obtain(downTime, downTime + 35L, MotionEvent.ACTION_UP, x, y, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        val ok = try {
            injectEventViaBinder(down) && injectEventViaBinder(up)
        } finally {
            down.recycle()
            up.recycle()
        }
        return ok || !runShellCommand("input tap ${x.toInt()} ${y.toInt()}").startsWith("UNSUPPORTED_ON_OEM")
    }

    @SuppressLint("PrivateApi")
    private fun injectEventViaBinder(event: android.view.InputEvent): Boolean {
        return runCatching {
            val smClass = Class.forName("android.os.ServiceManager")
            val getService = smClass.getMethod("getService", String::class.java)
            val binder = getService.invoke(null, "input") as? IBinder ?: return false
            val stubClass = Class.forName("android.hardware.input.IInputManager\$Stub")
            val asInterface = stubClass.getMethod("asInterface", IBinder::class.java)
            val inputMgr = asInterface.invoke(null, binder) ?: return false
            val injectMethod = inputMgr.javaClass.methods.firstOrNull {
                it.name == "injectInputEvent" && it.parameterTypes.size >= 2
            } ?: return false
            val mode = 0 // INJECT_INPUT_EVENT_MODE_ASYNC
            val args = when (injectMethod.parameterTypes.size) {
                2 -> arrayOf<Any?>(event, mode)
                3 -> arrayOf<Any?>(event, mode, 0)
                else -> arrayOf<Any?>(event, mode)
            }
            (injectMethod.invoke(inputMgr, *args) as? Boolean) ?: true
        }.getOrDefault(false)
    }

    @SuppressLint("PrivateApi")
    override fun setStreamVolumeSafe(streamType: Int, index: Int, flags: Int): Int {
        return runCatching {
            val amClass = Class.forName("android.media.IAudioService\$Stub")
            val smClass = Class.forName("android.os.ServiceManager")
            val binder = smClass.getMethod("getService", String::class.java).invoke(null, "audio") as? IBinder
                ?: return -1
            val audioSvc = amClass.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
                ?: return -1
            val pkg = appContext?.packageName ?: "com.echosense.suite"
            val m = audioSvc.javaClass.methods.firstOrNull {
                it.name == "setStreamVolume" && it.parameterTypes.size >= 4
            } ?: return -2
            m.invoke(audioSvc, streamType, index, flags, pkg)
            index
        }.getOrElse { -3 }
    }

    override fun setDisplayKeepOn(enabled: Boolean): Boolean {
        val valStr = if (enabled) "2" else "0"
        return !runShellCommand("settings put global stay_on_while_plugged_in $valStr")
            .startsWith("UNSUPPORTED_ON_OEM")
    }
}
