package com.focus.core

import kotlin.math.abs
import kotlin.math.max

/** Lecture d'un pixel (0xRRGGBB) de la capture, fournie par la plateforme (telephone ou banc d'essai PC). */
fun interface PixelSource {
    fun rgb(x: Int, y: Int): Int
}

/**
 * Empreinte d'une zone detectee : sa taille, sa position horizontale et une petite grille de luminosite.
 * Elle reste la meme quand l'image defile verticalement, ce qui permet de reconnaitre une photo deja
 * comptee meme si elle a change de place a l'ecran.
 */
class HitPrint(val cx: Float, val width: Float, val height: Float, val luma: IntArray)

object HitPrints {
    const val GRID = 8
    private const val SUB = 3

    /** Ecart moyen de luminosite en dessous duquel deux zones montrent la meme image (mesure : SeenImagesBenchTest). */
    const val SAME_BELOW = 10f

    /** Null si la zone est trop petite ou hors de la capture. */
    fun of(src: PixelSource, d: Detection, bounds: Box): HitPrint? {
        val b = Box.of(d).intersect(bounds) ?: return null
        if (b.width < 16 || b.height < 16) return null
        val luma = IntArray(GRID * GRID)
        for (gy in 0 until GRID) {
            for (gx in 0 until GRID) {
                var sum = 0
                for (sy in 0 until SUB) {
                    for (sx in 0 until SUB) {
                        val x = (b.left + (gx + (sx + 0.5f) / SUB) * b.width / GRID).toInt().coerceIn(b.left, b.right - 1)
                        val y = (b.top + (gy + (sy + 0.5f) / SUB) * b.height / GRID).toInt().coerceIn(b.top, b.bottom - 1)
                        val p = src.rgb(x, y)
                        sum += (((p shr 16) and 0xFF) * 3 + ((p shr 8) and 0xFF) * 6 + (p and 0xFF)) / 10
                    }
                }
                luma[gy * GRID + gx] = sum / (SUB * SUB)
            }
        }
        return HitPrint((b.left + b.right) / 2f, b.width.toFloat(), b.height.toFloat(), luma)
    }

    fun distance(a: HitPrint, b: HitPrint): Float {
        var s = 0L
        for (i in a.luma.indices) s += abs(a.luma[i] - b.luma[i])
        return s.toFloat() / a.luma.size
    }

    /** Meme image : meme taille, meme colonne de l'ecran (le defilement est vertical), meme contenu. */
    fun same(a: HitPrint, b: HitPrint, screenWidth: Int): Boolean {
        if (abs(a.width - b.width) > 0.25f * max(a.width, b.width)) return false
        if (abs(a.height - b.height) > 0.25f * max(a.height, b.height)) return false
        if (abs(a.cx - b.cx) > 0.08f * screenWidth) return false
        return distance(a, b) < SAME_BELOW
    }
}

/**
 * Images floutees recemment : sert a ne compter qu'UNE fois une meme image, meme si elle a defile
 * (sinon faire defiler lentement une seule photo declencherait la regle "3 detections en 1 minute").
 * A utiliser depuis un seul fil.
 */
class SeenImages(private val windowMs: Long = 60_000, private val capacity: Int = 40) {
    private class Entry(var box: Box, val prints: MutableList<HitPrint>, var seenAt: Long)

    private val entries = ArrayList<Entry>()

    val size: Int get() = entries.size

    fun clear() = entries.clear()

    /**
     * Vrai si cette image n'a pas ete vue depuis `windowMs`.
     * `scrolled` : la page a defile depuis la derniere image floutee. Sans defilement, une detection au
     * meme endroit est la meme chose (video qui continue, menu referme, ecran rallume) ; apres un
     * defilement, seul le contenu compte : une autre photo arrivee au meme endroit est bien nouvelle.
     */
    fun isNew(box: Box, prints: List<HitPrint>, now: Long, screenWidth: Int, scrolled: Boolean): Boolean {
        entries.removeAll { now - it.seenAt > windowMs }
        val known = entries.firstOrNull { e -> prints.any { p -> e.prints.any { HitPrints.same(it, p, screenWidth) } } }
            ?: entries.firstOrNull { e -> e.box.iou(box) > 0.5f && (!scrolled || prints.isEmpty() || e.prints.isEmpty()) }
        if (known != null) {
            known.box = box
            known.seenAt = now
            for (p in prints) {
                if (known.prints.size < 12 && known.prints.none { HitPrints.same(it, p, screenWidth) }) known.prints += p
            }
            return false
        }
        if (entries.size >= capacity) entries.removeAt(0)
        entries += Entry(box, prints.toMutableList(), now)
        return true
    }
}
