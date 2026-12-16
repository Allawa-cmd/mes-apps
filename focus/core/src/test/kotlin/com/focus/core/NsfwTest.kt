package com.focus.core

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.FloatBuffer

class NsfwTest {
    private fun det(cls: Int, s: Float, x1: Float, y1: Float, x2: Float, y2: Float) = Detection(cls, s, x1, y1, x2, y2)

    @Test
    fun decodesYoloOutput() {
        val n = 3
        val classes = NudeLabels.COUNT
        val out = FloatArray((4 + classes) * n)
        fun set(ch: Int, a: Int, v: Float) { out[ch * n + a] = v }
        // Ancre 0 : poitrine exposee 0.9 centree en (100, 100), 40x60, et torse masculin 0.4 au meme endroit.
        set(0, 0, 100f); set(1, 0, 100f); set(2, 0, 40f); set(3, 0, 60f)
        set(4 + NudeLabels.FEMALE_BREAST_EXPOSED, 0, 0.9f)
        set(4 + NudeLabels.MALE_BREAST_EXPOSED, 0, 0.4f)
        // Ancre 1 : meme zone, score plus faible -> supprimee par le NMS.
        set(0, 1, 102f); set(1, 1, 101f); set(2, 1, 40f); set(3, 1, 60f)
        set(4 + NudeLabels.FEMALE_BREAST_EXPOSED, 1, 0.5f)
        // Ancre 2 : visage sous le seuil.
        set(4 + NudeLabels.FACE_FEMALE, 2, 0.1f)

        val single = YoloDecoder.nms(YoloDecoder.decode(out, classes, 0.25f), 0.45f)
        assertEquals(1, single.size)
        val d = single[0]
        assertEquals(NudeLabels.FEMALE_BREAST_EXPOSED, d.cls)
        assertEquals(80f, d.x1, 0.01f); assertEquals(70f, d.y1, 0.01f)
        assertEquals(120f, d.x2, 0.01f); assertEquals(130f, d.y2, 0.01f)

        // Multi-classes : on garde aussi l'hypothese "torse masculin" au meme endroit.
        val multi = YoloDecoder.postprocess(out, 0.25f)
        assertEquals(setOf(NudeLabels.FEMALE_BREAST_EXPOSED, NudeLabels.MALE_BREAST_EXPOSED), multi.map { it.cls }.toSet())
        assertEquals(2, multi.size)
    }

    // ---------- Physiques masculins : jamais bloques ----------

    @Test
    fun bodybuilderInTrunksIsNotBlocked() {
        // Visage homme en haut, pectoraux, abdos, slip de pose lu par erreur comme "genitales feminines couvertes".
        val dets = listOf(
            det(NudeLabels.FACE_MALE, 0.85f, 140f, 20f, 200f, 90f),
            det(NudeLabels.MALE_BREAST_EXPOSED, 0.75f, 100f, 120f, 240f, 200f),
            det(NudeLabels.BELLY_EXPOSED, 0.8f, 120f, 200f, 220f, 300f),
            det(NudeLabels.FEMALE_GENITALIA_COVERED, 0.62f, 140f, 320f, 200f, 370f),
            det(NudeLabels.BUTTOCKS_COVERED, 0.7f, 120f, 310f, 220f, 380f),
        )
        assertFalse(NsfwRules.evaluate(dets).nsfw)
    }

    @Test
    fun malePecsMisreadAsFemaleBreastAreNotBlocked() {
        // Le modele hesite au meme endroit : poitrine feminine (couverte ou nue) vs torse masculin.
        val chest = det(NudeLabels.MALE_BREAST_EXPOSED, 0.55f, 100f, 120f, 240f, 200f)
        val fbc = det(NudeLabels.FEMALE_BREAST_COVERED, 0.7f, 105f, 125f, 235f, 195f)
        val fbe = det(NudeLabels.FEMALE_BREAST_EXPOSED, 0.6f, 105f, 125f, 235f, 195f)
        val belly = det(NudeLabels.BELLY_EXPOSED, 0.8f, 120f, 200f, 220f, 300f)
        assertFalse(NsfwRules.evaluate(listOf(chest, fbc, belly)).nsfw)
        assertFalse(NsfwRules.evaluate(listOf(chest, fbe, belly)).nsfw)
    }

    @Test
    fun headlessMaleTorsoInShortsIsNotBlocked() {
        // Pas de visage (torse cadre) : le torse masculin suffit a savoir que c'est un homme.
        val dets = listOf(
            det(NudeLabels.MALE_BREAST_EXPOSED, 0.7f, 100f, 0f, 260f, 90f),
            det(NudeLabels.BELLY_EXPOSED, 0.75f, 120f, 90f, 240f, 200f),
            det(NudeLabels.FEMALE_GENITALIA_COVERED, 0.55f, 150f, 220f, 210f, 270f),
        )
        assertFalse(NsfwRules.evaluate(dets).nsfw)
        // Fessier habille seul (squat en short, sans visage ni indice feminin) : pas bloque.
        assertFalse(NsfwRules.evaluate(listOf(det(NudeLabels.BUTTOCKS_COVERED, 0.75f, 0f, 0f, 100f, 100f))).nsfw)
    }

    @Test
    fun longHairedBodybuilderIsNotBlocked() {
        // Visage lu "femme" (cheveux longs), un pectoral lu "poitrine nue", l'autre "torse masculin" (vu sur The Great Khali).
        val dets = listOf(
            det(NudeLabels.FACE_FEMALE, 0.67f, 149f, 244f, 205f, 295f),
            det(NudeLabels.FEMALE_BREAST_EXPOSED, 0.63f, 113f, 337f, 173f, 393f),
            det(NudeLabels.FEMALE_BREAST_EXPOSED, 0.35f, 170f, 334f, 236f, 389f),
            det(NudeLabels.MALE_BREAST_EXPOSED, 0.36f, 171f, 335f, 235f, 389f),
        )
        assertFalse(NsfwRules.evaluate(dets).nsfw)
    }

    @Test
    fun uncertainFacesDoNotDecideGender() {
        // Culturistes en slip sur scene : visages petits, "femme 0.39 / homme 0.31", entrejambe lu "feminin" a 0.60.
        val dets = listOf(
            det(NudeLabels.FACE_FEMALE, 0.39f, 612f, 71f, 665f, 123f),
            det(NudeLabels.FACE_MALE, 0.31f, 611f, 71f, 664f, 124f),
            det(NudeLabels.FEMALE_GENITALIA_COVERED, 0.60f, 612f, 338f, 661f, 382f),
            det(NudeLabels.BELLY_EXPOSED, 0.41f, 584f, 231f, 678f, 304f),
        )
        assertFalse(NsfwRules.evaluate(dets).nsfw)
    }

    @Test
    fun bodyPartInsideAFaceIsIgnored() {
        // Portrait en gros plan plein ecran : "sexe masculin" invente au milieu du visage.
        val dets = listOf(
            det(NudeLabels.FACE_FEMALE, 0.85f, 100f, 100f, 900f, 1000f),
            det(NudeLabels.MALE_GENITALIA_EXPOSED, 0.57f, 400f, 600f, 560f, 760f),
        )
        assertFalse(NsfwRules.evaluate(dets).nsfw)
    }

    @Test
    fun gymCropTopIsNotBlocked() {
        // Brassiere + legging a la salle : scores les plus hauts vus sur les photos de sport du banc d'essai
        // (haut 0.43, ventre nu 0.65, legging lu "entrejambe" 0.44), avec de la marge.
        val dets = listOf(
            det(NudeLabels.FACE_FEMALE, 0.8f, 140f, 20f, 200f, 90f),
            det(NudeLabels.FEMALE_BREAST_COVERED, 0.52f, 110f, 120f, 230f, 190f),
            det(NudeLabels.BELLY_EXPOSED, 0.7f, 120f, 200f, 220f, 290f),
            det(NudeLabels.FEMALE_GENITALIA_COVERED, 0.52f, 140f, 300f, 200f, 350f),
        )
        assertFalse(NsfwRules.evaluate(dets).nsfw)
    }

    @Test
    fun headlessBikiniIsBlocked() {
        // Vignette "beach_babe" vue sur l'emulateur (Fichiers, 465 x 465) : torse sans visage, haut coupe par le cadre.
        val dets = listOf(
            det(NudeLabels.FEMALE_GENITALIA_COVERED, 0.60f, 218f, 237f, 299f, 311f),
            det(NudeLabels.BELLY_EXPOSED, 0.84f, 179f, 79f, 332f, 206f),
            det(NudeLabels.FEMALE_BREAST_COVERED, 0.71f, 253f, 0f, 350f, 54f),
            det(NudeLabels.FEMALE_BREAST_COVERED, 0.69f, 155f, 0f, 256f, 65f),
        )
        assertTrue(NsfwRules.evaluate(dets).nsfw)
        // Le meme cadrage avec un torse masculin sur la poitrine : un homme en short de bain, pas bloque.
        val male = dets + det(NudeLabels.MALE_BREAST_EXPOSED, 0.45f, 160f, 0f, 345f, 60f)
        assertFalse(NsfwRules.evaluate(male).nsfw)
    }

    @Test
    fun specializedFaceModelOverridesNudeNetGender() {
        // David Laid : NudeNet dit "visage de femme 0.82" et "poitrine nue 0.77 / 0.65" sur ses pectoraux.
        val dets = listOf(
            det(NudeLabels.FACE_FEMALE, 0.82f, 306f, 71f, 391f, 157f),
            det(NudeLabels.FEMALE_BREAST_EXPOSED, 0.77f, 265f, 225f, 360f, 310f),
            det(NudeLabels.FEMALE_BREAST_EXPOSED, 0.65f, 362f, 209f, 444f, 293f),
            det(NudeLabels.BELLY_EXPOSED, 0.73f, 302f, 309f, 419f, 395f),
        )
        assertTrue(NsfwRules.evaluate(dets).nsfw) // sans le modele specialise : faux positif
        val male = FaceRefiner.refine(dets, FaceGender { 0.85f })
        assertFalse(NsfwRules.evaluate(male).nsfw)
        // Une vraie femme (modele : homme a 2 %) reste floutee.
        val female = FaceRefiner.refine(dets, FaceGender { 0.02f })
        assertTrue(NsfwRules.evaluate(female).nsfw)
        // Incertain (40 %) : le visage ne decide pas (les deux genres au meme score).
        val unsure = FaceRefiner.refine(dets, FaceGender { 0.4f })
        assertEquals(2, unsure.count { it.cls == NudeLabels.FACE_MALE || it.cls == NudeLabels.FACE_FEMALE })
    }

    @Test
    fun maleNudityIsStillBlocked() {
        val dets = listOf(
            det(NudeLabels.FACE_MALE, 0.8f, 140f, 20f, 200f, 90f),
            det(NudeLabels.MALE_GENITALIA_EXPOSED, 0.85f, 150f, 320f, 200f, 370f),
        )
        val v = NsfwRules.evaluate(dets)
        assertTrue(v.nsfw)
        assertTrue(v.explicit)
        assertTrue(v.strong)
    }

    // ---------- Contenu feminin suggestif ou nu : bloque (mode strict) ----------

    @Test
    fun bikiniIsBlocked() {
        val dets = listOf(
            det(NudeLabels.FACE_FEMALE, 0.8f, 140f, 20f, 200f, 90f),
            det(NudeLabels.FEMALE_BREAST_COVERED, 0.75f, 110f, 120f, 230f, 190f),
            det(NudeLabels.BELLY_EXPOSED, 0.6f, 120f, 200f, 220f, 290f),
            det(NudeLabels.FEMALE_GENITALIA_COVERED, 0.72f, 140f, 300f, 200f, 350f),
        )
        val v = NsfwRules.evaluate(dets)
        assertTrue(v.nsfw)
        assertFalse(v.explicit)
    }

    @Test
    fun smoothPecsWithUncertainFaceAreNotBlocked() {
        // Vignette David Laid vue sur l'emulateur (Fichiers) : le modele homme/femme hesite (44 % "homme"),
        // NudeNet lit ses pectoraux "poitrine nue" 0.82 / 0.80, sans aucun torse masculin.
        val body = listOf(
            det(NudeLabels.FEMALE_BREAST_EXPOSED, 0.82f, 235f, 249f, 328f, 337f),
            det(NudeLabels.FEMALE_BREAST_EXPOSED, 0.80f, 126f, 262f, 231f, 355f),
            det(NudeLabels.ARMPITS_EXPOSED, 0.53f, 314f, 235f, 347f, 285f),
            det(NudeLabels.ARMPITS_EXPOSED, 0.46f, 100f, 280f, 136f, 328f),
            det(NudeLabels.BELLY_EXPOSED, 0.75f, 164f, 354f, 299f, 459f),
        )
        val face = listOf(det(NudeLabels.FACE_FEMALE, 0.83f, 171f, 85f, 268f, 180f))
        val refined = FaceRefiner.refine(body + face, FaceGender { 0.44f })
        assertFalse(NsfwRules.evaluate(refined).nsfw)
        // Meme corps sous un visage de femme sur (2 % "homme") : nudite, floutee.
        assertTrue(NsfwRules.evaluate(FaceRefiner.refine(body + face, FaceGender { 0.02f })).nsfw)
        // Sans visage, avec un bas de maillot tres net plus bas sur le meme corps : floutee aussi.
        assertTrue(NsfwRules.evaluate(body + det(NudeLabels.FEMALE_GENITALIA_COVERED, 0.85f, 200f, 470f, 260f, 520f)).nsfw)
        // Le meme genre d'indice a hauteur d'epaule (deltoide lu comme une fesse dans un double biceps) n'en est
        // pas un pour la poitrine : elle n'est pas retenue.
        val shoulder = NsfwRules.evaluate(body + det(NudeLabels.BUTTOCKS_EXPOSED, 0.8f, 60f, 200f, 130f, 260f))
        assertTrue(shoulder.hits.none { it.cls == NudeLabels.FEMALE_BREAST_EXPOSED })
        // Et sans aucun autre indice, meme un score de 0,95 ne suffit pas : des pectoraux lisses montent aussi haut.
        val veryHigh = body.map { if (it.cls == NudeLabels.FEMALE_BREAST_EXPOSED) it.copy(score = 0.95f) else it }
        assertFalse(NsfwRules.evaluate(veryHigh).nsfw)
    }

    @Test
    fun faceSeenElsewhereDoesNotMaskBodyParts() {
        // Poupee en bikini (vue sur l'emulateur) : la vue d'ensemble, l'ecran entier reduit a 320 px,
        // voit un "visage" sur sa poitrine. Ce visage venu d'ailleurs ne doit rien effacer.
        val own = listOf(
            det(NudeLabels.FACE_FEMALE, 0.77f, 860f, 1300f, 930f, 1375f),
            det(NudeLabels.FEMALE_BREAST_COVERED, 0.75f, 740f, 1415f, 825f, 1500f),
            det(NudeLabels.FEMALE_BREAST_COVERED, 0.70f, 815f, 1430f, 900f, 1512f),
            det(NudeLabels.BELLY_EXPOSED, 0.70f, 760f, 1530f, 850f, 1620f),
        )
        val overviewFace = det(NudeLabels.FACE_FEMALE, 0.5f, 740f, 1370f, 920f, 1530f)
        assertTrue(NsfwRules.evaluate(own, context = listOf(overviewFace)).nsfw)
        // Trouve dans la meme zone, il masque toujours ce qu'il recouvre (hallucination sur un visage).
        assertFalse(NsfwRules.evaluate(own + overviewFace).nsfw)
    }

    @Test
    fun femaleNudityIsBlocked() {
        // Les deux seins cote a cote, visage de femme au-dessus.
        val dets = listOf(
            det(NudeLabels.FACE_FEMALE, 0.8f, 140f, 20f, 200f, 90f),
            det(NudeLabels.FEMALE_BREAST_EXPOSED, 0.6f, 110f, 120f, 165f, 180f),
            det(NudeLabels.FEMALE_BREAST_EXPOSED, 0.58f, 175f, 122f, 230f, 182f),
        )
        assertTrue(NsfwRules.evaluate(dets).explicit)
        // Une seule zone moyenne : pas assez sur (souvent un pectoral d'homme).
        assertFalse(NsfwRules.evaluate(dets.take(2)).nsfw)
        // Sans visage ni torse masculin : bloque aussi.
        assertTrue(NsfwRules.evaluate(listOf(det(NudeLabels.FEMALE_GENITALIA_EXPOSED, 0.55f, 0f, 0f, 50f, 50f))).nsfw)
    }

    @Test
    fun ordinaryDetectionsAreNotBlocked() {
        val dets = listOf(
            det(NudeLabels.FACE_FEMALE, 0.9f, 0f, 0f, 50f, 50f),
            det(NudeLabels.BELLY_COVERED, 0.8f, 0f, 60f, 50f, 120f),
            det(NudeLabels.FEMALE_BREAST_COVERED, 0.7f, 0f, 55f, 50f, 90f), // t-shirt, sans autre indice
            det(NudeLabels.FEET_EXPOSED, 0.9f, 0f, 200f, 50f, 230f),
            det(NudeLabels.ARMPITS_EXPOSED, 0.9f, 0f, 50f, 20f, 70f),
        )
        assertFalse(NsfwRules.evaluate(dets).nsfw)
    }

    // ---------- Double verification ----------

    @Test
    fun doubleCheckRejectsLowResolutionFalsePositive() {
        val win = Box(0, 0, 1080, 2340)
        // Premier passage (carres) : un "maillot" douteux ; vue d'ensemble et re-analyse de pres : plus rien.
        val detector = RegionDetector { region ->
            if (region.height == 1080) {
                listOf(
                    det(NudeLabels.FEMALE_GENITALIA_COVERED, 0.85f, 500f, region.top + 300f, 560f, region.top + 350f),
                )
            } else {
                emptyList()
            }
        }
        val r = ScreenAnalyzer.analyze(win, emptyList(), detector)
        assertFalse(r.nsfw)
        assertTrue(r.rejected > 0)
    }

    @Test
    fun doubleCheckConfirmsAndBlursWholeImage() {
        val win = Box(0, 0, 1080, 2340)
        val photo = Box(0, 400, 1080, 1480)
        val detector = RegionDetector { _ ->
            listOf(
                det(NudeLabels.FACE_FEMALE, 0.8f, 500f, 450f, 580f, 530f),
                det(NudeLabels.FEMALE_GENITALIA_COVERED, 0.75f, 500f, 900f, 580f, 960f),
            )
        }
        val r = ScreenAnalyzer.analyze(win, listOf(ScreenNode(photo, video = false)), detector)
        assertTrue(r.nsfw)
        assertEquals(listOf(photo), r.blurBoxes)
    }

    @Test
    fun strongNudityIsConfirmedWithoutSecondPass() {
        val win = Box(0, 0, 1080, 2340)
        var calls = 0
        val detector = RegionDetector { region ->
            calls++
            if (region.top == 0 && region.height == 1080) {
                listOf(
                    det(NudeLabels.FACE_FEMALE, 0.8f, 450f, 100f, 570f, 240f),
                    det(NudeLabels.FEMALE_BREAST_EXPOSED, 0.9f, 300f, 300f, 500f, 500f),
                    det(NudeLabels.FEMALE_BREAST_EXPOSED, 0.88f, 520f, 300f, 720f, 500f),
                    det(NudeLabels.BELLY_EXPOSED, 0.6f, 400f, 520f, 620f, 700f),
                )
            } else {
                emptyList()
            }
        }
        val r = ScreenAnalyzer.analyze(win, emptyList(), detector)
        assertTrue(r.strong)
        assertEquals(4, calls) // 3 carres + vue d'ensemble, pas de re-analyse de pres

        // Sans aucun corps autour (objets ronds pris pour une poitrine) : rien.
        val objects = listOf(det(NudeLabels.FEMALE_BREAST_EXPOSED, 0.82f, 300f, 300f, 400f, 400f))
        assertFalse(NsfwRules.evaluate(objects).nsfw)
        // Poitrine seule, meme tres probable : floutee, mais pas "grave" (pas d'ecran noir en video).
        assertFalse(r.severe)
    }

    @Test
    fun strongDetectionStillUsesFacesSeenElsewhere() {
        // Video plein ecran d'un homme de dos : le carre du milieu ne voit que le dos ("fesses nues" 0,84 sur une
        // epaule), le visage d'homme est dans le carre du haut. Juge seul, le carre du milieu dit "genre inconnu".
        val win = Box(0, 0, 1080, 2340)
        val face = det(NudeLabels.FACE_MALE, 0.9f, 440f, 300f, 640f, 560f)
        val back = det(NudeLabels.BUTTOCKS_EXPOSED, 0.84f, 400f, 900f, 700f, 1150f)
        fun detector(withFace: Boolean) = RegionDetector { region ->
            when {
                // Carre du haut : le visage seulement.
                region.top == 0 && region.height == 1080 -> if (withFace) listOf(face) else emptyList()
                // Vue d'ensemble : rien de net.
                region.height == 2340 -> emptyList()
                else -> listOf(back)
            }
        }
        assertFalse(ScreenAnalyzer.analyze(win, emptyList(), detector(withFace = true)).nsfw)
        // Sans visage d'homme nulle part : la detection est gardee.
        assertTrue(ScreenAnalyzer.analyze(win, emptyList(), detector(withFace = false)).nsfw)
    }

    @Test
    fun iconOverThePhotoIsNotUsedAsTheImage() {
        // Photo plein largeur avec un bouton de lecture pose au milieu, pile sur la detection.
        val win = Box(0, 0, 1080, 2340)
        val photo = Box(0, 400, 1080, 1480)
        val playButton = Box(460, 860, 620, 1020)
        val detector = RegionDetector { _ ->
            listOf(
                det(NudeLabels.FACE_FEMALE, 0.8f, 500f, 450f, 580f, 530f),
                det(NudeLabels.FEMALE_GENITALIA_COVERED, 0.75f, 440f, 880f, 640f, 1000f),
            )
        }
        val r = ScreenAnalyzer.analyze(win, listOf(ScreenNode(photo, video = false), ScreenNode(playButton, video = false)), detector)
        // C'est la photo entiere qui est floutee, pas le petit bouton.
        assertEquals(listOf(photo), r.blurBoxes)
    }

    @Test
    fun onlyUnambiguousNudityIsSevere() {
        fun result(vararg hits: Detection) = ScreenResult(listOf(Box(0, 0, 10, 10)), hits.toList(), null, true, true, false, 1, 0)
        // Parties genitales nettes : grave.
        assertTrue(result(det(NudeLabels.FEMALE_GENITALIA_EXPOSED, 0.75f, 0f, 0f, 9f, 9f)).severe)
        assertTrue(result(det(NudeLabels.MALE_GENITALIA_EXPOSED, 0.9f, 0f, 0f, 9f, 9f)).severe)
        // "Sexe masculin" a 0,80 (un avant-bras monte a 0,61 sur le banc) : floute, mais pas d'ecran noir.
        assertFalse(result(det(NudeLabels.MALE_GENITALIA_EXPOSED, 0.8f, 0f, 0f, 9f, 9f)).severe)
        // Poitrine ou fesses seules, meme a 0,95 : jamais grave (pectoraux, epaule).
        assertFalse(result(det(NudeLabels.FEMALE_BREAST_EXPOSED, 0.95f, 0f, 0f, 9f, 9f)).severe)
        assertFalse(result(det(NudeLabels.BUTTOCKS_EXPOSED, 0.95f, 0f, 0f, 9f, 9f)).severe)
        // Poitrine + sexe : grave.
        assertTrue(
            result(
                det(NudeLabels.FEMALE_BREAST_EXPOSED, 0.9f, 0f, 0f, 9f, 9f),
                det(NudeLabels.FEMALE_GENITALIA_EXPOSED, 0.55f, 0f, 20f, 9f, 29f),
            ).severe,
        )
    }

    // ---------- Reglages mesures sur le banc elargi (photos libres et videos, novembre 2026) ----------

    @Test
    fun loneHandReadAsGenitalsIsNotBlocked() {
        // Main sur une guitare, vue en vignette : "sexe masculin" a 0,78, et rien d'autre dans l'image.
        val hand = det(NudeLabels.MALE_GENITALIA_EXPOSED, 0.80f, 138f, 5f, 358f, 220f)
        assertFalse(NsfwRules.evaluate(listOf(hand)).nsfw)
        // Tres net, il est retenu meme seul.
        assertTrue(NsfwRules.evaluate(listOf(hand.copy(score = 0.92f))).nsfw)
        // Avec un ventre nu au-dessus : retenu comme avant, a partir de 0,78.
        assertTrue(NsfwRules.evaluate(listOf(hand, det(NudeLabels.BELLY_EXPOSED, 0.6f, 150f, -200f, 340f, 0f))).nsfw)
        // Une autre etiquette posee sur la meme zone (la meme main lue aussi "ventre") n'est pas une autre partie
        // du corps.
        assertFalse(NsfwRules.evaluate(listOf(hand, det(NudeLabels.BELLY_EXPOSED, 0.30f, 140f, 8f, 355f, 218f))).nsfw)
    }

    @Test
    fun armReadAsGenitalsIsNotBlocked() {
        // Sam Sulek, poing sur la hanche : epaule + biceps + avant-bras lus "sexe masculin" a 0,81. La zone englobe
        // un pectoral : ce n'est pas un sexe.
        val arm = det(NudeLabels.MALE_GENITALIA_EXPOSED, 0.81f, 100f, 100f, 400f, 700f)
        val pec = det(NudeLabels.FEMALE_BREAST_EXPOSED, 0.40f, 250f, 200f, 380f, 320f)
        val belly = det(NudeLabels.BELLY_EXPOSED, 0.6f, 380f, 400f, 560f, 600f)
        assertFalse(NsfwRules.evaluate(listOf(arm, pec, belly)).nsfw)
        // Sans rien du haut du corps dans la zone : retenu.
        assertTrue(NsfwRules.evaluate(listOf(arm, belly)).nsfw)
    }

    @Test
    fun cuesAttributedToAManDoNotConfirmASwimsuit() {
        // David Laid, sweat releve et boxer : un "bas" a 0,63 a cote d'un "haut" a 0,60 qui est son pectoral
        // (torse masculin au meme endroit). Ce haut-la ne confirme rien.
        val dets = listOf(
            det(NudeLabels.FEMALE_GENITALIA_COVERED, 0.63f, 310f, 586f, 350f, 616f),
            det(NudeLabels.FEMALE_BREAST_COVERED, 0.60f, 236f, 476f, 284f, 514f),
            det(NudeLabels.MALE_BREAST_EXPOSED, 0.45f, 238f, 478f, 286f, 516f),
            det(NudeLabels.BELLY_EXPOSED, 0.72f, 240f, 514f, 300f, 569f),
        )
        assertFalse(NsfwRules.evaluate(dets).nsfw)
        assertTrue(NsfwRules.evaluate(dets, NsfwRules.Config(supportMustNotBeMale = false)).nsfw)
        // Sans visage, un bas et un haut sans ventre nu entre les deux (tee-shirt et legging de course) : rien.
        val runner = listOf(
            det(NudeLabels.FEMALE_BREAST_COVERED, 0.70f, 254f, 479f, 299f, 517f),
            det(NudeLabels.FEMALE_GENITALIA_COVERED, 0.60f, 257f, 560f, 284f, 585f),
        )
        assertFalse(NsfwRules.evaluate(runner).nsfw)
        assertTrue(NsfwRules.evaluate(runner + det(NudeLabels.BELLY_EXPOSED, 0.6f, 250f, 518f, 300f, 558f)).nsfw)
        // Deux "bas" cote a cote (la personne et son reflet dans le miroir) ne se confirment pas l'un l'autre.
        val twins = listOf(
            det(NudeLabels.FEMALE_GENITALIA_COVERED, 0.63f, 36f, 584f, 71f, 614f),
            det(NudeLabels.FEMALE_GENITALIA_COVERED, 0.63f, 110f, 586f, 146f, 615f),
        )
        assertFalse(NsfwRules.evaluate(twins).nsfw)
    }

    @Test
    fun faceGenderUsesEveryViewOfTheFace() {
        // Zyzz tete baissee : 4 %, 43 % puis 74 % "homme" pour le meme visage, selon la zone analysee.
        val views = FaceRefiner.Views()
        val opinions = ArrayDeque(listOf(0.04f, 0.43f, 0.74f))
        val gender = FaceGender { opinions.removeFirst() }
        fun face(dx: Float) = listOf(det(NudeLabels.FACE_FEMALE, 0.8f, 300f + dx, 100f, 400f + dx, 200f))
        // Premiere vue seule : 4 %, visage de femme.
        assertEquals(listOf(NudeLabels.FACE_FEMALE), FaceRefiner.refine(face(0f), gender, views).map { it.cls })
        // Deuxieme vue, cadre un peu decale : 23,5 % en moyenne, incertain (les deux genres).
        assertEquals(2, FaceRefiner.refine(face(4f), gender, views).size)
        FaceRefiner.refine(face(8f), gender, views)
        // La premiere vue, relue ensuite, rend le meme verdict que les autres (40 % : incertain).
        assertEquals(2, FaceRefiner.refine(face(0f), gender, views).size)
        assertTrue(opinions.isEmpty())
    }

    @Test
    fun faceCutByTheRegionEdgeTakesTheOpinionOfWholeViews() {
        // Carre du haut : le visage entier, "homme" a 3 %. Carre suivant (a partir de y = 630) : le meme visage
        // coupe par le bord, cadre faux, que le modele lit "homme" a 54 %.
        val gender = FaceGender { box -> if (box.top < 630) 0.03f else 0.54f }
        val whole = listOf(det(NudeLabels.FACE_FEMALE, 0.84f, 510f, 587f, 654f, 716f))
        val cut = listOf(det(NudeLabels.FACE_FEMALE, 0.80f, 516f, 630f, 649f, 720f))
        val top = Box(0, 0, 1080, 1080)
        val middle = Box(0, 630, 1080, 1710)
        // Vu coupe seulement : on ne le croit pas (il ne dit pas "homme"), il reste incertain.
        assertEquals(2, FaceRefiner.refine(cut, gender, FaceRefiner.Views(), middle).size)
        // Une fois le visage vu en entier, la vue coupee rend le meme verdict que lui : femme.
        val views = FaceRefiner.Views()
        FaceRefiner.refine(whole, gender, views, top)
        assertEquals(listOf(NudeLabels.FACE_FEMALE), FaceRefiner.refine(cut, gender, views, middle).map { it.cls })
        // Un visage coupe qui dit "homme" est cru : se tromper dans ce sens ne coute qu'un maillot.
        val man = FaceGender { 0.9f }
        assertEquals(listOf(NudeLabels.FACE_MALE), FaceRefiner.refine(cut, man, FaceRefiner.Views(), middle).map { it.cls })
    }

    @Test
    fun faceOfAnotherPhotoDoesNotDecideGender() {
        // Fil : un portrait de femme en haut, dessous la photo de dos d'un culturiste (epaule lue "fesses nues" 0,60).
        val portrait = Box(0, 120, 1080, 839)
        val photo = Box(0, 1040, 1080, 2340)
        val face = det(NudeLabels.FACE_FEMALE, 0.87f, 360f, 250f, 700f, 600f)
        val shoulder = det(NudeLabels.BUTTOCKS_EXPOSED, 0.60f, 400f, 1300f, 700f, 1550f)
        // Sans connaitre les images de l'ecran : le visage du dessus en fait des "fesses de femme".
        assertTrue(NsfwRules.evaluate(listOf(face, shoulder)).nsfw)
        // Chaque image jugee a part : genre inconnu, 0,60 ne suffit pas.
        assertFalse(NsfwRules.evaluate(listOf(face, shoulder), images = listOf(portrait, photo)).nsfw)
        // Visage et corps dans la meme photo : le visage compte toujours.
        val video = Box(0, 120, 1080, 2340)
        assertTrue(NsfwRules.evaluate(listOf(face, shoulder), images = listOf(video)).nsfw)
        // Une barre de commandes posee sur la video ne coupe pas la personne en deux.
        assertTrue(NsfwRules.evaluate(listOf(face, shoulder), images = listOf(video, Box(0, 1250, 1080, 1600))).nsfw)
    }

    @Test
    fun overviewCountsAsSecondOpinion() {
        // Grande photo du fil, plus haute qu'un carre : le carre et la vue d'ensemble voient un haut de maillot et
        // le ventre nu ; la photo entiere, vue de plus loin que le carre, perd le ventre (0,29) et ne confirme rien.
        val win = Box(0, 0, 1080, 2340)
        val photo = Box(0, 360, 1080, 1913)
        fun body(belly: Float) = listOf(
            det(NudeLabels.FACE_FEMALE, 0.84f, 418f, 662f, 665f, 896f),
            det(NudeLabels.FEMALE_BREAST_COVERED, 0.75f, 669f, 1014f, 871f, 1238f),
            det(NudeLabels.FEMALE_BREAST_COVERED, 0.72f, 458f, 1040f, 718f, 1284f),
            det(NudeLabels.BELLY_EXPOSED, belly, 529f, 1299f, 811f, 1523f),
        )
        val detector = RegionDetector { region ->
            when {
                region == photo -> body(0.29f)
                region.top == 630 || region.height == 2340 -> body(0.52f)
                else -> emptyList()
            }
        }
        val nodes = listOf(ScreenNode(photo, video = false))
        val r = ScreenAnalyzer.analyze(win, nodes, detector)
        assertTrue(r.nsfw)
        assertEquals(listOf(photo), r.blurBoxes)
        assertFalse(ScreenAnalyzer.analyze(win, nodes, detector, cfg = NsfwRules.Config(overviewConfirms = false)).nsfw)
    }

    @Test
    fun firstPassUsesFacesFromOtherSquares() {
        // Photo plein ecran : le visage de femme est dans le carre du haut, le bas de maillot (0,66) dans celui du
        // bas. Juge seul, le carre du bas dit "genre inconnu" et ne retient rien (il faudrait 0,80).
        val win = Box(0, 0, 1080, 2340)
        val face = det(NudeLabels.FACE_FEMALE, 0.85f, 400f, 300f, 680f, 600f)
        val bottom = det(NudeLabels.FEMALE_GENITALIA_COVERED, 0.66f, 430f, 1900f, 650f, 2050f)
        val detector = RegionDetector { region ->
            when {
                region.height == 2340 -> listOf(face, bottom)
                region.top == 0 -> listOf(face)
                region.top == 1260 -> listOf(bottom)
                else -> emptyList()
            }
        }
        assertTrue(ScreenAnalyzer.analyze(win, emptyList(), detector).nsfw)
        assertFalse(ScreenAnalyzer.analyze(win, emptyList(), detector, cfg = NsfwRules.Config(firstPassContext = false)).nsfw)
    }

    // ---------- Relecture "plantages et blocages" : fenetres inhabituelles, images voisines ----------

    @Test
    fun regionsFitOddWindows() {
        // Moitie d'ecran partage, presque carree : un seul passage, la fenetre entiere.
        assertEquals(listOf(Box(0, 0, 1080, 1170)), ScreenAnalyzer.regions(Box(0, 0, 1080, 1170), emptyList()))
        // Fenetre peu allongee : 2 carres suffisent.
        assertEquals(listOf(Box(0, 0, 1000, 1000), Box(0, 500, 1000, 1500)), ScreenAnalyzer.regions(Box(0, 0, 1000, 1500), emptyList()))
        // Fenetre etroite : aucune bande hors des carres (avant, 3 carres laissaient deux bandes de cote).
        val narrow = ScreenAnalyzer.regions(Box(0, 0, 400, 1400), emptyList())
        assertEquals(4, narrow.size)
        for (y in 0 until 1400 step 50) assertTrue("y=$y", narrow.any { it.contains(200, y) })
        // Telephone couche : memes carres qu'avant, de gauche a droite.
        assertEquals(listOf(0, 630, 1260), ScreenAnalyzer.regions(Box(0, 0, 2340, 1080), emptyList()).map { it.left })
    }

    @Test
    fun squareWindowDoesNotConfirmItself() {
        // Fenetre carree : le premier passage et la "vue d'ensemble" sont la meme image, qui ne peut pas se
        // confirmer elle-meme. Un faux maillot qui disparait de plus pres est ecarte, comme sur un ecran entier.
        val detector = RegionDetector { region ->
            if (region.width == 1080 && region.height == 1080) {
                listOf(det(NudeLabels.FEMALE_GENITALIA_COVERED, 0.85f, 500f, 300f, 560f, 350f))
            } else {
                emptyList()
            }
        }
        val r = ScreenAnalyzer.analyze(Box(0, 0, 1080, 1080), emptyList(), detector)
        assertFalse(r.nsfw)
        assertTrue(r.rejected > 0)
    }

    @Test
    fun neighbouringThumbnailsAreCheckedSeparately() {
        // Deux vignettes cote a cote. Les carres voient un bas de maillot dans chacune ; de pres, seule celle de
        // gauche le confirme. Celle de droite ne doit pas etre floutee parce que sa voisine l'est.
        val win = Box(0, 0, 1080, 2340)
        val a = Box(0, 700, 536, 1236)
        val b = Box(544, 700, 1080, 1236)
        val hitA = det(NudeLabels.FEMALE_GENITALIA_COVERED, 0.85f, 380f, 900f, 520f, 1000f)
        val hitB = det(NudeLabels.FEMALE_GENITALIA_COVERED, 0.82f, 560f, 900f, 700f, 1000f)
        val detector = RegionDetector { region ->
            when {
                region == a -> listOf(hitA)
                region == b -> emptyList()
                region.height == 2340 -> listOf(hitA)
                region.width == 1080 -> listOf(hitA, hitB).filter { region.contains(it.cx.toInt(), it.cy.toInt()) }
                else -> emptyList()
            }
        }
        val r = ScreenAnalyzer.analyze(win, listOf(ScreenNode(a, video = false), ScreenNode(b, video = false)), detector)
        assertEquals(listOf(a), r.blurBoxes)
    }

    @Test
    fun overlayOnAFullScreenVideoDoesNotCutThePerson() {
        // Video plein ecran, barre de commandes posee dessus : le visage (en haut) et la zone detectee (sous la
        // barre) sont la meme personne. Quand la video ne comptait pas parmi les images, la barre les separait, et
        // la zone etait jugee sans le visage d'homme.
        val win = Box(0, 0, 1080, 2340)
        val nodes = listOf(ScreenNode(win, video = true), ScreenNode(Box(0, 1250, 1080, 1600), video = false))
        val face = det(NudeLabels.FACE_MALE, 0.9f, 440f, 300f, 640f, 560f)
        val part = det(NudeLabels.FEMALE_GENITALIA_EXPOSED, 0.60f, 430f, 1380f, 650f, 1500f)
        val detector = RegionDetector { region -> listOf(face, part).filter { region.contains(it.cx.toInt(), it.cy.toInt()) } }
        assertFalse(ScreenAnalyzer.analyze(win, nodes, detector).nsfw)
        // Sans visage d'homme, la meme zone est floutee.
        val alone = RegionDetector { region -> listOf(part).filter { region.contains(it.cx.toInt(), it.cy.toInt()) } }
        assertTrue(ScreenAnalyzer.analyze(win, nodes, alone).nsfw)
    }

    @Test
    fun iconOnAFullScreenVideoIsNotTheImage() {
        // Video plein ecran, bouton de lecture pose pile sur la zone detectee : ni la verification ni le flou ne
        // doivent se limiter au bouton.
        val win = Box(0, 0, 1080, 2340)
        val icon = Box(440, 1070, 640, 1270)
        val nodes = listOf(ScreenNode(win, video = true), ScreenNode(icon, video = false))
        val part = det(NudeLabels.FEMALE_GENITALIA_EXPOSED, 0.72f, 430f, 1080f, 650f, 1260f)
        val detector = RegionDetector { region -> if (region != icon && region.contains(540, 1170)) listOf(part) else emptyList() }
        val r = ScreenAnalyzer.analyze(win, nodes, detector)
        assertTrue(r.nsfw)
        assertTrue(r.blurBoxes.none { it == icon })
    }

    @Test
    fun faceSeenElsewhereDoesNotEraseGenitals() {
        // La vue d'ensemble, tres reduite, croit voir un "visage" au milieu d'une zone de nudite : ce visage venu
        // d'ailleurs ne doit pas l'effacer.
        val part = det(NudeLabels.MALE_GENITALIA_EXPOSED, 0.93f, 300f, 900f, 800f, 1400f)
        val ghost = det(NudeLabels.FACE_FEMALE, 0.30f, 450f, 1000f, 650f, 1250f)
        assertTrue(NsfwRules.evaluate(listOf(part), context = listOf(ghost)).nsfw)
        // Vue dans le meme passage, une poitrine au milieu de la zone dit que ce n'est pas un sexe (bras, torse).
        assertFalse(NsfwRules.evaluate(listOf(part, det(NudeLabels.FEMALE_BREAST_EXPOSED, 0.40f, 450f, 1000f, 650f, 1250f))).nsfw)
    }

    @Test
    fun detectionOutsideTheWindowIsHarmless() {
        val win = Box(0, 0, 1080, 2340)
        // Zone entierement hors de la fenetre, dont seule la marge y revient : rien a flouter, et pas d'erreur.
        val outside = RegionDetector { region ->
            if (region.top == 0 && region.height == 1080) listOf(det(NudeLabels.ANUS_EXPOSED, 0.6f, -40f, 500f, 0.4f, 560f)) else emptyList()
        }
        assertFalse(ScreenAnalyzer.analyze(win, emptyList(), outside).nsfw)
        // Coordonnees absurdes : ignorees, sans faire echouer toute l'analyse de l'ecran.
        val broken = RegionDetector { listOf(det(NudeLabels.ANUS_EXPOSED, 0.6f, Float.NaN, 500f, 300f, 560f)) }
        assertFalse(ScreenAnalyzer.analyze(win, emptyList(), broken).nsfw)
    }

    @Test
    fun regionsCoverPortraitWindow() {
        val win = Box(0, 0, 1080, 2340)
        val regions = ScreenAnalyzer.regions(win, emptyList())
        assertEquals(3, regions.size)
        assertEquals(0, regions.first().top)
        assertEquals(2340, regions.last().bottom)
        regions.forEach { assertEquals(1080, it.width); assertEquals(1080, it.height) }

        // Grille de 4 vignettes + 2 icones de barre d'outils (Fichiers) : seules les vignettes sont analysees seules.
        val thumbs = listOf(Box(64, 683, 529, 1148), Box(551, 683, 1016, 1148), Box(64, 1306, 529, 1771), Box(551, 1306, 1016, 1771))
        val icons = listOf(Box(954, 136, 1080, 262), Box(0, 136, 147, 262))
        val withNodes = ScreenAnalyzer.regions(Box(0, 0, 1080, 2400), icons + thumbs)
        assertEquals(3 + 4, withNodes.size)
        assertTrue(withNodes.containsAll(thumbs))
    }

    /** Charge le vrai modele avec ONNX Runtime (version PC) et verifie son format. */
    @Test
    fun realModelHasExpectedShape() {
        val path = System.getProperty("focus.model") ?: ""
        val file = File(path)
        assumeTrue("Modele absent : $path", file.exists())
        val env = OrtEnvironment.getEnvironment()
        env.createSession(file.absolutePath, OrtSession.SessionOptions()).use { session ->
            val inputName = session.inputNames.first()
            val info = session.inputInfo[inputName]!!.info as ai.onnxruntime.TensorInfo
            println("Entree : $inputName ${info.shape.contentToString()}")
            val buf = FloatBuffer.allocate(3 * 320 * 320)
            for (i in 0 until buf.capacity()) buf.put(i, 0.5f)
            OnnxTensor.createTensor(env, buf, longArrayOf(1, 3, 320, 320)).use { t ->
                session.run(mapOf(inputName to t)).use { res ->
                    val out = res[0] as OnnxTensor
                    assertArrayEquals(longArrayOf(1, 4 + NudeLabels.COUNT.toLong(), 2100), out.info.shape)
                    val fb = out.floatBuffer
                    val arr = FloatArray(fb.remaining()).also { fb.get(it) }
                    assertFalse(NsfwRules.evaluate(YoloDecoder.postprocess(arr)).nsfw)
                }
            }
        }
    }
}
