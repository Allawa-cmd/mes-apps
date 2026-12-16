package com.focus.core

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Image ou video reperee dans l'arbre d'accessibilite de l'appli (coordonnees de la capture). */
class ScreenNode(val box: Box, val video: Boolean)

/** Lance l'IA sur une zone de la capture ; renvoie les detections en coordonnees de la capture. */
fun interface RegionDetector {
    fun detect(region: Box): List<Detection>
}

/** Resultat de l'analyse d'une capture d'ecran. */
class ScreenResult(
    /** Zones a flouter. */
    val blurBoxes: List<Box>,
    /** Detections confirmees par la double verification. */
    val hits: List<Detection>,
    val reason: String?,
    val explicit: Boolean,
    val strong: Boolean,
    /** Une zone confirmee est dans un lecteur video. */
    val videoHit: Boolean,
    /** Nombre de passages de l'IA. */
    val inferences: Int,
    /** Candidats ecartes par la double verification (diagnostic / calibration). */
    val rejected: Int,
) {
    val nsfw: Boolean get() = blurBoxes.isNotEmpty()

    /**
     * Nudite grave et sans ambiguite : seule elle declenche l'ecran noir + retour a l'accueil dans une video.
     * Le reste est seulement floute.
     *  - parties genitales ou anus, avec un score eleve ;
     *  - poitrine nue ou fesses nues tres probables, mais seulement avec un second indice : seules, elles
     *    ressemblent trop a des pectoraux lisses (0,90 sur David Laid) ou a une epaule de dos (0,60 sur
     *    Jeff Seid). Un physique masculin mal lu est donc au pire floute, jamais sorti de l'appli.
     */
    val severe: Boolean
        get() {
            fun has(cls: Int, min: Float) = hits.any { it.cls == cls && it.score >= min }
            // (Une main en gros plan sort en "sexe masculin" jusqu'a 0,78 : 0,90 garde de la marge.)
            if (has(NudeLabels.FEMALE_GENITALIA_EXPOSED, 0.70f) || has(NudeLabels.MALE_GENITALIA_EXPOSED, 0.90f) ||
                has(NudeLabels.ANUS_EXPOSED, 0.70f)
            ) return true
            val breast = has(NudeLabels.FEMALE_BREAST_EXPOSED, 0.88f)
            val buttocks = has(NudeLabels.BUTTOCKS_EXPOSED, 0.85f)
            val lower = has(NudeLabels.FEMALE_GENITALIA_EXPOSED, 0.50f) || has(NudeLabels.MALE_GENITALIA_EXPOSED, 0.78f) ||
                has(NudeLabels.ANUS_EXPOSED, 0.50f)
            return (breast && (buttocks || lower)) || (buttocks && lower)
        }

    companion object {
        fun empty(inferences: Int, rejected: Int = 0) = ScreenResult(emptyList(), emptyList(), null, false, false, false, inferences, rejected)
    }
}

/**
 * Analyse d'une capture, utilisee a l'identique sur le telephone et dans le banc d'essai PC :
 *  1. 3 carres couvrent la fenetre + les petites images analysees seules (meilleure resolution) ;
 *  2. chaque zone suspecte est re-analysee de plus pres (double verification) : un faux positif
 *     a basse resolution disparait. La nudite quasi certaine n'est pas re-analysee, mais on revoit
 *     quand meme a qui appartient le corps avec tout ce que l'ecran montre ;
 *  3. on floute l'image entiere qui contient la detection, sinon la detection elargie.
 */
object ScreenAnalyzer {
    /** 3 carres + jusqu'a 6 images analysees de pres (grilles, fils avec plusieurs photos). */
    const val MAX_REGIONS = 9

    /**
     * Zones re-analysees de pres par capture, au plus. Au-dela (une page entiere de vignettes suspectes), les
     * suivantes ne sont pas floutees a cette passe : les premieres le sont, et la regle "3 images en 1 minute"
     * fait quitter la page.
     */
    const val MAX_CHECKS = 16

    /** Part d'une zone qu'une image de l'ecran doit couvrir pour etre "l'image qui la contient". */
    private const val COVER = 0.7f

    fun regions(win: Box, nodeBoxes: List<Box>, maxRegions: Int = MAX_REGIONS): List<Box> {
        val regions = ArrayList<Box>()
        val w = win.width
        val h = win.height
        val short = min(w, h)
        val long = max(w, h)
        if (short <= 0) return regions
        if (long <= short * 1.15f) {
            // Fenetre presque carree (moitie d'ecran partage, fenetre flottante) : elle passe en une seule fois.
            regions += win
        } else {
            // Assez de carres pour ne laisser aucune bande de cote : 3 sur un telephone tenu droit (1080 x 2340),
            // 2 pour une fenetre peu allongee, jusqu'a 5 pour une fenetre tres etroite.
            val n = ((long + short - 1) / short).coerceIn(2, 5)
            for (i in 0 until n) {
                val offset = ((long - short).toLong() * i / (n - 1)).toInt()
                regions += if (h >= w) {
                    Box(win.left, win.top + offset, win.right, win.top + offset + short)
                } else {
                    Box(win.left + offset, win.top, win.left + offset + short, win.bottom)
                }
            }
        }
        val tileArea = min(w, h).toLong() * min(w, h)
        // Icones et petits avatars (moins de 15 % de la largeur) : les carres les couvrent deja.
        val minSide = (min(w, h) * 0.15f).roundToInt()
        val budget = max(0, maxRegions - regions.size)
        val picked = ArrayList<Box>()
        for (b in nodeBoxes.filter { it.area < tileArea * 0.45 && min(it.width, it.height) >= minSide }.sortedByDescending { it.area }) {
            if (picked.size >= budget) break
            // Une image et son cadre (meme rectangle a quelques pixels pres) ne valent qu'un passage de l'IA.
            if (picked.none { it.iou(b) > 0.85f }) picked += b
        }
        return regions + picked
    }

    fun analyze(
        win: Box,
        nodes: List<ScreenNode>,
        detector: RegionDetector,
        faceGender: FaceGender? = null,
        cfg: NsfwRules.Config = NsfwRules.config,
        maxRegions: Int = MAX_REGIONS,
    ): ScreenResult {
        val usable = nodes.mapNotNull { n -> n.box.intersect(win)?.let { ScreenNode(it, n.video) } }
            .filter { it.box.width >= 48 && it.box.height >= 48 }
        var inferences = 0
        // Genre des visages par le modele specialise : un avis par cadre de visage. Un meme visage est vu dans
        // plusieurs zones, et son genre est decide avec tous ces avis ensemble (voir FaceRefiner.Rules.combine).
        val faceViews = FaceRefiner.Views()
        // Une meme zone ne passe qu'une fois dans l'IA : une image deja vue seule au premier passage
        // sert directement a sa propre verification (meme entree = meme resultat).
        val memo = HashMap<Box, List<Detection>>()
        // Le genre des visages, lui, est relu a chaque usage : il se precise au fil des vues.
        fun detect(r: Box): List<Detection> = FaceRefiner.refine(
            memo.getOrPut(r) {
                inferences++
                // (Une zone aux coordonnees absurdes ferait echouer toute l'analyse de l'ecran.)
                detector.detect(r).filter { it.x1.isFinite() && it.y1.isFinite() && it.x2.isFinite() && it.y2.isFinite() }
            },
            faceGender, faceViews, r,
        )
        // Les photos et videos de l'ecran (pas les icones) : chacune est jugee a part, avec ses propres visages.
        // L'image ou la video plein ecran en fait partie : c'est elle qui tient ensemble une personne sur laquelle
        // est pose un bouton (lecture, son), sinon ce bouton couperait la personne en deux.
        val minSide = (min(win.width, win.height) * 0.15f).roundToInt()
        val images = usable.map { it.box }.filter { min(it.width, it.height) >= minSide }
        /** La plus grande image qui contient cette zone (la fenetre entiere s'il n'y en a pas). */
        fun homeOf(d: Detection): Box =
            images.filter { it.contains(d.cx.toInt(), d.cy.toInt()) }.maxByOrNull { it.area } ?: win

        // 1. Premier passage. L'IA passe d'abord sur toutes les zones : un visage a cheval sur deux carres est
        // alors connu en entier, et chaque carre est juge avec les visages et les torses masculins des autres
        // (une grande photo du fil met le visage dans un carre et le corps dans le suivant).
        val first = regions(win, usable.map { it.box }, maxRegions)
        first.forEach { detect(it) }
        val others = if (cfg.firstPassContext) first.flatMap { detect(it) }.filter { it.cls in NudeLabels.CONTEXT } else emptyList()
        val candidates = ArrayList<Detection>()
        for (r in first) candidates += NsfwRules.evaluate(detect(r), cfg, others, images).hits
        if (candidates.isEmpty()) return ScreenResult.empty(inferences)

        // 2. Double verification, groupe par groupe.
        // Vue d'ensemble (tout l'ecran en petit) : retrouve le visage ou le torse masculin quand une zone
        // agrandie (video plein ecran) coupe la personne en morceaux.
        detect(win)
        // Visages et torses masculins de tout l'ecran, avec le genre tel qu'on le connait a cet instant.
        fun context() = (first.flatMap { detect(it) } + detect(win)).filter { it.cls in NudeLabels.CONTEXT }
        // Un groupe ne deborde pas de son image : deux vignettes voisines sont verifiees chacune de son cote
        // (sinon la vraie detection de l'une confirmait la fausse de l'autre).
        val clusters = Box.merge(candidates.map { Box.of(it).expand(0.25f, homeOf(it)) })
        // La vue d'ensemble ne vaut "deuxieme avis" que si elle montre autre chose qu'un carre du premier passage :
        // dans une fenetre carree ou presque, c'est la meme image, qui se confirmerait elle-meme.
        val overviewIsAnotherView = win !in first && max(win.width, win.height) >= 1.5f * min(win.width, win.height)
        // (Vue d'ensemble : la personne entiere, mais en tres petit ; ses scores sont plus bas que ceux des carres.)
        val overviewCfg = if (cfg.overviewSlack > 0f) cfg.lowered(cfg.overviewSlack) else cfg
        val confirmed = ArrayList<Detection>()
        var rejected = 0
        var checks = 0
        for (c in clusters) {
            val inCluster = candidates.filter { c.intersects(Box.of(it)) }
            // (Zone hors de la fenetre dont seule la marge y revient : rien a verifier.)
            if (inCluster.isEmpty()) continue
            val seenSoFar = context()
            // Les zones du premier passage, rejugees avec les visages et les torses masculins de tout l'ecran.
            fun again() = first.flatMap { NsfwRules.evaluate(detect(it), cfg, seenSoFar, images).hits }.filter { h -> c.intersects(Box.of(h)) }
            if (inCluster.any { it.cls in NudeLabels.EXPLICIT && it.score >= cfg.strongExplicit }) {
                // Nudite quasi certaine : pas de re-analyse de pres, seulement ce nouveau jugement (un torse dont
                // le visage d'homme n'apparait que dans la vue d'ensemble n'est plus "de genre inconnu").
                val sure = again()
                if (sure.any { it.cls in NudeLabels.EXPLICIT && it.score >= cfg.strongExplicit }) {
                    confirmed += sure
                    continue
                }
            }
            // Deuxieme avis deja en main : la vue d'ensemble. Si elle retient elle aussi quelque chose a cet
            // endroit, deux vues independantes sont d'accord. (Avant, seule la zone de verification comptait : pour
            // une grande photo du fil, c'est la photo entiere, vue de plus loin que le carre, et un ventre nu passe
            // de 0,52 a 0,29 suffisait a annuler un maillot que le carre et la vue d'ensemble voyaient tous deux.)
            if (cfg.overviewConfirms && overviewIsAnotherView &&
                NsfwRules.evaluate(detect(win), overviewCfg, seenSoFar, images).hits.any { h -> c.intersects(Box.of(h)) }
            ) {
                val close = again()
                if (close.isNotEmpty()) {
                    confirmed += close
                    continue
                }
            }
            if (++checks > MAX_CHECKS) {
                rejected += inCluster.size
                continue
            }
            val core = inCluster.map { Box.of(it) }.reduce { a, b -> a.union(b) }
            // (Une zone de verification qui retombe sur un carre du premier passage le confirmerait lui-meme : on
            // reprend alors la vue rapprochee.)
            val wide = verificationCrop(c, core, usable, win, cfg.mediaVerifyMin)
            val crop = if (first.any { it.iou(wide) > 0.9f }) verificationCrop(c, core, usable, win) else wide
            // (La zone de verification donne aussi une vue de plus des visages : le contexte se lit apres.)
            val dets = detect(crop)
            val ok = NsfwRules.evaluate(dets, cfg, context(), images).hits.filter { h -> c.intersects(Box.of(h)) }
            if (ok.isEmpty()) rejected += inCluster.size else confirmed += ok
        }
        if (confirmed.isEmpty()) return ScreenResult.empty(inferences, rejected)

        // 3. Zones a flouter.
        val boxes = confirmed.map { d ->
            val b = Box.of(d)
            enclosingNode(b, usable, win) ?: b.expand(0.6f, win)
        }
        val blur = Box.merge(boxes.mapNotNull { it.intersect(win) })
        val videoHit = usable.any { n -> n.video && confirmed.any { n.box.intersects(Box.of(it)) } }
        val best = confirmed.maxByOrNull { (if (it.cls in NudeLabels.EXPLICIT) 1f else 0f) + it.score }
        return ScreenResult(
            blurBoxes = blur,
            hits = confirmed,
            reason = best?.label,
            explicit = confirmed.any { it.cls in NudeLabels.EXPLICIT },
            strong = confirmed.any { it.cls in NudeLabels.EXPLICIT && it.score >= cfg.strongExplicit },
            videoHit = videoHit,
            inferences = inferences,
            rejected = rejected,
        )
    }

    /**
     * Plus petite image de l'ecran qui contient (presque toute) la zone `b`, hors image plein ecran.
     * Une icone posee sur la photo (bouton de lecture, pastille "plusieurs photos") contient parfois le centre
     * de la detection sans contenir la detection : elle ne doit ni servir de zone de verification, ni de flou.
     */
    private fun enclosingNode(b: Box, nodes: List<ScreenNode>, win: Box): Box? {
        val area = b.area
        if (area <= 0L) return null
        val around = nodes.map { it.box }
            .filter { it.area < win.area * 0.8 && (it.intersect(b)?.area ?: 0L) >= area * COVER }
            .sortedBy { it.area }
        // Une icone a peine plus grande que la detection n'est pas "l'image" : on lui prefere l'image, plus grande,
        // qui les contient toutes les deux. Seule candidate, elle est gardee (vignette en tres gros plan)... sauf
        // si la vraie image est celle qui remplit l'ecran : l'icone n'est alors qu'un bouton pose dessus.
        val whole = nodes.any { it.box.area >= win.area * 0.8 && (it.box.intersect(b)?.area ?: 0L) >= area * COVER }
        return around.firstOrNull { it.area >= area * 3 / 2 } ?: if (whole) null else around.lastOrNull()
    }

    /**
     * Zone de re-analyse d'un groupe : l'image qui contient ses detections (`core`),
     * sinon un carre 2,2 x plus grand que le groupe.
     */
    fun verificationCrop(cluster: Box, core: Box, nodes: List<ScreenNode>, win: Box, mediaMin: Float = 0f): Box {
        enclosingNode(core, nodes, win)?.let { return it }
        // (Plein ecran : assez large pour garder le corps autour de la zone, voir NsfwRules.Config.mediaVerifyMin.)
        val size = max(max(160, (max(cluster.width, cluster.height) * 2.2f).roundToInt()), (min(win.width, win.height) * mediaMin).roundToInt())
        return Box.squareAround(cluster.centerX, cluster.centerY, size, win)
    }
}
