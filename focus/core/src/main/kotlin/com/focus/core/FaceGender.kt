package com.focus.core

/**
 * Probabilite qu'un visage soit celui d'un homme (0..1), ou null si on ne peut pas le dire.
 * Fourni par la plateforme (telephone : ONNX Runtime Android ; PC : ONNX Runtime Java),
 * avec le modele specialise genderage (InsightFace).
 */
fun interface FaceGender {
    fun maleProbability(face: Box): Float?
}

/**
 * Remplace le genre des visages donne par NudeNet (peu fiable : il voit souvent les hommes
 * aux cheveux longs comme des femmes) par celui du modele specialise.
 * Mesure sur le banc d'essai (FaceGenderStatsTest) : 85 % des visages d'hommes au-dessus de 65 % "homme",
 * mais 8 % sous 30 % (cheveux longs, visage jeune : David Laid, Zyzz) ; 2/3 des femmes sous 5 %.
 * A partir de 70 % : homme ; sous 10 % : femme ; entre les deux : incertain (NsfwRules ne s'y fie pas).
 */
object FaceRefiner {

    /** Reglage du modele homme / femme (modifiable pour comparer des reglages sur le banc d'essai). */
    data class Rules(
        /**
         * A partir de cette probabilite "homme" : visage d'homme. Entre 50 et 70 %, ce sont surtout des femmes
         * (cheveux tires, casquette, profil) : a 50 %, 7 maillots du banc passaient pour des tenues d'homme.
         * Mesure sur 6 212 photos : aucun physique masculin ne se rapproche du flou jusqu'a 80 % ; a 90 %, trois
         * sont floutes. 70 % garde donc de la marge des deux cotes.
         */
        val maleFrom: Float = 0.70f,
        /** Sous cette probabilite "homme" : visage de femme. */
        val femaleBelow: Float = 0.10f,
        /** Visage plus petit (pixels de la capture) : trop flou pour le modele, son avis "femme" ne compte pas. */
        val minFacePx: Int = 36,
        /**
         * "Femme" seulement si NudeNet voit lui aussi un visage de femme : deux modeles qui se trompent en meme
         * temps sur un homme, c'est plus rare qu'un seul.
         */
        val femaleNeedsNudeNet: Boolean = false,
        /**
         * Le meme visage est vu plusieurs fois par ecran (carres qui se recouvrent, vue d'ensemble, zone de
         * verification), chaque fois avec un cadre un peu different, et le modele peut changer d'avis du tout au
         * tout : 4 %, 43 % puis 74 % "homme" pour un meme visage de Zyzz tete baissee.
         * MEAN : la moyenne de toutes les vues (ce visage de Zyzz : 40 %, incertain). MAX : l'avis le plus "homme"
         * (un visage n'est "de femme" que si toutes les vues le disent ; coute des maillots sur le banc pour le
         * meme resultat cote physiques masculins). Avant, le premier avis calcule decidait : ce Zyzz etait floute.
         */
        val combine: Combine = Combine.MEAN,
        /**
         * "Femme" seulement si NudeNet est assez sur qu'il y a bien un visage a cet endroit : sur un "visage" a 0,3
         * (une affiche floue au fond de la salle, un visage tete baissee), le modele homme / femme repond n'importe
         * quoi avec aplomb. "Homme", lui, est accepte meme sur un visage douteux : l'erreur ne coute qu'un maillot.
         */
        val femaleMinFaceScore: Float = 0.40f,
        /**
         * Deux cadres qui se recouvrent plus que cela sont deux vues du meme visage (meme limite que NsfwRules
         * pour dire qu'un visage "homme" et un visage "femme" au meme endroit se contredisent).
         */
        val sameFace: Float = 0.4f,
        /**
         * Un visage coupe par le bord de la zone analysee (il depasse du carre) a un cadre faux, donc un avis faux :
         * 54 % "homme" pour une femme vue a 3 % dans le carre voisin, ou elle est entiere. Et ce visage "incertain"
         * rendait douteux le bon, au meme endroit : plus personne ne savait a qui etait le corps. Un visage coupe
         * reprend donc l'avis des vues ou il est entier ; vu entier nulle part, on ne le croit que s'il dit "homme".
         */
        val cutFaces: Boolean = true,
    )

    enum class Combine { MAX, MEAN }

    @Volatile
    var rules = Rules()

    /** Avis du modele sur les visages d'une capture, gardes d'une zone analysee a l'autre. */
    class Views {
        /** Un avis par cadre de visage entier, avec le score "c'est un visage" de NudeNet. */
        internal val whole = HashMap<Box, View>()

        /** A part, les visages coupes par le bord d'une zone : leur avis ne compte pour aucune autre vue. */
        internal val cut = HashMap<Box, Float?>()
    }

    internal class View(val male: Float?, val score: Float)

    private fun isFace(d: Detection) = d.cls == NudeLabels.FACE_MALE || d.cls == NudeLabels.FACE_FEMALE

    /**
     * `region` : zone de la capture que l'IA vient d'analyser (pour reperer les visages coupes par son bord).
     * A rappeler a chaque usage des detections d'une zone : le genre d'un visage se precise au fil des vues.
     */
    fun refine(dets: List<Detection>, gender: FaceGender?, views: Views = Views(), region: Box? = null): List<Detection> {
        if (gender == null) return dets
        val r = rules
        val faces = dets.filter { isFace(it) && it.score >= 0.25f }.sortedByDescending { it.score }
        if (faces.isEmpty()) return dets
        // Un seul visage par endroit (NudeNet donne parfois "homme" ET "femme" pour le meme visage) :
        // on garde l'avis le plus sur de NudeNet.
        val unique = ArrayList<Detection>()
        for (f in faces) if (unique.none { YoloDecoder.iou(it, f) > 0.4f }) unique += f
        val refined = unique.flatMap { f ->
            val box = Box.of(f)
            val cut = r.cutFaces && region != null && touchesEdge(box, region)
            if (!cut && !views.whole.containsKey(box)) views.whole[box] = View(gender.maleProbability(box), f.score)
            // Toutes les vues entieres de ce visage : c'est a elles toutes qu'on demande son genre, sa taille et
            // si c'est bien un visage. Chaque vue du meme visage rend ainsi le meme verdict.
            val same = views.whole.entries.filter { (b, _) -> b.iou(box) > r.sameFace || (cut && holds(b, box)) }
            val opinions = same.mapNotNull { it.value.male }
            val alone = same.isEmpty()
            val raw = when {
                alone -> {
                    if (!views.cut.containsKey(box)) views.cut[box] = gender.maleProbability(box)
                    views.cut[box]
                }
                opinions.isEmpty() -> null
                r.combine == Combine.MAX -> opinions.max()
                else -> opinions.average().toFloat()
            }
            // Petit visage (groupe de culturistes, vignette) : trop flou, on ne croit le modele que s'il dit
            // "homme" (se tromper dans ce sens ne fait que laisser passer un maillot) ; sinon incertain.
            val small = (same.maxOfOrNull { minOf(it.key.width, it.key.height) } ?: minOf(box.width, box.height)) < r.minFacePx
            // Meme chose quand les deux modeles ne sont pas d'accord sur "femme" (si cette regle est active).
            val disputed = r.femaleNeedsNudeNet && f.cls == NudeLabels.FACE_MALE
            // Ou quand NudeNet n'est sur dans aucune vue que ce soit un visage.
            val weak = (same.maxOfOrNull { it.value.score } ?: f.score) < r.femaleMinFaceScore
            val p = if (raw != null && (small || disputed || weak || alone) && raw < r.maleFrom) (r.maleFrom + r.femaleBelow) / 2 else raw
            // Le score reste "c'est bien un visage" (sert aussi a ignorer les parties intimes inventees dessus) ;
            // un genre certain rend le visage fiable pour NsfwRules (score au moins 0,5).
            val sure = maxOf(f.score, 0.5f)
            when {
                p == null -> listOf(f)
                p >= r.maleFrom -> listOf(Detection(NudeLabels.FACE_MALE, sure, f.x1, f.y1, f.x2, f.y2))
                p < r.femaleBelow -> listOf(Detection(NudeLabels.FACE_FEMALE, sure, f.x1, f.y1, f.x2, f.y2))
                // Incertain : les deux genres au meme score, NsfwRules ne s'y fie pas.
                else -> listOf(
                    Detection(NudeLabels.FACE_MALE, f.score, f.x1, f.y1, f.x2, f.y2),
                    Detection(NudeLabels.FACE_FEMALE, f.score, f.x1, f.y1, f.x2, f.y2),
                )
            }
        }
        return dets.filter { !isFace(it) } + refined
    }

    /** Le cadre touche le bord de la zone analysee : le visage en depasse. */
    private fun touchesEdge(b: Box, region: Box) =
        b.left <= region.left + 1 || b.top <= region.top + 1 || b.right >= region.right - 1 || b.bottom >= region.bottom - 1

    /** `part` (visage coupe) est un morceau du visage entier `whole` : presque tout dedans, et pas minuscule a cote. */
    private fun holds(whole: Box, part: Box): Boolean {
        val inside = whole.intersect(part)?.area ?: return false
        return inside >= part.area * 0.7f && part.area >= whole.area * 0.25f
    }

    /** Zone a donner au modele : carre centre sur le visage, 1,5 x sa taille (comme InsightFace). */
    fun cropFor(face: Box): Box {
        val side = (maxOf(face.width, face.height) * 1.5f).toInt().coerceAtLeast(8)
        val cx = face.centerX
        val cy = face.centerY
        return Box(cx - side / 2, cy - side / 2, cx - side / 2 + side, cy - side / 2 + side)
    }

    /** Sortie du modele [femme, homme, age] -> probabilite "homme" (softmax des deux premiers). */
    fun maleFromOutput(out: FloatArray): Float {
        val a = out[0]
        val b = out[1]
        val m = maxOf(a, b)
        val ea = kotlin.math.exp((a - m).toDouble())
        val eb = kotlin.math.exp((b - m).toDouble())
        return (eb / (ea + eb)).toFloat()
    }
}
