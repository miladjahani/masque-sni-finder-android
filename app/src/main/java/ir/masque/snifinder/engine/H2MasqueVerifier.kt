package ir.masque.snifinder.engine

import ir.masque.snifinder.model.TunnelStage
import ir.masque.snifinder.model.TunnelTestResult
import ir.masque.snifinder.model.WarpMasqueAccount
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import kotlin.math.round
import kotlin.math.sqrt

/**
 * Pure-Kotlin Real MASQUE-over-HTTP/2 (TCP:443) 3-Stage Tunnel Verifier.
 *
 * Stage 1: TLS 1.3 + Custom SNI + WARP mTLS Client Cert + SPKI SHA-256 Pinning
 * Stage 2: Raw RFC 7540/8441 HTTP/2 Extended CONNECT (`:protocol: cf-connect-ip`) -> 200 OK
 * Stage 3: Real Layer-3 IPv4 ICMP Echo (1.1.1.1) + UDP DNS Query (1.1.1.1:53)
 *          encapsulated inside RFC 9297 DATAGRAM Capsules over the live H2 stream.
 */
object H2MasqueVerifier {

    private val H2_CLIENT_PREFACE = "PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n".toByteArray(Charsets.US_ASCII)
    private const val FRAME_DATA = 0x00
    private const val FRAME_HEADERS = 0x01
    private const val FRAME_RST_STREAM = 0x03
    private const val FRAME_SETTINGS = 0x04
    private const val FRAME_PING = 0x06
    private const val FRAME_GOAWAY = 0x07
    private const val FRAME_WINDOW_UPDATE = 0x08

    private const val FLAG_ACK = 0x01
    private const val FLAG_END_HEADERS = 0x04
    private val rng = SecureRandom()

    private fun writeH2Frame(out: OutputStream, type: Int, flags: Int, streamId: Int, payload: ByteArray) {
        val len = payload.size
        val hdr = byteArrayOf(
            ((len ushr 16) and 0xFF).toByte(),
            ((len ushr 8) and 0xFF).toByte(),
            (len and 0xFF).toByte(),
            (type and 0xFF).toByte(),
            (flags and 0xFF).toByte(),
            ((streamId ushr 24) and 0x7F).toByte(),
            ((streamId ushr 16) and 0xFF).toByte(),
            ((streamId ushr 8) and 0xFF).toByte(),
            (streamId and 0xFF).toByte(),
        )
        out.write(hdr)
        if (payload.isNotEmpty()) out.write(payload)
        out.flush()
    }

    private data class H2Frame(val type: Int, val flags: Int, val streamId: Int, val payload: ByteArray)

    private fun readH2Frame(input: DataInputStream): H2Frame {
        val hdr = ByteArray(9)
        input.readFully(hdr)
        val len = ((hdr[0].toInt() and 0xFF) shl 16) or
            ((hdr[1].toInt() and 0xFF) shl 8) or
            (hdr[2].toInt() and 0xFF)
        val type = hdr[3].toInt() and 0xFF
        val flags = hdr[4].toInt() and 0xFF
        val streamId = ((hdr[5].toInt() and 0x7F) shl 24) or
            ((hdr[6].toInt() and 0xFF) shl 16) or
            ((hdr[7].toInt() and 0xFF) shl 8) or
            (hdr[8].toInt() and 0xFF)
        val payload = ByteArray(len)
        if (len > 0) input.readFully(payload)
        return H2Frame(type, flags, streamId, payload)
    }

    /** Encode HPACK literal header field without indexing (RFC 7541 Section 6.2.2). */
    private fun encodeHpackLiteral(out: ByteArrayOutputStream, name: String, value: String) {
        out.write(0x00) // Literal Header Field without Indexing - New Name
        writeHpackString(out, name.toByteArray(Charsets.US_ASCII))
        writeHpackString(out, value.toByteArray(Charsets.US_ASCII))
    }

    private fun writeHpackString(out: ByteArrayOutputStream, bytes: ByteArray) {
        val len = bytes.size
        if (len < 127) {
            out.write(len) // H=0 (raw ASCII)
        } else {
            out.write(127)
            var rem = len - 127
            while (rem >= 128) {
                out.write((rem and 0x7F) or 0x80)
                rem = rem ushr 7
            }
            out.write(rem)
        }
        out.write(bytes)
    }

    /** Extract HTTP status code from response HPACK block (handles indexed :status 200 = 0x88 and literal). */
    private fun parseHpackStatus(block: ByteArray): Int? {
        if (block.isEmpty()) return null
        val first = block[0].toInt() and 0xFF
        // Static table index 8 = ":status: 200" -> 0x80 | 8 = 0x88
        if (first == 0x88) return 200
        if (first == 0x89) return 204
        if (first == 0x8A) return 206
        if (first == 0x8B) return 304
        if (first == 0x8C) return 400
        if (first == 0x8D) return 404
        if (first == 0x8E) return 500
        // Fallback: scan for ASCII "200" inside literal header block
        val ascii = String(block, Charsets.ISO_8859_1)
        if (ascii.contains("200")) return 200
        return null
    }

    fun verify(
        account: WarpMasqueAccount,
        endpoint: String,
        port: Int,
        sni: String,
        icmpCount: Int = 3,
        verifyDns: Boolean = true,
        verifyPin: Boolean = true,
        timeoutMs: Int = 5000,
    ): TunnelTestResult {
        var rawSock: Socket? = null
        var sslSock: SSLSocket? = null
        var stage = TunnelStage.FAILED
        var pinVerified = false
        var tlsRttMs: Double? = null
        var connectRttMs: Double? = null
        var connectStatus: Int? = null

        return try {
            val sslCtx = WarpApiClient.buildMtlsSslContext(account)
            val t0 = System.nanoTime()

            rawSock = Socket()
            rawSock.connect(InetSocketAddress(endpoint, port), timeoutMs)
            rawSock.soTimeout = timeoutMs

            sslSock = (sslCtx.socketFactory.createSocket(rawSock, endpoint, port, true) as SSLSocket).apply {
                enabledProtocols = arrayOf("TLSv1.3")
                val params = sslParameters
                params.serverNames = listOf(SNIHostName(sni))
                params.applicationProtocols = arrayOf("h2")
                sslParameters = params
                soTimeout = timeoutMs
            }
            sslSock.startHandshake()
            tlsRttMs = round(((System.nanoTime() - t0) / 1_000_000.0) * 10.0) / 10.0
            stage = TunnelStage.TLS_OK

            // Verify SPKI SHA-256 Pin
            val peerCerts = sslSock.session.peerCertificates
            if (peerCerts.isEmpty()) throw IllegalStateException("No peer certificate")
            val serverCert = peerCerts[0] as X509Certificate
            val expectedPin = WarpApiClient.computeSpkiSha256(account.endpointPubKeyPem)
            if (expectedPin != null) {
                pinVerified = WarpApiClient.verifyPeerCertSpki(serverCert, expectedPin)
                if (verifyPin && !pinVerified) {
                    throw IllegalStateException("SPKI Pin mismatch (DPI MITM / non-WARP)")
                }
            }

            val input = DataInputStream(sslSock.inputStream)
            val output = sslSock.outputStream

            // HTTP/2 Client Preface + SETTINGS (ENABLE_CONNECT_PROTOCOL 0x08 = 1)
            output.write(H2_CLIENT_PREFACE)
            val settingsPayload = byteArrayOf(
                0x00, 0x08, 0x00, 0x00, 0x00, 0x01, // ENABLE_CONNECT_PROTOCOL = 1
                0x00, 0x04, 0x00, 0x10, 0x00, 0x00, // INITIAL_WINDOW_SIZE = 1MB
            )
            writeH2Frame(output, FRAME_SETTINGS, 0, 0, settingsPayload)

            // Send Extended CONNECT (`cf-connect-ip`) on Stream 1
            val t1 = System.nanoTime()
            val hpack = ByteArrayOutputStream().apply {
                encodeHpackLiteral(this, ":method", "CONNECT")
                encodeHpackLiteral(this, ":protocol", "cf-connect-ip")
                encodeHpackLiteral(this, ":scheme", "https")
                encodeHpackLiteral(this, ":authority", "cloudflareaccess.com")
                encodeHpackLiteral(this, ":path", "/")
                encodeHpackLiteral(this, "capsule-protocol", "?1")
                encodeHpackLiteral(this, "cf-connect-proto", "cf-connect-ip")
                encodeHpackLiteral(this, "pq-enabled", "false")
                encodeHpackLiteral(this, "cf-client-version", WarpApiClient.CF_CLIENT_VERSION)
                encodeHpackLiteral(this, "user-agent", "")
            }.toByteArray()
            writeH2Frame(output, FRAME_HEADERS, FLAG_END_HEADERS, 1, hpack)

            // Wait for 200 OK on Stream 1
            val rxBuf = ByteArrayOutputStream()
            val connectDeadline = System.nanoTime() + timeoutMs * 1_000_000L
            while (connectStatus == null && System.nanoTime() < connectDeadline) {
                val frame = readH2Frame(input)
                when (frame.type) {
                    FRAME_SETTINGS -> {
                        if ((frame.flags and FLAG_ACK) == 0) {
                            writeH2Frame(output, FRAME_SETTINGS, FLAG_ACK, 0, ByteArray(0))
                        }
                    }
                    FRAME_PING -> {
                        if ((frame.flags and FLAG_ACK) == 0) {
                            writeH2Frame(output, FRAME_PING, FLAG_ACK, 0, frame.payload)
                        }
                    }
                    FRAME_HEADERS -> {
                        if (frame.streamId == 1) {
                            connectStatus = parseHpackStatus(frame.payload) ?: 0
                        }
                    }
                    FRAME_DATA -> {
                        if (frame.streamId == 1 && frame.payload.isNotEmpty()) {
                            rxBuf.write(frame.payload)
                        }
                    }
                    FRAME_RST_STREAM -> {
                        if (frame.streamId == 1) throw IllegalStateException("HTTP/2 stream reset")
                    }
                    FRAME_GOAWAY -> throw IllegalStateException("HTTP/2 GOAWAY")
                }
            }

            connectRttMs = round(((System.nanoTime() - t1) / 1_000_000.0) * 10.0) / 10.0
            if (connectStatus == null || connectStatus !in 200..299) {
                throw IllegalStateException("MASQUE CONNECT rejected (HTTP ${connectStatus ?: "timeout"})")
            }
            stage = TunnelStage.CONNECT_OK

            // Stage 3A: Real IPv4 ICMP Echo inside RFC 9297 DATAGRAM Capsules
            val srcIp = account.ipv4.ifBlank { "172.16.0.2" }
            val ident = rng.nextInt(0x10000)
            val rtts = mutableListOf<Double>()
            var leftover = rxBuf.toByteArray()

            fun drainIncomingIpPackets(readTimeoutMs: Int): List<ByteArray> {
                val outPkts = mutableListOf<ByteArray>()
                if (leftover.isNotEmpty()) {
                    val (caps, rem) = MasquePackets.decodeCapsules(leftover)
                    leftover = rem
                    caps.filter { it.first == MasquePackets.CAPSULE_TYPE_DATAGRAM }.forEach { (_, p) ->
                        MasquePackets.unwrapIpFromDatagram(p)?.let { outPkts += it }
                    }
                    if (outPkts.isNotEmpty()) return outPkts
                }
                sslSock.soTimeout = readTimeoutMs.coerceAtLeast(150)
                val frame = readH2Frame(input)
                when (frame.type) {
                    FRAME_DATA -> {
                        if (frame.streamId == 1 && frame.payload.isNotEmpty()) {
                            leftover += frame.payload
                            // Send WINDOW_UPDATE so flow control never stalls
                            val inc = frame.payload.size
                            val wu = byteArrayOf(
                                ((inc ushr 24) and 0x7F).toByte(),
                                ((inc ushr 16) and 0xFF).toByte(),
                                ((inc ushr 8) and 0xFF).toByte(),
                                (inc and 0xFF).toByte(),
                            )
                            writeH2Frame(output, FRAME_WINDOW_UPDATE, 0, 0, wu)
                            writeH2Frame(output, FRAME_WINDOW_UPDATE, 0, 1, wu)
                            val (caps, rem) = MasquePackets.decodeCapsules(leftover)
                            leftover = rem
                            caps.filter { it.first == MasquePackets.CAPSULE_TYPE_DATAGRAM }.forEach { (_, p) ->
                                MasquePackets.unwrapIpFromDatagram(p)?.let { outPkts += it }
                            }
                        }
                    }
                    FRAME_PING -> {
                        if ((frame.flags and FLAG_ACK) == 0) {
                            writeH2Frame(output, FRAME_PING, FLAG_ACK, 0, frame.payload)
                        }
                    }
                    FRAME_RST_STREAM -> if (frame.streamId == 1) throw IllegalStateException("Tunnel stream reset")
                    FRAME_GOAWAY -> throw IllegalStateException("Tunnel GOAWAY")
                }
                return outPkts
            }

            for (seq in 1..icmpCount) {
                val icmpPkt = MasquePackets.buildIpv4IcmpEcho(srcIp = srcIp, dstIp = "1.1.1.1", ident = ident, seq = seq)
                val cap = MasquePackets.encodeCapsule(icmpPkt, includeContextId = false)
                val tSend = System.nanoTime()
                writeH2Frame(output, FRAME_DATA, 0, 1, cap)
                val deadline = tSend + minOf(2500, timeoutMs) * 1_000_000L
                var got = false
                while (System.nanoTime() < deadline && !got) {
                    val remMs = ((deadline - System.nanoTime()) / 1_000_000L).toInt()
                    if (remMs <= 0) break
                    val pkts = try {
                        drainIncomingIpPackets(remMs)
                    } catch (_: Exception) {
                        break
                    }
                    for (pkt in pkts) {
                        val rep = MasquePackets.parseIpv4IcmpReply(pkt, expectedIdent = ident)
                        if (rep != null && rep.seq == seq) {
                            rtts += (System.nanoTime() - tSend) / 1_000_000.0
                            got = true
                            break
                        }
                    }
                }
            }

            // Stage 3B: Real UDP DNS Query inside the tunnel
            var dnsOk = false
            if (verifyDns) {
                val (txid, dnsPkt) = MasquePackets.buildIpv4UdpDnsQuery(srcIp = srcIp, dstIp = "1.1.1.1", domain = "cloudflare.com")
                writeH2Frame(output, FRAME_DATA, 0, 1, MasquePackets.encodeCapsule(dnsPkt, includeContextId = false))
                val deadline = System.nanoTime() + minOf(2500, timeoutMs) * 1_000_000L
                while (System.nanoTime() < deadline && !dnsOk) {
                    val remMs = ((deadline - System.nanoTime()) / 1_000_000L).toInt()
                    if (remMs <= 0) break
                    val pkts = try {
                        drainIncomingIpPackets(remMs)
                    } catch (_: Exception) {
                        break
                    }
                    for (pkt in pkts) {
                        val drep = MasquePackets.parseIpv4UdpDnsReply(pkt, expectedTxid = txid)
                        if (drep != null && drep.rcode == 0 && drep.answerCount > 0) {
                            dnsOk = true
                            break
                        }
                    }
                }
            }

            val lossPct = round(((icmpCount - rtts.size).toDouble() / icmpCount.coerceAtLeast(1)) * 1000.0) / 10.0
            val avgRtt = if (rtts.isNotEmpty()) round(rtts.average() * 10.0) / 10.0 else null
            val jitter = if (rtts.size > 1) {
                val mean = rtts.average()
                round(sqrt(rtts.map { (it - mean) * (it - mean) }.average()) * 10.0) / 10.0
            } else 0.0

            if (rtts.isNotEmpty() || dnsOk) {
                stage = TunnelStage.TUNNEL_VERIFIED
            }

            TunnelTestResult(
                transport = "h2",
                endpoint = endpoint,
                port = port,
                sni = sni,
                stage = stage,
                pinVerified = pinVerified,
                tlsRttMs = tlsRttMs,
                connectRttMs = connectRttMs,
                tunnelRttAvgMs = avgRtt,
                tunnelJitterMs = jitter,
                packetLossPct = lossPct,
                dnsVerified = dnsOk,
                icmpReceived = rtts.size,
                icmpSent = icmpCount,
                connectStatus = connectStatus,
            ).withComputedScore()
        } catch (e: Exception) {
            TunnelTestResult(
                transport = "h2",
                endpoint = endpoint,
                port = port,
                sni = sni,
                stage = stage,
                pinVerified = pinVerified,
                tlsRttMs = tlsRttMs,
                connectRttMs = connectRttMs,
                connectStatus = connectStatus,
                error = e.message ?: e.javaClass.simpleName,
            ).withComputedScore()
        } finally {
            runCatching { sslSock?.close() }
            runCatching { rawSock?.close() }
        }
    }
}
