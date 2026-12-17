package ir.masque.snifinder

import ir.masque.snifinder.engine.MasquePackets
import ir.masque.snifinder.engine.QuicInitialProbe
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MasqueProtocolTest {

    @Test
    fun varintRoundTrip() {
        val values = listOf(0L, 1L, 63L, 64L, 16383L, 16384L, 1073741823L)
        for (v in values) {
            val enc = MasquePackets.encodeVarint(v)
            val dec = MasquePackets.decodeVarint(enc, 0)
            assertNotNull(dec)
            assertEquals(v, dec!!.first)
            assertEquals(enc.size, dec.second)
        }
    }

    @Test
    fun capsuleRoundTripBothModes() {
        val icmp = MasquePackets.buildIpv4IcmpEcho("172.16.0.2", "1.1.1.1", ident = 0x1234, seq = 2)
        for (includeCtx in listOf(false, true)) {
            val cap = MasquePackets.encodeCapsule(icmp, includeContextId = includeCtx)
            val (caps, rem) = MasquePackets.decodeCapsules(cap)
            assertEquals(0, rem.size)
            assertEquals(1, caps.size)
            val unwrapped = MasquePackets.unwrapIpFromDatagram(caps[0].second)
            assertNotNull(unwrapped)
            assertArrayEquals(icmp, unwrapped)
        }
    }

    @Test
    fun quicV1InitialPacketMatchesCloudflareWarpRequirements() {
        val pkt = QuicInitialProbe.buildQuicV1InitialPacket("www.apple.com", alpn = "h3", minSize = 1242)
        assertTrue(pkt.size >= 1242)
        assertEquals(0xC0, pkt[0].toInt() and 0xC0)
        assertEquals(0x01, pkt[4].toInt() and 0xFF) // QUIC v1
        assertEquals(20, pkt[5].toInt() and 0xFF)   // 20-byte DCID
    }
}
