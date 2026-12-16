package com.focus.core

/**
 * Flou calcule une fois pour toutes sur la petite image d'un calque (quelques milliers de points), au lieu d'un
 * flou recalcule par la carte graphique a chaque image affichee : pendant un defilement, les flous bougent a
 * chaque image, et ce recalcul ralentissait tout le telephone.
 *
 * Trois passes de moyenne glissante valent un flou gaussien.
 */
object SoftBlur {
    /** Floute sur place les points `px` (ARGB) d'une image `w` x `h`. `radius` : demi-largeur de la moyenne, en points. */
    fun blur(px: IntArray, w: Int, h: Int, radius: Int, passes: Int = 3) {
        if (w <= 0 || h <= 0 || radius <= 0 || px.size < w * h) return
        val tmp = IntArray(w * h)
        repeat(passes) {
            pass(px, tmp, w, h, radius, horizontal = true)
            pass(tmp, px, w, h, radius, horizontal = false)
        }
    }

    private fun pass(src: IntArray, dst: IntArray, w: Int, h: Int, radius: Int, horizontal: Boolean) {
        val lines = if (horizontal) h else w
        val len = if (horizontal) w else h
        val step = if (horizontal) 1 else w
        val window = 2 * radius + 1
        for (line in 0 until lines) {
            val base = if (horizontal) line * w else line
            var a = 0
            var r = 0
            var g = 0
            var b = 0
            // Les bords sont prolonges par leur dernier point (pas de liseré sombre autour du flou).
            for (k in -radius..radius) {
                val p = src[base + k.coerceIn(0, len - 1) * step]
                a += p ushr 24
                r += (p shr 16) and 0xFF
                g += (p shr 8) and 0xFF
                b += p and 0xFF
            }
            for (i in 0 until len) {
                dst[base + i * step] = ((a / window) shl 24) or ((r / window) shl 16) or ((g / window) shl 8) or (b / window)
                val out = src[base + (i - radius).coerceIn(0, len - 1) * step]
                val inn = src[base + (i + radius + 1).coerceIn(0, len - 1) * step]
                a += (inn ushr 24) - (out ushr 24)
                r += ((inn shr 16) and 0xFF) - ((out shr 16) and 0xFF)
                g += ((inn shr 8) and 0xFF) - ((out shr 8) and 0xFF)
                b += (inn and 0xFF) - (out and 0xFF)
            }
        }
    }
}
