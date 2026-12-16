package com.focus.guard.data

import kotlin.random.Random

/** Messages affiches sur les images floutees et les pages de blocage. */
object Messages {
    private val lines = listOf(
        "Tu tiens depuis {d}. Ne lâche rien.",
        "Cette envie va passer. Toi, tu restes.",
        "Chaque refus te rend plus fort.",
        "{d} de liberté. Continue comme ça.",
        "Respire un grand coup. Tu vaux mieux que quelques secondes.",
        "Ton futur toi te remercie déjà.",
        "Le plus dur, c'est maintenant. Dans dix minutes, tu seras fier.",
        "Ce n'est pas toi qui en as besoin, c'est l'habitude.",
        "Pose le téléphone, bouge, bois un verre d'eau. Ça passe.",
        "Tu as déjà gagné {d}. Ne les jette pas.",
        "Chaque fois que tu dis non, ça devient plus facile.",
        "Tu reprends le contrôle, une journée à la fois.",
    )

    fun pick(days: Int = Store.currentDays(), reasons: List<String> = Store.reasons, random: Random = Random.Default): String {
        val usable = reasons.filter { it.isNotBlank() }
        if (usable.isNotEmpty() && random.nextInt(3) == 0) {
            return "Rappelle-toi : « ${usable.random(random).trim()} »"
        }
        val pool = if (days >= 1) lines else lines.filter { !it.contains("{d}") }
        return pool.random(random).replace("{d}", daysLabel(days))
    }

    fun daysLabel(days: Int) = if (days <= 1) "$days jour" else "$days jours"
}
