package com.echosense.suite.tv

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import javax.net.ssl.SSLSocket

sealed interface TvPairingState {
    data object Idle : TvPairingState
    data class Connecting(val host: String) : TvPairingState
    data class AwaitingPin(val host: String, val serverName: String) : TvPairingState
    data object SubmittingPin : TvPairingState
    data class Paired(val host: String, val serverName: String) : TvPairingState
    data class Error(val message: String) : TvPairingState
}

data class TvRemoteConnectionState(
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val host: String = "",
    val deviceLabel: String = "",
    val currentApp: String = "",
    val volumeLevel: Int = 0,
    val volumeMax: Int = 100,
    val volumeMuted: Boolean = false,
    val latencyMs: Long = 0L,
    val error: String? = null,
)

class AndroidTvRemoteClient(private val certStore: TvCertificateStore) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _pairingState = MutableStateFlow<TvPairingState>(TvPairingState.Idle)
    val pairingState: StateFlow<TvPairingState> = _pairingState.asStateFlow()

    private val _connectionState = MutableStateFlow(TvRemoteConnectionState())
    val connectionState: StateFlow<TvRemoteConnectionState> = _connectionState.asStateFlow()

    // Pairing session resources
    private var pairingSocket: SSLSocket? = null
    private var pairingIn: InputStream? = null
    private var pairingOut: OutputStream? = null
    private var pairingIdentity: TvClientIdentity? = null
    private var pairingServerCert: X509Certificate? = null
    private var pairingServerName: String = ""
    private var pairingHost: String = ""

    // Remote control session resources
    private var remoteSocket: SSLSocket? = null
    private var remoteOut: OutputStream? = null
    private var readerJob: Job? = null
    private var pingJob: Job? = null
    private val writeLock = Any()

    @Volatile
    private var activeFeatures: Int = RemoteCodec.DEFAULT_FEATURES

    @Volatile
    private var pingSeq: Int = 0

    @Volatile
    private var lastPingSentNs: Long = 0L

    suspend fun startPairing(host: String, pairingPort: Int = 6467) = withContext(Dispatchers.IO) {
        cancelPairing()
        _pairingState.value = TvPairingState.Connecting(host)
        try {
            val identity = certStore.getOrCreateIdentity()
            val sslCtx = certStore.createMutualTlsContext(identity)
            val sock = (sslCtx.socketFactory.createSocket() as SSLSocket).apply {
                soTimeout = 15_000
                connect(InetSocketAddress(host, pairingPort), 5_000)
                startHandshake()
            }
            val serverCert = sock.session.peerCertificates.firstOrNull() as? X509Certificate
                ?: error("TV presented no TLS certificate")

            val input = sock.inputStream
            val output = sock.outputStream

            pairingSocket = sock
            pairingIn = input
            pairingOut = output
            pairingIdentity = identity
            pairingServerCert = serverCert
            pairingHost = host

            // Step 1: PairingRequest
            VarintFraming.writeFrame(output, PoloCodec.buildPairingRequest("EchoSense Tablet"))
            val msg1 = PoloCodec.parseOuter(VarintFraming.readFrame(input) ?: error("EOF after PairingRequest"))
            if (msg1.status != PoloCodec.STATUS_OK || !msg1.hasPairingRequestAck) {
                error("Pairing rejected (status=${msg1.status})")
            }
            val serverName = msg1.serverName?.takeIf { it.isNotBlank() } ?: host
            pairingServerName = serverName

            // Step 2: Options
            VarintFraming.writeFrame(output, PoloCodec.buildOptions())
            val msg2 = PoloCodec.parseOuter(VarintFraming.readFrame(input) ?: error("EOF waiting for Options"))
            if (msg2.status != PoloCodec.STATUS_OK || !msg2.hasOptions) {
                error("Options rejected (status=${msg2.status})")
            }

            // Step 3: Configuration -> TV displays 6-char hex PIN
            VarintFraming.writeFrame(output, PoloCodec.buildConfiguration())
            val msg3 = PoloCodec.parseOuter(VarintFraming.readFrame(input) ?: error("EOF waiting for ConfigurationAck"))
            if (msg3.status != PoloCodec.STATUS_OK || !msg3.hasConfigurationAck) {
                error("Configuration rejected (status=${msg3.status})")
            }

            // Extend socket timeout while waiting for user to read PIN from TV screen.
            sock.soTimeout = 120_000
            _pairingState.value = TvPairingState.AwaitingPin(host, serverName)
        } catch (err: Exception) {
            cancelPairing()
            _pairingState.value = TvPairingState.Error(err.message ?: "Pairing failed")
        }
    }

    suspend fun submitPairingPin(hexPin: String): Result<String> = withContext(Dispatchers.IO) {
        val sock = pairingSocket
        val input = pairingIn
        val output = pairingOut
        val identity = pairingIdentity
        val serverCert = pairingServerCert
        val host = pairingHost
        val serverName = pairingServerName

        if (sock == null || input == null || output == null || identity == null || serverCert == null) {
            return@withContext Result.failure(IllegalStateException("No active pairing session"))
        }

        _pairingState.value = TvPairingState.SubmittingPin
        return@withContext runCatching {
            val clientPub = identity.certificate.publicKey as RSAPublicKey
            val serverPub = serverCert.publicKey as RSAPublicKey
            val secret = PoloCodec.computePairingSecret(
                clientModulus = clientPub.modulus,
                clientExponent = clientPub.publicExponent,
                serverModulus = serverPub.modulus,
                serverExponent = serverPub.publicExponent,
                hexPin = hexPin,
            )

            VarintFraming.writeFrame(output, PoloCodec.buildSecret(secret))
            val ack = PoloCodec.parseOuter(VarintFraming.readFrame(input) ?: error("EOF after Secret"))
            if (ack.status != PoloCodec.STATUS_OK || !ack.hasSecretAck) {
                error("Invalid PIN or pairing denied (status=${ack.status})")
            }

            closePairingResources()
            _pairingState.value = TvPairingState.Paired(host, serverName)
            serverName
        }.onFailure { err ->
            closePairingResources()
            _pairingState.value = TvPairingState.Error(err.message ?: "PIN verification failed")
        }
    }

    fun cancelPairing() {
        closePairingResources()
        _pairingState.value = TvPairingState.Idle
    }

    fun connect(host: String, remotePort: Int = 6466, deviceLabel: String = host) {
        disconnect()
        _connectionState.value = TvRemoteConnectionState(
            connecting = true,
            host = host,
            deviceLabel = deviceLabel,
        )

        readerJob = scope.launch {
            try {
                val identity = certStore.getOrCreateIdentity()
                val sslCtx = certStore.createMutualTlsContext(identity)
                val sock = (sslCtx.socketFactory.createSocket() as SSLSocket).apply {
                    soTimeout = 20_000
                    connect(InetSocketAddress(host, remotePort), 5_000)
                    startHandshake()
                }
                remoteSocket = sock
                remoteOut = sock.outputStream
                val input = sock.inputStream

                startPingLoop()

                while (isActive) {
                    val frame = VarintFraming.readFrame(input) ?: break
                    val events = RemoteCodec.parseIncoming(frame)
                    for (ev in events) {
                        handleIncomingEvent(ev)
                    }
                }
            } catch (err: Exception) {
                _connectionState.update {
                    it.copy(
                        connected = false,
                        connecting = false,
                        error = err.message ?: "Remote connection closed",
                    )
                }
            } finally {
                pingJob?.cancel()
                pingJob = null
                runCatching { remoteSocket?.close() }
                remoteSocket = null
                remoteOut = null
                _connectionState.update { it.copy(connected = false, connecting = false) }
            }
        }
    }

    fun sendKey(keyCode: Int, direction: Int = TvKeyCodes.DIRECTION_SHORT): Boolean {
        val out = remoteOut ?: return false
        return runCatching {
            synchronized(writeLock) {
                VarintFraming.writeFrame(out, RemoteCodec.buildKeyInject(keyCode, direction))
            }
            true
        }.getOrDefault(false)
    }

    fun disconnect() {
        pingJob?.cancel()
        pingJob = null
        readerJob?.cancel()
        readerJob = null
        runCatching { remoteSocket?.close() }
        remoteSocket = null
        remoteOut = null
        _connectionState.value = TvRemoteConnectionState()
    }

    private fun startPingLoop() {
        pingJob?.cancel()
        pingJob = scope.launch {
            while (isActive) {
                delay(4_000L)
                val out = remoteOut ?: break
                val seq = ++pingSeq
                lastPingSentNs = System.nanoTime()
                runCatching {
                    synchronized(writeLock) {
                        VarintFraming.writeFrame(out, RemoteCodec.buildPingRequest(seq, 0))
                    }
                }.onFailure { break }
            }
        }
    }

    private fun handleIncomingEvent(event: RemoteIncomingEvent) {
        val out = remoteOut ?: return
        when (event) {
            is RemoteIncomingEvent.Configure -> {
                val negotiated = RemoteCodec.DEFAULT_FEATURES and event.supportedFeatures
                activeFeatures = if (negotiated == 0) RemoteCodec.DEFAULT_FEATURES else negotiated
                val label = listOf(event.vendor, event.model).filter { it.isNotBlank() }.joinToString(" ")
                if (label.isNotBlank()) {
                    _connectionState.update { it.copy(deviceLabel = label) }
                }
                synchronized(writeLock) {
                    VarintFraming.writeFrame(out, RemoteCodec.buildConfigure(activeFeatures))
                }
            }
            is RemoteIncomingEvent.SetActive -> {
                synchronized(writeLock) {
                    VarintFraming.writeFrame(out, RemoteCodec.buildSetActive(activeFeatures))
                }
            }
            is RemoteIncomingEvent.Start -> {
                _connectionState.update {
                    it.copy(connected = true, connecting = false, error = null)
                }
            }
            is RemoteIncomingEvent.PingRequest -> {
                synchronized(writeLock) {
                    VarintFraming.writeFrame(out, RemoteCodec.buildPingResponse(event.val1))
                }
            }
            is RemoteIncomingEvent.PingResponse -> {
                if (event.val1 == pingSeq && lastPingSentNs > 0L) {
                    val rttMs = ((System.nanoTime() - lastPingSentNs) / 1_000_000L).coerceAtLeast(1L)
                    _connectionState.update { it.copy(latencyMs = rttMs) }
                }
            }
            is RemoteIncomingEvent.VolumeLevel -> {
                _connectionState.update {
                    it.copy(volumeLevel = event.level, volumeMax = event.max, volumeMuted = event.muted)
                }
            }
            is RemoteIncomingEvent.CurrentApp -> {
                _connectionState.update { it.copy(currentApp = event.packageName) }
            }
            is RemoteIncomingEvent.Error -> {
                if (event.value) {
                    _connectionState.update { it.copy(error = "Remote protocol error") }
                }
            }
        }
    }

    private fun closePairingResources() {
        runCatching { pairingSocket?.close() }
        pairingSocket = null
        pairingIn = null
        pairingOut = null
        pairingServerCert = null
    }
}
