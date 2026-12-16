package com.focus.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Memoire des zones deja analysees (batterie) et reconnaissance d'une image deja comptee. */
class MemoryTest {

    // ---------- PixelMemo ----------

    @Test
    fun sameZoneWithSamePixelsIsNotComputedAgain() {
        val memo = PixelMemo<String>()
        val zone = Box(0, 0, 100, 100)
        var calls = 0
        fun get(sig: IntArray) = memo.get(zone, sig) { calls++; "resultat $calls" }

        assertEquals("resultat 1", get(intArrayOf(10, 20, 30)))
        // Memes pixels (a 4 pres : rendu legerement different d'une capture a l'autre) : resultat repris.
        assertEquals("resultat 1", get(intArrayOf(10, 20, 30)))
        assertEquals("resultat 1", get(intArrayOf(12, 18, 33)))
        assertEquals(1, calls)
        assertEquals(2L, memo.reused)
        // Un seul point qui change vraiment : recalcul.
        assertEquals("resultat 2", get(intArrayOf(10, 20, 60)))
        assertEquals(2, calls)
        // Autre zone, memes pixels : rien a voir, calcul.
        memo.get(Box(0, 0, 50, 50), intArrayOf(10, 20, 60)) { calls++; "autre" }
        assertEquals(3, calls)
    }

    @Test
    fun slowlyChangingZoneIsEventuallyComputedAgain() {
        // Une image qui apparait tout doucement (3 niveaux par capture) : chaque capture ressemble a la precedente,
        // mais la reference reste le dernier vrai calcul, donc le changement finit par etre vu.
        val memo = PixelMemo<Int>()
        val zone = Box(0, 0, 10, 10)
        var calls = 0
        for (step in 0..10) memo.get(zone, intArrayOf(100 + 3 * step)) { ++calls }
        assertTrue("recalculs : $calls", calls >= 5)
    }

    @Test
    fun memoForgetsOldestZonesAndCanBeCleared() {
        val memo = PixelMemo<Int>(capacity = 2)
        var calls = 0
        val sig = intArrayOf(1)
        memo.get(Box(0, 0, 1, 1), sig) { ++calls }
        memo.get(Box(0, 0, 2, 2), sig) { ++calls }
        memo.get(Box(0, 0, 3, 3), sig) { ++calls }
        assertEquals(2, memo.size)
        // La premiere zone a ete oubliee.
        memo.get(Box(0, 0, 1, 1), sig) { ++calls }
        assertEquals(4, calls)
        memo.clear()
        assertEquals(0, memo.size)
        // Un resultat null se garde comme un autre (visage que le modele ne sait pas classer).
        val nullable = PixelMemo<Float?>()
        var asked = 0
        repeat(2) { assertNull(nullable.get(Box(0, 0, 1, 1), sig) { asked++; null }) }
        assertEquals(1, asked)
    }

    // ---------- Empreintes d'images ----------

    /** Image de test : un degrade propre a chaque "photo", pose a la hauteur `top` d'un ecran de 400 x 800. */
    private fun screen(photo: Int, top: Int) = PixelSource { x, y ->
        val v = if (y in top until top + 300) ((x * (3 + photo) + (y - top) * (5 + 2 * photo)) % 256) else 240
        (v shl 16) or (v shl 8) or v
    }

    private fun printAt(photo: Int, top: Int): HitPrint {
        val d = Detection(NudeLabels.FEMALE_BREAST_COVERED, 0.8f, 120f, top + 60f, 280f, top + 180f)
        return assertNotNullAnd(HitPrints.of(screen(photo, top), d, Box(0, 0, 400, 800)))
    }

    private fun <T> assertNotNullAnd(v: T?): T {
        assertNotNull(v)
        return v!!
    }

    @Test
    fun sameImageIsRecognizedAfterScrolling() {
        // La meme photo, 250 pixels plus haut apres un defilement : meme empreinte.
        assertTrue(HitPrints.same(printAt(1, 400), printAt(1, 150), 400))
        // Une autre photo au meme endroit : empreinte differente.
        assertFalse(HitPrints.same(printAt(1, 400), printAt(2, 400), 400))
        // Zone trop petite ou hors de l'ecran : pas d'empreinte.
        assertNull(HitPrints.of(screen(1, 0), Detection(0, 0.9f, 10f, 10f, 20f, 20f), Box(0, 0, 400, 800)))
        assertNull(HitPrints.of(screen(1, 0), Detection(0, 0.9f, 900f, 10f, 990f, 90f), Box(0, 0, 400, 800)))
    }

    @Test
    fun scrolledImageIsCountedOnce() {
        val seen = SeenImages()
        fun box(top: Int) = Box(0, top, 400, top + 300)
        // Une photo apparait en bas, puis defile jusqu'en haut en plusieurs fois.
        assertTrue(seen.isNew(box(450), listOf(printAt(1, 450)), now = 0, screenWidth = 400, scrolled = true))
        assertFalse(seen.isNew(box(250), listOf(printAt(1, 250)), now = 5_000, screenWidth = 400, scrolled = true))
        assertFalse(seen.isNew(box(20), listOf(printAt(1, 20)), now = 10_000, screenWidth = 400, scrolled = true))
        // Une autre photo arrive exactement a la place de la premiere apres un defilement : elle compte.
        assertTrue(seen.isNew(box(20), listOf(printAt(2, 20)), now = 15_000, screenWidth = 400, scrolled = true))
        assertEquals(2, seen.size)
    }

    @Test
    fun samePlaceWithoutScrollingIsTheSameThing() {
        val seen = SeenImages()
        val box = Box(0, 100, 400, 400)
        assertTrue(seen.isNew(box, listOf(printAt(1, 100)), now = 0, screenWidth = 400, scrolled = false))
        // Video : l'image change au meme endroit sans que rien ne defile. Ce n'est pas une nouvelle image.
        assertFalse(seen.isNew(box, listOf(printAt(2, 100)), now = 1_000, screenWidth = 400, scrolled = false))
        // Sans empreinte (zone trop petite), on se fie a l'endroit.
        assertFalse(seen.isNew(box, emptyList(), now = 2_000, screenWidth = 400, scrolled = true))
        // Une minute plus tard, tout est oublie.
        assertTrue(seen.isNew(box, listOf(printAt(1, 100)), now = 70_000, screenWidth = 400, scrolled = false))
    }
}
