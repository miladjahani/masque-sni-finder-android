package ir.masque.snifinder.engine

import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.nio.ByteBuffer
import java.security.SecureRandom

/**
 * Real RFC 9000 Varint, RFC 9297/9484 HTTP Datagram Capsules,
 * and Layer-3 IPv4 ICMP Echo + UDP DNS packet builders/parsers.
 */
object MasquePackets {

    const val CAPSULE_TYPE_DATAGRAM: Long = 0x00L
    private val rng = SecureRandom()

    fun encodeVarint(value: Long): ByteArray {
        require(value >= 0) { "Varint must be non-negative" }
        return when {
            value < (1L shl 6) -> byteArrayOf(value.toByte())
            value < (1L shl 14) -> ByteBuffer.allocate(2).putShort((value or 0x4000L).toShort()).array()
            value < (1L shl 30) -> ByteBuffer.allocate(4).putInt((value or 0x80000000L).toInt()).array()
            value < (1L shl 62) -> ByteBuffer.allocate(8).putLong(value or -0x4000000000000000L).array()
            else -> throw IllegalArgumentException("Varint overflow: $value")
        }
    }

    fun decodeVarint(data: ByteArray, offset: Int = 0): Pair<Long, Int>? {
        if (offset >= data.size) return null
        val first = data[offset].toInt() and 0xFF
        val len = 1 shl (first ushr 6)
        if (offset + len > data.size) return null
        var value = (first and 0x3F).toLong()
        for (i in 1 until len) {
            value = (value shl 8) or (data[offset + i].toInt() and 0xFF).toLong()
        }
        return value to (offset + len)
    }

    fun encodeCapsule(
        ipPacket: ByteArray,
        capsuleType: Long = CAPSULE_TYPE_DATAGRAM,
        includeContextId: Boolean = false,
        contextId: Long = 0L,
    ): ByteArray {
        val body = if (includeContextId) encodeVarint(contextId) + ipPacket else ipPacket
        val out = ByteArrayOutputStream()
        out.write(encodeVarint(capsuleType))
        out.write(encodeVarint(body.size.toLong()))
        out.write(body)
        return out.toByteArray()
    }

    fun decodeCapsules(buffer: ByteArray): Pair<List<Pair<Long, ByteArray>>, ByteArray> {
        val capsules = mutableListOf<Pair<Long, ByteArray>>()
        var offset = 0
        while (offset < buffer.size) {
            val start = offset
            val (ctype, o1) = decodeVarint(buffer, offset) ?: return capsules to buffer.copyOfRange(start, buffer.size)
            val (clen, o2) = decodeVarint(buffer, o1) ?: return capsules to buffer.copyOfRange(start, buffer.size)
            val lenInt = clen.toInt()
            if (o2 + lenInt > buffer.size) {
                return capsules to buffer.copyOfRange(start, buffer.size)
            }
            capsules += ctype to buffer.copyOfRange(o2, o2 + lenInt)
            offset = o2 + lenInt
        }
        return capsules to ByteArray(0)
    }

    fun unwrapIpFromDatagram(payload: ByteArray): ByteArray? {
        if (payload.isEmpty()) return null
        val ver = (payload[0].toInt() and 0xFF) ushr 4
        if ((ver == 4 || ver == 6) && payload.size >= 20) return payload
        val (ctxId, off) = decodeVarint(payload, 0) ?: return null
        if (ctxId == 0L && off < payload.size) {
            val inner = payload.copyOfRange(off, payload.size)
            val innerVer = (inner[0].toInt() and 0xFF) ushr 4
            if ((innerVer == 4 || innerVer == 6) && inner.size >= 20) return inner
        }
        return null
    }

    fun internetChecksum(data: ByteArray): Int {
        var sum = 0
        var i = 0
        while (i + 1 < data.size) {
            val word = ((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF)
            sum += word
            i += 2
        }
        if (i < data.size) {
            sum += (data[i].toInt() and 0xFF) shl 8
        }
        while ((sum ushr 16) != 0) {
            sum = (sum and 0xFFFF) + (sum ushr 16)
        }
        return sum.inv() and 0xFFFF
    }

    private fun buildIpv4Header(srcIp: String, dstIp: String, proto: Int, payloadLen: Int, ident: Int): ByteArray {
        val src = InetAddress.getByName(srcIp).address
        val dst = InetAddress.getByName(dstIp).address
        val buf = ByteBuffer.allocate(20)
        buf.put(0x45.toByte())
        buf.put(0x00.toByte())
        buf.putShort((20 + payloadLen).toShort())
        buf.putShort((ident and 0xFFFF).toShort())
        buf.putShort(0x4000.toShort()) // DF
        buf.put(64.toByte())
        buf.put(proto.toByte())
        buf.putShort(0.toShort())
        buf.put(src)
        buf.put(dst)
        val raw = buf.array()
        val csum = internetChecksum(raw)
        raw[10] = ((csum ushr 8) and 0xFF).toByte()
        raw[11] = (csum and 0xFF).toByte()
        return raw
    }

    fun buildIpv4IcmpEcho(
        srcIp: String,
        dstIp: String = "1.1.1.1",
        ident: Int = 0x4D51,
        seq: Int = 1,
        payload: ByteArray = "MASQUE-ANDROID-PROBE".toByteArray(Charsets.US_ASCII),
    ): ByteArray {
        val icmp = ByteBuffer.allocate(8 + payload.size)
        icmp.put(8.toByte()) // Echo Request
        icmp.put(0.toByte())
        icmp.putShort(0.toShort())
        icmp.putShort((ident and 0xFFFF).toShort())
        icmp.putShort((seq and 0xFFFF).toShort())
        icmp.put(payload)
        val icmpArr = icmp.array()
        val csum = internetChecksum(icmpArr)
        icmpArr[2] = ((csum ushr 8) and 0xFF).toByte()
        icmpArr[3] = (csum and 0xFF).toByte()
        val ipHdr = buildIpv4Header(srcIp, dstIp, proto = 1, payloadLen = icmpArr.size, ident = ident xor seq)
        return ipHdr + icmpArr
    }

    data class IcmpReply(val srcIp: String, val ident: Int, val seq: Int)

    fun parseIpv4IcmpReply(packet: ByteArray, expectedIdent: Int? = null): IcmpReply? {
        if (packet.size < 28) return null
        if (((packet[0].toInt() and 0xFF) ushr 4) != 4) return null
        val ihl = (packet[0].toInt() and 0x0F) * 4
        if (ihl < 20 || packet.size < ihl + 8) return null
        if ((packet[9].toInt() and 0xFF) != 1) return null
        val icmpType = packet[ihl].toInt() and 0xFF
        val icmpCode = packet[ihl + 1].toInt() and 0xFF
        if (icmpType != 0 || icmpCode != 0) return null
        val ident = ((packet[ihl + 4].toInt() and 0xFF) shl 8) or (packet[ihl + 5].toInt() and 0xFF)
        val seq = ((packet[ihl + 6].toInt() and 0xFF) shl 8) or (packet[ihl + 7].toInt() and 0xFF)
        if (expectedIdent != null && ident != (expectedIdent and 0xFFFF)) return null
        val srcIp = InetAddress.getByAddress(packet.copyOfRange(12, 16)).hostAddress ?: ""
        return IcmpReply(srcIp = srcIp, ident = ident, seq = seq)
    }

    private fun encodeDnsName(domain: String): ByteArray {
        val out = ByteArrayOutputStream()
        domain.trim('.').split('.').filter { it.isNotEmpty() }.forEach { label ->
            val b = label.toByteArray(Charsets.US_ASCII)
            out.write(b.size)
            out.write(b)
        }
        out.write(0)
        return out.toByteArray()
    }

    fun buildIpv4UdpDnsQuery(
        srcIp: String,
        dstIp: String = "1.1.1.1",
        domain: String = "cloudflare.com",
        srcPort: Int = 53123,
        dstPort: Int = 53,
        txid: Int = rng.nextInt(0x10000),
    ): Pair<Int, ByteArray> {
        val dnsOut = ByteArrayOutputStream()
        val hdr = ByteBuffer.allocate(12)
        hdr.putShort((txid and 0xFFFF).toShort())
        hdr.putShort(0x0100.toShort()) // RD=1
        hdr.putShort(1.toShort())
        hdr.putShort(0.toShort())
        hdr.putShort(0.toShort())
        hdr.putShort(0.toShort())
        dnsOut.write(hdr.array())
        dnsOut.write(encodeDnsName(domain))
        dnsOut.write(byteArrayOf(0, 1, 0, 1)) // QTYPE=A, QCLASS=IN
        val dnsPayload = dnsOut.toByteArray()

        val udpLen = 8 + dnsPayload.size
        val srcBytes = InetAddress.getByName(srcIp).address
        val dstBytes = InetAddress.getByName(dstIp).address

        val udpBuf = ByteBuffer.allocate(udpLen)
        udpBuf.putShort(srcPort.toShort())
        udpBuf.putShort(dstPort.toShort())
        udpBuf.putShort(udpLen.toShort())
        udpBuf.putShort(0.toShort())
        udpBuf.put(dnsPayload)
        val udpArr = udpBuf.array()

        val pseudo = ByteBuffer.allocate(12 + udpArr.size)
        pseudo.put(srcBytes)
        pseudo.put(dstBytes)
        pseudo.put(0.toByte())
        pseudo.put(17.toByte())
        pseudo.putShort(udpLen.toShort())
        pseudo.put(udpArr)
        var ucsum = internetChecksum(pseudo.array())
        if (ucsum == 0) ucsum = 0xFFFF
        udpArr[6] = ((ucsum ushr 8) and 0xFF).toByte()
        udpArr[7] = (ucsum and 0xFF).toByte()

        val ipHdr = buildIpv4Header(srcIp, dstIp, proto = 17, payloadLen = udpArr.size, ident = txid)
        return (txid and 0xFFFF) to (ipHdr + udpArr)
    }

    data class DnsReply(val txid: Int, val rcode: Int, val answerCount: Int)

    fun parseIpv4UdpDnsReply(packet: ByteArray, expectedTxid: Int? = null): DnsReply? {
        if (packet.size < 40) return null
        if (((packet[0].toInt() and 0xFF) ushr 4) != 4) return null
        val ihl = (packet[0].toInt() and 0x0F) * 4
        if (ihl < 20 || packet.size < ihl + 20) return null
        if ((packet[9].toInt() and 0xFF) != 17) return null
        val sport = ((packet[ihl].toInt() and 0xFF) shl 8) or (packet[ihl + 1].toInt() and 0xFF)
        if (sport != 53) return null
        val dnsOff = ihl + 8
        val txid = ((packet[dnsOff].toInt() and 0xFF) shl 8) or (packet[dnsOff + 1].toInt() and 0xFF)
        val flags = ((packet[dnsOff + 2].toInt() and 0xFF) shl 8) or (packet[dnsOff + 3].toInt() and 0xFF)
        val ancount = ((packet[dnsOff + 6].toInt() and 0xFF) shl 8) or (packet[dnsOff + 7].toInt() and 0xFF)
        val isResp = (flags and 0x8000) != 0
        if (!isResp) return null
        if (expectedTxid != null && txid != (expectedTxid and 0xFFFF)) return null
        return DnsReply(txid = txid, rcode = flags and 0x000F, answerCount = ancount)
    }
}
