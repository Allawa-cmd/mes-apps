package com.focus.core

import kotlin.math.abs

/**
 * Memoire "meme zone, memes pixels -> meme resultat", d'une analyse d'ecran a la suivante.
 *
 * Sur un ecran dont une partie seulement change (video en haut et commentaires dessous, curseur qui
 * clignote, barre de progression), l'IA ne recalcule que les zones qui ont vraiment change : c'est
 * le plus gros gain de batterie de l'analyse d'ecran.
 *
 * La signature d'une zone (quelques centaines de points) doit etre presque identique a celle du
 * dernier VRAI calcul. La reference n'est jamais remplacee par une image seulement "proche" : une
 * image qui apparait tout doucement finit donc toujours par etre recalculee.
 * A utiliser depuis un seul fil.
 */
class PixelMemo<T>(private val capacity: Int = 32, private val tolerance: Int = 4) {
    private class Entry<T>(val signature: IntArray, val value: T)

    private val entries = object : LinkedHashMap<Box, Entry<T>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Box, Entry<T>>?) = size > capacity
    }

    /** Resultats repris tels quels / vraiment calcules (diagnostic). */
    var reused = 0L
        private set
    var computed = 0L
        private set

    val size: Int get() = entries.size

    /** A appeler quand les coordonnees ne veulent plus dire la meme chose (autre fenetre, autre taille de capture). */
    fun clear() = entries.clear()

    fun get(box: Box, signature: IntArray, compute: () -> T): T {
        val known = entries[box]
        if (known != null && same(known.signature, signature)) {
            reused++
            return known.value
        }
        computed++
        val value = compute()
        entries[box] = Entry(signature, value)
        return value
    }

    private fun same(a: IntArray, b: IntArray): Boolean {
        if (a.size != b.size) return false
        for (i in a.indices) if (abs(a[i] - b[i]) > tolerance) return false
        return true
    }
}
