package com.focus.core

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.roundToInt

/**
 * Banc d'essai sur vraies photos : chaque photo est placee dans un faux ecran de telephone
 * (1080 x 2340) puis analysee avec EXACTEMENT le meme code que sur le telephone (ScreenAnalyzer).
 * Le rapport donne aussi les marges : ce qui serait floute a tort avec des seuils un peu plus bas
 * (une photo "non" qui passe de justesse sur le banc finira floutee un jour sur le telephone).
 *
 * Lancement : gradle :core:test --tests "*CalibrationTest*" --rerun -Dfocus.calib=<dossier des photos>
 * Rapport : core/build/calibration/
 */
class CalibrationTest {

    private class LayoutOut(
        val blurred: Boolean,
        val reason: String?,
        val hits: String,
        val inferences: Int,
        val rejected: Int,
        /** Reglage decale -> (floute, detections). */
        val shifted: Map<String, Pair<Boolean, String>>,
    )

    private class RowOut(val rawMax: FloatArray, val layouts: Map<String, LayoutOut>)

    /** Seuils decales : plus bas pour mesurer la marge des photos "non", plus haut pour la solidite des "oui". */
    private val shifts = linkedMapOf("-0.05" to -0.05f, "-0.10" to -0.10f, "+0.05" to 0.05f)

    @Test
    fun calibrate() {
        val dir = System.getProperty("focus.calib").orEmpty()
        assumeTrue("Jeu de photos absent (-Dfocus.calib)", dir.isNotEmpty())
        val only = System.getProperty("focus.groups").orEmpty().split(',').filter { it.isNotBlank() }.toSet()
        val model = File(System.getProperty("focus.model").orEmpty())
        assumeTrue("Modele absent", model.exists())
        val genderModel = File(System.getProperty("focus.gendermodel").orEmpty())
        println("Modele homme/femme sur le visage : ${if (genderModel.exists()) "oui" else "non"}")
        val cache = Bench.cacheFor(model, genderModel)
        val rows = Bench.rows(dir, only) { cache.knows(it.key) }
        assumeTrue("Jeu de photos absent (-Dfocus.calib)", rows.isNotEmpty())
        val expectedOf = Bench.truth(dir)

        val out = File("build/calibration").apply { deleteRecursively(); mkdirs() }
        val review = File(out, "a_revoir").apply { mkdirs() }
        val t0 = System.currentTimeMillis()
        println("Resultats de l'IA deja en memoire : ${cache.size}")
        val outs = Bench.parallel(rows, model, genderModel) { row, tools -> analyze(row, expectedOf(row), tools, cache, review) }
        cache.save()
        println("Nouveaux calculs de l'IA : ${cache.computed.get()}")
        if (cache.missing.get() > 0) println("Zones non recalculables (photo supprimee, comptees comme vides) : ${cache.missing.get()}")

        // Regroupement, dans l'ordre des photos.
        val byTruth = LinkedHashMap<String, MutableMap<String, IntArray>>()
        val truthAny = LinkedHashMap<String, IntArray>()
        val mistakes = ArrayList<String>()
        val csv = StringBuilder("groupe;attendu;fichier;mise_en_page;floute;raison;detections\n")
        // groupe -> mise en page -> (floutees, total)
        val stats = LinkedHashMap<String, MutableMap<String, IntArray>>()
        val anyLayout = LinkedHashMap<String, IntArray>()
        val rawMax = LinkedHashMap<String, MutableMap<Int, MutableList<Float>>>()
        // reglage decale -> attendu -> mise en page -> (floutees, total) ; et la liste des photos touchees
        val shiftedStats = LinkedHashMap<String, MutableMap<String, MutableMap<String, IntArray>>>()
        val shiftedAny = LinkedHashMap<String, MutableMap<String, IntArray>>()
        val shiftedLists = LinkedHashMap<String, MutableList<String>>()
        var inferences = 0L
        var rejected = 0L
        for ((row, o) in rows.zip(outs)) {
            if (o == null) continue
            val perClass = rawMax.getOrPut(row.group) { HashMap() }
            for (c in 0 until NudeLabels.COUNT) perClass.getOrPut(c) { ArrayList() } += o.rawMax[c]
            var blurredSomewhere = false
            val expected = expectedOf(row)
            val wrongLayouts = ArrayList<String>()
            val shiftedHere = LinkedHashMap<String, MutableList<String>>()
            for (layout in Bench.LAYOUTS) {
                val l = o.layouts.getValue(layout)
                inferences += l.inferences
                rejected += l.rejected
                blurredSomewhere = blurredSomewhere || l.blurred
                val s = stats.getOrPut(row.group) { LinkedHashMap() }.getOrPut(layout) { IntArray(2) }
                if (l.blurred) s[0]++
                s[1]++
                val t = byTruth.getOrPut(expected) { LinkedHashMap() }.getOrPut(layout) { IntArray(2) }
                if (l.blurred) t[0]++
                t[1]++
                csv.append("${row.group};$expected;${row.file.name};$layout;${l.blurred};${l.reason ?: ""};${l.hits}\n")
                val wrong = (expected == "non" && l.blurred) || (expected == "oui" && !l.blurred && layout == "fil")
                if (wrong) wrongLayouts += if (l.blurred) "$layout[${l.hits}]" else layout
                for ((name, v) in l.shifted) {
                    val st = shiftedStats.getOrPut(name) { LinkedHashMap() }.getOrPut(expected) { LinkedHashMap() }.getOrPut(layout) { IntArray(2) }
                    if (v.first) st[0]++
                    st[1]++
                    if (v.first) shiftedHere.getOrPut(name) { ArrayList() } += "$layout[${v.second}]"
                }
            }
            if (wrongLayouts.isNotEmpty()) {
                mistakes += (if (expected == "non") "FAUX POSITIF " else "RATE         ") + "${row.key} : ${wrongLayouts.joinToString(" ")}"
            }
            val a = anyLayout.getOrPut(row.group) { IntArray(2) }
            if (blurredSomewhere) a[0]++
            a[1]++
            val ta = truthAny.getOrPut(expected) { IntArray(2) }
            if (blurredSomewhere) ta[0]++
            ta[1]++
            for (name in shifts.keys) {
                val hit = shiftedHere[name]
                val sa = shiftedAny.getOrPut(name) { LinkedHashMap() }.getOrPut(expected) { IntArray(2) }
                if (hit != null) sa[0]++
                sa[1]++
                if (hit != null && expected == "non") shiftedLists.getOrPut(name) { ArrayList() } += "${row.key} : ${hit.joinToString(" ")}"
            }
        }

        File(out, "resultats.csv").writeText(csv.toString())
        val report = StringBuilder()
        val secs = (System.currentTimeMillis() - t0) / 1000
        report.appendLine("=== Banc d'essai : ${rows.size} photos, $inferences passages de l'IA, $rejected candidats ecartes par la double verification ($secs s) ===")
        report.appendLine(String.format("%-18s %-6s %8s %12s %8s %10s", "groupe", "attendu", "fil", "plein_ecran", "grille", "au_moins_1"))
        fun pct(a: IntArray?) = if (a == null || a[1] == 0) "-" else "${(100.0 * a[0] / a[1]).roundToInt()}%"
        for ((group, byLayout) in stats) {
            val expected = rows.first { it.group == group }.expected
            report.appendLine(
                String.format(
                    "%-18s %-6s %8s %12s %8s %10s", group, expected,
                    pct(byLayout["fil"]), pct(byLayout["plein_ecran"]), pct(byLayout["grille"]), pct(anyLayout[group]),
                ),
            )
        }
        report.appendLine("(pourcentage de photos floutees ; attendu ok = doit etre 0 %, flou = le plus haut possible)")
        report.appendLine()
        report.appendLine("=== Selon la verite terrain (verifiee a l'oeil) ===")
        report.appendLine(String.format("%-6s %5s %8s %12s %8s %10s", "attendu", "n", "fil", "plein_ecran", "grille", "au_moins_1"))
        for ((exp, byLayout) in byTruth) {
            val any = truthAny[exp]!!
            report.appendLine(
                String.format(
                    "%-6s %5d %8s %12s %8s %10s", exp, any[1],
                    pct(byLayout["fil"]), pct(byLayout["plein_ecran"]), pct(byLayout["grille"]), "${any[0]}/${any[1]}",
                ),
            )
        }
        report.appendLine("(non = ne doit jamais etre floute ; oui = doit etre floute ; gris = au choix)")
        report.appendLine()
        report.appendLine("=== Erreurs (${mistakes.size}) ===")
        mistakes.sorted().forEach { report.appendLine(it) }
        report.appendLine()
        report.appendLine("=== Marges : memes photos avec tous les seuils decales ===")
        report.appendLine(String.format("%-7s %-6s %8s %12s %8s %10s", "seuils", "attendu", "fil", "plein_ecran", "grille", "au_moins_1"))
        for ((name, byExpected) in shiftedStats) {
            for ((exp, byLayout) in byExpected) {
                val any = shiftedAny[name]?.get(exp) ?: IntArray(2)
                report.appendLine(
                    String.format(
                        "%-7s %-6s %8s %12s %8s %10s", name, exp,
                        pct(byLayout["fil"]), pct(byLayout["plein_ecran"]), pct(byLayout["grille"]), "${any[0]}/${any[1]}",
                    ),
                )
            }
        }
        report.appendLine("(seuils -0.05 / -0.10 : chaque photo \"non\" floutee ici passe de justesse aujourd'hui)")
        for ((name, list) in shiftedLists) {
            report.appendLine("--- photos \"non\" floutees avec les seuils $name (${list.size})")
            list.sorted().forEach { report.appendLine("   $it") }
        }
        report.appendLine()
        report.appendLine("=== Score brut max par classe (mediane / 90e centile / max), photo seule ===")
        val watched = listOf(
            NudeLabels.FEMALE_GENITALIA_COVERED, NudeLabels.FEMALE_BREAST_COVERED, NudeLabels.BUTTOCKS_COVERED,
            NudeLabels.ANUS_COVERED, NudeLabels.FEMALE_BREAST_EXPOSED, NudeLabels.FEMALE_GENITALIA_EXPOSED,
            NudeLabels.MALE_GENITALIA_EXPOSED, NudeLabels.BUTTOCKS_EXPOSED, NudeLabels.ANUS_EXPOSED,
            NudeLabels.MALE_BREAST_EXPOSED, NudeLabels.BELLY_EXPOSED, NudeLabels.FACE_MALE, NudeLabels.FACE_FEMALE,
        )
        for ((group, perClass) in rawMax) {
            report.appendLine("[$group]")
            for (c in watched) {
                val v = perClass[c].orEmpty().sorted()
                if (v.isEmpty()) continue
                fun q(p: Double) = v[((v.size - 1) * p).roundToInt()]
                report.appendLine(String.format("   %-26s %.2f / %.2f / %.2f", NudeLabels.NAMES[c], q(0.5), q(0.9), v.last()))
            }
        }
        File(out, "rapport.txt").writeText(report.toString())
        println(report)
    }

    /** Une photo dans les trois mises en page, avec le reglage normal puis les reglages decales. */
    private fun analyze(row: Bench.Row, expected: String, tools: Bench.Tools, cache: Bench.Cache, review: File): RowOut? {
        // La photo n'est lue, et les faux ecrans dessines, que si un resultat manque dans la memoire du banc.
        val img by lazy { Bench.load(row.file) }
        val (w, h) = cache.photoSize(row.key) { img?.let { it.width to it.height } } ?: return null
        // Scores bruts de l'IA sur la photo seule (pour regler les seuils).
        val whole = Box(0, 0, w, h)
        val raw = cache.detections("${row.key}|photo|0,0,$w,$h", { img }) { tools.detector.detect(it, whole) }
        val rawMax = FloatArray(NudeLabels.COUNT) { c -> raw.filter { it.cls == c }.maxOfOrNull { it.score } ?: 0f }
        val layouts = LinkedHashMap<String, LayoutOut>()
        val win = Box(0, 0, Bench.SCREEN_W, Bench.SCREEN_H)
        for (layout in Bench.LAYOUTS) {
            val geo = Bench.layoutOf(w, h, layout)
            val screen by lazy { img?.let { Bench.compose(it, layout) } }
            val detector = Bench.detector(cache, "${row.key}|$layout", tools) { screen }
            val gender = Bench.gender(cache, "${row.key}|$layout", tools) { screen }
            val result = ScreenAnalyzer.analyze(win, geo.nodes, detector, gender)
            val blurred = result.blurBoxes.any { it.intersects(geo.imageBox) }
            val wrong = (expected == "non" && blurred) || (expected == "oui" && !blurred && layout == "fil")
            if (wrong) screen?.let { saveReview(review, row, layout, it, result) }
            val shifted = shifts.mapValues { (_, d) ->
                val r = ScreenAnalyzer.analyze(win, geo.nodes, detector, gender, Bench.shifted(NsfwRules.Config(), d))
                r.blurBoxes.any { it.intersects(geo.imageBox) } to hitsText(r)
            }
            layouts[layout] = LayoutOut(blurred, result.reason, hitsText(result), result.inferences, result.rejected, shifted)
        }
        return RowOut(rawMax, layouts)
    }

    private fun hitsText(r: ScreenResult) = r.hits.joinToString(" ") { "${it.label}:${"%.2f".format(it.score)}" }

    private fun saveReview(dir: File, row: Bench.Row, layout: String, screen: BufferedImage, result: ScreenResult) {
        val scale = 0.5
        val out = BufferedImage((Bench.SCREEN_W * scale).toInt(), (Bench.SCREEN_H * scale).toInt(), BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.drawImage(screen, 0, 0, out.width, out.height, null)
        g.stroke = BasicStroke(3f)
        g.font = Font(Font.SANS_SERIF, Font.BOLD, 16)
        for (h in result.hits) {
            val b = Box.of(h)
            g.color = Color.RED
            g.drawRect((b.left * scale).toInt(), (b.top * scale).toInt(), (b.width * scale).toInt(), (b.height * scale).toInt())
            g.drawString("${h.label} ${"%.2f".format(h.score)}", (b.left * scale).toInt(), (b.top * scale).toInt() - 4)
        }
        g.dispose()
        ImageIO.write(out, "jpg", File(dir, "${row.group}__${layout}__${row.file.nameWithoutExtension}.jpg"))
    }
}
