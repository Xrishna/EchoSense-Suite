package com.echosense.suite.ui.tv

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import com.echosense.suite.data.SavedTvDevice
import com.echosense.suite.data.TvControlMode
import com.echosense.suite.service.EchoSenseForegroundService
import com.echosense.suite.tv.DiscoveredTvDevice
import com.echosense.suite.tv.TvHubController
import com.echosense.suite.tv.TvHubSnapshot
import kotlinx.coroutines.flow.StateFlow

class TvHubViewModel(application: Application) : AndroidViewModel(application) {

    private val controller = TvHubController.getInstance(application)
    val snapshot: StateFlow<TvHubSnapshot> = controller.snapshot

    fun startScan() = controller.startLanScan()
    fun stopScan() = controller.stopLanScan()

    fun pairDiscoveredAtv(device: DiscoveredTvDevice) {
        // Android TV Remote v2 advertises port 6466 over mDNS; pairing runs on port + 1 (6467).
        val pairingPort = if (device.port == 6466) 6467 else device.port + 1
        controller.startAtvPairing(device.host, pairingPort)
    }

    fun connectDiscoveredAdb(device: DiscoveredTvDevice) {
        controller.connectManualAdb(device.host, device.port, device.name)
    }

    fun startManualAtvPairing(host: String, pairingPort: Int) {
        controller.startAtvPairing(host, pairingPort)
    }

    fun connectManualAdb(host: String, port: Int) {
        controller.connectManualAdb(host, port)
    }

    fun submitPin(pinHex: String) {
        controller.submitAtvPin(pinHex)
    }

    fun cancelPairing() = controller.cancelAtvPairing()

    fun connectSaved(device: SavedTvDevice) = controller.connectDevice(device)
    fun disconnect() = controller.disconnect()
    fun forgetDevice(id: String) = controller.forgetDevice(id)

    fun setControlMode(mode: TvControlMode) = controller.setControlMode(mode)
    fun toggleControlMode() = controller.toggleControlMode()

    fun setTabletopGesturesEnabled(enabled: Boolean) {
        controller.setTabletopGesturesEnabled(enabled)
        if (enabled && hasAnySensorPermission()) {
            EchoSenseForegroundService.start(getApplication())
        }
    }

    fun hasAnySensorPermission(): Boolean {
        val ctx = getApplication<Application>()
        val mic = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val cam = ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        return mic || cam
    }

    fun sendKey(keyCode: Int, label: String) = controller.sendKey(keyCode, label)

    override fun onCleared() {
        controller.stopLanScan()
        super.onCleared()
    }
}
