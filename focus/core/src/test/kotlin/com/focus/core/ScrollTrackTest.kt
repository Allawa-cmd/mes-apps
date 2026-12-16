package com.focus.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrollTrackTest {
    private val list = Box(0, 240, 1080, 2298)
    private val thumb = Box(11, 485, 535, 1323)

    /** Les pas d'un vrai defilement de la grille de TikTok (S23+, 19 nov. 2026) : 1082 px en tout. */
    private val swipe = listOf(206, 182, 251, 129, 130, 67, 44, 27, 20, 14, 8, 4)

    private fun play(track: ScrollTrack, from: Long = 1000L): Long {
        var t = from
        for (dy in swipe) {
            track.add(t, 0, dy, list)
            t += 105
        }
        return t - 105
    }

    @Test
    fun `le flou monte d'autant que la page a defile`() {
        val track = ScrollTrack()
        val end = play(track)
        val s = track.moved(thumb, since = 900L)
        assertEquals(0, s.dx)
        assertEquals(-swipe.sum(), s.dy)
        assertEquals(list, s.area)
        // Meme chose une fois le defilement fini, avec l'heure d'affichage.
        assertEquals(-swipe.sum(), track.moved(thumb, 900L, now = end + 1000).dy)
    }

    @Test
    fun `une capture prise pendant le defilement ne compte que la suite`() {
        val track = ScrollTrack()
        play(track)
        // Capture juste apres le 3e pas (1210) : il reste les pas 4 a 12.
        assertEquals(-swipe.drop(3).sum(), track.moved(thumb, since = 1211L).dy)
        // Capture au milieu du 4e pas (entre 1210 et 1315) : la moitie de ce pas compte.
        val mid = track.moved(thumb, since = 1263L).dy
        assertTrue("$mid", mid < -swipe.drop(4).sum() && mid > -swipe.drop(3).sum())
        // Capture apres la fin : rien.
        assertTrue(track.moved(thumb, since = 5000L).isZero)
    }

    @Test
    fun `entre deux pas la position est prolongee`() {
        val track = ScrollTrack()
        track.add(1000L, 0, 200, list)
        track.add(1100L, 0, 200, list)
        val exact = track.moved(thumb, 900L).dy
        assertEquals(-400, exact)
        val ahead = track.moved(thumb, 900L, now = 1150L).dy
        // 50 ms plus tard, a 200 px par 100 ms : environ 100 px de plus (un peu moins, la page ralentit).
        assertTrue("$ahead", ahead < -460 && ahead > -500)
        // Pas de nouveau pas : le defilement est fini, on revient au chemin annonce.
        assertEquals(-400, track.moved(thumb, 900L, now = 1100L + ScrollTrack.COAST_MS).dy)
        assertTrue(track.active(1150L))
        assertFalse(track.active(1100L + ScrollTrack.COAST_MS))
    }

    @Test
    fun `une autre liste de la page ne deplace pas l'image`() {
        val track = ScrollTrack()
        val tabs = Box(0, 100, 1080, 240)
        track.add(1000L, 300, 0, tabs)
        assertTrue(track.moved(thumb, 900L).isZero)
        assertNull(track.moved(thumb, 900L).area)
        // Liste inconnue : tout l'ecran est concerne.
        track.add(1100L, 0, 50, null)
        assertEquals(-50, track.moved(thumb, 900L).dy)
    }

    @Test
    fun `aller et retour d'une video TikTok`() {
        val track = ScrollTrack()
        val page = Box(0, 0, 1080, 2160)
        var t = 1000L
        // Demi-glissement puis retour (S23+) : la somme est nulle.
        for (dy in listOf(77, 80, 78, 73, 78, -373, -13)) {
            track.add(t, 0, dy, page)
            t += 105
        }
        assertTrue(track.moved(page, 900L).isZero)
        // Video suivante : exactement une page.
        for (dy in listOf(551, 1437, 172)) {
            track.add(t, 0, dy, page)
            t += 120
        }
        assertEquals(-2160, track.moved(page, 900L).dy)
    }

    @Test
    fun `les vieux pas sont oublies`() {
        val track = ScrollTrack(keepMs = 1000L)
        track.add(1000L, 0, 100, list)
        track.add(5000L, 0, 30, list)
        assertEquals(-30, track.moved(thumb, 0L).dy)
        track.clear()
        assertTrue(track.moved(thumb, 0L).isZero)
    }
}
