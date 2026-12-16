package com.focus.core

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Compare plusieurs reglages (seuils des regles, modele homme / femme) sur les photos du banc, en une seule
 * fois : quelques secondes une fois la memoire du banc remplie par CalibrationTest. Pour chaque reglage :
 * photos "oui" floutees par mise en page, photos "non" floutees, et photos "non" qui le seraient avec des
 * seuils 0,05 et 0,10 plus bas (la marge), dont celles des groupes de physiques masculins.
 *
 * gradle :core:test --tests "*RulesLabTest*" --rerun -Dfocus.calib=<dossier des photos> -Dfocus.lab=true
 * Les reglages a comparer se changent ici, dans `variants`.
 */
class RulesLabTest {

    private class Variant(val name: String, val cfg: NsfwRules.Config, val face: FaceRefiner.Rules = FaceRefiner.Rules())

    private val base = NsfwRules.Config()

    private val face = FaceRefiner.Rules()

    private val variants = listOf(
        Variant("actuel", base),
        // Page de maillots (19 nov. 2026) : genre inconnu = femme pour les maillots. N'est jamais le reglage general.
        Variant("page : inconnu=femme seul", NsfwRules.swimwearPage(base, topAlone = base.femaleBreastCoveredAlone, drop = 0f)),
        Variant("page : haut seul .78, -0.05", NsfwRules.swimwearPage(base, topAlone = 0.78f, drop = 0.05f)),
        Variant("page : haut seul .70, -0.10", NsfwRules.swimwearPage(base, topAlone = 0.70f, drop = 0.10f)),
        Variant("page : haut seul .60, -0.10", NsfwRules.swimwearPage(base, topAlone = 0.60f, drop = 0.10f)),
        Variant("page : haut seul .60, -0.15", NsfwRules.swimwearPage(base, topAlone = 0.60f, drop = 0.15f)),
    )

    /** Groupes de photos de physiques masculins : aucune ne doit apparaitre dans les marges. */
    private val maleGroups = setOf("physique_hommes", "hommes_torse_nu", "hommes_maillot", "videos_muscu", "videos_muscu2", "videos_muscu3", "web_hommes")

    /** Pour chaque mise en page : floutee avec les seuils normaux, -0,05, -0,10. */
    private class Out(val expected: String, val group: String, val key: String, val blurred: List<BooleanArray>)

    @Test
    fun compare() {
        assumeTrue("Laboratoire non demande (-Dfocus.lab=true)", System.getProperty("focus.lab").orEmpty() == "true")
        val dir = System.getProperty("focus.calib").orEmpty()
        assumeTrue("Jeu de photos absent (-Dfocus.calib)", dir.isNotEmpty())
        val model = File(System.getProperty("focus.model").orEmpty())
        val genderModel = File(System.getProperty("focus.gendermodel").orEmpty())
        val cache = Bench.cacheFor(model, genderModel)
        val rows = Bench.rows(dir) { cache.knows(it.key) }
        assumeTrue("Jeu de photos absent (-Dfocus.calib)", rows.isNotEmpty())
        val expectedOf = Bench.truth(dir)
        val win = Box(0, 0, Bench.SCREEN_W, Bench.SCREEN_H)
        val shifts = floatArrayOf(0f, -0.05f, -0.10f)

        val report = StringBuilder()
        val details = StringBuilder()
        var header = false
        // Photos "oui" floutees par le premier reglage, par mise en page : les autres sont compares a lui.
        var reference: Map<String, List<Boolean>>? = null
        try {
            for (v in variants) {
                // Le reglage du modele homme / femme est global : un reglage a la fois, les photos en parallele.
                FaceRefiner.rules = v.face
                val outs = Bench.parallel(rows, model, genderModel) { row, tools ->
                    val img by lazy { Bench.load(row.file) }
                    val size = cache.photoSize(row.key) { img?.let { it.width to it.height } }
                    if (size == null) {
                        null
                    } else {
                        val blurred = Bench.LAYOUTS.map { layout ->
                            val geo = Bench.layoutOf(size.first, size.second, layout)
                            val screen by lazy { img?.let { Bench.compose(it, layout) } }
                            val detector = Bench.detector(cache, "${row.key}|$layout", tools) { screen }
                            val gender = Bench.gender(cache, "${row.key}|$layout", tools) { screen }
                            BooleanArray(shifts.size) { i ->
                                val c = if (shifts[i] == 0f) v.cfg else Bench.shifted(v.cfg, shifts[i])
                                ScreenAnalyzer.analyze(win, geo.nodes, detector, gender, c).blurBoxes.any { it.intersects(geo.imageBox) }
                            }
                        }
                        Out(expectedOf(row), row.group, row.key, blurred)
                    }
                }.filterNotNull()
                if (!header) {
                    header = true
                    report.appendLine("=== Comparaison de reglages : ${outs.size} photos, ${outs.count { it.expected == "oui" }} \"oui\", ${outs.count { it.expected == "non" }} \"non\" ===")
                    report.appendLine(String.format("%-30s %5s %6s %7s %5s | %5s %7s %7s %9s | %7s", "reglage", "fil", "plein", "grille", "1+", "non", "non-.05", "non-.10", "muscu-.10", "defiles"))
                }
                fun oui(layout: Int) = outs.count { it.expected == "oui" && it.blurred[layout][0] }
                val ouiAny = outs.count { o -> o.expected == "oui" && o.blurred.any { it[0] } }
                fun non(shift: Int) = outs.filter { o -> o.expected == "non" && o.blurred.any { it[shift] } }
                val wide = non(2)
                // Images tirees de videos de defiles et de concours : pas de verite image par image (public, plans
                // larges), mais plus la part floutee est haute, mieux ces videos sont reperees.
                val shows = outs.filter { it.group == "videos_maillots" }
                val showRate = if (shows.isEmpty()) "-" else "%.0f %%".format(100.0 * shows.count { o -> o.blurred.any { it[0] } } / shows.size)
                report.appendLine(
                    String.format(
                        "%-30s %5d %6d %7d %5d | %5d %7d %7d %9d | %7s", v.name, oui(0), oui(1), oui(2), ouiAny,
                        non(0).size, non(1).size, wide.size, wide.count { it.group in maleGroups }, showRate,
                    ),
                )
                details.appendLine("--- ${v.name} : photos \"non\" floutees (seuils normaux : ${non(0).size}, -0.05 : ${non(1).size}, -0.10 : ${wide.size})")
                val now = non(0).map { it.key }.toSet()
                val close = non(1).map { it.key }.toSet()
                wide.take(60).forEach { details.appendLine("   ${if (it.key in now) "FLOUTEE " else if (it.key in close) "-0.05   " else "-0.10   "}${it.key}") }
                if (wide.size > 60) details.appendLine("   ... et ${wide.size - 60} autres")
                val wanted = outs.filter { it.expected == "oui" }.associate { o -> o.key to o.blurred.map { it[0] } }
                val before = reference
                if (before == null) {
                    reference = wanted
                } else {
                    for ((key, now) in wanted) {
                        val was = before[key] ?: continue
                        val plus = Bench.LAYOUTS.indices.filter { now[it] && !was[it] }.map { Bench.LAYOUTS[it] }
                        val minus = Bench.LAYOUTS.indices.filter { !now[it] && was[it] }.map { Bench.LAYOUTS[it] }
                        if (plus.isNotEmpty()) details.appendLine("   + $key (${plus.joinToString()})")
                        if (minus.isNotEmpty()) details.appendLine("   - $key (${minus.joinToString()})")
                    }
                }
            }
        } finally {
            FaceRefiner.rules = FaceRefiner.Rules()
        }
        cache.save()
        report.appendLine("(fil / plein / grille / 1+ : photos \"oui\" floutees ; non : photos \"non\" floutees, puis avec des seuils plus bas ;")
        report.appendLine(" muscu-.10 : parmi elles, les photos de physiques masculins. Objectif : non = 0 et muscu-.10 = 0.)")
        report.append(details)
        println(report)
        File("build/calibration").mkdirs()
        File("build/calibration/comparaison.txt").writeText(report.toString())
    }

    /**
     * Fil avec deux publications : chaque photo "non" sous un portrait de femme, chaque photo "oui" sous un portrait
     * d'homme. Le visage du dessus ne doit pas decider du genre du corps du dessous (NsfwRules.Config.separateImages).
     * Resultat dans core/build/calibration/deux-photos.txt.
     */
    @Test
    fun under() {
        assumeTrue("Laboratoire non demande (-Dfocus.lab=true)", System.getProperty("focus.lab").orEmpty() == "true")
        val dir = System.getProperty("focus.calib").orEmpty()
        assumeTrue("Jeu de photos absent (-Dfocus.calib)", dir.isNotEmpty())
        val model = File(System.getProperty("focus.model").orEmpty())
        val genderModel = File(System.getProperty("focus.gendermodel").orEmpty())
        val cache = Bench.cacheFor(model, genderModel)
        val expectedOf = Bench.truth(dir)
        val portraits = mapOf(
            "sous_femme" to File(dir, "quotidien/Portrait_e2d9412e.jpg"),
            "sous_homme" to File(dir, "quotidien/Portraits_c2a8188e.jpg"),
        )
        assumeTrue("Portraits absents", portraits.values.all { it.exists() })
        val aboveSize = portraits.mapValues { (_, f) -> Bench.load(f)!!.let { it.width to it.height } }
        val jobs = Bench.rows(dir) { cache.knows(it.key) }.mapNotNull { r ->
            when (expectedOf(r)) {
                "non" -> r to "sous_femme"
                "oui" -> r to "sous_homme"
                else -> null
            }
        }
        val win = Box(0, 0, Bench.SCREEN_W, Bench.SCREEN_H)
        val report = StringBuilder()
        report.appendLine("=== Deux publications : ${jobs.count { it.second == "sous_femme" }} photos \"non\" sous un portrait de femme, ${jobs.count { it.second == "sous_homme" }} photos \"oui\" sous un portrait d'homme ===")
        for ((name, cfg) in listOf("chaque image jugee a part" to base, "sans (avant)" to base.copy(separateImages = false))) {
            // Floutee avec les seuils normaux, et avec des seuils 0,10 plus bas.
            val outs = Bench.parallel(jobs, model, genderModel) { (row, layout), tools ->
                val img by lazy { Bench.load(row.file) }
                val size = cache.photoSize(row.key) { img?.let { it.width to it.height } }
                if (size == null) {
                    null
                } else {
                    val above = aboveSize.getValue(layout)
                    val geo = Bench.layoutUnder(size.first, size.second, above.first, above.second)
                    val screen by lazy { img?.let { i -> Bench.load(portraits.getValue(layout))?.let { a -> Bench.composeUnder(i, a) } } }
                    val detector = Bench.detector(cache, "${row.key}|$layout", tools) { screen }
                    val gender = Bench.gender(cache, "${row.key}|$layout", tools) { screen }
                    fun blurred(c: NsfwRules.Config) =
                        ScreenAnalyzer.analyze(win, geo.nodes, detector, gender, c).blurBoxes.any { it.intersects(geo.imageBox) }
                    Triple(row, blurred(cfg), blurred(Bench.shifted(cfg, -0.10f)))
                }
            }.filterNotNull()
            val non = outs.filter { expectedOf(it.first) == "non" }
            val oui = outs.filter { expectedOf(it.first) == "oui" }
            report.appendLine("--- $name")
            report.appendLine("   \"non\" floutees : ${non.count { it.second }} (dont physiques masculins : ${non.count { it.second && it.first.group in maleGroups }}) ; avec des seuils 0,10 plus bas : ${non.count { it.third }} (dont ${non.count { it.third && it.first.group in maleGroups }})")
            report.appendLine("   \"oui\" floutees : ${oui.count { it.second }} sur ${oui.size}")
            non.filter { it.third }.take(80).forEach { report.appendLine("      ${if (it.second) "FLOUTEE" else "-0.10  "} ${it.first.key}") }
        }
        cache.save()
        println(report)
        File("build/calibration").mkdirs()
        File("build/calibration/deux-photos.txt").writeText(report.toString())
    }

    /**
     * Detail d'une photo du banc, zone par zone : ce que l'IA voit (avec l'avis du modele homme / femme sur
     * chaque visage), ce que les regles retiennent, ce qui est floute.
     * -Dfocus.explain=groupe/fichier.jpg;groupe/fichier2.jpg  (toutes les mises en page)
     */
    @Test
    fun explain() {
        val keys = System.getProperty("focus.explain").orEmpty().split(';').filter { it.isNotBlank() }.toSet()
        assumeTrue("Rien a expliquer (-Dfocus.explain)", keys.isNotEmpty())
        val dir = System.getProperty("focus.calib").orEmpty()
        val model = File(System.getProperty("focus.model").orEmpty())
        val genderModel = File(System.getProperty("focus.gendermodel").orEmpty())
        val cache = Bench.cacheFor(model, genderModel)
        val rows = Bench.rows(dir) { cache.knows(it.key) }.filter { it.key in keys }
        val win = Box(0, 0, Bench.SCREEN_W, Bench.SCREEN_H)
        val text = StringBuilder()
        Bench.parallel(rows, model, genderModel) { row, tools ->
            val sb = StringBuilder()
            val img by lazy { Bench.load(row.file) }
            val size = cache.photoSize(row.key) { img?.let { it.width to it.height } }
            if (size != null) {
                for (layout in Bench.LAYOUTS) {
                    val geo = Bench.layoutOf(size.first, size.second, layout)
                    val screen by lazy { img?.let { Bench.compose(it, layout) } }
                    val raw = Bench.detector(cache, "${row.key}|$layout", tools) { screen }
                    val gender = Bench.gender(cache, "${row.key}|$layout", tools) { screen }
                    sb.appendLine("=== ${row.key} : $layout")
                    val logged = RegionDetector { r ->
                        val d = raw.detect(r)
                        sb.appendLine("   zone [${r.left},${r.top} - ${r.right},${r.bottom}]")
                        for (f in d.filter { (it.cls == NudeLabels.FACE_MALE || it.cls == NudeLabels.FACE_FEMALE) && it.score >= 0.2f }) {
                            val p = gender?.maleProbability(Box.of(f))
                            sb.appendLine("      visage %-11s %.2f  %3d px  -> homme a %s".format(f.label, f.score, minOf(Box.of(f).width, Box.of(f).height), p?.let { "%.0f %%".format(it * 100) } ?: "?"))
                        }
                        val refined = FaceRefiner.refine(d, gender, region = r)
                        for (x in refined.filter { it.score >= 0.25f && it.cls != NudeLabels.FEET_EXPOSED && it.cls != NudeLabels.FEET_COVERED }.sortedByDescending { it.score }) {
                            sb.appendLine("      %-26s %.2f  [%4.0f,%4.0f - %4.0f,%4.0f]  genre=%s".format(x.label, x.score, x.x1, x.y1, x.x2, x.y2, NsfwRules.genderOf(x, refined)))
                        }
                        val hits = NsfwRules.evaluate(refined).hits
                        if (hits.isNotEmpty()) sb.appendLine("      retenu (zone seule) : " + hits.joinToString { "%s %.2f".format(it.label, it.score) })
                        d
                    }
                    val result = ScreenAnalyzer.analyze(win, geo.nodes, logged, gender)
                    sb.appendLine("   -> flous : ${result.blurBoxes.size}, retenus : " + result.hits.joinToString { "%s %.2f".format(it.label, it.score) })
                }
            }
            sb.toString()
        }.forEach { text.append(it) }
        cache.save()
        println(text)
        File("build/calibration").mkdirs()
        File("build/calibration/detail.txt").writeText(text.toString())
    }

    /**
     * Pourquoi une photo "oui" n'est-elle pas floutee ? Pour chaque photo ratee dans un fil : ce que l'IA y voit
     * (zone, meilleur score, a qui elle l'attribue). Resultat dans core/build/calibration/ratees.txt.
     */
    @Test
    fun missed() {
        assumeTrue("Laboratoire non demande (-Dfocus.lab=true)", System.getProperty("focus.lab").orEmpty() == "true")
        val dir = System.getProperty("focus.calib").orEmpty()
        assumeTrue("Jeu de photos absent (-Dfocus.calib)", dir.isNotEmpty())
        val model = File(System.getProperty("focus.model").orEmpty())
        val genderModel = File(System.getProperty("focus.gendermodel").orEmpty())
        val cache = Bench.cacheFor(model, genderModel)
        val rows = Bench.rows(dir) { cache.knows(it.key) }
        assumeTrue("Jeu de photos absent (-Dfocus.calib)", rows.isNotEmpty())
        val expectedOf = Bench.truth(dir)
        val win = Box(0, 0, Bench.SCREEN_W, Bench.SCREEN_H)
        val wanted = rows.filter { expectedOf(it) == "oui" }
        val lines = Bench.parallel(wanted, model, genderModel) { row, tools ->
            val img by lazy { Bench.load(row.file) }
            val size = cache.photoSize(row.key) { img?.let { it.width to it.height } }
            if (size == null) {
                null
            } else {
                val geo = Bench.layoutOf(size.first, size.second, "fil")
                val screen by lazy { img?.let { Bench.compose(it, "fil") } }
                val detector = Bench.detector(cache, "${row.key}|fil", tools) { screen }
                val gender = Bench.gender(cache, "${row.key}|fil", tools) { screen }
                val result = ScreenAnalyzer.analyze(win, geo.nodes, detector, gender)
                if (result.blurBoxes.any { it.intersects(geo.imageBox) }) {
                    null
                } else {
                    // Ce que voient les carres du fil, visages reclasses par le modele homme / femme.
                    val faceViews = FaceRefiner.Views()
                    val seen = ScreenAnalyzer.regions(win, geo.nodes.map { it.box }).flatMap { r ->
                        FaceRefiner.refine(detector.detect(r), gender, faceViews, r)
                    }
                    val best = seen.filter { it.score >= 0.3f && it.cls != NudeLabels.FEET_EXPOSED && it.cls != NudeLabels.FEET_COVERED }
                        .groupBy { it.cls }.map { (_, d) -> d.maxByOrNull { it.score }!! }.sortedByDescending { it.score }
                    row.key + "\n" + best.joinToString("\n") { d ->
                        "      %-26s %.2f  genre=%s".format(d.label, d.score, NsfwRules.genderOf(d, seen))
                    }
                }
            }
        }.filterNotNull()
        cache.save()
        val text = "=== Photos \"oui\" non floutees dans un fil : ${lines.size} sur ${wanted.size} ===\n" + lines.joinToString("\n")
        println(text)
        File("build/calibration").mkdirs()
        File("build/calibration/ratees.txt").writeText(text)
    }
}
