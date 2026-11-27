package com.echosense.suite.tv

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.security.MessageDigest

class ProtoWriter {
    private val out = ByteArrayOutputStream()

    fun writeVarint(fieldNumber: Int, value: Long) {
        writeRawVarint(((fieldNumber shl 3) or 0).toLong())
        writeRawVarint(value)
    }

    fun writeBool(fieldNumber: Int, value: Boolean) {
        writeVarint(fieldNumber, if (value) 1L else 0L)
    }

    fun writeBytes(fieldNumber: Int, data: ByteArray) {
        writeRawVarint(((fieldNumber shl 3) or 2).toLong())
        writeRawVarint(data.size.toLong())
        out.write(data)
    }

    fun writeString(fieldNumber: Int, text: String) {
        writeBytes(fieldNumber, text.toByteArray(Charsets.UTF_8))
    }

    fun writeMessage(fieldNumber: Int, block: ProtoWriter.() -> Unit) {
        val nested = ProtoWriter().apply(block).toByteArray()
        writeBytes(fieldNumber, nested)
    }

    fun toByteArray(): ByteArray = out.toByteArray()

    private fun writeRawVarint(v: Long) {
        var x = v
        while ((x and 0x7FL.inv()) != 0L) {
            out.write(((x and 0x7FL) or 0x80L).toInt())
            x = x ushr 7
        }
        out.write((x and 0x7FL).toInt())
    }
}

object ProtoReader {
    fun parseFields(
        data: ByteArray,
        onField: (fieldNumber: Int, wireType: Int, varintValue: Long, bytesValue: ByteArray?) -> Unit,
    ) {
        var pos = 0
        while (pos < data.size) {
            val (tag, nextPos) = readVarint(data, pos)
            pos = nextPos
            val fieldNumber = (tag ushr 3).toInt()
            val wireType = (tag and 0x7L).toInt()
            when (wireType) {
                0 -> {
                    val (v, p2) = readVarint(data, pos)
                    pos = p2
                    onField(fieldNumber, wireType, v, null)
                }
                1 -> {
                    pos = (pos + 8).coerceAtMost(data.size)
                }
                2 -> {
                    val (len, p2) = readVarint(data, pos)
                    pos = p2
                    val safeLen = len.toInt().coerceIn(0, data.size - pos)
                    val slice = data.copyOfRange(pos, pos + safeLen)
                    pos += safeLen
                    onField(fieldNumber, wireType, 0L, slice)
                }
                5 -> {
                    pos = (pos + 4).coerceAtMost(data.size)
                }
                else -> return
            }
        }
    }

    private fun readVarint(data: ByteArray, startPos: Int): Pair<Long, Int> {
        var pos = startPos
        var result = 0L
        var shift = 0
        while (pos < data.size && shift < 64) {
            val b = data[pos++].toInt() and 0xFF
            result = result or ((b.toLong() and 0x7FL) shl shift)
            if ((b and 0x80) == 0) {
                return result to pos
            }
            shift += 7
        }
        return result to pos
    }
}

object VarintFraming {
    fun writeFrame(out: OutputStream, payload: ByteArray) {
        var len = payload.size
        val prefix = ByteArrayOutputStream(5)
        while ((len and 0x7F.inv()) != 0) {
            prefix.write((len and 0x7F) or 0x80)
            len = len ushr 7
        }
        prefix.write(len and 0x7F)
        out.write(prefix.toByteArray())
        out.write(payload)
        out.flush()
    }

    fun readFrame(input: InputStream): ByteArray? {
        var len = 0
        var shift = 0
        while (true) {
            val b = input.read()
            if (b < 0) return null
            len = len or ((b and 0x7F) shl shift)
            if ((b and 0x80) == 0) break
            shift += 7
            if (shift > 28) error("Malformed varint frame length")
        }
        if (len <= 0 || len > 4 * 1024 * 1024) {
            if (len == 0) return ByteArray(0)
            error("Invalid protobuf frame length: $len")
        }
        val buf = ByteArray(len)
        var offset = 0
        while (offset < len) {
            val n = input.read(buf, offset, len - offset)
            if (n < 0) throw EOFException("Unexpected EOF reading $len-byte frame")
            offset += n
        }
        return buf
    }
}

data class PoloOuterMessage(
    val protocolVersion: Int = 2,
    val status: Int = 200,
    val hasPairingRequestAck: Boolean = false,
    val serverName: String? = null,
    val hasOptions: Boolean = false,
    val hasConfigurationAck: Boolean = false,
    val hasSecretAck: Boolean = false,
)

object PoloCodec {
    const val STATUS_OK = 200
    const val ENCODING_HEXADECIMAL = 3
    const val ROLE_INPUT = 1

    fun buildPairingRequest(clientName: String): ByteArray = ProtoWriter().apply {
        writeVarint(1, 2L)
        writeVarint(2, STATUS_OK.toLong())
        writeMessage(10) {
            writeString(1, "atvremote")
            writeString(2, clientName)
        }
    }.toByteArray()

    fun buildOptions(): ByteArray = ProtoWriter().apply {
        writeVarint(1, 2L)
        writeVarint(2, STATUS_OK.toLong())
        writeMessage(20) {
            writeMessage(1) {
                writeVarint(1, ENCODING_HEXADECIMAL.toLong())
                writeVarint(2, 6L)
            }
            writeVarint(3, ROLE_INPUT.toLong())
        }
    }.toByteArray()

    fun buildConfiguration(): ByteArray = ProtoWriter().apply {
        writeVarint(1, 2L)
        writeVarint(2, STATUS_OK.toLong())
        writeMessage(30) {
            writeMessage(1) {
                writeVarint(1, ENCODING_HEXADECIMAL.toLong())
                writeVarint(2, 6L)
            }
            writeVarint(2, ROLE_INPUT.toLong())
        }
    }.toByteArray()

    fun buildSecret(secretHash: ByteArray): ByteArray = ProtoWriter().apply {
        writeVarint(1, 2L)
        writeVarint(2, STATUS_OK.toLong())
        writeMessage(40) {
            writeBytes(1, secretHash)
        }
    }.toByteArray()

    fun parseOuter(data: ByteArray): PoloOuterMessage {
        var version = 1
        var status = 0
        var hasPairAck = false
        var serverName: String? = null
        var hasOptions = false
        var hasConfigAck = false
        var hasSecretAck = false

        ProtoReader.parseFields(data) { field, _, varint, bytes ->
            when (field) {
                1 -> version = varint.toInt()
                2 -> status = varint.toInt()
                11 -> {
                    hasPairAck = true
                    if (bytes != null) {
                        ProtoReader.parseFields(bytes) { sf, _, _, sb ->
                            if (sf == 1 && sb != null) serverName = sb.toString(Charsets.UTF_8)
                        }
                    }
                }
                20 -> hasOptions = true
                31 -> hasConfigAck = true
                41 -> hasSecretAck = true
            }
        }
        return PoloOuterMessage(
            protocolVersion = version,
            status = status,
            hasPairingRequestAck = hasPairAck,
            serverName = serverName,
            hasOptions = hasOptions,
            hasConfigurationAck = hasConfigAck,
            hasSecretAck = hasSecretAck,
        )
    }

    fun computePairingSecret(
        clientModulus: BigInteger,
        clientExponent: BigInteger,
        serverModulus: BigInteger,
        serverExponent: BigInteger,
        hexPin: String,
    ): ByteArray {
        val clean = hexPin.trim().uppercase()
        require(clean.length == 6 && clean.all { it in '0'..'9' || it in 'A'..'F' }) {
            "Pairing PIN must be 6 hexadecimal characters"
        }
        val digest = MessageDigest.getInstance("SHA-256").apply {
            update(unsignedBigEndian(clientModulus))
            update(unsignedBigEndian(clientExponent))
            update(unsignedBigEndian(serverModulus))
            update(unsignedBigEndian(serverExponent))
            update(hexToBytes(clean.substring(2)))
        }.digest()

        val expectedFirstByte = clean.substring(0, 2).toInt(16).toByte()
        require(digest[0] == expectedFirstByte) {
            "Pairing PIN checksum mismatch (expected prefix ${clean.substring(0, 2)})"
        }
        return digest
    }

    private fun unsignedBigEndian(value: BigInteger): ByteArray {
        val raw = value.toByteArray()
        return if (raw.size > 1 && raw[0] == 0.toByte()) {
            raw.copyOfRange(1, raw.size)
        } else {
            raw
        }
    }

    private fun hexToBytes(hex: String): ByteArray {
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            out[i] = hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }
}

object TvKeyCodes {
    const val HOME = 3
    const val BACK = 4
    const val DPAD_UP = 19
    const val DPAD_DOWN = 20
    const val DPAD_LEFT = 21
    const val DPAD_RIGHT = 22
    const val DPAD_CENTER = 23
    const val VOLUME_UP = 24
    const val VOLUME_DOWN = 25
    const val POWER = 26
    const val MEDIA_PLAY_PAUSE = 85
    const val MEDIA_NEXT = 87
    const val MEDIA_PREVIOUS = 88
    const val MEDIA_REWIND = 89
    const val MEDIA_FAST_FORWARD = 90
    const val VOLUME_MUTE = 164

    const val DIRECTION_START_LONG = 1
    const val DIRECTION_END_LONG = 2
    const val DIRECTION_SHORT = 3
}

sealed interface RemoteIncomingEvent {
    data class Configure(val supportedFeatures: Int, val vendor: String, val model: String) : RemoteIncomingEvent
    data class SetActive(val active: Int) : RemoteIncomingEvent
    data class PingRequest(val val1: Int, val val2: Int) : RemoteIncomingEvent
    data class PingResponse(val val1: Int) : RemoteIncomingEvent
    data class Start(val started: Boolean) : RemoteIncomingEvent
    data class VolumeLevel(val level: Int, val max: Int, val muted: Boolean) : RemoteIncomingEvent
    data class CurrentApp(val packageName: String) : RemoteIncomingEvent
    data class Error(val value: Boolean) : RemoteIncomingEvent
}

object RemoteCodec {
    const val DEFAULT_FEATURES = 1 or 2 or 32 or 64 or 512 // PING | KEY | POWER | VOLUME | APP_LINK

    fun buildConfigure(features: Int = DEFAULT_FEATURES, model: String = "Redmi Pad Pro 5G"): ByteArray =
        ProtoWriter().apply {
            writeMessage(1) {
                writeVarint(1, features.toLong())
                writeMessage(2) {
                    writeString(1, model)
                    writeString(2, "EchoSense")
                    writeVarint(3, 1L)
                    writeString(4, "1")
                    writeString(5, "atvremote")
                    writeString(6, "1.0.0")
                }
            }
        }.toByteArray()

    fun buildSetActive(features: Int = DEFAULT_FEATURES): ByteArray =
        ProtoWriter().apply {
            writeMessage(2) {
                writeVarint(1, features.toLong())
            }
        }.toByteArray()

    fun buildPingRequest(val1: Int, val2: Int = 0): ByteArray =
        ProtoWriter().apply {
            writeMessage(8) {
                writeVarint(1, val1.toLong())
                writeVarint(2, val2.toLong())
            }
        }.toByteArray()

    fun buildPingResponse(val1: Int): ByteArray =
        ProtoWriter().apply {
            writeMessage(9) {
                writeVarint(1, val1.toLong())
            }
        }.toByteArray()

    fun buildKeyInject(keyCode: Int, direction: Int = TvKeyCodes.DIRECTION_SHORT): ByteArray =
        ProtoWriter().apply {
            writeMessage(10) {
                writeVarint(1, keyCode.toLong())
                writeVarint(2, direction.toLong())
            }
        }.toByteArray()

    fun parseIncoming(data: ByteArray): List<RemoteIncomingEvent> {
        val events = mutableListOf<RemoteIncomingEvent>()
        ProtoReader.parseFields(data) { field, _, _, bytes ->
            if (bytes == null) return@parseFields
            when (field) {
                1 -> {
                    var features = DEFAULT_FEATURES
                    var vendor = ""
                    var model = ""
                    ProtoReader.parseFields(bytes) { cf, _, cv, cb ->
                        when (cf) {
                            1 -> features = cv.toInt()
                            2 -> if (cb != null) {
                                ProtoReader.parseFields(cb) { df, _, _, db ->
                                    if (db != null) {
                                        when (df) {
                                            1 -> model = db.toString(Charsets.UTF_8)
                                            2 -> vendor = db.toString(Charsets.UTF_8)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    events += RemoteIncomingEvent.Configure(features, vendor, model)
                }
                2 -> {
                    var active = 0
                    ProtoReader.parseFields(bytes) { sf, _, sv, _ ->
                        if (sf == 1) active = sv.toInt()
                    }
                    events += RemoteIncomingEvent.SetActive(active)
                }
                3 -> {
                    var errVal = false
                    ProtoReader.parseFields(bytes) { ef, _, ev, _ ->
                        if (ef == 1) errVal = ev != 0L
                    }
                    events += RemoteIncomingEvent.Error(errVal)
                }
                8 -> {
                    var v1 = 0
                    var v2 = 0
                    ProtoReader.parseFields(bytes) { pf, _, pv, _ ->
                        when (pf) {
                            1 -> v1 = pv.toInt()
                            2 -> v2 = pv.toInt()
                        }
                    }
                    events += RemoteIncomingEvent.PingRequest(v1, v2)
                }
                9 -> {
                    var v1 = 0
                    ProtoReader.parseFields(bytes) { pf, _, pv, _ ->
                        if (pf == 1) v1 = pv.toInt()
                    }
                    events += RemoteIncomingEvent.PingResponse(v1)
                }
                20 -> {
                    var pkg = ""
                    ProtoReader.parseFields(bytes) { imef, _, _, imeb ->
                        if (imef == 1 && imeb != null) {
                            ProtoReader.parseFields(imeb) { af, _, _, ab ->
                                if (af == 12 && ab != null) pkg = ab.toString(Charsets.UTF_8)
                            }
                        }
                    }
                    if (pkg.isNotBlank()) events += RemoteIncomingEvent.CurrentApp(pkg)
                }
                40 -> {
                    var started = false
                    ProtoReader.parseFields(bytes) { sf, _, sv, _ ->
                        if (sf == 1) started = sv != 0L
                    }
                    events += RemoteIncomingEvent.Start(started)
                }
                50 -> {
                    var max = 100
                    var level = 0
                    var muted = false
                    ProtoReader.parseFields(bytes) { vf, _, vv, _ ->
                        when (vf) {
                            6 -> max = vv.toInt().coerceAtLeast(1)
                            7 -> level = vv.toInt()
                            8 -> muted = vv != 0L
                        }
                    }
                    events += RemoteIncomingEvent.VolumeLevel(level, max, muted)
                }
            }
        }
        return events
    }
}
