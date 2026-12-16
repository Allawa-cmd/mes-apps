package com.focus.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.InetAddress

class IpPacketTest {
    private val phone4 = InetAddress.getByName("10.111.222.1").address
    private val dns4 = InetAddress.getByName("10.111.222.2").address
    private val phone6 = InetAddress.getByName("fd00:f0c5::1").address
    private val dns6 = InetAddress.getByName("fd00:f0c5::2").address

    @Test
    fun ipv4RoundTrip() {
        val query = Dns.buildQuery(5, "example.com", Dns.TYPE_A)
        val pkt = IpPacket.buildV4(phone4, dns4, 40000, 53, query)
        // En-tete IP valide : la somme de controle sur l'en-tete complet vaut 0.
        assertEquals(0, IpPacket.checksum(pkt, 0, 20, 0L))
        val udp = IpPacket.parseUdp(pkt, pkt.size)
        assertNotNull(udp)
        assertEquals(4, udp!!.ipVersion)
        assertEquals(40000, udp.srcPort)
        assertEquals(53, udp.dstPort)
        assertArrayEquals(dns4, udp.dstAddr)
        assertArrayEquals(query, udp.payload)

        val reply = IpPacket.buildUdpReply(udp, byteArrayOf(1, 2, 3))
        val back = IpPacket.parseUdp(reply, reply.size)!!
        assertArrayEquals(dns4, back.srcAddr)
        assertArrayEquals(phone4, back.dstAddr)
        assertEquals(53, back.srcPort)
        assertEquals(40000, back.dstPort)
        assertArrayEquals(byteArrayOf(1, 2, 3), back.payload)
        assertUdpChecksumValid4(reply)
    }

    @Test
    fun ipv6RoundTrip() {
        val query = Dns.buildQuery(6, "example.com", Dns.TYPE_AAAA)
        val pkt = IpPacket.buildV6(phone6, dns6, 41000, 53, query)
        val udp = IpPacket.parseUdp(pkt, pkt.size)!!
        assertEquals(6, udp.ipVersion)
        assertArrayEquals(dns6, udp.dstAddr)
        assertArrayEquals(query, udp.payload)
        val reply = IpPacket.buildUdpReply(udp, query)
        val back = IpPacket.parseUdp(reply, reply.size)!!
        assertArrayEquals(phone6, back.dstAddr)
        assertEquals(41000, back.dstPort)
        // Verification de la somme UDP avec le pseudo-en-tete IPv6.
        val udpLen = reply.size - 40
        val pseudo = IpPacket.sumWords(reply, 8, 16) + IpPacket.sumWords(reply, 24, 16) + udpLen + 17
        assertEquals(0, IpPacket.checksum(reply, 40, udpLen, pseudo))
    }

    @Test
    fun ignoresTcpAndFragments() {
        val pkt = IpPacket.buildV4(phone4, dns4, 1, 53, ByteArray(10))
        val tcp = pkt.copyOf().also { it[9] = 6 }
        assertNull(IpPacket.parseUdp(tcp, tcp.size))
        val frag = pkt.copyOf().also { it[6] = 0x20 }
        assertNull(IpPacket.parseUdp(frag, frag.size))
    }

    private fun assertUdpChecksumValid4(p: ByteArray) {
        val udpLen = p.size - 20
        val pseudo = IpPacket.sumWords(p, 12, 4) + IpPacket.sumWords(p, 16, 4) + 17 + udpLen
        assertEquals(0, IpPacket.checksum(p, 20, udpLen, pseudo))
    }
}
