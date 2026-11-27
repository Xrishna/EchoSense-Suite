package com.echosense.suite.tv

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.MessageDigest

class ProtobufWireTest {

    @Test
    fun varintFramingAndRemoteKeyInjectRoundTrip() {
        val payload = RemoteCodec.buildKeyInject(TvKeyCodes.DPAD_CENTER, TvKeyCodes.DIRECTION_SHORT)
        val baos = ByteArrayOutputStream()
        VarintFraming.writeFrame(baos, payload)

        val decoded = VarintFraming.readFrame(ByteArrayInputStream(baos.toByteArray()))
        assertThat(decoded).isEqualTo(payload)

        var keyCode = 0
        var direction = 0
        ProtoReader.parseFields(decoded!!) { field, _, _, inner ->
            if (field == 10 && inner != null) {
                ProtoReader.parseFields(inner) { kf, _, kv, _ ->
                    when (kf) {
                        1 -> keyCode = kv.toInt()
                        2 -> direction = kv.toInt()
                    }
                }
            }
        }
        assertThat(keyCode).isEqualTo(TvKeyCodes.DPAD_CENTER)
        assertThat(direction).isEqualTo(TvKeyCodes.DIRECTION_SHORT)
    }

    @Test
    fun parseIncomingPingAndVolumeEvents() {
        val pingBytes = RemoteCodec.buildPingRequest(val1 = 777, val2 = 1)
        val parsed = RemoteCodec.parseIncoming(pingBytes)
        assertThat(parsed).containsExactly(RemoteIncomingEvent.PingRequest(777, 1))
    }

    @Test
    fun pairingSecretValidatesAndRejectsBadChecksum() {
        val mod = BigInteger.valueOf(65537L)
        val exp = BigInteger.valueOf(65537L)
        val suffixHex = "12AB"
        val digest = MessageDigest.getInstance("SHA-256").apply {
            val bytes = mod.toByteArray()
            val expBytes = exp.toByteArray()
            update(bytes)
            update(expBytes)
            update(bytes)
            update(expBytes)
            update(byteArrayOf(0x12, 0xAB.toByte()))
        }.digest()

        val validPrefix = String.format("%02X", digest[0].toInt() and 0xFF)
        val validSecret = PoloCodec.computePairingSecret(mod, exp, mod, exp, validPrefix + suffixHex)
        assertThat(validSecret).hasLength(32)

        val wrongFirstByte = ((digest[0].toInt() xor 0xFF) and 0xFF)
        val badPrefix = String.format("%02X", wrongFirstByte)
        var threw = false
        try {
            PoloCodec.computePairingSecret(mod, exp, mod, exp, badPrefix + suffixHex)
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertThat(threw).isTrue()
    }
}
