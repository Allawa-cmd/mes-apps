package com.focus.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class DnsTest {
    @Test
    fun parsesQuery() {
        val q = Dns.parseQuery(Dns.buildQuery(0x1234, "WWW.PornHub.com", Dns.TYPE_A))
        assertNotNull(q)
        assertEquals(0x1234, q!!.id)
        assertEquals("www.pornhub.com", q.name)
        assertEquals(Dns.TYPE_A, q.type)
        assertEquals(1, q.qclass)
    }

    @Test
    fun rejectsResponsesAndGarbage() {
        val resp = Dns.buildQuery(1, "a.com", Dns.TYPE_A).also { it[2] = 0x81.toByte() }
        assertNull(Dns.parseQuery(resp))
        assertNull(Dns.parseQuery(ByteArray(5)))
        // Pointeur de compression en boucle.
        val loop = Dns.buildQuery(1, "a.com", Dns.TYPE_A).copyOf(18)
        loop[12] = 0xC0.toByte(); loop[13] = 12
        assertNull(Dns.parseQuery(loop))
    }

    @Test
    fun nxdomainKeepsIdAndQuestion() {
        val query = Dns.buildQuery(0xBEEF, "xvideos.com", Dns.TYPE_AAAA)
        val q = Dns.parseQuery(query)!!
        val r = Dns.nxdomain(query, q)
        assertEquals(0xBE.toByte(), r[0]); assertEquals(0xEF.toByte(), r[1])
        assertTrue((r[2].toInt() and 0x80) != 0) // QR
        assertTrue((r[2].toInt() and 0x01) != 0) // RD recopie
        assertEquals(3, r[3].toInt() and 0x0F)
        assertEquals(q.questionEnd, r.size)
        val answers = Dns.parseAnswers(r)!!
        assertTrue(answers.isEmpty())
    }

    @Test
    fun cnameResponseRedirectsToSafeSearch() {
        val query = Dns.buildQuery(77, "www.google.fr", Dns.TYPE_A)
        val q = Dns.parseQuery(query)!!
        val upstream = fakeUpstream(99, "forcesafesearch.google.com", byteArrayOf(216.toByte(), 239.toByte(), 38, 120))
        val resp = Dns.cnameResponse(query, q, "forcesafesearch.google.com", upstream)
        assertEquals(77, u16(resp, 0))
        assertEquals(0, resp[3].toInt() and 0x0F)
        val answers = Dns.parseAnswers(resp)!!
        assertEquals(2, answers.size)
        assertEquals(Dns.TYPE_CNAME, answers[0].type)
        assertEquals("www.google.fr", answers[0].name)
        assertEquals("forcesafesearch.google.com", answers[0].target)
        assertEquals(Dns.TYPE_A, answers[1].type)
        assertEquals("forcesafesearch.google.com", answers[1].name)
        assertArrayEquals(byteArrayOf(216.toByte(), 239.toByte(), 38, 120), answers[1].rdata)
    }

    @Test
    fun detectsFilteredAnswers() {
        assertTrue(Dns.isFilteredAnswer(fakeUpstream(1, "porn.example", byteArrayOf(0, 0, 0, 0))))
        assertFalse(Dns.isFilteredAnswer(fakeUpstream(1, "wikipedia.org", byteArrayOf(1, 2, 3, 4))))
    }

    /** Reponse type d'un serveur : question + un A avec nom compresse (pointeur 0xC00C). */
    private fun fakeUpstream(id: Int, name: String, ip: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write16(id); out.write16(0x8180); out.write16(1); out.write16(1); out.write16(0); out.write16(0)
        out.write(Dns.nameBytes(name)); out.write16(Dns.TYPE_A); out.write16(1)
        out.write16(0xC00C); out.write16(Dns.TYPE_A); out.write16(1); out.write32(60)
        out.write16(ip.size); out.write(ip)
        return out.toByteArray()
    }
}
