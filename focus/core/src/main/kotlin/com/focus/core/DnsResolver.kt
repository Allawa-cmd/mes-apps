package com.focus.core

/**
 * Decision du filtre DNS, partagee entre le VPN du telephone et les tests :
 *  - domaine bloque (liste Focus) -> "n'existe pas" ;
 *  - Google / YouTube / Bing / DuckDuckGo -> version filtree (CNAME vers SafeSearch / mode restreint),
 *    sans enregistrement HTTPS/SVCB qui permettrait de contourner ;
 *  - le reste -> serveur filtrant (Cloudflare Famille), dont les refus (0.0.0.0) sont signales.
 */
class DnsResolver(
    private val isBlocked: (String) -> Boolean,
    private val forward: (ByteArray) -> ByteArray?,
) {
    /** `blocked` : le domaine, s'il a ete bloque (par Focus ou par le serveur filtrant). */
    class Answer(val response: ByteArray, val blocked: String?)

    /** Null si la requete est invalide ou si aucun serveur n'a repondu (le telephone reessaiera). */
    fun resolve(query: ByteArray): Answer? {
        val q = Dns.parseQuery(query) ?: return null
        val name = q.name
        if (isBlocked(name)) return Answer(Dns.nxdomain(query, q), name)
        val target = SafeSearch.targetFor(name)
        if (target != null) {
            if (q.type != Dns.TYPE_A && q.type != Dns.TYPE_AAAA) return Answer(Dns.noData(query, q), null)
            val up = forward(Dns.buildQuery(q.id, target, q.type, q.qclass)) ?: return Answer(Dns.servFail(query, q), null)
            return Answer(Dns.cnameResponse(query, q, target, up), null)
        }
        val up = forward(query) ?: return null
        return Answer(up, if (Dns.isFilteredAnswer(up)) name else null)
    }
}
