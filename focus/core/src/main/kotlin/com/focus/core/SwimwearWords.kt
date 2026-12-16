package com.focus.core

import java.text.Normalizer

/**
 * Mots qui disent qu'une page parle de maillots de bain ou de lingerie : la recherche tapee ("maillot de bain"),
 * un mot-diese (#bikini), le titre d'une video. Sur une telle page, les regles passent en "page de maillots"
 * (voir NsfwRules.swimwearPage) : un corps sans visage sur y est juge comme celui d'une femme.
 *
 * Un texte qui parle d'hommes ("maillot de bain homme") ne compte pas : la page montre alors surtout des hommes en
 * short ou en slip de bain, qu'il ne faut jamais flouter.
 */
object SwimwearWords {
    private val WORDS = Regex(
        "(?<![a-z])(bikinis?|biquinis?|monokinis?|microkinis?|trikinis?|maillots? de bain|swimsuits?|swimwear|" +
            "bathing ?suits?|lingerie|tangas?|thongs?|string)(?![a-z])",
    )
    private val MEN = Regex("(?<![a-z])(hommes?|men|mens|man|mec|mecs|garcons?|boys?|masculins?|male|males)(?![a-z])")
    private val MARKS = Regex("\\p{M}+")

    /** Mot-diese colle (#bikinigirl, #maillotdebain2026) ; pas ceux qui parlent d'hommes (#maillotdebainhomme). */
    private val TAGS = Regex("#[a-z0-9_]*(bikini|biquini|monokini|microkini|trikini|maillotdebain|maillotsdebain|swimsuit|swimwear|bathingsuit|lingerie)[a-z0-9_]*")
    private val MEN_TAG = Regex("^#mens|homme|garcon|boy|formen")

    private fun plain(text: CharSequence) =
        MARKS.replace(Normalizer.normalize(text, Normalizer.Form.NFD), "").lowercase().replace('\'', ' ').replace('’', ' ')

    /**
     * Ce texte parle de maillots de bain ou de lingerie (et pas d'hommes). A n'utiliser que pour une recherche tapee
     * (champ de recherche, barre d'adresse) : dans un texte quelconque de la page, le mot seul ne prouve rien (la liste
     * des recherches passees de TikTok affiche "maillot de bain" pendant qu'on tape "sam sulek").
     */
    fun matches(text: CharSequence?): Boolean {
        if (text == null || text.length < 5 || text.length > 300) return false
        val t = plain(text)
        return WORDS.containsMatchIn(t) && !MEN.containsMatchIn(t)
    }

    /** Ce texte (titre d'une video, legende) porte un mot-diese de maillots de bain : #bikini, #maillotdebain... */
    fun hasTag(text: CharSequence?): Boolean {
        if (text == null || text.length < 6 || text.length > 600 || !text.contains('#')) return false
        return TAGS.findAll(plain(text)).any { !MEN_TAG.containsMatchIn(it.value) }
    }
}
