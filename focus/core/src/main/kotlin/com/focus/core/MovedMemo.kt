package com.focus.core

import kotlin.math.abs

/**
 * Memoire "memes pixels, ailleurs sur l'ecran -> meme resultat, deplace".
 *
 * Apres un defilement, les vignettes deja analysees sont toujours la, quelques centaines de pixels plus haut ou
 * plus bas : PixelMemo (meme zone, memes pixels) ne les reconnait pas, et l'IA les recalculait toutes. Ici, une zone
 * de meme taille aux memes pixels est reprise ou qu'elle soit, et ses detections sont deplacees d'autant : seules
 * les vignettes vraiment nouvelles passent dans l'IA, et le flou arrive plus vite.
 *
 * Meme entree de l'IA (meme decoupe, memes pixels) = meme sortie : le resultat est exact, pas approche.
 * A utiliser depuis un seul fil.
 */
class MovedMemo(private val capacity: Int = 24, private val tolerance: Int = 4) {
    private class Entry(val box: Box, val signature: IntArray, val value: List<Detection>)

    private val entries = ArrayDeque<Entry>()

    /** Resultats repris d'une zone deplacee (diagnostic). */
    var reused = 0L
        private set

    val size: Int get() = entries.size

    fun clear() = entries.clear()

    /** Detections d'une zone de meme taille et de memes pixels vue ailleurs, deplacees a la place de `box` ; null sinon. */
    fun find(box: Box, signature: IntArray): List<Detection>? {
        for (e in entries) {
            if (e.box == box || e.box.width != box.width || e.box.height != box.height || !same(e.signature, signature)) continue
            reused++
            val dx = (box.left - e.box.left).toFloat()
            val dy = (box.top - e.box.top).toFloat()
            return e.value.map { it.copy(x1 = it.x1 + dx, y1 = it.y1 + dy, x2 = it.x2 + dx, y2 = it.y2 + dy) }
        }
        return null
    }

    /** Garde le resultat de cette zone (il remplace celui de la meme zone, s'il y en avait un). */
    fun put(box: Box, signature: IntArray, value: List<Detection>) {
        entries.removeAll { it.box == box }
        entries.addLast(Entry(box, signature, value))
        while (entries.size > capacity) entries.removeFirst()
    }

    private fun same(a: IntArray, b: IntArray): Boolean {
        if (a.size != b.size) return false
        for (i in a.indices) if (abs(a[i] - b[i]) > tolerance) return false
        return true
    }
}
