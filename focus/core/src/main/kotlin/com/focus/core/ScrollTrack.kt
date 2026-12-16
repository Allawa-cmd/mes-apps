package com.focus.core

import kotlin.math.min
import kotlin.math.roundToInt

/** Deplacement d'une zone de l'ecran, et la zone qui defile (hors d'elle, le contenu n'est plus visible). */
class Shift(val dx: Int, val dy: Int, val area: Box?) {
    val isZero: Boolean get() = dx == 0 && dy == 0
}

/**
 * Suit le defilement d'une page a partir des pas que l'appli annonce ("j'ai defile de tant de pixels"), pour
 * que les flous restent sur leur image pendant qu'elle bouge, au lieu de couvrir tout l'ecran le temps d'une
 * nouvelle analyse.
 *
 * Une appli annonce son defilement environ dix fois par seconde : chaque pas porte le chemin fait depuis le
 * precedent. Entre deux pas, la position est prolongee a la vitesse du dernier (sinon le flou avancerait par
 * a-coups, en retard sur l'image).
 *
 * Utilisable depuis plusieurs fils.
 */
class ScrollTrack(private val keepMs: Long = 5000L) {
    companion object {
        /** Ecart habituel entre deux pas annonces par une appli (Android les regroupe par 100 ms). */
        const val STEP_MS = 100L
        private const val MIN_SPAN_MS = 16L

        /** Sans nouveau pas apres ce delai, le defilement est fini : la position n'est plus prolongee. */
        const val COAST_MS = 170L

        /** Un defilement ralentit presque toujours : on prolonge un peu moins vite que le dernier pas. */
        private const val COAST_SPEED = 0.8f
    }

    /** `dx`, `dy` : chemin fait par la page pendant les `span` ms avant `at` (le contenu, lui, part a l'oppose). */
    private class Step(val at: Long, val span: Long, val dx: Int, val dy: Int, val area: Box?)

    private val steps = ArrayDeque<Step>()

    /** Nouveau pas de defilement. `area` : la liste qui defile (null : inconnue, tout l'ecran est concerne). */
    @Synchronized
    fun add(at: Long, dx: Int, dy: Int, area: Box?) {
        if (dx == 0 && dy == 0) return
        val prev = steps.lastOrNull { it.area == area }
        val span = if (prev == null) STEP_MS else (at - prev.at).coerceIn(MIN_SPAN_MS, STEP_MS)
        steps.addLast(Step(at, span, dx, dy, area))
        while (steps.isNotEmpty() && at - steps.first().at > keepMs) steps.removeFirst()
    }

    /** Un defilement est en cours (un pas il y a moins de COAST_MS). */
    @Synchronized
    fun active(now: Long): Boolean {
        val last = steps.lastOrNull() ?: return false
        return now - last.at < COAST_MS
    }

    /** Heure du dernier pas (0 : aucun). */
    @Synchronized
    fun lastAt(): Long = steps.lastOrNull()?.at ?: 0L

    @Synchronized
    fun clear() = steps.clear()

    /**
     * Deplacement a l'ecran, entre `since` et maintenant, du contenu qui etait dans `box` a l'instant `since`.
     * `now` > 0 : la position est prolongee jusqu'a cet instant a la vitesse du dernier pas (affichage) ;
     * 0 : seulement les pas annonces (calculs).
     */
    @Synchronized
    fun moved(box: Box, since: Long, now: Long = 0L): Shift {
        var x = 0f
        var y = 0f
        var area: Box? = null
        var last: Step? = null
        val cx = box.centerX
        val cy = box.centerY
        for (s in steps) {
            if (s.at <= since) continue
            // Une autre liste de la page qui defile (bandeau horizontal au-dessus d'une grille) ne deplace pas cette image.
            if (s.area != null && !s.area.contains(cx, cy)) continue
            // Pas a cheval sur `since` : seule la part faite apres compte.
            val part = if (since <= s.at - s.span) 1f else (s.at - since).toFloat() / s.span
            x -= s.dx * part
            y -= s.dy * part
            area = s.area
            last = s
        }
        if (last != null && now > last.at && now - last.at < COAST_MS && last === steps.lastOrNull { it.area == last.area }) {
            val ahead = min(now - last.at, STEP_MS).toFloat() / last.span * COAST_SPEED
            x -= last.dx * ahead
            y -= last.dy * ahead
        }
        return Shift(x.roundToInt(), y.roundToInt(), area)
    }
}
