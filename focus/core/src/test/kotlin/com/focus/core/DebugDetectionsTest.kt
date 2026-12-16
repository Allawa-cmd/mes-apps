package com.focus.core

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * Affiche les detections brutes (et le genre deduit) pour quelques photos.
 * gradle :core:test --tests "*DebugDetectionsTest*" --rerun -Dfocus.debug=<fichier1>;<fichier2>
 */
class DebugDetectionsTest {
    @Test
    fun dump() {
        val list = System.getProperty("focus.debug").orEmpty()
        assumeTrue("Rien a analyser (-Dfocus.debug)", list.isNotBlank())
        val model = File(System.getProperty("focus.model").orEmpty())
        val genderModel = File(System.getProperty("focus.gendermodel").orEmpty())
        val gender = if (genderModel.exists()) JvmFaceGender(genderModel) else null
        JvmDetector(model).use { det ->
            for (path in list.split(';').filter { it.isNotBlank() }) {
                val src = ImageIO.read(File(path)) ?: continue
                val img = BufferedImage(src.width, src.height, BufferedImage.TYPE_INT_RGB).apply {
                    createGraphics().apply { color = Color.WHITE; fillRect(0, 0, width, height); drawImage(src, 0, 0, null); dispose() }
                }
                val rawDets = det.detect(img, Box(0, 0, img.width, img.height))
                println("=== ${File(path).name} (${img.width}x${img.height})")
                rawDets.filter { it.cls == NudeLabels.FACE_MALE || it.cls == NudeLabels.FACE_FEMALE }.forEach { f ->
                    val p = gender?.maleProbability(img, Box.of(f))
                    println(String.format("   visage NudeNet %-11s %.2f -> modele specialise : homme a %s", f.label, f.score, p?.let { "%.0f %%".format(it * 100) } ?: "?"))
                }
                val dets = FaceRefiner.refine(rawDets, gender?.forImage(img)).sortedBy { it.cls }
                for (d in dets) {
                    val g = NsfwRules.genderOf(d, dets)
                    println(String.format("   %-26s %.2f  [%4.0f,%4.0f - %4.0f,%4.0f]  genre=%s", d.label, d.score, d.x1, d.y1, d.x2, d.y2, g))
                }
                val v = NsfwRules.evaluate(dets)
                println("   -> nsfw=${v.nsfw} raison=${v.reason}")
            }
        }
    }

    /**
     * Rejoue l'analyse du telephone sur une vraie capture d'ecran, zone par zone.
     * -Dfocus.screen=<capture.png> -Dfocus.nodes=g,h,d,b;g,h,d,b (images de l'arbre d'accessibilite)
     */
    @Test
    fun screen() {
        val path = System.getProperty("focus.screen").orEmpty()
        assumeTrue("Pas de capture (-Dfocus.screen)", path.isNotBlank())
        val src = ImageIO.read(File(path))
        val img = BufferedImage(src.width, src.height, BufferedImage.TYPE_INT_RGB).apply {
            createGraphics().apply { drawImage(src, 0, 0, null); dispose() }
        }
        val nodes = System.getProperty("focus.nodes").orEmpty().split(';').filter { it.isNotBlank() }.map { s ->
            val p = s.split(',').map { it.trim().toInt() }
            ScreenNode(Box(p[0], p[1], p[2], p[3]), video = false)
        }
        val win = Box(0, 0, img.width, img.height)
        val genderModel = File(System.getProperty("focus.gendermodel").orEmpty())
        val gender = if (genderModel.exists()) JvmFaceGender(genderModel) else null
        val old = NsfwRules.Config(
            femaleGenitaliaCovered = 0.74f, femaleGenitaliaCoveredUnknown = 0.78f,
            femaleBreastCoveredWithBelly = 0.70f, femaleBreastCoveredWithOther = 0.60f,
            femaleBreastCoveredAlone = 0.85f, unknownPenalty = 0.05f,
        )
        JvmDetector(File(System.getProperty("focus.model").orEmpty())).use { det ->
            for ((name, cfg, maxRegions) in listOf(Triple("ancien (6 zones)", old, 6), Triple("nouveau (9 zones)", NsfwRules.Config(), 9))) {
                println("===== $name")
                val faceGender = gender?.forImage(img)
                val result = ScreenAnalyzer.analyze(win, nodes, RegionDetector { r ->
                    val d = det.detect(img, r)
                    val refined = FaceRefiner.refine(d, faceGender)
                    val hits = NsfwRules.evaluate(refined, cfg).hits
                    println("   zone [${r.left},${r.top} - ${r.right},${r.bottom}] : " +
                        refined.filter { it.score >= 0.3f }.sortedByDescending { it.score }
                            .joinToString { "%s %.2f@%.0f,%.0f".format(it.label, it.score, it.cx, it.cy) })
                    if (hits.isNotEmpty()) println("      retenu : " + hits.joinToString { "%s %.2f".format(it.label, it.score) })
                    d
                }, faceGender, cfg, maxRegions)
                println("   -> flous : " + result.blurBoxes.joinToString { "[${it.left},${it.top} - ${it.right},${it.bottom}]" } +
                    "  ecartes=${result.rejected}  passages=${result.inferences}")
            }
        }
    }
}
