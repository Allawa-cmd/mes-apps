package com.focus.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * Filtre DNS contre le VRAI serveur Cloudflare Famille (reseau requis).
 * Lancement : gradle :core:test --tests "*LiveDnsTest*" --rerun -Dfocus.live=true
 */
class LiveDnsTest {
    private val blocklist by lazy {
        val f = File(System.getProperty("user.dir"), "../app/src/main/assets/blocklist.txt")
        DomainMatcher(f.readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") })
    }

    private fun forward(query: ByteArray): ByteArray? {
        for (server in listOf("1.1.1.3", "1.0.0.3")) {
            try {
                DatagramSocket().use { s ->
                    s.soTimeout = 3000
                    s.send(DatagramPacket(query, query.size, InetAddress.getByName(server), 53))
                    val buf = ByteArray(4096)
                    val p = DatagramPacket(buf, buf.size)
                    s.receive(p)
                    return buf.copyOf(p.length)
                }
            } catch (_: Exception) {
            }
        }
        return null
    }

    private val resolver by lazy { DnsResolver(blocklist::isBlocked, ::forward) }

    private fun ask(name: String, type: Int = Dns.TYPE_A): DnsResolver.Answer {
        val a = resolver.resolve(Dns.buildQuery((Math.random() * 65535).toInt(), name, type))
        assertNotNull("Pas de reponse pour $name", a)
        return a!!
    }

    private fun ipv4(a: DnsResolver.Answer) =
        Dns.parseAnswers(a.response)!!.filter { it.type == Dns.TYPE_A }.map { r -> r.rdata.joinToString(".") { (it.toInt() and 0xFF).toString() } }

    @Test
    fun liveFiltering() {
        assumeTrue("Test reseau desactive (-Dfocus.live=true)", System.getProperty("focus.live") == "true")

        // 1. Site de la liste Focus : bloque localement, sans meme interroger le serveur.
        val ph = ask("www.pornhub.com")
        assertEquals("www.pornhub.com", ph.blocked)
        assertEquals(Dns.RCODE_NXDOMAIN, ph.response[3].toInt() and 0x0F)

        // 2. Site adulte absent de la liste Focus : bloque par Cloudflare Famille.
        for (site in listOf("www.sexyhub.com", "www.hotmovies.com", "www.adultdvdempire.com")) {
            val a = ask(site)
            println("$site -> bloque=${a.blocked} ${ipv4(a)}")
        }
        val cf = listOf("www.sexyhub.com", "www.hotmovies.com", "www.adultdvdempire.com").count { ask(it).blocked != null }
        assertTrue("Cloudflare Famille devrait bloquer ces sites adultes ($cf/3)", cf >= 2)

        // 3. Sites normaux : vraies adresses.
        for (site in listOf("fr.wikipedia.org", "www.lemonde.fr", "www.instagram.com", "www.basic-fit.com", "www.myprotein.fr")) {
            val a = ask(site)
            println("$site -> ${ipv4(a)}")
            assertNull("$site ne doit pas etre bloque", a.blocked)
            assertTrue("$site doit avoir une adresse", ipv4(a).isNotEmpty())
        }

        // 4. Google force en SafeSearch, YouTube en mode restreint.
        val g = ask("www.google.fr")
        val gRecords = Dns.parseAnswers(g.response)!!
        println("www.google.fr -> ${gRecords.map { "${it.name} ${it.type} ${it.target ?: ipv4(g)}" }}")
        assertEquals("forcesafesearch.google.com", gRecords.first().target)
        assertTrue("Adresse SafeSearch attendue", ipv4(g).contains("216.239.38.120"))
        val yt = ask("www.youtube.com")
        assertEquals("restrict.youtube.com", Dns.parseAnswers(yt.response)!!.first().target)
        assertTrue("Adresse mode restreint attendue", ipv4(yt).isNotEmpty())
        // Pas d'enregistrement HTTPS pour Google (sinon contournement possible).
        val https = ask("www.google.com", 65)
        assertTrue(Dns.parseAnswers(https.response)!!.isEmpty())

        // 5. Resolveurs chiffres bloques (empeche de contourner le filtre).
        assertNotNull(ask("dns.google").blocked)
        assertNotNull(ask("mozilla.cloudflare-dns.com").blocked)

        // 6. Repli HTTPS (Wi-Fi qui bloque le port 53) : meme filtrage Cloudflare Famille.
        val viaHttps = DnsResolver(blocklist::isBlocked, ::forwardHttps)
        val adult = viaHttps.resolve(Dns.buildQuery(4242, "www.sexyhub.com", Dns.TYPE_A))!!
        assertNotNull("Le repli HTTPS doit aussi bloquer les sites adultes", adult.blocked)
        val normal = viaHttps.resolve(Dns.buildQuery(4343, "fr.wikipedia.org", Dns.TYPE_A))!!
        assertNull(normal.blocked)
        assertEquals(4343, u16(normal.response, 0))
        println("Repli HTTPS : sexyhub bloque, wikipedia -> ${ipv4(normal)}")
    }

    /** Copie du repli du telephone (FocusVpnService.forwardHttps). */
    private fun forwardHttps(query: ByteArray): ByteArray? = try {
        val conn = java.net.URL("https://family.cloudflare-dns.com/dns-query").openConnection() as java.net.HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 5000
        conn.readTimeout = 5000
        conn.setRequestProperty("Content-Type", "application/dns-message")
        conn.setRequestProperty("Accept", "application/dns-message")
        conn.outputStream.use { it.write(query.copyOf().also { q -> q[0] = 0; q[1] = 0 }) }
        if (conn.responseCode != 200) null else conn.inputStream.use { it.readBytes() }.also {
            it[0] = query[0]
            it[1] = query[1]
        }
    } catch (_: Exception) {
        null
    }
}
