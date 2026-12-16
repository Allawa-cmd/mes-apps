package com.focus.core

import java.net.URLDecoder
import java.text.Normalizer

/**
 * Detecte une recherche porno dans un texte tape (francais + anglais).
 * Gere les accents, le "leet" (p0rn, s3xe) et les lettres espacees (p o r n).
 * Les mots courants qui ressemblent a un terme bloque sont laisses tranquilles
 * (Pornic, tee-shirt XXXL, chien a poil long, Moby Dick, nue-propriete...).
 */
object KeywordFilter {
    /** Contenus dans un mot : "pornhub", "xxxvideos"... */
    private val FRAGMENTS = listOf(
        "porn", "xxx", "hentai", "xvideo", "xnxx", "xhamster", "redtube", "youporn", "onlyfans",
        "chaturbate", "stripchat", "bongacams", "livejasmin", "camsoda", "brazzers", "bangbros",
        "rule34", "nsfw", "fansly", "redgifs", "nhentai", "missav", "jacquieetmichel", "dorcel",
        "blowjob", "deepthroat", "cumshot", "creampie", "gangbang", "handjob", "footjob", "bukkake",
        "ahegao", "masturbat", "fellation", "sodomie", "branlette", "levrette", "partouze", "ejacul",
        "camgirl", "sextape", "nudes",
    )

    /**
     * Noms sans rapport qui contiennent un fragment : villes de Pornic et Pornichet (et leurs habitants),
     * tailles XXXL / XXXXL, l'enseigne XXXLutz, le rappeur XXXTentacion. Le nom doit se terminer la :
     * "campingpornic" passe, "pornicom" (un vrai site) reste bloque.
     */
    val SAFE_PARTS = Regex(
        "xxxtentacion|xxxlutz|pornichet(ins?|ines?)?(?![a-z0-9])|pornic(ais|aise|aises)?(?![a-z0-9])|x{3,4}l(arge)?(?![a-z0-9])",
    )

    /** Mots entiers uniquement (pour eviter "Sussex", "cocktail", "analyse"...). */
    private val WORDS = setOf(
        // ("hardcore", "booty", "nude" seuls sont exclus : "hardcore workout", "booty workout", "nude lipstick" ;
        //  "fetiche" aussi : "film fetiche", "chiffre fetiche".)
        "sex", "sexe", "sexy", "naked", "nue", "nues", "nichons", "tits", "titties",
        "boobs", "boobies", "pussy", "chatte", "dick", "cock", "anal", "fesses", "baise",
        "baiseuse", "salope", "salopes", "pute", "putes", "escort", "escorts", "milf", "milfs",
        "lingerie", "bikini", "bikinis", "striptease", "stripteaseuse", "twerk", "twerking",
        "upskirt", "voyeur", "fetish", "fetichisme", "fetichiste", "bdsm", "bondage", "orgasm", "orgasme", "orgy",
        "orgie", "erotic", "erotique", "erotica", "playboy", "threesome",
    )

    /** Expressions de plusieurs mots. */
    private val PHRASES = listOf(
        "a poil", "femme nue", "femmes nues", "fille nue", "filles nues", "seins nus",
        "hot girl", "hot girls", "sexy girl", "nude girl", "nude girls", "nude women", "nude woman",
        "nude pics", "nude photos", "nude video", "nude videos", "only fans", "sans culotte", "sans soutif",
        "jacquie et michel", "jacquie michel",
    )

    /** Expressions courantes qui contiennent un mot de la liste sans etre une recherche porno. */
    private val SAFE_PHRASES = listOf(
        "moby dick", "philip k dick", "dick rivers", "dick annegarn", "dick tracy", "dick cheney", "dick van dyke",
        "dick grayson", "ford escort", "escort cosworth", "escort rs", "escort mk", "escort xr",
        "nue propriete", "nues proprietes", "nue proprietaire", "main nue", "mains nues", "tete nue",
        "racine nue", "racines nues", "terre nue", "verite nue",
        "atoll de bikini", "bikini atoll", "bikini bottom", "bikini kill", "pussy riot",
        "blue tits", "great tits", "coal tits",
        "naked gun", "naked chef", "naked and afraid", "naked eye", "naked mole", "naked juice", "naked truth",
        "un sans culotte", "le sans culotte", "sans culotte parisien", "sans culotte revolution", "sans culotte definition",
    )

    /** "a poil long", "a poil ras"... : pelage d'un animal, tapis, brosse. */
    private val FUR = Regex(
        " a poil (long|longs|court|courts|ras|dur|durs|mi|doux|soyeux|laineux|frise|frises|lisse|lisses|fin|fins|" +
            "epais|raide|raides|souple|souples|boucle|boucles|angora) ",
    )

    /** Un mot de la liste est ignore quand l'un de ces mots l'accompagne : la chatte de la maison, une moto "naked". */
    private val CONTEXT = mapOf(
        "chatte" to setOf(
            "chat", "chats", "chaton", "chatons", "veterinaire", "sterilisation", "steriliser", "sterilisee", "gestante",
            "croquettes", "litiere", "portee", "vermifuge", "vaccin", "siamoise", "persane", "adoption", "adopter",
            "nom", "noms", "race", "ecaille", "miaule",
        ),
        "naked" to setOf(
            "moto", "motos", "motorcycle", "bike", "bikes", "roadster", "yamaha", "honda", "kawasaki", "suzuki",
            "ducati", "ktm", "triumph", "aprilia", "benelli",
        ),
    )

    /** Parametres d'adresse qui portent des mots tapes par l'utilisateur (recherche, hashtag). */
    private val SEARCH_KEYS = setOf(
        "q", "query", "search", "search_query", "searchterm", "search_term", "term", "terms", "text", "keyword",
        "keywords", "kw", "k", "p", "s", "wd", "word", "oq", "as_q", "as_epq", "field-keywords", "_nkw",
        "tag", "tags", "hashtag",
    )

    private val SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://")

    /**
     * Mots et expressions ajoutes par l'utilisateur : ses propres declencheurs (un nom, un hashtag...), que
     * lui seul connait. Mot entier ou expression entiere, jamais un morceau de mot.
     */
    @Volatile
    private var custom: List<String> = emptyList()

    fun setCustom(words: Collection<String>) {
        custom = words.mapNotNull { normalizeCustom(it) }.distinct()
    }

    /** Forme sous laquelle un mot perso est garde et compare ; null s'il est trop court (moins de 3 lettres). */
    fun normalizeCustom(raw: String): String? = normalize(raw).takeIf { it.length >= 3 }

    /** Renvoie le terme detecte, ou null. */
    fun match(text: String?): String? {
        if (text.isNullOrBlank()) return null
        // La Baise (avec un trema) est une riviere de Gascogne.
        val norm = normalize(text.lowercase().replace("ba\u00EFse", "baize"))
        if (norm.isEmpty()) return null
        val words = norm.split(' ')
        val tokens = collapseSingleLetters(words)
        for (t in tokens) fragmentIn(t)?.let { return it }
        // "x-videos" -> "xvideos" : les lettres isolees sont collees au mot suivant.
        for (t in prefixSingleLetters(words)) fragmentIn(t)?.let { return it }
        var padded = " ${tokens.joinToString(" ")} "
        // Les mots perso passent avant les exceptions : l'utilisateur les a choisis.
        custom.firstOrNull { padded.contains(" $it ") }?.let { return it }
        for (s in SAFE_PHRASES) padded = padded.replace(" $s ", "  ")
        padded = FUR.replace(padded, "  ")
        val rest = padded.split(' ').filter { it.isNotEmpty() }
        val all = tokens.toSet()
        for (t in rest) {
            if (t in WORDS && CONTEXT[t]?.any { it in all } != true) return t
        }
        return PHRASES.firstOrNull { padded.contains(" $it ") }
    }

    /**
     * Meme chose pour le texte d'une barre d'adresse qui contient une adresse complete.
     * On ne regarde que ce qui est lisible : le nom du site, les mots du chemin et les termes de recherche.
     * Les identifiants au hasard (videos YouTube, jetons de suivi de Google...) ne sont pas lus : sur une
     * longue adresse, ils finissent par contenir "xxx" par pur hasard.
     */
    fun matchUrl(text: String?): String? {
        if (text.isNullOrBlank()) return null
        val s = SCHEME.replaceFirst(text.trim(), "")
        val cut = s.indexOfFirst { it == '/' || it == '?' || it == '#' }
        val host = (if (cut < 0) s else s.substring(0, cut)).substringAfterLast('@').substringBefore(':')
        val rest = if (cut < 0) "" else s.substring(cut)
        // Nom du site, sans son extension.
        match(host.split('.').dropLast(1).joinToString(" "))?.let { return it }
        val path = rest.substringBefore('?').substringBefore('#')
        for (segment in path.split('/')) {
            if (segment.isEmpty()) continue
            val words = readable(decode(segment)) ?: continue
            match(words)?.let { return it }
        }
        val query = rest.substringAfter('?', "").substringBefore('#')
        val fragment = rest.substringAfter('#', "")
        for (pair in query.split('&') + fragment.split('&')) {
            if (!pair.contains('=')) continue
            if (pair.substringBefore('=').lowercase() !in SEARCH_KEYS) continue
            match(decode(pair.substringAfter('=')))?.let { return it }
        }
        return null
    }

    /**
     * Le terme detecte tient au dernier mot du texte, peut-etre encore en cours de frappe
     * ("anal" avant "analyse", "sex" avant "sexologue") : on peut attendre un peu avant de bloquer.
     */
    fun matchIsOnLastWord(text: String): Boolean {
        if (text.isEmpty() || text.last().isWhitespace()) return false
        if (match(text) == null) return false
        val cut = text.indexOfLast { it.isWhitespace() }
        return match(if (cut < 0) "" else text.substring(0, cut)) == null
    }

    private fun fragmentIn(token: String): String? {
        val t = SAFE_PARTS.replace(token, " ")
        return FRAGMENTS.firstOrNull { t.contains(it) }
    }

    private fun decode(s: String): String = try {
        URLDecoder.decode(s, "UTF-8")
    } catch (_: Exception) {
        s
    }

    /** Mots lisibles d'un morceau d'adresse ; les identifiants au hasard ("dQw4w9WgXcQ", "3fa85f64") sont ecartes. */
    private fun readable(s: String): String? {
        val out = StringBuilder()
        val run = StringBuilder()
        fun flush() {
            if (run.isNotEmpty()) {
                if (!looksRandom(run)) out.append(run).append(' ')
                run.clear()
            }
        }
        for (c in s) if (c.isLetterOrDigit()) run.append(c) else flush()
        flush()
        return out.toString().trim().ifEmpty { null }
    }

    /**
     * Lettres et chiffres entremeles ("a1b2c3") ou majuscules semees au hasard ("AbCdEfGhIjK").
     * Un nom compose ("OnlyFans", "PornIsCheating") reste lisible : ses morceaux sont longs.
     */
    private fun looksRandom(t: CharSequence): Boolean {
        if (t.length < 6) return false
        var switches = 0
        var ups = 0
        for (i in 1 until t.length) {
            val c = t[i]
            val p = t[i - 1]
            if (c.isDigit() != p.isDigit()) switches++
            if (c.isUpperCase() && p.isLowerCase()) ups++
        }
        return switches >= 2 || (ups >= 2 && t.length < 3.5f * (ups + 1))
    }

    private fun prefixSingleLetters(words: List<String>): List<String> {
        val out = ArrayList<String>(words.size)
        val run = StringBuilder()
        for (w in words) {
            if (w.length == 1) {
                run.append(w)
            } else if (w.isNotEmpty()) {
                out += run.toString() + w
                run.clear()
            }
        }
        if (run.isNotEmpty()) out += run.toString()
        return out
    }

    // (Compilees une seule fois : normalize tourne a chaque lettre tapee.)
    private val MARKS = Regex("\\p{Mn}+")
    private val SPACES = Regex("\\s+")

    /** Minuscules, sans accents, leet remplace, separateurs -> espaces. */
    fun normalize(text: String): String {
        val noAccents = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD)
            .replace(MARKS, "")
        val sb = StringBuilder(noAccents.length)
        for (c in noAccents) {
            sb.append(
                when (c) {
                    '0' -> 'o'
                    '1' -> 'i'
                    '3' -> 'e'
                    '4' -> 'a'
                    '5' -> 's'
                    '7' -> 't'
                    '@' -> 'a'
                    '$' -> 's'
                    else -> if (c in 'a'..'z' || c in '0'..'9') c else ' '
                },
            )
        }
        return sb.toString().trim().replace(SPACES, " ")
    }

    /** "p o r n video" -> ["porn", "video"]. */
    private fun collapseSingleLetters(words: List<String>): List<String> {
        val out = ArrayList<String>(words.size)
        val run = StringBuilder()
        for (w in words) {
            if (w.length == 1) {
                run.append(w)
            } else {
                if (run.isNotEmpty()) {
                    out += run.toString()
                    run.clear()
                }
                if (w.isNotEmpty()) out += w
            }
        }
        if (run.isNotEmpty()) out += run.toString()
        return out
    }
}
