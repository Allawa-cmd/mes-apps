package com.focus.core

/**
 * Decide si un domaine est bloque : liste integree, liste perso, extensions adultes
 * (.xxx, .porn...), fragments evidents dans le nom, et proxys de traduction
 * (www-site-com.translate.goog) souvent utilises pour contourner.
 */
class DomainMatcher(builtIn: Collection<String>) {
    private val builtIn: Set<String> = builtIn.mapNotNull { normalize(it) }.toHashSet()

    @Volatile
    private var custom: Set<String> = emptySet()

    val builtInSize: Int get() = builtIn.size

    fun setCustom(domains: Collection<String>) {
        custom = domains.mapNotNull { normalize(it) }.toHashSet()
    }

    fun isBlocked(host: String): Boolean {
        val h = normalize(host) ?: return false
        if (matches(h)) return true
        val decoded = decodeTranslateProxy(h) ?: return false
        return matches(decoded)
    }

    private fun matches(h: String): Boolean {
        if (h.substringAfterLast('.') in ADULT_TLDS) return true
        if (hasKeyword(h)) return true
        var d = h
        while (true) {
            if (d in builtIn || d in custom) return true
            val i = d.indexOf('.')
            if (i < 0 || i == d.length - 1) return false
            d = d.substring(i + 1)
        }
    }

    companion object {
        val ADULT_TLDS = setOf("xxx", "porn", "sex", "adult")

        /** Fragments qui n'apparaissent pratiquement que dans des noms de sites porno. */
        val HOST_KEYWORDS = listOf(
            "porn", "xvideo", "xnxx", "xhamster", "hentai", "redtube", "youporn", "brazzers",
            "onlyfans", "chaturbate", "stripchat", "bongacams", "livejasmin", "rule34", "nsfw",
        )

        /** Avant l'extension d'un pays, ces mots font partie de l'extension : site.co.uk, site.com.au, site.gouv.fr. */
        private val SECOND_LEVEL = setOf("co", "com", "net", "org", "gov", "gouv", "ac", "edu", "or", "ne", "go", "asso")

        private fun hasKeyword(h: String): Boolean {
            // Noms sans rapport qui contiennent un fragment : Pornic, Pornichet, XXXLutz (voir KeywordFilter).
            val name = KeywordFilter.SAFE_PARTS.replace(h, "-")
            if (HOST_KEYWORDS.any { name.contains(it) }) return true
            // "xxx" : seulement dans le nom du site lui-meme. Les sous-domaines techniques tires au hasard
            // (d1xxxabc.cloudfront.net, rr3---sn-axxxq.googlevideo.com) le contiennent parfois par pur hasard.
            val labels = name.split('.')
            if (labels.any { it == "xxx" }) return true
            val n = labels.size
            if (n < 2) return false
            val site = if (n >= 3 && labels[n - 1].length == 2 && labels[n - 2] in SECOND_LEVEL) labels[n - 3] else labels[n - 2]
            return site.contains("xxx")
        }

        /** "https://www.Site.com/page" -> "site.com". Null si ce n'est pas un domaine. */
        fun normalize(raw: String): String? {
            var s = raw.trim().lowercase()
            if (s.isEmpty() || s.startsWith("#")) return null
            s = s.substringAfter("://", s)
            s = s.substringBefore('/').substringBefore('?').substringBefore('#')
            if (s.count { it == ':' } == 1) s = s.substringBefore(':')
            s = s.trimEnd('.').removePrefix("*.").removePrefix(".").removePrefix("www.")
            // (253 caracteres au plus pour un nom de domaine ; "a..b" n'en est pas un.)
            if (s.isEmpty() || s.length > 253 || s.contains("..")) return null
            if (!s.all { it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '-' || it == '_' }) return null
            return s
        }

        /** www-pornhub-com.translate.goog -> www.pornhub.com */
        fun decodeTranslateProxy(h: String): String? {
            val suffix = ".translate.goog"
            if (!h.endsWith(suffix)) return null
            val label = h.removeSuffix(suffix).substringAfterLast('.')
            if (label.isEmpty()) return null
            return label.replace("--", "\u0000").replace('-', '.').replace('\u0000', '-')
        }
    }
}
