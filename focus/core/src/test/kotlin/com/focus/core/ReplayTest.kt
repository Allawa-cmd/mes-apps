package com.focus.core

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/**
 * Rejoue sur le PC les captures gardees par le diagnostic du telephone (adb shell setprop log.tag.FocusDiag DEBUG,
 * puis adb pull /sdcard/Android/data/com.focus.guard/files/diag) : meme image, memes images de l'ecran (arbre
 * d'accessibilite), meme code d'analyse. Compare plusieurs reglages sur de vraies pages de TikTok, Instagram...
 *
 * Verite : fichier `etiquettes.txt` dans le dossier, une ligne par plage horaire ou par capture :
 *   00:34:36-00:35:58 oui        (heure locale des captures)
 *   1795044884080_10 non
 * Etiquettes : oui (a flouter), non (ne jamais flouter), grille (page de vignettes a flouter), ignore.
 *
 * gradle :core:test --tests "*ReplayTest*" --rerun -Dfocus.replay=<dossier des captures>
 * Rapport : core/build/calibration/rejeu.txt
 */
class ReplayTest {

    private class Variant(val name: String, val cfg: NsfwRules.Config)

    private val base = NsfwRules.Config()

    private val variants = listOf(
        Variant("actuel", base),
        Variant("page : inconnu=femme seul", NsfwRules.swimwearPage(base, topAlone = base.femaleBreastCoveredAlone, drop = 0f)),
        Variant("page : haut seul .78, -0.05", NsfwRules.swimwearPage(base, topAlone = 0.78f, drop = 0.05f)),
        Variant("page : haut seul .70, -0.10", NsfwRules.swimwearPage(base, topAlone = 0.70f, drop = 0.10f)),
        Variant("page : haut seul .60, -0.10", NsfwRules.swimwearPage(base, topAlone = 0.60f, drop = 0.10f)),
        Variant("page : haut seul .60, -0.15", NsfwRules.swimwearPage(base, topAlone = 0.60f, drop = 0.15f)),
    )

    private class Frame(
        val name: String,
        val time: LocalTime,
        val pkg: String,
        val win: Box,
        val nodes: List<ScreenNode>,
        val phoneBlur: Boolean,
        val image: File,
    )

    /** `boxes` : nombre de zones floutees avec les seuils normaux (dans une grille : nombre de vignettes floutees). */
    private class Out(val frame: Frame, val label: String, val blurred: BooleanArray, val reasons: Array<String>, val boxes: Int)

    @Test
    fun replay() {
        val dirName = System.getProperty("focus.replay").orEmpty()
        assumeTrue("Pas de captures a rejouer (-Dfocus.replay)", dirName.isNotEmpty())
        val dir = File(dirName)
        val model = File(System.getProperty("focus.model").orEmpty())
        val genderModel = File(System.getProperty("focus.gendermodel").orEmpty())
        val frames = dir.listFiles { f -> f.name.endsWith(".txt") && f.name[0].isDigit() }.orEmpty().sortedBy { it.name }.mapNotNull { parse(it) }
        assumeTrue("Aucune capture dans $dirName", frames.isNotEmpty())
        val labelOf = labels(File(dir, "etiquettes.txt"))
        val cache = Bench.Cache(File(dir, "memoire-ia-rejeu.tsv"))
        val shifts = floatArrayOf(0f, -0.05f, -0.10f)
        val report = StringBuilder()
        val details = StringBuilder()
        val labelled = frames.map { it to labelOf(it) }.filter { it.second != "ignore" }
        report.appendLine("=== Rejeu de ${labelled.size} captures du telephone : " +
            listOf("oui", "grille", "non").joinToString { l -> "${labelled.count { it.second == l }} $l" } + " ===")
        report.appendLine(String.format("%-32s %9s %9s | %4s %6s %6s", "reglage", "oui", "grille", "non", "non-05", "non-10"))
        var fidelity = ""
        for (v in variants) {
            val outs = Bench.parallel(labelled, model, genderModel) { (f, label), tools ->
                val img by lazy { Bench.load(f.image) }
                val detector = Bench.detector(cache, "rejeu|${f.name}", tools) { img }
                val gender = Bench.gender(cache, "rejeu|${f.name}", tools) { img }
                val reasons = Array(shifts.size) { "" }
                var boxes = 0
                val blurred = BooleanArray(shifts.size) { i ->
                    val c = if (shifts[i] == 0f) v.cfg else Bench.shifted(v.cfg, shifts[i])
                    val r = ScreenAnalyzer.analyze(f.win, f.nodes, detector, gender, c)
                    reasons[i] = r.hits.joinToString { "%s %.2f".format(it.label, it.score) }
                    if (i == 0) boxes = r.blurBoxes.size
                    r.nsfw
                }
                Out(f, label, blurred, reasons, boxes)
            }
            cache.save()
            fun count(label: String, shift: Int = 0) = outs.count { it.label == label && it.blurred[shift] }
            fun total(label: String) = outs.count { it.label == label }
            report.appendLine(
                String.format(
                    "%-32s %4d/%-4d %4d/%-4d | %4d %6d %6d", v.name, count("oui"), total("oui"), count("grille"), total("grille"),
                    count("non"), count("non", 1), count("non", 2),
                ),
            )
            report.appendLine("   vignettes floutees dans les grilles : ${outs.filter { it.label == "grille" }.sumOf { it.boxes }}")
            if (v === variants.first()) {
                val diff = outs.count { it.blurred[0] != it.frame.phoneBlur }
                fidelity = "Fidelite du rejeu (reglage actuel) : $diff capture(s) sur ${outs.size} jugees autrement que sur le telephone (JPEG)"
            }
            // Par video (entre deux defilements) : ce que tu vois vraiment avec le flou garde sur toute la video.
            val events = cuts(File(dir, "evenements.txt"))
            if (events.isNotEmpty()) {
                for ((near, label) in listOf(-1 to "", 1 to " + cumul -0.05", 2 to " + cumul -0.10")) {
                    val sim = simulate(outs, events, near)
                    report.appendLine(String.format("   %-29s %s", "videos$label", sim))
                }
            }
            details.appendLine("--- ${v.name}")
            outs.filter { it.label == "non" && it.blurred[2] }.forEach {
                val level = if (it.blurred[0]) "FLOUTEE" else if (it.blurred[1]) "-0.05  " else "-0.10  "
                details.appendLine("   non $level ${it.frame.time} ${it.frame.name} : ${it.reasons[if (it.blurred[0]) 0 else if (it.blurred[1]) 1 else 2]}")
            }
            outs.filter { it.label == "oui" && !it.blurred[0] }.forEach { details.appendLine("   oui manquee ${it.frame.time} ${it.frame.name}") }
        }
        report.appendLine(fidelity)
        val out = File("build/calibration").apply { mkdirs() }
        File(out, "rejeu.txt").writeText(report.toString() + "\n" + details.toString())
        println(report)
    }

    /**
     * Detail d'une ou plusieurs captures : detections de chaque zone apres le modele homme / femme, genre attribue,
     * retenue ou non par les regles. -Dfocus.replay=<dossier> -Dfocus.explain=nom1;nom2
     */
    @Test
    fun explain() {
        val dirName = System.getProperty("focus.replay").orEmpty()
        val names = System.getProperty("focus.explain").orEmpty().split(';').filter { it.isNotBlank() }
        assumeTrue("Rien a detailler (-Dfocus.replay et -Dfocus.explain)", dirName.isNotEmpty() && names.isNotEmpty())
        val dir = File(dirName)
        val model = File(System.getProperty("focus.model").orEmpty())
        val genderModel = File(System.getProperty("focus.gendermodel").orEmpty())
        val cache = Bench.Cache(File(dir, "memoire-ia-rejeu.tsv"))
        val cfgBase = NsfwRules.Config()
        Bench.Tools(model, genderModel).use { tools ->
            for (name in names) {
                val f = parse(File(dir, "$name.txt")) ?: continue
                // Capture prise en "page de maillots" : memes regles que sur le telephone.
                val cfg = if (File(dir, "$name.txt").readText().contains("swimwear=1")) NsfwRules.swimwearPage(cfgBase) else cfgBase
                val img by lazy { Bench.load(f.image) }
                val detector = Bench.detector(cache, "rejeu|${f.name}", tools) { img }
                val gender = Bench.gender(cache, "rejeu|${f.name}", tools) { img }
                println("===== ${f.name} ${f.time} (${f.nodes.size} images de l'ecran)")
                val usable = f.nodes.mapNotNull { n -> n.box.intersect(f.win)?.let { ScreenNode(it, n.video) } }.filter { it.box.width >= 48 && it.box.height >= 48 }
                val minSide = (minOf(f.win.width, f.win.height) * 0.15f).toInt()
                val images = usable.map { it.box }.filter { minOf(it.width, it.height) >= minSide }
                val regions = ScreenAnalyzer.regions(f.win, usable.map { it.box })
                val views = FaceRefiner.Views()
                // (Comme ScreenAnalyzer : toutes les zones d'abord, puis le genre des visages relu avec toutes les vues.)
                regions.forEach { r -> FaceRefiner.refine(detector.detect(r), gender, views, r) }
                val all = regions.associateWith { r -> FaceRefiner.refine(detector.detect(r), gender, views, r) }
                val context = all.values.flatten().filter { it.cls in NudeLabels.CONTEXT }
                for ((r, dets) in all) {
                    println("  zone [${r.left},${r.top} - ${r.right},${r.bottom}]")
                    detector.detect(r).filter { (it.cls == NudeLabels.FACE_MALE || it.cls == NudeLabels.FACE_FEMALE) && it.score >= 0.25f }.forEach { face ->
                        val p = img?.let { tools.gender?.maleProbability(it, Box.of(face)) }
                        println(String.format("     (visage NudeNet %s %.2f : modele homme/femme -> homme a %s)", face.label, face.score, p?.let { "%.0f %%".format(it * 100) } ?: "?"))
                    }
                    val hits = NsfwRules.evaluate(dets, cfg, context, images).hits.toSet()
                    for (d in dets.filter { it.score >= 0.3f && it.cls != NudeLabels.FEET_EXPOSED && it.cls != NudeLabels.FEET_COVERED }) {
                        val g = NsfwRules.genderOf(d, dets + context, cfg)
                        println(String.format("     %-26s %.2f [%4.0f,%4.0f-%4.0f,%4.0f] genre=%-7s %s", d.label, d.score, d.x1, d.y1, d.x2, d.y2, g, if (d in hits) "RETENU" else ""))
                    }
                }
                val r = ScreenAnalyzer.analyze(f.win, f.nodes, detector, gender, cfg)
                println("  -> flous ${r.blurBoxes.size}, retenu ${r.hits.joinToString { "%s %.2f".format(it.label, it.score) }}, ecartes ${r.rejected}")
            }
        }
    }

    /** Debuts des defilements et changements de page (heure locale), un par rafale d'evenements. */
    private fun cuts(file: File): List<LocalTime> {
        if (!file.exists()) return emptyList()
        return file.readLines().mapNotNull { l -> l.trim().substringBefore(' ').takeIf { it.isNotEmpty() }?.let { LocalTime.parse(it) } }.sorted()
    }

    private fun millis(a: LocalTime, b: LocalTime) = java.time.Duration.between(a, b).toMillis()

    /**
     * Rejoue la logique de l'appli video par video : le flou couvre toute la video, il est garde apres deux images
     * floutees en 4 s (captures faites 400 ms au moins apres un defilement), et part apres 4 analyses sans rien et
     * 4 s sans detection. `near` : indice d'un reglage plus sensible (seuils abaisses) dont deux images en 4 s sur
     * la meme video suffisent aussi a la garder floutee (-1 : pas de cumul).
     */
    private fun simulate(outs: List<Out>, events: List<LocalTime>, near: Int): String {
        val player = outs.filter { o -> o.frame.nodes.any { n -> n.box.intersect(o.frame.win)?.let { it.area >= o.frame.win.area * 0.4 } == true } }
            .sortedBy { it.frame.time }
        // Une video = les captures entre deux evenements, de la meme etiquette.
        val segments = ArrayList<MutableList<Out>>()
        var lastCut: LocalTime? = null
        for (o in player) {
            val cut = events.lastOrNull { it <= o.frame.time }
            val seg = segments.lastOrNull()
            if (seg == null || cut != lastCut || seg.last().label != o.label || millis(seg.last().frame.time, o.frame.time) > 8000) segments += mutableListOf(o) else seg += o
            lastCut = cut
        }
        var ouiVideos = 0
        var ouiSeen = 0
        val delays = ArrayList<Long>()
        var ouiShown = 0
        var ouiFrames = 0
        var nonVideos = 0
        var nonBlurred = 0
        var nonFrames = 0
        for (seg in segments) {
            val label = seg.first().label
            if (label != "oui" && label != "non") continue
            var sticky = false
            var stickyLastHit = LocalTime.MIN
            var stickyClean = 0
            var evidenceAt: LocalTime? = null
            var firstShown: LocalTime? = null
            var shownCount = 0
            for (o in seg) {
                val t = o.frame.time
                val cut = events.lastOrNull { it <= t }
                val settled = cut == null || millis(cut, t) >= 400
                val hit = o.blurred[0]
                val weak = near >= 0 && o.blurred[near]
                var shown: Boolean
                if (hit || weak) {
                    if (sticky) {
                        stickyLastHit = t
                        stickyClean = 0
                    } else if (settled) {
                        val prev = evidenceAt
                        if (prev != null && millis(prev, t) <= 4000 && (hit || near >= 0)) {
                            sticky = true
                            stickyLastHit = t
                            stickyClean = 0
                        }
                        evidenceAt = t
                    }
                }
                if (hit) {
                    shown = true
                } else if (sticky && (stickyClean + 1 < 4 || millis(stickyLastHit, t) < 4000)) {
                    stickyClean++
                    shown = true
                } else {
                    sticky = false
                    shown = sticky
                }
                if (shown) {
                    shownCount++
                    if (firstShown == null) firstShown = t
                }
            }
            if (label == "oui") {
                ouiVideos++
                ouiFrames += seg.size
                ouiShown += shownCount
                firstShown?.let {
                    ouiSeen++
                    delays += millis(seg.first().frame.time, it)
                }
            } else {
                nonVideos++
                nonFrames += seg.size
                if (shownCount > 0) nonBlurred++
            }
        }
        val median = delays.sorted().let { if (it.isEmpty()) 0 else it[it.size / 2] }
        return "oui : $ouiSeen/$ouiVideos videos floutees, ${if (ouiFrames == 0) 0 else 100 * ouiShown / ouiFrames} % du temps, " +
            "delai median ${median} ms | non : $nonBlurred/$nonVideos videos touchees"
    }

    private fun parse(txt: File): Frame? {
        val kv = HashMap<String, String>()
        val nodes = ArrayList<ScreenNode>()
        var phoneBlur = false
        txt.forEachLine { line ->
            val k = line.substringBefore('=')
            val v = line.substringAfter('=')
            when (k) {
                "node" -> {
                    val p = v.split(',')
                    nodes += ScreenNode(Box(p[0].toInt(), p[1].toInt(), p[2].toInt(), p[3].toInt()), p[4] == "1")
                }
                "blur" -> phoneBlur = true
                else -> kv[k] = v
            }
        }
        val image = File(txt.parentFile, txt.name.removeSuffix(".txt") + ".jpg")
        if (!image.exists()) return null
        val w = kv["win"]?.split(',')?.map { it.toInt() } ?: return null
        val ms = txt.name.substringBefore('_').toLongOrNull() ?: return null
        val time = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalTime()
        return Frame(txt.name.removeSuffix(".txt"), time, kv["pkg"].orEmpty(), Box(w[0], w[1], w[2], w[3]), nodes, phoneBlur, image)
    }

    private fun labels(file: File): (Frame) -> String {
        val ranges = ArrayList<Triple<LocalTime, LocalTime, String>>()
        val single = HashMap<String, String>()
        if (file.exists()) {
            file.readLines().map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }.forEach { line ->
                val (what, label) = line.split(Regex("\\s+"), limit = 2).let { it[0] to it.getOrElse(1) { "ignore" }.trim() }
                if ('-' in what && ':' in what) {
                    ranges += Triple(LocalTime.parse(what.substringBefore('-')), LocalTime.parse(what.substringAfter('-')), label)
                } else {
                    single[what] = label
                }
            }
        }
        return { f -> single[f.name] ?: ranges.lastOrNull { f.time >= it.first && f.time <= it.second }?.third ?: "ignore" }
    }
}
