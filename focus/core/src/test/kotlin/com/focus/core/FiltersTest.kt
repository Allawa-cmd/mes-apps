package com.focus.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class FiltersTest {
    private val matcher = DomainMatcher(listOf("pornhub.com", "xvideos.com", "# commentaire", "", "spankbang.com"))

    @Test
    fun blocksListedDomainsAndSubdomains() {
        assertTrue(matcher.isBlocked("pornhub.com"))
        assertTrue(matcher.isBlocked("www.pornhub.com"))
        assertTrue(matcher.isBlocked("fr.spankbang.com."))
        assertTrue(matcher.isBlocked("WWW.XVIDEOS.COM"))
    }

    @Test
    fun blocksAdultTldsKeywordsAndTranslateProxy() {
        assertTrue(matcher.isBlocked("anything.xxx"))
        assertTrue(matcher.isBlocked("site.porn"))
        assertTrue(matcher.isBlocked("freeporntube.net"))
        assertTrue(matcher.isBlocked("www-spankbang-com.translate.goog"))
        assertEquals("my-site.example.com", DomainMatcher.decodeTranslateProxy("my--site-example-com.translate.goog"))
    }

    @Test
    fun letsNormalSitesThrough() {
        for (ok in listOf("google.com", "wikipedia.org", "essex.ac.uk", "sussex.ac.uk", "middlesex.gov", "github.com", "youtube.com", "translate.goog")) {
            assertFalse(ok, matcher.isBlocked(ok))
        }
    }

    @Test
    fun customList() {
        assertFalse(matcher.isBlocked("reddit.com"))
        matcher.setCustom(listOf("https://www.reddit.com/r/x"))
        assertTrue(matcher.isBlocked("old.reddit.com"))
        matcher.setCustom(emptyList())
        assertFalse(matcher.isBlocked("reddit.com"))
    }

    @Test
    fun customKeywords() {
        assertNull(KeywordFilter.match("video de belle delphine"))
        try {
            // Un nom, un mot trop court (ignore), un mot avec accent.
            KeywordFilter.setCustom(listOf("  Belle   Delphine ", "ab", "\u00C9t\u00E9"))
            // Mot entier ou expression entiere, sans tenir compte des majuscules, des accents ni des espaces.
            assertEquals("belle delphine", KeywordFilter.match("video de BELLE  delphine hd"))
            assertEquals("ete", KeywordFilter.match("photos de l'\u00E9t\u00E9"))
            // Jamais un morceau de mot, et rien en dessous de 3 lettres.
            assertNull(KeywordFilter.match("la sete en fete"))
            assertNull(KeywordFilter.match("ab"))
            assertNull(KeywordFilter.normalizeCustom("ab"))
            assertEquals("belle delphine", KeywordFilter.normalizeCustom("  Belle   Delphine "))
        } finally {
            KeywordFilter.setCustom(emptyList())
        }
        assertNull(KeywordFilter.match("video de belle delphine"))
    }

    @Test
    fun oversizedOrMalformedHostsAreRejected() {
        // Texte tres long colle dans un champ : ce n'est pas un nom de domaine (253 caracteres au plus), et il n'est
        // ni decoupe ni compare morceau par morceau.
        val long = "a.".repeat(3000) + "com"
        assertNull(UrlText.hostOf(long))
        assertFalse(matcher.isBlocked(long))
        assertNull(DomainMatcher.normalize("zzz..example"))
        assertEquals("site.example", DomainMatcher.normalize("https://www.Site.example/page"))
    }

    @Test
    fun bundledBlocklistIsValid() {
        val f = File(System.getProperty("user.dir"), "../app/src/main/assets/blocklist.txt")
        if (!f.exists()) return
        val lines = f.readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        val bad = lines.filter { DomainMatcher.normalize(it) == null || !it.contains('.') }
        assertTrue("Lignes invalides : $bad", bad.isEmpty())
        val m = DomainMatcher(lines)
        assertTrue(m.builtInSize > 150)
        for (ok in listOf("google.com", "instagram.com", "reddit.com", "x.com", "wikipedia.org", "lemonde.fr")) {
            assertFalse("$ok ne doit pas etre bloque", m.isBlocked(ok))
        }
    }

    @Test
    fun safeSearchTargets() {
        assertEquals("forcesafesearch.google.com", SafeSearch.targetFor("www.google.com"))
        assertEquals("forcesafesearch.google.com", SafeSearch.targetFor("google.fr"))
        assertEquals("forcesafesearch.google.com", SafeSearch.targetFor("www.google.co.uk"))
        assertEquals("restrict.youtube.com", SafeSearch.targetFor("m.youtube.com"))
        assertEquals("strict.bing.com", SafeSearch.targetFor("www.bing.com"))
        assertEquals("safe.duckduckgo.com", SafeSearch.targetFor("duckduckgo.com"))
        assertNull(SafeSearch.targetFor("mail.google.com"))
        assertNull(SafeSearch.targetFor("forcesafesearch.google.com"))
        assertNull(SafeSearch.targetFor("accounts.google.com"))
    }

    @Test
    fun keywordFilter() {
        val bad = listOf("porn", "Pornhub", "vidéos X x x", "p o r n", "s3xe gratuit", "filles nues", "SEXY girls", "onlyfans leak", "x-videos", "jacquie et michel")
        for (t in bad) assertTrue(t, KeywordFilter.match(t) != null)
        val ok = listOf(
            "shop ornaments", "Sussex university", "cocktail recipes", "analyse de texte", "météo Paris", "match PSG",
            "cancer des seins", "ornithologie", "",
            // Recherches de muscu : jamais bloquees.
            "david laid physique", "jeff seid", "zyzz", "sam sulek", "chris bumstead classic physique",
            "hardcore workout", "booty workout", "programme pecs", "nude lipstick", "shirtless gym",
        )
        for (t in ok) assertNull(t, KeywordFilter.match(t))
        assertTrue(KeywordFilter.match("nude girls") != null)
    }

    @Test
    fun urlText() {
        assertEquals("pornhub.com", UrlText.hostOf("pornhub.com/video?id=1"))
        assertEquals("m.site.fr", UrlText.hostOf("https://m.site.fr/page"))
        assertEquals("example.com", UrlText.hostOf("http://user@example.com:8080/x"))
        assertNull(UrlText.hostOf("chats mignons"))
        assertNull(UrlText.hostOf("bonjour"))
        assertNull(UrlText.hostOf("192.168.1.1"))
    }

    @Test
    fun ordinaryWordsThatLookLikeBlockedOnesAreAllowed() {
        val ok = listOf(
            // Villes, tailles, artistes.
            "meteo Pornic", "camping Pornichet", "office de tourisme pornic", "tee-shirt XXXL", "veste xxxxl homme",
            "xxxtentacion", "XXXLutz cuisine",
            // Pelage, immobilier, jardin, expressions.
            "chien a poil long", "chat à poil ras", "tapis à poil court", "nue-propriete definition",
            "combat a mains nues", "rosiers racines nues", "croisiere sur la Baïse",
            // Noms propres et modeles de voiture.
            "moby dick resume", "Philip K. Dick", "dick rivers", "ford escort rs", "atoll de Bikini",
            // Mots courants du francais.
            "film fetiche", "mon chiffre fétiche", "nom pour chatte", "ma chatte ne mange plus veterinaire",
            "moto naked 125", "yamaha naked",
        )
        for (t in ok) assertNull(t, KeywordFilter.match(t))
        val bad = listOf(
            "pornic porn", "xxxl xxx", "a poil", "femme a poil", "ma chatte", "naked girls", "dick pic", "escort paris",
            "fetichisme", "nue", "bikini", "moby dick porn",
        )
        for (t in bad) assertTrue(t, KeywordFilter.match(t) != null)
    }

    @Test
    fun wordStillBeingTypedIsRecognized() {
        // Le mot detecte est le dernier, sans espace apres : peut-etre inacheve.
        assertTrue(KeywordFilter.matchIsOnLastWord("anal"))
        assertTrue(KeywordFilter.matchIsOnLastWord("video sex"))
        // Mot termine (espace), mot detecte plus tot dans le texte, ou rien a detecter.
        assertFalse(KeywordFilter.matchIsOnLastWord("anal "))
        assertFalse(KeywordFilter.matchIsOnLastWord("porn video"))
        assertFalse(KeywordFilter.matchIsOnLastWord("analyse"))
    }

    @Test
    fun addressBarKeywordsIgnoreRandomIdentifiers() {
        // Termes de recherche et chemin lisible : detectes.
        assertTrue(KeywordFilter.matchUrl("google.com/search?q=porn+video&oq=porn") != null)
        assertTrue(KeywordFilter.matchUrl("https://www.youtube.com/results?search_query=sexy+girls") != null)
        assertTrue(KeywordFilter.matchUrl("reddit.com/r/nsfw/") != null)
        assertTrue(KeywordFilter.matchUrl("twitter.com/hashtag/OnlyFans?src=hash") != null)
        assertTrue(KeywordFilter.matchUrl("fr.wikipedia.org/wiki/Bikini") != null)
        assertTrue(KeywordFilter.matchUrl("www.lingerie.fr/soldes") != null)
        assertTrue(KeywordFilter.matchUrl("google.com/search?q=p0rn") != null)
        // Identifiants et jetons au hasard : ignores, meme s'ils contiennent "xxx", "nsfw" ou "porn".
        val ok = listOf(
            "youtube.com/watch?v=aXxXb1Qz9kE",
            "m.youtube.com/shorts/xXxAbCdEfGh",
            "google.com/search?q=recette+cocktail&oq=recette&gs_lcrp=EgZjaHJvbWUyBggAEEUYxxxOdIBCDE4nsfwNTZqMGo3qAIAsAIA&sourceid=chrome&ie=UTF-8",
            "google.com/search?q=meteo&sca_esv=5f3xxx9a2c1b&ei=pOrNZ9xXxKq2",
            "example.com/files/3fa85xxx64b1/download",
            "lemonde.fr/culture/article/2026/11/17/moby-dick-le-retour_6234567_3246.html",
            "www.leboncoin.fr/recherche?text=ford+escort",
            "ville-pornic.fr/agenda",
            "amazon.fr/s?k=tee+shirt+xxxl",
        )
        for (u in ok) assertNull(u, KeywordFilter.matchUrl(u))
    }

    @Test
    fun domainKeywordsSpareTownsAndTechnicalHosts() {
        val m = DomainMatcher(emptyList())
        // Pornic et Pornichet (Loire-Atlantique), enseigne XXXLutz.
        for (ok in listOf("pornic.fr", "www.ot-pornic.fr", "pornichet.fr", "meteo-pornichet.com", "www.xxxlutz.de")) {
            assertFalse(ok, m.isBlocked(ok))
        }
        // "xxx" tire au hasard dans un sous-domaine technique : ce n'est pas le nom du site.
        for (ok in listOf("d1xxxabc.cloudfront.net", "rr3---sn-axxxq7.googlevideo.com", "s3-xxx1.amazonaws.com")) {
            assertFalse(ok, m.isBlocked(ok))
        }
        // "xxx" dans le nom du site, ou comme sous-domaine entier : bloque.
        for (bad in listOf("xxxvideos.com", "hotxxx.tv", "sexxxy.co.uk", "freexxx.com.au", "xxx.example.org", "pornichub.com", "bestporn.net")) {
            assertTrue(bad, m.isBlocked(bad))
        }
    }

    @Test
    fun truncatedDnsAnswerIsDetected() {
        val query = Dns.buildQuery(7, "example.com", Dns.TYPE_A)
        val q = Dns.parseQuery(query)!!
        val answer = Dns.noData(query, q)
        assertFalse(Dns.isTruncated(answer))
        // Bit TC (0x02 du 3e octet) : reponse coupee.
        answer[2] = (answer[2].toInt() or 0x02).toByte()
        assertTrue(Dns.isTruncated(answer))
        assertFalse(Dns.isTruncated(ByteArray(3)))
    }
}
