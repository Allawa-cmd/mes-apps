package com.focus.core

import java.io.ByteArrayOutputStream

/** Premiere question d'une requete DNS. */
class DnsQuestion(
    val id: Int,
    val name: String,
    val type: Int,
    val qclass: Int,
    /** Position juste apres la question (fin de l'en-tete + question). */
    val questionEnd: Int,
)

/** Un enregistrement de la section reponse. */
class DnsRecord(
    val name: String,
    val type: Int,
    val cls: Int,
    val ttl: Long,
    val rdata: ByteArray,
    /** Pour un CNAME : le nom cible decompresse. */
    val target: String?,
)

/** Lecture et construction de messages DNS (RFC 1035), sans dependance Android. */
object Dns {
    const val TYPE_A = 1
    const val TYPE_CNAME = 5
    const val TYPE_AAAA = 28

    const val RCODE_OK = 0
    const val RCODE_SERVFAIL = 2
    const val RCODE_NXDOMAIN = 3

    /** Decode une requete (pas une reponse). Null si le message est invalide. */
    fun parseQuery(msg: ByteArray, len: Int = msg.size): DnsQuestion? {
        if (len < 12) return null
        val flags = u16(msg, 2)
        if ((flags and 0x8000) != 0) return null
        if (u16(msg, 4) < 1) return null
        val (name, end) = readName(msg, 12, len) ?: return null
        if (end + 4 > len) return null
        return DnsQuestion(u16(msg, 0), name, u16(msg, end), u16(msg, end + 2), end + 4)
    }

    /** "Ce domaine n'existe pas" : le site ne s'ouvre pas. */
    fun nxdomain(query: ByteArray, q: DnsQuestion): ByteArray = emptyAnswer(query, q, RCODE_NXDOMAIN)

    /** Reponse vide sans erreur (aucun enregistrement de ce type). */
    fun noData(query: ByteArray, q: DnsQuestion): ByteArray = emptyAnswer(query, q, RCODE_OK)

    fun servFail(query: ByteArray, q: DnsQuestion): ByteArray = emptyAnswer(query, q, RCODE_SERVFAIL)

    private fun emptyAnswer(query: ByteArray, q: DnsQuestion, rcode: Int): ByteArray {
        val out = query.copyOf(q.questionEnd)
        // QR=1, opcode et RD recopies ; RA=1 et code retour.
        out[2] = (0x80 or (query[2].toInt() and 0x79)).toByte()
        out[3] = (0x80 or (rcode and 0x0F)).toByte()
        put16(out, 4, 1)
        put16(out, 6, 0)
        put16(out, 8, 0)
        put16(out, 10, 0)
        return out
    }

    /** Requete simple pour `name` (utilisee pour resoudre les cibles SafeSearch). */
    fun buildQuery(id: Int, name: String, type: Int, qclass: Int = 1): ByteArray {
        val out = ByteArrayOutputStream()
        out.write16(id)
        out.write16(0x0100) // RD
        out.write16(1)
        out.write16(0)
        out.write16(0)
        out.write16(0)
        out.write(nameBytes(name))
        out.write16(type)
        out.write16(qclass)
        return out.toByteArray()
    }

    /**
     * Reponse a `q` qui redirige vers `target` (ex. www.google.com -> forcesafesearch.google.com) :
     * un CNAME puis les A / AAAA / CNAME renvoyes par le serveur pour la cible.
     */
    fun cnameResponse(query: ByteArray, q: DnsQuestion, target: String, upstream: ByteArray): ByteArray {
        val records = parseAnswers(upstream) ?: return servFail(query, q)
        val rcode = upstream[3].toInt() and 0x0F
        val keep = records.filter { it.type == TYPE_A || it.type == TYPE_AAAA || it.type == TYPE_CNAME }
        val out = ByteArrayOutputStream()
        out.write16(q.id)
        out.write(0x80 or (query[2].toInt() and 0x79))
        out.write(0x80 or rcode)
        out.write16(1)
        out.write16(1 + keep.size)
        out.write16(0)
        out.write16(0)
        // Question recopiee telle quelle (meme casse que la requete).
        out.write(query, 12, q.questionEnd - 12)
        // CNAME : nom de la question (pointeur vers l'octet 12) -> cible.
        out.write16(0xC00C)
        out.write16(TYPE_CNAME)
        out.write16(1)
        out.write32(300)
        val t = nameBytes(target)
        out.write16(t.size)
        out.write(t)
        for (r in keep) {
            out.write(nameBytes(r.name))
            out.write16(r.type)
            out.write16(r.cls)
            out.write32(r.ttl)
            val data = if (r.type == TYPE_CNAME) nameBytes(r.target ?: "") else r.rdata
            out.write16(data.size)
            out.write(data)
        }
        return out.toByteArray()
    }

    /** Liste des enregistrements de la section reponse. Null si le message est invalide. */
    fun parseAnswers(msg: ByteArray, len: Int = msg.size): List<DnsRecord>? {
        if (len < 12) return null
        val qd = u16(msg, 4)
        val an = u16(msg, 6)
        var pos = 12
        repeat(qd) {
            val r = readName(msg, pos, len) ?: return null
            pos = r.second + 4
            if (pos > len) return null
        }
        val out = ArrayList<DnsRecord>(an)
        repeat(an) {
            val (name, p) = readName(msg, pos, len) ?: return null
            if (p + 10 > len) return null
            val type = u16(msg, p)
            val cls = u16(msg, p + 2)
            val ttl = u32(msg, p + 4)
            val rdlen = u16(msg, p + 8)
            val start = p + 10
            if (start + rdlen > len) return null
            val target = if (type == TYPE_CNAME) readName(msg, start, len)?.first else null
            out += DnsRecord(name, type, cls, ttl, msg.copyOfRange(start, start + rdlen), target)
            pos = start + rdlen
        }
        return out
    }

    /**
     * Reponse coupee par le serveur (trop longue pour un paquet UDP). Le telephone la redemanderait en TCP,
     * que le filtre ne transporte pas : il faut aller chercher la reponse complete autrement.
     */
    fun isTruncated(resp: ByteArray): Boolean = resp.size >= 12 && (resp[2].toInt() and 0x02) != 0

    /** Vrai si le serveur filtrant (Cloudflare Famille) a bloque le domaine : reponse 0.0.0.0 ou ::. */
    fun isFilteredAnswer(resp: ByteArray): Boolean {
        val records = parseAnswers(resp) ?: return false
        return records.any {
            (it.type == TYPE_A && it.rdata.size == 4 && it.rdata.all { b -> b.toInt() == 0 }) ||
                (it.type == TYPE_AAAA && it.rdata.size == 16 && it.rdata.all { b -> b.toInt() == 0 })
        }
    }

    /** Lit un nom (gere les pointeurs de compression). Renvoie le nom en minuscules et la position apres le nom. */
    fun readName(msg: ByteArray, start: Int, len: Int): Pair<String, Int>? {
        val sb = StringBuilder()
        var pos = start
        var end = -1
        var jumps = 0
        while (true) {
            if (pos >= len) return null
            val l = msg[pos].toInt() and 0xFF
            when {
                l == 0 -> {
                    if (end < 0) end = pos + 1
                    return sb.toString().lowercase() to end
                }
                (l and 0xC0) == 0xC0 -> {
                    if (pos + 1 >= len) return null
                    if (end < 0) end = pos + 2
                    pos = ((l and 0x3F) shl 8) or (msg[pos + 1].toInt() and 0xFF)
                    if (++jumps > 30) return null
                }
                (l and 0xC0) != 0 -> return null
                else -> {
                    if (pos + 1 + l > len) return null
                    if (sb.isNotEmpty()) sb.append('.')
                    for (i in 1..l) sb.append((msg[pos + i].toInt() and 0xFF).toChar())
                    if (sb.length > 255) return null
                    pos += 1 + l
                }
            }
        }
    }

    /** Encode un nom sans compression. */
    fun nameBytes(name: String): ByteArray {
        val out = ByteArrayOutputStream()
        for (label in name.trimEnd('.').split('.')) {
            if (label.isEmpty()) continue
            val b = label.toByteArray(Charsets.US_ASCII)
            val n = minOf(b.size, 63)
            out.write(n)
            out.write(b, 0, n)
        }
        out.write(0)
        return out.toByteArray()
    }
}
