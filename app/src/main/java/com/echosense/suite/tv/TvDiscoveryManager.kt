package com.echosense.suite.tv

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import androidx.core.content.ContextCompat
import com.echosense.suite.data.TvTransportType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.net.Inet4Address

data class DiscoveredTvDevice(
    val id: String,
    val name: String,
    val host: String,
    val port: Int,
    val serviceType: String,
    val transport: TvTransportType,
)

class TvDiscoveryManager(private val context: Context) {

    companion object {
        private const val SERVICE_TYPE_ATV_V2 = "_androidtvremote2._tcp."
        private const val SERVICE_TYPE_ADB_TLS = "_adb-tls-connect._tcp."
        private const val SERVICE_TYPE_ADB_TCP = "_adb._tcp."
    }

    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val mainExecutor = ContextCompat.getMainExecutor(context)

    private val _devices = MutableStateFlow<List<DiscoveredTvDevice>>(emptyList())
    val devices: StateFlow<List<DiscoveredTvDevice>> = _devices.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private var multicastLock: WifiManager.MulticastLock? = null
    private val discoveryListeners = mutableListOf<NsdManager.DiscoveryListener>()
    private val infoCallbacks = mutableMapOf<String, NsdManager.ServiceInfoCallback>()

    @Synchronized
    fun startDiscovery() {
        stopDiscovery()
        _devices.value = emptyList()
        _isScanning.value = true

        runCatching {
            multicastLock = wifiManager.createMulticastLock("EchoSenseTvMdns").apply {
                setReferenceCounted(false)
                acquire()
            }
        }

        startTypeDiscovery(SERVICE_TYPE_ATV_V2, TvTransportType.ATV_REMOTE_V2)
        startTypeDiscovery(SERVICE_TYPE_ADB_TLS, TvTransportType.WIRELESS_ADB)
        startTypeDiscovery(SERVICE_TYPE_ADB_TCP, TvTransportType.WIRELESS_ADB)
    }

    @Synchronized
    fun stopDiscovery() {
        _isScanning.value = false
        for (listener in discoveryListeners) {
            runCatching { nsdManager.stopServiceDiscovery(listener) }
        }
        discoveryListeners.clear()

        for ((_, cb) in infoCallbacks) {
            runCatching { nsdManager.unregisterServiceInfoCallback(cb) }
        }
        infoCallbacks.clear()

        runCatching {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        }
        multicastLock = null
    }

    private fun startTypeDiscovery(serviceType: String, transport: TvTransportType) {
        val listener = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                val key = "${serviceInfo.serviceType}:${serviceInfo.serviceName}"
                if (infoCallbacks.containsKey(key)) return

                val cb = object : NsdManager.ServiceInfoCallback {
                    override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                        infoCallbacks.remove(key)
                    }

                    override fun onServiceUpdated(updated: NsdServiceInfo) {
                        val addresses = updated.hostAddresses
                        val ip = addresses.firstOrNull { it is Inet4Address }?.hostAddress
                            ?: addresses.firstOrNull()?.hostAddress
                            ?: return
                        val port = updated.port
                        if (port <= 0) return

                        val entry = DiscoveredTvDevice(
                            id = "${transport.name}_$ip:$port",
                            name = updated.serviceName.ifBlank { ip },
                            host = ip,
                            port = port,
                            serviceType = serviceType,
                            transport = transport,
                        )
                        _devices.update { list ->
                            (listOf(entry) + list.filterNot { it.id == entry.id }).sortedBy { it.name }
                        }
                    }

                    override fun onServiceLost() {
                        _devices.update { list -> list.filterNot { it.name == serviceInfo.serviceName } }
                    }

                    override fun onServiceInfoCallbackUnregistered() = Unit
                }

                infoCallbacks[key] = cb
                runCatching {
                    nsdManager.registerServiceInfoCallback(serviceInfo, mainExecutor, cb)
                }.onFailure {
                    infoCallbacks.remove(key)
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                val key = "${serviceInfo.serviceType}:${serviceInfo.serviceName}"
                infoCallbacks.remove(key)?.let { cb ->
                    runCatching { nsdManager.unregisterServiceInfoCallback(cb) }
                }
                _devices.update { list -> list.filterNot { it.name == serviceInfo.serviceName } }
            }
        }

        discoveryListeners += listener
        runCatching {
            nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
        }
    }
}
