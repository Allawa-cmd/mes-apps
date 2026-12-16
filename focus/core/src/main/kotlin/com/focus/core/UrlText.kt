package com.focus.core

/** Extraction du domaine depuis le texte d'une barre d'adresse. */
object UrlText {
    private val hostRegex =
        Regex("^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$")

    /** "pornhub.com/x", "https://m.site.fr/page" -> domaine ; une recherche ("chats mignons") -> null. */
    fun hostOf(text: String?): String? {
        if (text.isNullOrBlank()) return null
        var s = text.trim().lowercase()
        if (s.any { it.isWhitespace() }) return null
        s = s.substringAfter("://", s)
        s = s.substringBefore('/').substringBefore('?').substringBefore('#')
        s = s.substringAfterLast('@')
        if (s.count { it == ':' } == 1) s = s.substringBefore(':')
        s = s.trimEnd('.')
        // Un nom de domaine ne depasse pas 253 caracteres : au-dela (texte colle dans un champ), ce n'en est pas un.
        if (s.length > 253) return null
        val tld = s.substringAfterLast('.', "")
        if (tld.length < 2 || tld.all { it.isDigit() }) return null
        return if (hostRegex.matches(s)) s else null
    }
}
