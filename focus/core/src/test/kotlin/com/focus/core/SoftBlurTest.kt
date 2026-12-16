package com.focus.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SoftBlurTest {
    private fun red(p: Int) = (p shr 16) and 0xFF

    @Test
    fun `une image unie reste unie`() {
        val px = IntArray(20 * 30) { 0xFF336699.toInt() }
        SoftBlur.blur(px, 20, 30, radius = 4)
        assertTrue(px.all { it == 0xFF336699.toInt() })
    }

    @Test
    fun `un bord net devient un degrade`() {
        val w = 40
        val h = 10
        // Moitie gauche noire, moitie droite blanche.
        val px = IntArray(w * h) { if (it % w < w / 2) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
        SoftBlur.blur(px, w, h, radius = 4)
        val row = (0 until w).map { red(px[5 * w + it]) }
        // Toujours noir tout a gauche, blanc tout a droite, et croissant entre les deux.
        assertEquals(0, row.first())
        assertEquals(255, row.last())
        assertTrue(row.zipWithNext().all { (a, b) -> b >= a })
        // Le bord n'est plus net : plus de 10 points de degrade.
        assertTrue(row.count { it in 10..245 } > 10)
        // Opaque partout.
        assertTrue(px.all { (it ushr 24) == 0xFF })
    }

    @Test
    fun `tailles limites`() {
        val one = intArrayOf(0xFF102030.toInt())
        SoftBlur.blur(one, 1, 1, radius = 4)
        assertEquals(0xFF102030.toInt(), one[0])
        val line = IntArray(7) { 0xFF000000.toInt() or (it * 30) }
        SoftBlur.blur(line, 7, 1, radius = 2)
        SoftBlur.blur(line, 1, 7, radius = 2)
        assertTrue(line.all { (it ushr 24) == 0xFF })
    }
}
