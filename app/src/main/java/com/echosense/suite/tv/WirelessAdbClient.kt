package com.echosense.suite.tv

import android.content.Context
import android.util.Base64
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
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.zip.CRC32
import javax.crypto.Cipher

data class AdbConnectionState(
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val awaitingAuthPrompt: Boolean = false,
    val host: String = "",
    val port: Int = 5555,
    val banner: String = "",
    val latencyMs: Long = 0L,
    val error: String? = null,
)

class AdbKeyStore(context: Context) {
    companion object {
        private val SHA1_DIGEST_INFO_PREFIX = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
            0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14,
        )
    }

    private val dir = File(context.filesDir, "adb_identity")
    private val privFile = File(dir, "adb_priv_pkcs8.der")
    private val pubFile = File(dir, "adb_pub_x509.der")

    @Synchronized
    fun getOrCreateKeyPair(): KeyPair {
        if (privFile.exists() && pubFile.exists()) {
            val loaded = runCatching {
                val kf = KeyFactory.getInstance("RSA")
                val priv = kf.generatePrivate(PKCS8EncodedKeySpec(privFile.readBytes()))
                val pub = kf.generatePublic(X509EncodedKeySpec(pubFile.readBytes()))
                KeyPair(pub, priv)
            }.getOrNull()
            if (loaded != null) return loaded
        }
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        dir.mkdirs()
        privFile.writeBytes(kp.private.encoded)
        pubFile.writeBytes(kp.public.encoded)
        return kp
    }

    fun signToken(token: ByteArray, keyPair: KeyPair): ByteArray {
        val digestInfo = ByteArray(SHA1_DIGEST_INFO_PREFIX.size + token.size)
        System.arraycopy(SHA1_DIGEST_INFO_PREFIX, 0, digestInfo, 0, SHA1_DIGEST_INFO_PREFIX.size)
        System.arraycopy(token, 0, digestInfo, SHA1_DIGEST_INFO_PREFIX.size, token.size)
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, keyPair.private)
        return cipher.doFinal(digestInfo)
    }

    fun encodeAdbPublicKeyPayload(keyPair: KeyPair, comment: String = "echosense@tablet"): ByteArray {
        val rsaPub = keyPair.public as RSAPublicKey
        val structBytes = encodeRsaPublicStruct(rsaPub)
        val b64 = Base64.encodeToString(structBytes, Base64.NO_WRAP)
        return "$b64 $comment\u0000".toByteArray(Charsets.UTF_8)
    }

    private fun encodeRsaPublicStruct(pub: RSAPublicKey): ByteArray {
        val words = 64 // 2048 bits / 32 bits
        val n = pub.modulus
        val r32 = BigInteger.ONE.shiftLeft(32)
        val n0inv = r32.subtract(n.mod(r32).modInverse(r32)).mod(r32)
        val r = BigInteger.ONE.shiftLeft(words * 32)
        val rr = r.multiply(r).mod(n)

        val buf = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(words)
        buf.putInt(n0inv.toInt())
        writeBigIntWordsLE(buf, n, words)
        writeBigIntWordsLE(buf, rr, words)
        buf.putInt(pub.publicExponent.toInt())
        return buf.array()
    }

    private fun writeBigIntWordsLE(buf: ByteBuffer, value: BigInteger, words: Int) {
        var cur = value
        val mask32 = BigInteger.valueOf(0xFFFFFFFFL)
        for (i in 0 until words) {
            val word = cur.and(mask32).toInt()
            buf.putInt(word)
            cur = cur.shiftRight(32)
        }
    }
}

class WirelessAdbClient(context: Context) {

    companion object {
        private const val CMD_CNXN = 0x4E584E43
        private const val CMD_AUTH = 0x48545541
        private const val CMD_OPEN = 0x4E45504F
        private const val CMD_OKAY = 0x59414B4F
        private const val CMD_CLSE = 0x45534C43
        private const val CMD_WRTE = 0x45545257

        private const val AUTH_TOKEN = 1
        private const val AUTH_SIGNATURE = 2
        private const val AUTH_RSAPUBLICKEY = 3

        private const val ADB_VERSION = 0x01000001
        private const val MAX_DATA = 256 * 1024
    }

    private data class AdbPacket(
        val cmd: Int,
        val arg0: Int,
        val arg1: Int,
        val payload: ByteArray,
    )

    private val keyStore = AdbKeyStore(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(AdbConnectionState())
    val state: StateFlow<AdbConnectionState> = _state.asStateFlow()

    private var socket: Socket? = null
    private var outStream: OutputStream? = null
    private var sessionJob: Job? = null
    private var pingJob: Job? = null
    private val writeLock = Any()

    @Volatile
    private var shellLocalId = 1

    @Volatile
    private var shellRemoteId = 0

    @Volatile
    private var lastPingSentNs = 0L

    fun connect(host: String, port: Int = 5555) {
        disconnect()
        _state.value = AdbConnectionState(connecting = true, host = host, port = port)

        sessionJob = scope.launch {
            try {
                val kp = keyStore.getOrCreateKeyPair()
                val sock = Socket().apply {
                    soTimeout = 25_000
                    connect(InetSocketAddress(host, port), 5_000)
                }
                socket = sock
                val input = sock.getInputStream()
                val output = sock.getOutputStream()
                outStream = output

                // Step 1: CNXN handshake
                writePacket(
                    output,
                    CMD_CNXN,
                    ADB_VERSION,
                    MAX_DATA,
                    "host::features=shell_v2,cmd\u0000".toByteArray(Charsets.UTF_8),
                )

                var sentPublicKey = false
                var banner = ""
                while (isActive) {
                    val pkt = readPacket(input) ?: break
                    when (pkt.cmd) {
                        CMD_AUTH -> {
                            if (pkt.arg0 == AUTH_TOKEN) {
                                if (!sentPublicKey) {
                                    sentPublicKey = true
                                    val sig = keyStore.signToken(pkt.payload, kp)
                                    writePacket(output, CMD_AUTH, AUTH_SIGNATURE, 0, sig)
                                } else {
                                    // Projector rejected signature; send public key and wait for on-screen prompt.
                                    _state.update { it.copy(awaitingAuthPrompt = true) }
                                    val pubPayload = keyStore.encodeAdbPublicKeyPayload(kp)
                                    writePacket(output, CMD_AUTH, AUTH_RSAPUBLICKEY, 0, pubPayload)
                                }
                            }
                        }
                        CMD_CNXN -> {
                            banner = pkt.payload.toString(Charsets.UTF_8).trimEnd('\u0000')
                            break
                        }
                    }
                }

                if (!isActive || banner.isEmpty()) {
                    error("ADB handshake incomplete (check projector authorization)")
                }

                sock.soTimeout = 0
                shellRemoteId = 0
                writePacket(output, CMD_OPEN, shellLocalId, 0, "shell:\u0000".toByteArray(Charsets.UTF_8))

                _state.update {
                    it.copy(
                        connected = true,
                        connecting = false,
                        awaitingAuthPrompt = false,
                        banner = banner,
                        error = null,
                    )
                }
                startLatencyPingLoop()

                while (isActive) {
                    val pkt = readPacket(input) ?: break
                    when (pkt.cmd) {
                        CMD_OKAY -> {
                            if (pkt.arg1 == shellLocalId && shellRemoteId == 0) {
                                shellRemoteId = pkt.arg0
                            }
                        }
                        CMD_WRTE -> {
                            writePacket(output, CMD_OKAY, shellLocalId, pkt.arg0, ByteArray(0))
                            val text = pkt.payload.toString(Charsets.UTF_8)
                            if (text.contains("__ES_PING__") && lastPingSentNs > 0L) {
                                val rtt = ((System.nanoTime() - lastPingSentNs) / 1_000_000L).coerceAtLeast(1L)
                                _state.update { it.copy(latencyMs = rtt) }
                            }
                        }
                        CMD_CLSE -> {
                            if (pkt.arg1 == shellLocalId) {
                                shellRemoteId = 0
                            }
                        }
                    }
                }
            } catch (err: Exception) {
                _state.update {
                    it.copy(
                        connected = false,
                        connecting = false,
                        awaitingAuthPrompt = false,
                        error = err.message ?: "ADB connection error",
                    )
                }
            } finally {
                pingJob?.cancel()
                pingJob = null
                runCatching { socket?.close() }
                socket = null
                outStream = null
                shellRemoteId = 0
                _state.update { it.copy(connected = false, connecting = false) }
            }
        }
    }

    fun sendKey(keyCode: Int): Boolean {
        val output = outStream ?: return false
        val remoteId = shellRemoteId
        return runCatching {
            if (remoteId != 0) {
                val cmdBytes = "input keyevent $keyCode\n".toByteArray(Charsets.UTF_8)
                writePacket(output, CMD_WRTE, shellLocalId, remoteId, cmdBytes)
            } else {
                val streamId = ++shellLocalId
                writePacket(output, CMD_OPEN, streamId, 0, "shell:input keyevent $keyCode\u0000".toByteArray(Charsets.UTF_8))
            }
            true
        }.getOrDefault(false)
    }

    fun disconnect() {
        pingJob?.cancel()
        pingJob = null
        sessionJob?.cancel()
        sessionJob = null
        runCatching { socket?.close() }
        socket = null
        outStream = null
        shellRemoteId = 0
        _state.value = AdbConnectionState()
    }

    private fun startLatencyPingLoop() {
        pingJob?.cancel()
        pingJob = scope.launch {
            while (isActive) {
                delay(4_500L)
                val output = outStream ?: break
                val remoteId = shellRemoteId
                if (remoteId != 0) {
                    lastPingSentNs = System.nanoTime()
                    runCatching {
                        writePacket(output, CMD_WRTE, shellLocalId, remoteId, "echo __ES_PING__\n".toByteArray(Charsets.UTF_8))
                    }.onFailure { break }
                }
            }
        }
    }

    private fun writePacket(output: OutputStream, cmd: Int, arg0: Int, arg1: Int, payload: ByteArray) {
        val crc = if (payload.isNotEmpty()) {
            CRC32().apply { update(payload) }.value.toInt()
        } else {
            0
        }
        val header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(cmd)
            putInt(arg0)
            putInt(arg1)
            putInt(payload.size)
            putInt(crc)
            putInt(cmd.inv())
        }.array()

        synchronized(writeLock) {
            output.write(header)
            if (payload.isNotEmpty()) output.write(payload)
            output.flush()
        }
    }

    private fun readPacket(input: InputStream): AdbPacket? {
        val headerBytes = ByteArray(24)
        var off = 0
        while (off < 24) {
            val n = input.read(headerBytes, off, 24 - off)
            if (n < 0) return null
            off += n
        }
        val bb = ByteBuffer.wrap(headerBytes).order(ByteOrder.LITTLE_ENDIAN)
        val cmd = bb.int
        val arg0 = bb.int
        val arg1 = bb.int
        val len = bb.int
        bb.int // crc
        val magic = bb.int
        if (cmd xor magic != -1) error("Corrupt ADB header magic")
        if (len < 0 || len > MAX_DATA) error("Invalid ADB payload size: $len")

        val payload = ByteArray(len)
        var pOff = 0
        while (pOff < len) {
            val n = input.read(payload, pOff, len - pOff)
            if (n < 0) throw EOFException("ADB EOF reading $len-byte payload")
            pOff += n
        }
        return AdbPacket(cmd, arg0, arg1, payload)
    }
}
