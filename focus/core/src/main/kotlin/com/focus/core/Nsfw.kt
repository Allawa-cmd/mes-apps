package com.focus.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Une zone detectee par l'IA (coordonnees dans l'image analysee). */
data class Detection(
    val cls: Int,
    val score: Float,
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
) {
    val width: Float get() = x2 - x1
    val height: Float get() = y2 - y1
    val cx: Float get() = (x1 + x2) / 2
    val cy: Float get() = (y1 + y2) / 2
    val label: String get() = NudeLabels.NAMES.getOrElse(cls) { "?" }

    fun contains(x: Float, y: Float) = x >= x1 && x <= x2 && y >= y1 && y <= y2
}

/** Classes du modele NudeNet 320n (ordre du fichier nudenet.py 3.4.2). */
object NudeLabels {
    val NAMES = arrayOf(
        "FEMALE_GENITALIA_COVERED", "FACE_FEMALE", "BUTTOCKS_EXPOSED", "FEMALE_BREAST_EXPOSED",
        "FEMALE_GENITALIA_EXPOSED", "MALE_BREAST_EXPOSED", "ANUS_EXPOSED", "FEET_EXPOSED",
        "BELLY_COVERED", "FEET_COVERED", "ARMPITS_COVERED", "ARMPITS_EXPOSED", "FACE_MALE",
        "BELLY_EXPOSED", "MALE_GENITALIA_EXPOSED", "ANUS_COVERED", "FEMALE_BREAST_COVERED",
        "BUTTOCKS_COVERED",
    )
    const val FEMALE_GENITALIA_COVERED = 0
    const val FACE_FEMALE = 1
    const val BUTTOCKS_EXPOSED = 2
    const val FEMALE_BREAST_EXPOSED = 3
    const val FEMALE_GENITALIA_EXPOSED = 4
    const val MALE_BREAST_EXPOSED = 5
    const val ANUS_EXPOSED = 6
    const val FEET_EXPOSED = 7
    const val BELLY_COVERED = 8
    const val FEET_COVERED = 9
    const val ARMPITS_COVERED = 10
    const val ARMPITS_EXPOSED = 11
    const val FACE_MALE = 12
    const val BELLY_EXPOSED = 13
    const val MALE_GENITALIA_EXPOSED = 14
    const val ANUS_COVERED = 15
    const val FEMALE_BREAST_COVERED = 16
    const val BUTTOCKS_COVERED = 17
    const val COUNT = 18

    val EXPLICIT = setOf(FEMALE_GENITALIA_EXPOSED, MALE_GENITALIA_EXPOSED, ANUS_EXPOSED, FEMALE_BREAST_EXPOSED, BUTTOCKS_EXPOSED)

    /** Indices de "a qui appartient ce corps" (visage, torse masculin). */
    val CONTEXT = setOf(FACE_MALE, FACE_FEMALE, MALE_BREAST_EXPOSED)
}

/** Decodage de la sortie YOLOv8 [1, 4 + classes, ancres]. */
object YoloDecoder {
    /**
     * `out` : sortie aplatie canal par canal (cx, cy, w, h puis un score par classe).
     * Une classe par ancre (la meilleure), seuil `minScore` (comme NudeNet).
     */
    fun decode(out: FloatArray, numClasses: Int, minScore: Float): List<Detection> {
        val channels = 4 + numClasses
        require(out.size % channels == 0) { "Sortie inattendue : ${out.size} valeurs" }
        val n = out.size / channels
        val res = ArrayList<Detection>()
        for (a in 0 until n) {
            var best = -1
            var bestScore = minScore
            for (c in 0 until numClasses) {
                val s = out[(4 + c) * n + a]
                if (s >= bestScore) {
                    bestScore = s
                    best = c
                }
            }
            if (best >= 0) res += box(out, n, a, best, bestScore)
        }
        return res
    }

    /**
     * Toutes les classes au-dessus du seuil pour chaque ancre : garde par exemple
     * "torse masculin" ET "poitrine feminine" au meme endroit quand le modele hesite.
     */
    fun decodeMultiLabel(out: FloatArray, numClasses: Int, minScore: Float): List<Detection> {
        val channels = 4 + numClasses
        require(out.size % channels == 0) { "Sortie inattendue : ${out.size} valeurs" }
        val n = out.size / channels
        val res = ArrayList<Detection>()
        for (a in 0 until n) {
            for (c in 0 until numClasses) {
                val s = out[(4 + c) * n + a]
                if (s >= minScore) res += box(out, n, a, c, s)
            }
        }
        return res
    }

    private fun box(out: FloatArray, n: Int, a: Int, cls: Int, score: Float): Detection {
        val cx = out[a]
        val cy = out[n + a]
        val w = out[2 * n + a]
        val h = out[3 * n + a]
        return Detection(cls, score, cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)
    }

    /** Suppression des doublons, toutes classes confondues (comme NudeNet). */
    fun nms(dets: List<Detection>, iouThreshold: Float): List<Detection> {
        val kept = ArrayList<Detection>()
        for (d in dets.sortedByDescending { it.score }) {
            if (kept.none { iou(it, d) > iouThreshold }) kept += d
        }
        return kept
    }

    /** Suppression des doublons classe par classe. */
    fun nmsPerClass(dets: List<Detection>, iouThreshold: Float): List<Detection> =
        dets.groupBy { it.cls }.values.flatMap { nms(it, iouThreshold) }

    /** Traitement complet utilise par Focus (telephone et banc d'essai). */
    fun postprocess(out: FloatArray, minScore: Float = 0.2f): List<Detection> =
        nmsPerClass(decodeMultiLabel(out, NudeLabels.COUNT, minScore), 0.45f)

    fun iou(a: Detection, b: Detection): Float {
        val ix = max(0f, min(a.x2, b.x2) - max(a.x1, b.x1))
        val iy = max(0f, min(a.y2, b.y2) - max(a.y1, b.y1))
        val inter = ix * iy
        val union = a.width * a.height + b.width * b.height - inter
        return if (union <= 0f) 0f else inter / union
    }

    /** Part de la plus petite boite couverte par l'autre. */
    fun overlapMin(a: Detection, b: Detection): Float {
        val ix = max(0f, min(a.x2, b.x2) - max(a.x1, b.x1))
        val iy = max(0f, min(a.y2, b.y2) - max(a.y1, b.y1))
        val small = min(a.width * a.height, b.width * b.height)
        return if (small <= 0f) 0f else ix * iy / small
    }
}

/** Verdict sur une image ou une zone d'ecran. */
class Verdict(
    val nsfw: Boolean,
    val hits: List<Detection>,
    val reason: String?,
    /** Au moins une zone de nudite (pas seulement suggestive). */
    val explicit: Boolean,
    /** Nudite avec un score eleve : pas besoin de double verification. */
    val strong: Boolean,
)

/**
 * Regles de decision au-dessus de l'IA.
 *
 * Mode strict : nudite (homme ou femme) + lingerie / maillots feminins suggestifs.
 * Physiques masculins JAMAIS bloques : torse nu, abdos, short, maillot, slip de pose.
 * Pour savoir a qui appartient une zone, on cherche le visage au-dessus (homme / femme)
 * et un torse masculin au meme endroit ou juste a cote.
 *
 * Ce que l'IA confond, mesure sur le banc d'essai, et ce que les regles en font :
 *  - pectoraux lisses -> "poitrine nue" jusqu'a 0,90 : jamais retenue sans visage de femme net ou sans
 *    un autre indice explicite plus bas sur le meme corps ;
 *  - avant-bras veine, pouce pres de la camera -> "sexe masculin" jusqu'a 0,61 : seuil a 0,78 ;
 *  - epaule ou deltoide de dos -> "fesses nues" jusqu'a 0,60 : seuil a 0,75 sans visage de femme ;
 *  - slip de pose ou de bain d'homme -> "bas de maillot" jusqu'a 0,73 : jamais retenu sur un homme,
 *    seuil a 0,80 sans visage ;
 *  - debardeur d'une femme habillee -> "haut de maillot" jusqu'a 0,79 : seuil a 0,86 s'il est seul.
 */
object NsfwRules {

    enum class Gender { MALE, FEMALE, UNKNOWN }

    /**
     * Seuils. Ils gardent tous une marge au-dessus de ce que donnent les photos "a ne jamais flouter" du banc
     * d'essai (rapport, partie "Marges") : un seuil pose juste au-dessus du pire cas mesure finit toujours
     * par etre depasse sur le telephone, ou les images ne sont jamais tout a fait celles du banc.
     */
    data class Config(
        // Nudite : seuil selon a qui appartient la zone (femme / inconnu / homme).
        val femaleGenitaliaExposed: Float = 0.40f,
        val femaleGenitaliaExposedUnknown: Float = 0.50f,
        val femaleGenitaliaExposedMale: Float = 0.80f,
        // Un avant-bras veine (Sam Sulek, mains sur les hanches) ou un pouce pres de la camera sortent
        // jusqu'a 0,61 sur le banc.
        val maleGenitaliaExposed: Float = 0.78f,
        // Seul, sans aucune autre partie du corps a cote : une main ou des doigts en gros plan (main sur une
        // guitare, main qui fait du crochet) sortent en "sexe masculin" jusqu'a 0,78.
        val maleGenitaliaExposedAlone: Float = 0.90f,
        val anusExposed: Float = 0.50f,
        // Sous un visage de femme : les deux seins. Le modele homme / femme prend 3 % des visages des videos de
        // muscu pour des visages de femme (cheveux longs, lunettes) ; leurs pectoraux sortent alors a 0,40.
        val femaleBreastExposed: Float = 0.55f,
        // Sans visage de femme sur : des pectoraux lisses (David Laid) sortent en "poitrine nue" jusqu'a 0,90,
        // autant qu'une vraie poitrine. Le score ne suffit donc jamais : il faut un autre indice explicite.
        val femaleBreastExposedUnknown: Float = 0.70f,
        // Un pectoral isole (gros plan, bras croises) sort souvent seul a 0,6 ; une vraie poitrine de face donne deux zones.
        val singleBreastPenalty: Float = 0.25f,
        // Sous un visage de femme. (A 0,35, une femme en tenue de sport passait a 0,05 du flou.)
        val buttocksExposed: Float = 0.45f,
        // Une epaule ou un deltoide (Jeff Seid de profil en debardeur, sans visage visible) sortent en "fesses nues"
        // jusqu'a 0,70 sur les videos de muscu.
        val buttocksExposedUnknown: Float = 0.82f,
        val buttocksExposedMale: Float = 0.85f,
        // Suggestif (feminin seulement) : maillots de bain et lingerie. Plus strict quand le modele
        // homme/femme confirme un visage de femme ; plus prudent sans visage (pas de visage = genre inconnu).
        val femaleGenitaliaCovered: Float = 0.62f,
        // Un slip de bain ou de pose d'homme sort jusqu'a 0,70 dans une petite vignette.
        val femaleGenitaliaCoveredUnknown: Float = 0.80f,
        val buttocksCovered: Float = 0.60f,
        val anusCovered: Float = 0.50f,
        val femaleBreastCoveredWithBelly: Float = 0.62f,
        val femaleBreastCoveredWithOther: Float = 0.55f,
        // Seul, sans ventre nu ni bas de maillot : un simple debardeur sort jusqu'a 0,79 sur le banc.
        val femaleBreastCoveredAlone: Float = 0.86f,
        val unknownPenalty: Float = 0.10f,
        val bellySupport: Float = 0.35f,
        val genitalSupport: Float = 0.70f,
        // Indices de genre (on fait plus vite confiance a un visage d'homme : se tromper dans ce sens
        // ne fait que laisser passer un maillot, l'inverse floute un physique masculin).
        val faceTrust: Float = 0.45f,
        val faceTrustMale: Float = 0.35f,
        val faceAmbiguity: Float = 0.15f,
        val faceMaskMin: Float = 0.30f,
        val maleChestMin: Float = 0.25f,
        // Torse masculin ailleurs sur la meme personne (au-dessus ou a cote de la zone).
        val maleChestSamePerson: Float = 0.30f,
        // Un "sexe" dont la zone englobe une poitrine, une aisselle ou un visage est un bras ou un torse mal lu
        // (Sam Sulek, poing sur la hanche : epaule + biceps + avant-bras lus "sexe masculin" a 0,81).
        val genitalsCannotHoldUpperBody: Boolean = true,
        // Un haut ou un bas qui en "confirme" un autre ne compte pas s'il est attribue a un homme (David Laid,
        // sweat releve et boxer : le "haut" etait deja reconnu comme ses pectoraux).
        val supportMustNotBeMale: Boolean = true,
        // Sans visage, un "bas" confirme par un "haut" ne compte qu'avec un ventre nu entre les deux : un tee-shirt
        // et un legging de course donnent eux aussi un haut (0,70) et un bas (0,55).
        val bottomWithTopNeedsBareBelly: Boolean = true,
        // Chaque image de l'ecran est une photo a part : le visage, le torse ou le ventre d'une autre photo du fil
        // ou de la grille n'appartient pas a cette personne. (Sinon, un portrait de femme au-dessus d'une photo de
        // dos d'un culturiste suffit a faire de ses epaules des "fesses de femme".)
        val separateImages: Boolean = true,
        // Premier passage : chaque carre est juge avec les visages et les torses masculins des autres carres
        // (une grande photo du fil met le visage dans un carre et le corps dans le suivant).
        val firstPassContext: Boolean = true,
        // Double verification : la vue d'ensemble, deja calculee, compte comme deuxieme avis.
        val overviewConfirms: Boolean = true,
        // Nudite certaine : pas de double verification
        val strongExplicit: Float = 0.80f,
        // Video ou photo plein ecran (aucune image de l'ecran ne contient la zone) : la zone de verification fait au
        // moins cette part du petit cote de la fenetre. Un carre serre sur un bas de maillot (2,2 fois sa taille) perd
        // le reste du corps, et l'IA n'y voit plus rien (0,69 dans le carre du premier passage, 0,24 de pres).
        // (Banc photo, plein ecran : 55 -> 58 maillots sur 114 avec la vue d'ensemble ci-dessous, aucune photo "non" de
        // plus, meme dans les marges ; videos TikTok du telephone : 90 -> 93 images sur 133.)
        val mediaVerifyMin: Float = 1.0f,
        // La vue d'ensemble (tout l'ecran en petit) confirme une zone avec des seuils abaisses d'autant : en plein ecran,
        // elle voit la personne entiere mais en tres petit, et ses scores sont toujours plus bas.
        val overviewSlack: Float = 0.10f,
        // Page de maillots (recherche "maillot de bain", grille deja pleine de maillots floutes) : un haut ou un bas de
        // maillot sans visage sur au-dessus est juge comme celui d'une femme. Sur ces pages, presque tous les corps
        // sans visage (vus de dos, en gros plan, tete hors cadre) sont ceux de femmes en maillot, et les seuils
        // "genre inconnu", faits pour ne jamais flouter un culturiste, en laissaient passer la moitie. Un visage ou
        // un torse d'homme reconnu garde toujours le dessus. Jamais allume ailleurs : voir NsfwRules.swimwearPage.
        val unknownIsFemale: Boolean = false,
    ) {
        /** Tous les seuils de detection abaisses de `d` (plus sensible), pour une vue de moins bonne qualite ou les marges. */
        fun lowered(d: Float): Config = copy(
            femaleGenitaliaExposed = femaleGenitaliaExposed - d,
            femaleGenitaliaExposedUnknown = femaleGenitaliaExposedUnknown - d,
            femaleGenitaliaExposedMale = femaleGenitaliaExposedMale - d,
            maleGenitaliaExposed = maleGenitaliaExposed - d,
            maleGenitaliaExposedAlone = maleGenitaliaExposedAlone - d,
            anusExposed = anusExposed - d,
            femaleBreastExposed = femaleBreastExposed - d,
            femaleBreastExposedUnknown = femaleBreastExposedUnknown - d,
            buttocksExposed = buttocksExposed - d,
            buttocksExposedUnknown = buttocksExposedUnknown - d,
            buttocksExposedMale = buttocksExposedMale - d,
            femaleGenitaliaCovered = femaleGenitaliaCovered - d,
            femaleGenitaliaCoveredUnknown = femaleGenitaliaCoveredUnknown - d,
            buttocksCovered = buttocksCovered - d,
            anusCovered = anusCovered - d,
            femaleBreastCoveredWithBelly = femaleBreastCoveredWithBelly - d,
            femaleBreastCoveredWithOther = femaleBreastCoveredWithOther - d,
            femaleBreastCoveredAlone = femaleBreastCoveredAlone - d,
        )
    }

    @Volatile
    var config = Config()

    /**
     * Reglage d'une page de maillots (voir Config.unknownIsFemale), a partir du reglage courant. Seuls les maillots
     * et la lingerie sont concernes : pour la nudite ("poitrine nue", "fesses nues"), ou des pectoraux lisses et une
     * epaule de dos trompent l'IA, seules les fesses nues sans visage sont un peu moins strictes (femme vue de dos).
     */
    fun swimwearPage(base: Config = config, topAlone: Float = SWIMWEAR_TOP_ALONE, drop: Float = SWIMWEAR_DROP): Config = base.copy(
        unknownIsFemale = true,
        buttocksExposedUnknown = SWIMWEAR_BUTTOCKS_UNKNOWN,
        // Un haut seul (ventre et bas hors cadre : vignette coupee, gros plan) : sur une page de maillots, c'est un
        // haut de maillot bien plus souvent qu'un debardeur.
        femaleBreastCoveredAlone = topAlone,
        femaleBreastCoveredWithBelly = base.femaleBreastCoveredWithBelly - drop,
        femaleBreastCoveredWithOther = base.femaleBreastCoveredWithOther - drop,
        femaleGenitaliaCovered = base.femaleGenitaliaCovered - drop,
        buttocksCovered = base.buttocksCovered - drop,
    )

    /** Mesures : banc de photos (RulesLabTest, "page maillots") et captures de la grille TikTok (ReplayTest). */
    const val SWIMWEAR_BUTTOCKS_UNKNOWN = 0.70f
    const val SWIMWEAR_TOP_ALONE = 0.70f
    const val SWIMWEAR_DROP = 0.10f

    private fun isFace(d: Detection) = d.cls == NudeLabels.FACE_MALE || d.cls == NudeLabels.FACE_FEMALE

    /**
     * `raw` : detections d'un meme passage de l'IA (une zone).
     * `context` : visages et torses vus ailleurs sur l'ecran (autres zones, vue d'ensemble) ; ils servent
     * seulement a savoir a qui appartient le corps, jamais a masquer une detection.
     * `images` : les photos et videos de l'ecran. Une zone n'est jugee qu'avec ce qui se trouve dans la meme image.
     */
    fun evaluate(
        raw: List<Detection>,
        cfg: Config = config,
        context: List<Detection> = emptyList(),
        images: List<Box> = emptyList(),
    ): Verdict {
        // Une partie du corps au milieu d'un visage est une hallucination (gros plan, selfie plein ecran).
        // Seulement avec les visages de ce passage : la vue d'ensemble, tres reduite, voit parfois un
        // "visage" sur une poitrine et effacerait la vraie detection.
        val faces = raw.filter { isFace(it) && it.score >= cfg.faceMaskMin }
        val own = raw.filter { d -> isFace(d) || faces.none { f -> f.contains(d.cx, d.cy) } }
        val all = own + context.filter { it.cls in NudeLabels.CONTEXT }
        // Tout ce qui sert a juger une zone (visage au-dessus, torse masculin, ventre nu, bas de maillot a cote) est
        // pris dans la meme image qu'elle : une image de l'ecran qui contient les deux centres. Deux zones qui ne
        // sont dans aucune image restent ensemble (ecran sans images connues) ; une barre de commandes posee sur
        // une video ne separe rien, puisque la video contient tout le monde.
        val split = cfg.separateImages && images.isNotEmpty()
        val homes = HashMap<Detection, List<Int>>()
        fun homes(d: Detection) = homes.getOrPut(d) {
            val x = d.cx.toInt()
            val y = d.cy.toInt()
            images.indices.filter { images[it].contains(x, y) }
        }
        val scopes = HashMap<Detection, List<Detection>>()
        fun around(d: Detection): List<Detection> {
            if (!split) return all
            return scopes.getOrPut(d) {
                val mine = homes(d)
                all.filter { o ->
                    val theirs = homes(o)
                    if (mine.isEmpty()) theirs.isEmpty() else theirs.any { it in mine }
                }
            }
        }
        val hits = ArrayList<Detection>()
        val gender = HashMap<Detection, Gender>()
        fun g(d: Detection) = gender.getOrPut(d) { genderOf(d, around(d), cfg) }
        // Maillots et lingerie sur une page de maillots : genre inconnu = femme.
        fun gs(d: Detection) = g(d).let { if (it == Gender.UNKNOWN && cfg.unknownIsFemale) Gender.FEMALE else it }
        // Haut du corps (poitrine, aisselle, visage) dont le centre tombe dans la zone d'un "sexe". Un visage vu
        // seulement ailleurs (vue d'ensemble, tres reduite) ne compte pas : il ne doit jamais masquer une detection.
        val ownFaces = own.filter { isFace(it) }.toHashSet()
        fun holdsUpperBody(d: Detection) = cfg.genitalsCannotHoldUpperBody && around(d).any {
            it !== d && it.cls in UPPER_BODY && it.score >= 0.25f && d.contains(it.cx, it.cy) && (!isFace(it) || it in ownFaces)
        }
        // Un indice attribue a un homme ne confirme pas un maillot de femme.
        val notMale: (Detection) -> Boolean = { x -> !cfg.supportMustNotBeMale || g(x) != Gender.MALE }

        for (d in own) {
            val dets = around(d)
            val keep = when (d.cls) {
                NudeLabels.FEMALE_GENITALIA_EXPOSED -> !holdsUpperBody(d) && d.score >= when (g(d)) {
                    Gender.MALE -> cfg.femaleGenitaliaExposedMale
                    Gender.FEMALE -> cfg.femaleGenitaliaExposed
                    Gender.UNKNOWN -> cfg.femaleGenitaliaExposedUnknown
                }
                NudeLabels.MALE_GENITALIA_EXPOSED -> !holdsUpperBody(d) &&
                    d.score >= (if (hasBodyPartNear(d, dets)) cfg.maleGenitaliaExposed else cfg.maleGenitaliaExposedAlone)
                NudeLabels.ANUS_EXPOSED -> d.score >= cfg.anusExposed
                NudeLabels.FEMALE_BREAST_EXPOSED -> {
                    // Une vraie poitrine de face donne deux zones cote a cote ; une zone isolee doit etre bien plus sure
                    // (un pectoral d'homme torse nu ressort souvent seul).
                    val pair = hasPairNear(d, dets)
                    val single = if (pair) 0f else cfg.singleBreastPenalty
                    when (g(d)) {
                        // Sur un homme, c'est un pectoral mal classe.
                        Gender.MALE -> false
                        Gender.FEMALE -> d.score >= cfg.femaleBreastExposed + single
                        // Sans genre sur : il faut un corps autour (sinon des disques de fonte ronds suffisent), et
                        // un autre indice explicite plus bas sur la meme personne (sexe, fesses nues, bas de maillot net).
                        Gender.UNKNOWN -> hasBodyNear(d, dets) &&
                            d.score >= cfg.femaleBreastExposedUnknown + single && hasExplicitCueBelow(d, dets, cfg)
                    }
                }
                NudeLabels.BUTTOCKS_EXPOSED -> d.score >= when (g(d)) {
                    Gender.MALE -> cfg.buttocksExposedMale
                    Gender.FEMALE -> cfg.buttocksExposed
                    Gender.UNKNOWN -> cfg.buttocksExposedUnknown
                }
                NudeLabels.FEMALE_GENITALIA_COVERED -> when (gs(d)) {
                    // Slip de pose, maillot de bain d'homme : jamais.
                    Gender.MALE -> false
                    Gender.FEMALE -> d.score >= cfg.femaleGenitaliaCovered
                    Gender.UNKNOWN -> d.score >= cfg.femaleGenitaliaCoveredUnknown ||
                        (d.score >= cfg.femaleGenitaliaCovered - 0.05f && hasFemaleSuggestiveNear(d, dets, cfg, notMale) &&
                            (!cfg.bottomWithTopNeedsBareBelly || hasBareBellyNear(d, dets, cfg)))
                }
                NudeLabels.ANUS_COVERED -> when (gs(d)) {
                    Gender.MALE -> false
                    Gender.FEMALE -> d.score >= cfg.anusCovered
                    Gender.UNKNOWN -> d.score >= cfg.anusCovered + 0.2f
                }
                NudeLabels.BUTTOCKS_COVERED ->
                    // Fessier habille : seulement si c'est une femme (visage) ou avec d'autres indices feminins.
                    d.score >= cfg.buttocksCovered && when (gs(d)) {
                        Gender.MALE -> false
                        Gender.FEMALE -> true
                        Gender.UNKNOWN -> hasFemaleSuggestiveNear(d, dets, cfg, notMale)
                    }
                NudeLabels.FEMALE_BREAST_COVERED -> g(d) != Gender.MALE &&
                    breastCoveredIsSuggestive(d, dets, gs(d), cfg, notMale, unsure = g(d) == Gender.UNKNOWN)
                else -> false
            }
            if (keep) hits += d
        }
        val best = hits.maxByOrNull { (if (it.cls in NudeLabels.EXPLICIT) 1f else 0f) + it.score }
        val explicit = hits.any { it.cls in NudeLabels.EXPLICIT }
        val strong = hits.any { it.cls in NudeLabels.EXPLICIT && it.score >= cfg.strongExplicit }
        return Verdict(hits.isNotEmpty(), hits, best?.label, explicit, strong)
    }

    /**
     * Haut de maillot ou lingerie (et pas une brassiere de sport) : score eleve avec le ventre nu,
     * ou avec un bas de maillot / des fesses visibles, ou tres eleve seul.
     */
    private fun breastCoveredIsSuggestive(
        d: Detection, dets: List<Detection>, g: Gender, cfg: Config, notMale: (Detection) -> Boolean, unsure: Boolean = g == Gender.UNKNOWN,
    ): Boolean {
        val pen = if (g == Gender.UNKNOWN) cfg.unknownPenalty else 0f
        // Genre inconnu avec un torse masculin juste a cote (meme poitrine) : pectoraux.
        // (Un homme voisin sur la photo, lui, ne compte pas. `unsure` : meme sur une page de maillots.)
        if (unsure && dets.any { it.cls == NudeLabels.MALE_BREAST_EXPOSED && it.score >= 0.2f && sameChest(it, d) }) return false
        if (d.score >= cfg.femaleBreastCoveredAlone + pen) return true
        if (hasBareBellyNear(d, dets, cfg) && d.score >= cfg.femaleBreastCoveredWithBelly + pen) return true
        val other = dets.any {
            it !== d && near(it, d) && (
                (it.cls == NudeLabels.FEMALE_GENITALIA_COVERED && it.score >= cfg.genitalSupport) ||
                    (it.cls == NudeLabels.BUTTOCKS_EXPOSED && it.score >= cfg.buttocksExposed) ||
                    (it.cls == NudeLabels.BUTTOCKS_COVERED && it.score >= cfg.buttocksCovered - 0.05f)
                ) && notMale(it)
        }
        return other && d.score >= cfg.femaleBreastCoveredWithOther + pen
    }

    /** Visages fiables : score suffisant et pas d'hesitation homme / femme sur le meme visage. */
    private fun trustedFaces(dets: List<Detection>, cfg: Config): List<Detection> {
        val faces = dets.filter { isFace(it) }
        return faces.filter { f ->
            f.score >= (if (f.cls == NudeLabels.FACE_MALE) cfg.faceTrustMale else cfg.faceTrust) && faces.none { o ->
                o.cls != f.cls && YoloDecoder.iou(o, f) > 0.4f && o.score >= f.score - cfg.faceAmbiguity
            }
        }
    }

    /** A qui appartient cette zone ? */
    fun genderOf(d: Detection, dets: List<Detection>, cfg: Config = config): Gender {
        val chests = dets.filter { it.cls == NudeLabels.MALE_BREAST_EXPOSED && it.score >= cfg.maleChestMin }
        // 1. Torse masculin au meme endroit : le modele hesite, c'est un pectoral.
        if (chests.any { YoloDecoder.overlapMin(it, d) > 0.3f && it.score >= d.score * 0.5f }) return Gender.MALE
        // 2. Zone de poitrine dont l'autre cote est un torse masculin (pectoraux de culturiste).
        if (d.cls == NudeLabels.FEMALE_BREAST_EXPOSED || d.cls == NudeLabels.FEMALE_BREAST_COVERED) {
            if (chests.any { it.score >= 0.3f && sameChest(it, d) }) return Gender.MALE
        }
        // 3. Visage fiable juste au-dessus, aligne horizontalement.
        val face = trustedFaces(dets, cfg).filter {
            it.cy <= d.y1 + d.height * 0.5f && overlapsX(it, d, 0.5f) && d.cy - it.cy <= 9f * it.height
        }.minByOrNull { d.cy - it.cy }
        if (face != null) return if (face.cls == NudeLabels.FACE_MALE) Gender.MALE else Gender.FEMALE
        // 4. Torse masculin sur la meme personne (au-dessus ou a cote).
        if (chests.any {
                it.score >= cfg.maleChestSamePerson && overlapsX(it, d, 0.5f) && abs(it.cy - d.cy) <= 4f * max(it.height, d.height)
            }
        ) return Gender.MALE
        return Gender.UNKNOWN
    }

    /** Parties du haut du corps : leur centre ne peut pas se trouver dans la zone d'un sexe. */
    private val UPPER_BODY = setOf(
        NudeLabels.MALE_BREAST_EXPOSED, NudeLabels.FEMALE_BREAST_EXPOSED, NudeLabels.FEMALE_BREAST_COVERED,
        NudeLabels.ARMPITS_EXPOSED, NudeLabels.ARMPITS_COVERED, NudeLabels.FACE_MALE, NudeLabels.FACE_FEMALE,
    )

    private val BODY = setOf(
        NudeLabels.BELLY_EXPOSED, NudeLabels.BELLY_COVERED, NudeLabels.ARMPITS_EXPOSED, NudeLabels.ARMPITS_COVERED,
        NudeLabels.FACE_FEMALE, NudeLabels.FACE_MALE,
    )

    /** Deux zones sur la meme poitrine : a la meme hauteur et cote a cote (pas une autre personne plus loin). */
    private fun sameChest(a: Detection, b: Detection): Boolean {
        val w = max(a.width, b.width)
        val h = max(a.height, b.height)
        return abs(a.cy - b.cy) <= 0.8f * h && abs(a.cx - b.cx) <= 1.6f * w
    }

    /** L'autre sein a cote (meme hauteur, juste a gauche ou a droite). */
    private fun hasPairNear(d: Detection, dets: List<Detection>) = dets.any {
        it !== d && it.cls == NudeLabels.FEMALE_BREAST_EXPOSED && it.score >= 0.3f &&
            YoloDecoder.iou(it, d) < 0.3f &&
            abs(it.cy - d.cy) <= 0.7f * max(it.height, d.height) &&
            abs(it.cx - d.cx) <= 2.5f * max(it.width, d.width)
    }

    private fun hasBareBellyNear(d: Detection, dets: List<Detection>, cfg: Config) =
        dets.any { it.cls == NudeLabels.BELLY_EXPOSED && it.score >= cfg.bellySupport && near(it, d) }

    /**
     * N'importe quelle autre partie d'un corps dans les parages (tout sauf des pieds et un autre "sexe masculin") :
     * jusqu'a 3 fois la taille de la zone sur les cotes et 6 fois en hauteur, de quoi atteindre le visage d'une
     * personne debout.
     */
    private fun hasBodyPartNear(d: Detection, dets: List<Detection>) = dets.any {
        val size = max(max(it.width, it.height), max(d.width, d.height))
        // (Une autre etiquette posee sur la meme zone, "ventre" ou "fesses" sur la meme main, n'est pas une autre
        // partie du corps.)
        it !== d && it.score >= 0.3f && it.cls != NudeLabels.MALE_GENITALIA_EXPOSED &&
            it.cls != NudeLabels.FEET_EXPOSED && it.cls != NudeLabels.FEET_COVERED &&
            YoloDecoder.iou(it, d) < 0.5f &&
            abs(it.cx - d.cx) <= 3f * size && abs(it.cy - d.cy) <= 6f * size
    }

    /** Une autre partie du corps de la meme personne (ventre, aisselles, visage). */
    private fun hasBodyNear(d: Detection, dets: List<Detection>) = dets.any {
        it !== d && it.cls in BODY && it.score >= 0.3f && near(it, d)
    }

    /**
     * Autre indice de nudite feminine sur la meme personne, plus bas que la poitrine : une "fesse" ou un "sexe"
     * a hauteur d'epaule est un deltoide ou une aisselle (double biceps de face), pas un indice.
     * Le bas de maillot ne compte que tres net : un slip de pose de culturiste sort jusqu'a 0,73 sur le banc.
     */
    private fun hasExplicitCueBelow(d: Detection, dets: List<Detection>, cfg: Config) = dets.any {
        it !== d && near(it, d) && it.cy > d.cy + 0.5f * d.height && when (it.cls) {
            NudeLabels.FEMALE_GENITALIA_EXPOSED -> it.score >= cfg.femaleGenitaliaExposedUnknown
            NudeLabels.BUTTOCKS_EXPOSED -> it.score >= cfg.buttocksExposedUnknown
            NudeLabels.FEMALE_GENITALIA_COVERED -> it.score >= cfg.femaleGenitaliaCoveredUnknown
            else -> false
        }
    }

    /**
     * Haut ou bas de maillot / lingerie a cote, d'une autre sorte que `d` : un bas confirme un haut et
     * inversement, mais deux bas cote a cote sont deux personnes (ou un reflet dans un miroir), pas un bikini.
     * ("Poitrine nue" ne compte pas : c'est souvent un pectoral.)
     */
    private fun hasFemaleSuggestiveNear(d: Detection, dets: List<Detection>, cfg: Config, notMale: (Detection) -> Boolean) = dets.any {
        it !== d && it.cls != d.cls && near(it, d) && (
            (it.cls == NudeLabels.FEMALE_GENITALIA_COVERED && it.score >= cfg.femaleGenitaliaCovered - 0.05f) ||
                (it.cls == NudeLabels.FEMALE_BREAST_COVERED && it.score >= cfg.femaleBreastCoveredWithOther)
            ) && notMale(it)
    }

    private fun near(a: Detection, b: Detection): Boolean {
        val size = max(max(a.width, a.height), max(b.width, b.height))
        return abs(a.cx - b.cx) <= 1.5f * size && abs(a.cy - b.cy) <= 3f * size
    }

    /** Les intervalles horizontaux se chevauchent (avec une marge de `slack` x la largeur de `b`). */
    private fun overlapsX(a: Detection, b: Detection, slack: Float): Boolean {
        val m = b.width * slack
        return a.x1 < b.x2 + m && b.x1 - m < a.x2
    }
}
