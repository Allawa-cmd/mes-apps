package com.focus.guard.filter

import android.content.Context
import com.focus.core.DomainMatcher
import com.focus.core.KeywordFilter
import com.focus.guard.data.BlockKind
import com.focus.guard.data.Store
import java.util.concurrent.ConcurrentHashMap

/** Filtre de domaines partage par le VPN et la lecture d'ecran. */
object Filters {
    @Volatile
    lateinit var domains: DomainMatcher
        private set

    fun init(ctx: Context) {
        val list = ctx.assets.open("blocklist.txt").bufferedReader().useLines { lines ->
            lines.map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toList()
        }
        domains = DomainMatcher(list)
        refreshCustom()
    }

    fun refreshCustom() {
        domains.setCustom(Store.customDomains)
        KeywordFilter.setCustom(Store.customKeywords)
    }
}

/** Domaines bloques recemment (par Focus ou par le DNS filtrant), pour la page de blocage et les stats. */
object BlockLog {
    private val recent = ConcurrentHashMap<String, Long>()
    private const val COUNT_WINDOW_MS = 5 * 60_000L

    fun record(domain: String) {
        val now = System.currentTimeMillis()
        val d = domain.lowercase().trimEnd('.')
        val prev = recent.put(d, now)
        // Un meme site n'est compte qu'une fois toutes les 5 minutes.
        if (prev == null || now - prev > COUNT_WINDOW_MS) Store.addBlock(BlockKind.SITE)
        if (recent.size > 400) {
            recent.entries.filter { now - it.value > 30 * 60_000L }.forEach { recent.remove(it.key) }
        }
    }

    fun recentlyBlocked(host: String, windowMs: Long = 120_000L): Boolean {
        val now = System.currentTimeMillis()
        var d = host.lowercase().trimEnd('.').removePrefix("www.")
        while (d.contains('.')) {
            val t = recent[d] ?: recent["www.$d"]
            if (t != null && now - t < windowMs) return true
            d = d.substringAfter('.')
        }
        return false
    }

    fun latest(n: Int): List<Pair<String, Long>> =
        recent.entries.sortedByDescending { it.value }.take(n).map { it.key to it.value }
}
