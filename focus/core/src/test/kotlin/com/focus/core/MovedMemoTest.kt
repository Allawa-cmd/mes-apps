package com.focus.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class MovedMemoTest {
    private fun sig(seed: Int) = IntArray(24 * 24 * 3) { (it * 7 + seed * 31) % 256 }
    private val hit = Detection(NudeLabels.FEMALE_BREAST_COVERED, 0.8f, 100f, 600f, 300f, 800f)

    @Test
    fun `une vignette qui a defile est reprise, detections deplacees`() {
        val memo = MovedMemo()
        val before = Box(11, 485, 535, 1323)
        memo.put(before, sig(1), listOf(hit))
        // La page a defile de 300 px vers le haut : meme vignette, memes pixels.
        val after = Box(11, 185, 535, 1023)
        val found = memo.find(after, sig(1))
        assertNotNull(found)
        assertEquals(1, found!!.size)
        assertEquals(100f, found[0].x1, 0f)
        assertEquals(300f, found[0].y1, 0f)
        assertEquals(500f, found[0].y2, 0f)
        assertEquals(0.8f, found[0].score, 0f)
        assertEquals(1L, memo.reused)
    }

    @Test
    fun `autres pixels ou autre taille, rien n'est repris`() {
        val memo = MovedMemo()
        memo.put(Box(11, 485, 535, 1323), sig(1), listOf(hit))
        // Autre image a la place.
        assertNull(memo.find(Box(11, 185, 535, 1023), sig(2)))
        // Vignette coupee par le bord de la liste (moins haute) : ce n'est plus la meme entree pour l'IA.
        assertNull(memo.find(Box(11, 240, 535, 700), sig(1)))
        // Meme zone exactement : c'est l'affaire de PixelMemo.
        assertNull(memo.find(Box(11, 485, 535, 1323), sig(1)))
        // Presque les memes pixels (bruit d'une image a l'autre) : repris.
        val noisy = sig(1).also { it[5] += 3 }
        assertNotNull(memo.find(Box(546, 485, 1070, 1323), noisy))
    }

    @Test
    fun `la memoire est bornee et clear la vide`() {
        val memo = MovedMemo(capacity = 3)
        for (i in 0 until 5) memo.put(Box(0, i * 100, 50, i * 100 + 80), sig(i), emptyList())
        assertEquals(3, memo.size)
        assertNull(memo.find(Box(200, 0, 250, 80), sig(0)))
        assertNotNull(memo.find(Box(200, 0, 250, 80), sig(4)))
        memo.clear()
        assertEquals(0, memo.size)
    }
}
