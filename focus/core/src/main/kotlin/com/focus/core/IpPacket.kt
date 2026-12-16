package com.focus.core

/** Datagramme UDP extrait d'un paquet IP. */
class UdpDatagram(
    val ipVersion: Int,
    val srcAddr: ByteArray,
    val dstAddr: ByteArray,
    val srcPort: Int,
    val dstPort: Int,
    val payload: ByteArray,
)

/** Lecture / ecriture minimales de paquets IPv4 et IPv6 contenant de l'UDP. */
object IpPacket {
    const val PROTO_UDP = 17

    fun parseUdp(buf: ByteArray, len: Int): UdpDatagram? {
        if (len < 1) return null
        return when ((buf[0].toInt() and 0xF0) shr 4) {
            4 -> parseV4(buf, len)
            6 -> parseV6(buf, len)
            else -> null
        }
    }

    /** Adresse de destination du paquet (4 ou 16 octets), quel que soit le protocole. */
    fun destination(buf: ByteArray, len: Int): ByteArray? = if (len < 1) null else when ((buf[0].toInt() and 0xF0) shr 4) {
        4 -> if (len >= 20) buf.copyOfRange(16, 20) else null
        6 -> if (len >= 40) buf.copyOfRange(24, 40) else null
        else -> null
    }

    private fun parseV4(b: ByteArray, len: Int): UdpDatagram? {
        if (len < 28) return null
        val ihl = (b[0].toInt() and 0x0F) * 4
        if (ihl < 20 || len < ihl + 8) return null
        if ((b[9].toInt() and 0xFF) != PROTO_UDP) return null
        val frag = u16(b, 6)
        if ((frag and 0x2000) != 0 || (frag and 0x1FFF) != 0) return null // fragments ignores
        val total = minOf(u16(b, 2), len)
        val udpLen = u16(b, ihl + 4)
        val start = ihl + 8
        val plen = minOf(udpLen - 8, total - start)
        if (plen < 0) return null
        return UdpDatagram(
            4, b.copyOfRange(12, 16), b.copyOfRange(16, 20),
            u16(b, ihl), u16(b, ihl + 2), b.copyOfRange(start, start + plen),
        )
    }

    private fun parseV6(b: ByteArray, len: Int): UdpDatagram? {
        if (len < 48) return null
        if ((b[6].toInt() and 0xFF) != PROTO_UDP) return null
        val payloadLen = u16(b, 4)
        val udpLen = u16(b, 44)
        val start = 48
        val plen = minOf(udpLen - 8, minOf(payloadLen - 8, len - start))
        if (plen < 0) return null
        return UdpDatagram(
            6, b.copyOfRange(8, 24), b.copyOfRange(24, 40),
            u16(b, 40), u16(b, 42), b.copyOfRange(start, start + plen),
        )
    }

    /** Reponse au datagramme `req` (adresses et ports inverses). */
    fun buildUdpReply(req: UdpDatagram, payload: ByteArray): ByteArray =
        if (req.ipVersion == 4) buildV4(req.dstAddr, req.srcAddr, req.dstPort, req.srcPort, payload)
        else buildV6(req.dstAddr, req.srcAddr, req.dstPort, req.srcPort, payload)

    fun buildV4(src: ByteArray, dst: ByteArray, srcPort: Int, dstPort: Int, payload: ByteArray): ByteArray {
        val udpLen = 8 + payload.size
        val total = 20 + udpLen
        val p = ByteArray(total)
        p[0] = 0x45
        put16(p, 2, total)
        put16(p, 6, 0x4000) // ne pas fragmenter
        p[8] = 64
        p[9] = PROTO_UDP.toByte()
        System.arraycopy(src, 0, p, 12, 4)
        System.arraycopy(dst, 0, p, 16, 4)
        put16(p, 10, checksum(p, 0, 20, 0L))
        put16(p, 20, srcPort)
        put16(p, 22, dstPort)
        put16(p, 24, udpLen)
        System.arraycopy(payload, 0, p, 28, payload.size)
        val pseudo = sumWords(src, 0, 4) + sumWords(dst, 0, 4) + PROTO_UDP + udpLen
        var c = checksum(p, 20, udpLen, pseudo)
        if (c == 0) c = 0xFFFF
        put16(p, 26, c)
        return p
    }

    fun buildV6(src: ByteArray, dst: ByteArray, srcPort: Int, dstPort: Int, payload: ByteArray): ByteArray {
        val udpLen = 8 + payload.size
        val p = ByteArray(40 + udpLen)
        p[0] = 0x60
        put16(p, 4, udpLen)
        p[6] = PROTO_UDP.toByte()
        p[7] = 64
        System.arraycopy(src, 0, p, 8, 16)
        System.arraycopy(dst, 0, p, 24, 16)
        put16(p, 40, srcPort)
        put16(p, 42, dstPort)
        put16(p, 44, udpLen)
        System.arraycopy(payload, 0, p, 48, payload.size)
        val pseudo = sumWords(src, 0, 16) + sumWords(dst, 0, 16) + udpLen + PROTO_UDP
        var c = checksum(p, 40, udpLen, pseudo)
        if (c == 0) c = 0xFFFF
        put16(p, 46, c)
        return p
    }

    /** Somme des mots de 16 bits (gros-boutiste). */
    fun sumWords(b: ByteArray, off: Int, len: Int): Long {
        var s = 0L
        var i = 0
        while (i + 1 < len) {
            s += (((b[off + i].toInt() and 0xFF) shl 8) or (b[off + i + 1].toInt() and 0xFF)).toLong()
            i += 2
        }
        if (i < len) s += ((b[off + i].toInt() and 0xFF) shl 8).toLong()
        return s
    }

    /** Somme de controle Internet (RFC 1071). */
    fun checksum(b: ByteArray, off: Int, len: Int, initial: Long): Int {
        var s = initial + sumWords(b, off, len)
        while ((s shr 16) != 0L) s = (s and 0xFFFF) + (s shr 16)
        return (s.inv() and 0xFFFF).toInt()
    }
}
