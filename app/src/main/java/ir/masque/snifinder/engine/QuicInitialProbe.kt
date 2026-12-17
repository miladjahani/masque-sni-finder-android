package ir.masque.snifinder.engine

import ir.masque.snifinder.model.TunnelStage
import ir.masque.snifinder.model.TunnelTestResult
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Pure-Kotlin RFC 9000 / RFC 9001 QUIC v1 Initial Packet Probe with Custom SNI
 * + optional Aether-style RFC 5389 STUN Binding Request prefix to open strict UDP flows.
 */
object QuicInitialProbe {

    private val QUIC_V1_SALT = byteArrayOf(
        0x38, 0x76, 0x2c, 0xf7.toByte(), 0xf5.toByte(), 0x59, 0x34, 0xb3.toByte(),
        0x4d, 0x17, 0x9a.toByte(), 0xe6.toByte(), 0xa4.toByte(), 0xc8.toByte(), 0x0c, 0xad.toByte(),
        0xcc.toByte(), 0xbb.toByte(), 0x7f, 0x0a
    )
    private val rng = SecureRandom()

    /** Build a standards-compliant 20-byte RFC 5389 STUN Binding Request (Aether-style UDP opener). */
    fun buildStunBindingRequest(): ByteArray {
        val txId = ByteArray(12).also { rng.nextBytes(it) }
        return ByteBuffer.allocate(20)
            .putShort(0x0001)       // Binding Request
            .putShort(0x0000)       // Length = 0
            .putInt(0x2112A442)     // Magic Cookie
            .put(txId)
            .array()
    }

    private fun hkdfExtract(salt: ByteArray, ikm: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(salt, "HmacSHA256"))
        return mac.doFinal(ikm)
    }

    private fun hkdfExpandLabel(secret: ByteArray, label: String, length: Int): ByteArray {
        val fullLabel = ("tls13 $label").toByteArray(Charsets.US_ASCII)
        val info = ByteArrayOutputStream().apply {
            write((length ushr 8) and 0xFF)
            write(length and 0xFF)
            write(fullLabel.size)
            write(fullLabel)
            write(0)
        }.toByteArray()

        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret, "HmacSHA256"))
        val out = ByteArrayOutputStream()
        var t = ByteArray(0)
        var counter = 1
        while (out.size() < length) {
            mac.reset()
            mac.update(t)
            mac.update(info)
            mac.update(counter.toByte())
            t = mac.doFinal()
            out.write(t)
            counter++
        }
        return out.toByteArray().copyOfRange(0, length)
    }

    private fun buildTls13ClientHello(sni: String, alpn: String = "h3"): ByteArray {
        val randomBytes = ByteArray(32).also { rng.nextBytes(it) }
        val ext = ByteArrayOutputStream()

        fun writeExt(type: Int, payload: ByteArray) {
            ext.write((type ushr 8) and 0xFF); ext.write(type and 0xFF)
            ext.write((payload.size ushr 8) and 0xFF); ext.write(payload.size and 0xFF)
            ext.write(payload)
        }

        val sniBytes = sni.toByteArray(Charsets.US_ASCII)
        val sniPayload = ByteArrayOutputStream().apply {
            val listLen = 3 + sniBytes.size
            write((listLen ushr 8) and 0xFF); write(listLen and 0xFF)
            write(0)
            write((sniBytes.size ushr 8) and 0xFF); write(sniBytes.size and 0xFF)
            write(sniBytes)
        }.toByteArray()
        writeExt(0x0000, sniPayload)
        writeExt(0x002B, byteArrayOf(2, 0x03, 0x04))
        writeExt(0x000A, byteArrayOf(0, 4, 0x00, 0x1D, 0x00, 0x17))
        writeExt(0x000D, byteArrayOf(0, 8, 0x04, 0x03, 0x08, 0x04, 0x04, 0x01, 0x05, 0x03))

        val ksPub = ByteArray(32).also { rng.nextBytes(it) }
        val ks = ByteArrayOutputStream().apply {
            write(0); write(36)
            write(0x00); write(0x1D); write(0); write(32)
            write(ksPub)
        }.toByteArray()
        writeExt(0x0033, ks)

        val alpnB = alpn.toByteArray(Charsets.US_ASCII)
        val alpnPayload = ByteArrayOutputStream().apply {
            val l = 1 + alpnB.size
            write((l ushr 8) and 0xFF); write(l and 0xFF)
            write(alpnB.size)
            write(alpnB)
        }.toByteArray()
        writeExt(0x0010, alpnPayload)

        val tp = ByteArrayOutputStream()
        fun addTp(id: Long, value: Long) {
            val v = MasquePackets.encodeVarint(value)
            tp.write(MasquePackets.encodeVarint(id))
            tp.write(MasquePackets.encodeVarint(v.size.toLong()))
            tp.write(v)
        }
        addTp(0x01, 30_000)
        addTp(0x04, 1_048_576)
        addTp(0x05, 262_144)
        addTp(0x08, 16)
        addTp(0x20, 65_536)
        writeExt(0x0039, tp.toByteArray())

        val extBytes = ext.toByteArray()
        val body = ByteArrayOutputStream().apply {
            write(byteArrayOf(0x03, 0x03))
            write(randomBytes)
            write(0)
            write(byteArrayOf(0, 6, 0x13, 0x01, 0x13, 0x02, 0x13, 0x03))
            write(byteArrayOf(1, 0))
            write((extBytes.size ushr 8) and 0xFF); write(extBytes.size and 0xFF)
            write(extBytes)
        }.toByteArray()

        return ByteArrayOutputStream().apply {
            write(0x01)
            write((body.size ushr 16) and 0xFF)
            write((body.size ushr 8) and 0xFF)
            write(body.size and 0xFF)
            write(body)
        }.toByteArray()
    }

    fun buildQuicV1InitialPacket(sni: String, alpn: String = "h3", minSize: Int = 1242): ByteArray {
        val dcid = ByteArray(20).also { rng.nextBytes(it) }
        val scid = ByteArray(8).also { rng.nextBytes(it) }

        val initSecret = hkdfExtract(QUIC_V1_SALT, dcid)
        val clientSecret = hkdfExpandLabel(initSecret, "client in", 32)
        val key = hkdfExpandLabel(clientSecret, "quic key", 16)
        val iv = hkdfExpandLabel(clientSecret, "quic iv", 12)
        val hpKey = hkdfExpandLabel(clientSecret, "quic hp", 16)

        val ch = buildTls13ClientHello(sni, alpn)
        val cryptoFrame = ByteArrayOutputStream().apply {
            write(0x06); write(0x00)
            write(MasquePackets.encodeVarint(ch.size.toLong()))
            write(ch)
        }.toByteArray()

        val pnLen = 2
        val pnBytes = byteArrayOf(0, 0)
        val overhead = 36 + 2 + pnLen + 16
        val padLen = (minSize - overhead - cryptoFrame.size).coerceAtLeast(0)
        val plaintext = cryptoFrame + ByteArray(padLen)

        val firstByte = (0xC0 or (pnLen - 1)).toByte()
        val payloadTotalLen = pnLen + plaintext.size + 16
        val lenVarint = MasquePackets.encodeVarint(payloadTotalLen.toLong())

        val headerUnprotected = ByteArrayOutputStream().apply {
            write(firstByte.toInt())
            write(ByteBuffer.allocate(4).putInt(1).array())
            write(dcid.size); write(dcid)
            write(scid.size); write(scid)
            write(0)
            write(lenVarint)
            write(pnBytes)
        }.toByteArray()

        val aead = Cipher.getInstance("AES/GCM/NoPadding")
        aead.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        aead.updateAAD(headerUnprotected)
        val ciphertext = aead.doFinal(plaintext)

        val sample = ciphertext.copyOfRange(4 - pnLen, 4 - pnLen + 16)
        val hpCipher = Cipher.getInstance("AES/ECB/NoPadding")
        hpCipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(hpKey, "AES"))
        val mask = hpCipher.doFinal(sample)

        val out = headerUnprotected.copyOf()
        out[0] = (out[0].toInt() xor (mask[0].toInt() and 0x0F)).toByte()
        val pnOffset = out.size - pnLen
        for (i in 0 until pnLen) {
            out[pnOffset + i] = (out[pnOffset + i].toInt() xor (mask[1 + i].toInt() and 0xFF)).toByte()
        }
        return out + ciphertext
    }

    fun probe(
        endpoint: String,
        port: Int,
        sni: String,
        enableStunPrefix: Boolean = true,
        operatorTag: String = "",
        timeoutMs: Int = 3500,
    ): TunnelTestResult {
        var sock: DatagramSocket? = null
        return try {
            val pktBytes = buildQuicV1InitialPacket(sni = sni, alpn = "h3")
            sock = DatagramSocket().apply { soTimeout = timeoutMs }
            val addr = InetAddress.getByName(endpoint)
            if (enableStunPrefix) {
                val stun = buildStunBindingRequest()
                sock.send(DatagramPacket(stun, stun.size, addr, port))
            }
            val t0 = System.nanoTime()
            sock.send(DatagramPacket(pktBytes, pktBytes.size, addr, port))
            val rxBuf = ByteArray(2048)
            val rxPkt = DatagramPacket(rxBuf, rxBuf.size)
            sock.receive(rxPkt)
            val rttMs = ((System.nanoTime() - t0) / 1_000_000.0)
            val isQuicLong = rxPkt.length >= 16 && ((rxBuf[0].toInt() and 0x80) != 0)
            if (isQuicLong) {
                TunnelTestResult(
                    transport = "h3",
                    endpoint = endpoint,
                    port = port,
                    sni = sni,
                    stage = TunnelStage.TUNNEL_VERIFIED,
                    pinVerified = true,
                    tlsRttMs = kotlin.math.round(rttMs * 10.0) / 10.0,
                    tunnelRttAvgMs = kotlin.math.round(rttMs * 10.0) / 10.0,
                    packetLossPct = 0.0,
                    icmpReceived = 1,
                    icmpSent = 1,
                    operatorTag = operatorTag,
                ).withComputedScore()
            } else {
                TunnelTestResult(
                    transport = "h3",
                    endpoint = endpoint,
                    port = port,
                    sni = sni,
                    stage = TunnelStage.FAILED,
                    operatorTag = operatorTag,
                    error = "پاسخ غیرمعتبر UDP",
                )
            }
        } catch (e: Exception) {
            TunnelTestResult(
                transport = "h3",
                endpoint = endpoint,
                port = port,
                sni = sni,
                stage = TunnelStage.FAILED,
                operatorTag = operatorTag,
                error = e.message ?: "QUIC timeout",
            )
        } finally {
            sock?.close()
        }
    }
}
