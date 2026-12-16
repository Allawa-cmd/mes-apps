package com.focus.core

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import kotlin.math.roundToInt

/**
 * Regle HitPrints.SAME_BELOW sur les photos du banc : une photo floutee, vue a trois hauteurs du fil
 * (elle defile), doit garder la meme empreinte ; deux photos differentes doivent en avoir de differentes.
 * C'est ce qui empeche de compter trois fois la meme image dans la regle "3 detections en 1 minute".
 *
 * gradle :core:test --tests "*SeenImagesBenchTest*" --rerun -Dfocus.calib=<dossier des photos>
 */
class SeenImagesBenchTest {

    private class Seen(val key: String, val tops: Map<Int, List<HitPrint>>)

    private val tops = listOf(360, 120, 700)

    @Test
    fun printsSurviveScrolling() {
        val dir = System.getProperty("focus.calib").orEmpty()
        val rows = if (dir.isEmpty()) emptyList() else Bench.rows(dir)
        assumeTrue("Jeu de photos absent (-Dfocus.calib)", rows.isNotEmpty())
        val model = File(System.getProperty("focus.model").orEmpty())
        assumeTrue("Modele absent", model.exists())
        val genderModel = File(System.getProperty("focus.gendermodel").orEmpty())
        val cache = Bench.cacheFor(model, genderModel)
        val win = Box(0, 0, Bench.SCREEN_W, Bench.SCREEN_H)

        val seen = Bench.parallel(rows, model, genderModel) { row, tools ->
            val img by lazy { Bench.load(row.file) }
            val size = cache.photoSize(row.key) { img?.let { it.width to it.height } }
            if (size == null) {
                null
            } else {
                val prints = LinkedHashMap<Int, List<HitPrint>>()
                for (top in tops) {
                    val geo = Bench.layoutOf(size.first, size.second, "fil", top)
                    val screen by lazy { img?.let { Bench.compose(it, "fil", top) } }
                    val prefix = if (top == 360) "${row.key}|fil" else "${row.key}|fil@$top"
                    val result = ScreenAnalyzer.analyze(
                        win, geo.nodes, Bench.detector(cache, prefix, tools) { screen }, Bench.gender(cache, prefix, tools) { screen },
                    )
                    // Sans flou a la hauteur de reference, la photo ne sert pas ici.
                    if (top == 360 && result.blurBoxes.isEmpty()) break
                    // Les empreintes se calculent sur les pixels : il faut la photo sur le disque.
                    val pixels = pixelsOf(screen ?: break)
                    prints[top] = result.hits.mapNotNull { HitPrints.of(pixels, it, win) }
                }
                if (prints.isEmpty()) null else Seen(row.key, prints)
            }
        }.filterNotNull()
        cache.save()
        assumeTrue("Aucune photo floutee dans ce jeu", seen.isNotEmpty())

        // 1. La meme photo a une autre hauteur : reconnue ?
        var moved = 0
        var recognized = 0
        val sameDistances = ArrayList<Float>()
        val lost = ArrayList<String>()
        for (s in seen) {
            val ref = s.tops[360].orEmpty()
            for (top in tops.drop(1)) {
                val other = s.tops[top].orEmpty()
                // Plus rien de floute a cette hauteur (photo coupee par le bord) : rien a compter, donc rien a reconnaitre.
                if (other.isEmpty() || ref.isEmpty()) continue
                moved++
                val best = ref.flatMap { a -> other.map { b -> HitPrints.distance(a, b) } }.minOrNull() ?: continue
                sameDistances += best
                if (ref.any { a -> other.any { b -> HitPrints.same(a, b, Bench.SCREEN_W) } }) recognized++ else lost += "${s.key} @$top (%.1f)".format(best)
            }
        }

        // 2. Deux photos differentes au meme endroit : confondues ?
        var pairs = 0
        var confused = 0
        val otherDistances = ArrayList<Float>()
        val mixed = ArrayList<String>()
        for (i in seen.indices) {
            for (j in i + 1 until seen.size) {
                val a = seen[i].tops[360].orEmpty()
                val b = seen[j].tops[360].orEmpty()
                if (a.isEmpty() || b.isEmpty()) continue
                pairs++
                a.flatMap { x -> b.map { y -> HitPrints.distance(x, y) } }.minOrNull()?.let { otherDistances += it }
                if (a.any { x -> b.any { y -> HitPrints.same(x, y, Bench.SCREEN_W) } }) {
                    confused++
                    if (mixed.size < 20) mixed += "${seen[i].key} / ${seen[j].key}"
                }
            }
        }

        fun q(v: List<Float>, p: Double) = if (v.isEmpty()) Float.NaN else v.sorted()[((v.size - 1) * p).roundToInt()]
        val report = StringBuilder()
        report.appendLine("=== Empreintes : ${seen.size} photos floutees, seuil ${HitPrints.SAME_BELOW} ===")
        report.appendLine("Meme photo apres defilement : $recognized reconnues sur $moved")
        report.appendLine("   ecart le plus proche : mediane %.1f, 90e centile %.1f, max %.1f".format(q(sameDistances, 0.5), q(sameDistances, 0.9), q(sameDistances, 1.0)))
        lost.forEach { report.appendLine("   non reconnue : $it") }
        report.appendLine("Photos differentes : $confused confondues sur $pairs paires")
        report.appendLine("   ecart le plus proche : min %.1f, 1er centile %.1f, 10e centile %.1f, mediane %.1f".format(q(otherDistances, 0.0), q(otherDistances, 0.01), q(otherDistances, 0.1), q(otherDistances, 0.5)))
        mixed.forEach { report.appendLine("   confondues : $it") }
        println(report)
        File("build/calibration").mkdirs()
        File("build/calibration/empreintes.txt").writeText(report.toString())

        assertTrue("Photos non reconnues apres defilement : ${moved - recognized} sur $moved", recognized >= moved * 0.85)
        assertTrue("Photos differentes confondues : $confused sur $pairs", confused <= pairs * 0.02)
    }

    private fun pixelsOf(img: BufferedImage) = PixelSource { x, y -> img.getRGB(x, y) and 0xFFFFFF }
}
