package com.focus.core

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * Repartition des sorties du modele homme / femme par groupe de photos du banc d'essai
 * (sert a choisir les seuils de FaceRefiner).
 * gradle :core:test --tests "*FaceGenderStatsTest*" --rerun -Dfocus.facestats=<dossier du banc>
 */
class FaceGenderStatsTest {
    @Test
    fun stats() {
        val dir = File(System.getProperty("focus.facestats").orEmpty())
        assumeTrue("Pas de dossier (-Dfocus.facestats)", dir.isDirectory)
        val model = File(System.getProperty("focus.model").orEmpty())
        val genderModel = File(System.getProperty("focus.gendermodel").orEmpty())
        val bins = floatArrayOf(0.05f, 0.1f, 0.2f, 0.3f, 0.4f, 0.5f, 0.65f, 1.01f)
        val gender = JvmFaceGender(genderModel)
        JvmDetector(model).use { det ->
            for (group in dir.listFiles { f -> f.isDirectory }.orEmpty().sortedBy { it.name }) {
                val counts = IntArray(bins.size)
                val examples = ArrayList<String>()
                for (f in group.listFiles { f -> f.extension.lowercase() in setOf("jpg", "jpeg", "png") }.orEmpty().sortedBy { it.name }) {
                    val src = try { ImageIO.read(f) } catch (_: Exception) { null } ?: continue
                    val img = BufferedImage(src.width, src.height, BufferedImage.TYPE_INT_RGB).apply {
                        createGraphics().apply { color = Color.WHITE; fillRect(0, 0, width, height); drawImage(src, 0, 0, null); dispose() }
                    }
                    val faces = det.detect(img, Box(0, 0, img.width, img.height))
                        .filter { (it.cls == NudeLabels.FACE_MALE || it.cls == NudeLabels.FACE_FEMALE) && it.score >= 0.5f }
                    val unique = ArrayList<Detection>()
                    for (d in faces.sortedByDescending { it.score }) if (unique.none { YoloDecoder.iou(it, d) > 0.4f }) unique += d
                    for (d in unique) {
                        val p = gender.maleProbability(img, Box.of(d)) ?: continue
                        val i = bins.indexOfFirst { p < it }
                        counts[i]++
                        if (p in 0.2f..0.65f && examples.size < 12) examples += "%s %.0f%%".format(f.name, p * 100)
                    }
                }
                println(String.format("%-20s <5%%:%4d  5-10:%4d  10-20:%4d  20-30:%4d  30-40:%4d  40-50:%4d  50-65:%4d  >65:%4d",
                    group.name, counts[0], counts[1], counts[2], counts[3], counts[4], counts[5], counts[6], counts[7]))
                if (examples.isNotEmpty()) println("      entre 20 et 65 % : " + examples.joinToString())
            }
        }
        gender.close()
    }
}
