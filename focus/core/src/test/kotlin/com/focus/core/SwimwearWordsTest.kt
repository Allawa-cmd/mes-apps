package com.focus.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SwimwearWordsTest {
    @Test
    fun `recherches et mots-diese de maillots`() {
        for (t in listOf(
            "maillot de bain", "Maillots de bain 2026", "#bikini #fyp", "Recherche · brazilian biquini", "biquíni brasileiro",
            "My favorite bikinis for the summer! #wishlist", "swimsuit try on haul", "bathing suits", "lingerie haul",
            "string de bain", "micro bikini", "Vacay booked? Now you need the bikini",
        )) assertTrue(t, SwimwearWords.matches(t))
    }

    @Test
    fun `textes sans rapport`() {
        for (t in listOf(
            "Pour toi", "leg day #gym #bodybuilding", "David au top de sa forme", "bain de soleil", "strings and things", "stringer gym",
            "", "ok", "mon maillot de foot", "Bikinigate".repeat(40),
        )) assertFalse(t, SwimwearWords.matches(t))
    }

    @Test
    fun `mots-diese`() {
        for (t in listOf("#bikini #fyp", "Trop beau ! #maillotdebain #ete", "#BikiniGirl", "#swimwear2026 haul", "look #lingerie")) {
            assertTrue(t, SwimwearWords.hasTag(t))
        }
        for (t in listOf("maillot de bain", "bikini sans diese", "#gym #bodybuilding", "#maillotdebainhomme", "#mensswimwear", "#bainmoussant")) {
            assertFalse(t, SwimwearWords.hasTag(t))
        }
    }

    @Test
    fun `maillots d'hommes ne comptent pas`() {
        for (t in listOf("maillot de bain homme", "men's swimwear", "bikini pour mec", "swimsuit for men", "maillots de bain garçon")) {
            assertFalse(t, SwimwearWords.matches(t))
        }
    }
}
