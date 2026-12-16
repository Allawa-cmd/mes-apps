package com.focus.core

/**
 * Domaines a rediriger vers la version "contenu filtre" des moteurs (methode officielle par DNS) :
 * Google SafeSearch, YouTube mode restreint (strict), Bing strict, DuckDuckGo safe.
 */
object SafeSearch {
    private val youtube = setOf(
        "www.youtube.com", "m.youtube.com", "youtubei.googleapis.com",
        "youtube.googleapis.com", "www.youtube-nocookie.com",
    )
    private val google = Regex("^(www\\.)?google\\.[a-z]{2,3}(\\.[a-z]{2})?$")

    /** Domaine cible, ou null si `host` n'est pas concerne. */
    fun targetFor(host: String): String? {
        val h = host.lowercase().trimEnd('.')
        return when {
            h in youtube -> "restrict.youtube.com"
            google.matches(h) || h == "images.google.com" -> "forcesafesearch.google.com"
            h == "www.bing.com" || h == "bing.com" -> "strict.bing.com"
            h == "duckduckgo.com" || h == "www.duckduckgo.com" || h == "start.duckduckgo.com" -> "safe.duckduckgo.com"
            else -> null
        }
    }
}
