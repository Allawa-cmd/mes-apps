package com.focus.core

import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import kotlin.math.max
import kotlin.math.roundToInt

/** Outils communs aux bancs d'essai sur photos : jeu de photos, faux ecrans de telephone, calcul en parallele. */
internal object Bench {
    const val SCREEN_W = 1080
    const val SCREEN_H = 2340
    val LAYOUTS = listOf("fil", "plein_ecran", "grille")
    private const val TAB = '\t'

    class Row(val group: String, val expected: String, val file: File) {
        val key: String get() = "$group/${file.name}"
    }

    /** Position de la photo et des images de l'arbre d'accessibilite dans le faux ecran. */
    class Layout(val imageBox: Box, val nodes: List<ScreenNode>)

    /** Un detecteur et un modele homme / femme par fil de calcul, charges seulement s'il y a quelque chose a calculer. */
    class Tools(model: File, genderModel: File?) : AutoCloseable {
        val hasGender = genderModel?.exists() == true
        private val lazyDetector = lazy { JvmDetector(model, 1) }
        private val lazyGender = lazy { JvmFaceGender(genderModel!!) }
        val detector: JvmDetector get() = lazyDetector.value
        val gender: JvmFaceGender? get() = if (hasGender) lazyGender.value else null

        override fun close() {
            if (lazyDetector.isInitialized()) lazyDetector.value.close()
            if (lazyGender.isInitialized()) lazyGender.value.close()
        }
    }

    /**
     * Resultats bruts de l'IA gardes sur disque (zones analysees, visages, taille des photos).
     * Le premier passage calcule tout ; ensuite, comparer d'autres regles ou d'autres seuils sur les memes
     * photos ne prend que quelques secondes : seules les zones jamais vues sont calculees.
     * Le fichier depend des deux modeles : en changer un repart de zero.
     */
    class Cache(private val file: File) {
        private val dets = ConcurrentHashMap<String, List<Detection>>()
        private val faces = ConcurrentHashMap<String, Float>()
        private val sizes = ConcurrentHashMap<String, Pair<Int, Int>>()
        val computed = AtomicInteger()

        init {
            if (file.exists()) {
                file.forEachLine { line ->
                    val p = line.split(TAB)
                    if (p.size == 3) {
                        when (p[0]) {
                            "D" -> dets[p[1]] = p[2].split(';').filter { it.isNotEmpty() }.map { d ->
                                val v = d.split(',')
                                Detection(v[0].toInt(), v[1].toFloat(), v[2].toFloat(), v[3].toFloat(), v[4].toFloat(), v[5].toFloat())
                            }
                            "F" -> faces[p[1]] = p[2].toFloat()
                            "S" -> sizes[p[1]] = p[2].substringBefore(',').toInt() to p[2].substringAfter(',').toInt()
                        }
                    }
                }
            }
        }

        /**
         * Zones demandees alors que la photo n'est plus sur le disque et que le resultat n'est pas en memoire :
         * comptees comme "rien vu". (Les photos telechargees pour le banc sont supprimees apres leur premiere analyse.)
         */
        val missing = AtomicInteger()

        val size: Int get() = dets.size + faces.size

        /** La photo a deja ete analysee : elle reste dans le banc meme si son fichier a ete supprime. */
        fun knows(photoKey: String) = sizes.containsKey(photoKey)

        /** `image` renvoie null si la photo n'est plus sur le disque. */
        fun <I> detections(key: String, image: () -> I?, compute: (I) -> List<Detection>): List<Detection> {
            dets[key]?.let { return it }
            val img = image()
            if (img == null) {
                missing.incrementAndGet()
                return emptyList()
            }
            return compute(img).also {
                dets[key] = it
                computed.incrementAndGet()
            }
        }

        /** NaN dans le fichier = "le modele ne peut pas le dire". */
        fun <I> face(key: String, image: () -> I?, compute: (I) -> Float?): Float? {
            val known = faces[key]
            if (known != null) return if (known.isNaN()) null else known
            val img = image()
            if (img == null) {
                missing.incrementAndGet()
                return null
            }
            val v = compute(img) ?: Float.NaN
            faces[key] = v
            computed.incrementAndGet()
            return if (v.isNaN()) null else v
        }

        /** Largeur et hauteur de la photo ; null si elle est illisible. */
        fun photoSize(key: String, compute: () -> Pair<Int, Int>?): Pair<Int, Int>? =
            sizes[key] ?: compute()?.also {
                sizes[key] = it
                computed.incrementAndGet()
            }

        fun save() {
            if (computed.get() == 0) return
            file.parentFile?.mkdirs()
            file.bufferedWriter().use { w ->
                for ((k, v) in sizes) w.write("S$TAB$k$TAB${v.first},${v.second}\n")
                for ((k, v) in faces) w.write("F$TAB$k$TAB$v\n")
                for ((k, v) in dets) {
                    w.write("D$TAB$k$TAB")
                    w.write(v.joinToString(";") { "${it.cls},${it.score},${it.x1},${it.y1},${it.x2},${it.y2}" })
                    w.write("\n")
                }
            }
        }
    }

    /**
     * Fichier de resultats gardes pour ces deux modeles, a cote des photos (dossier memoire-ia) : les photos
     * supprimees apres leur analyse ne se recalculent pas, leurs resultats ne doivent donc pas partir avec un
     * nettoyage de core/build (ou ils etaient ranges avant).
     */
    fun cacheFor(model: File, genderModel: File?): Cache {
        val gender = genderModel?.takeIf { it.exists() }?.let { "${it.length()}-${it.lastModified()}" } ?: "sans"
        val name = "ia-${model.length()}-${model.lastModified()}-$gender.tsv"
        val old = File("build/banc-memoire/$name")
        val dir = System.getProperty("focus.calib").orEmpty()
        if (dir.isEmpty()) return Cache(old)
        val file = File(File(dir, "memoire-ia"), name)
        if (!file.exists() && old.exists()) {
            file.parentFile.mkdirs()
            old.copyTo(file)
        }
        return Cache(file)
    }

    /**
     * Photos listees dans les manifest*.csv du dossier (groupe,attendu,fichier,...).
     * `known` : photo deja analysee (resultats en memoire), gardee meme si son fichier a ete supprime.
     */
    fun rows(dir: String, only: Set<String> = emptySet(), known: (Row) -> Boolean = { false }): List<Row> {
        val manifests = File(dir).listFiles { f -> f.name.startsWith("manifest") && f.name.endsWith(".csv") }.orEmpty()
        return manifests.sortedBy { it.name }.flatMap { m ->
            m.readLines().drop(1).mapNotNull { line ->
                val parts = parseCsv(line)
                if (parts.size < 3) null else Row(parts[0], parts[1], File(File(dir, parts[0]), parts[2]))
            }
        }.filter { (it.file.exists() || known(it)) && (only.isEmpty() || it.group in only) }.distinctBy { it.key }
    }

    /** Verite terrain verifiee a l'oeil (verite.csv : groupe;fichier;oui|non|gris), sinon l'attendu du groupe. */
    fun truth(dir: String): (Row) -> String {
        val truth = HashMap<String, String>()
        File(dir, "verite.csv").takeIf { it.exists() }?.readLines()?.forEach { line ->
            val p = line.trimStart(0xFEFF.toChar()).split(';')
            if (p.size >= 3) truth["${p[0]}/${p[1]}"] = p[2].trim()
        }
        return { r ->
            truth[r.key] ?: when (r.expected) {
                "ok" -> "non"
                "flou" -> "oui"
                else -> "gris"
            }
        }
    }

    /**
     * Ou se trouvent la photo et les images de l'ecran, pour une photo de `w` x `h` pixels.
     * `top` : position verticale de la photo dans le fil (pour simuler un defilement).
     */
    fun layoutOf(w: Int, h: Int, layout: String, top: Int = 360): Layout = when (layout) {
        "fil" -> {
            // Fil type Instagram : photo pleine largeur sous l'en-tete.
            val height = (h * SCREEN_W.toFloat() / w).roundToInt()
            val box = Box(0, top, SCREEN_W, minOf(SCREEN_H, top + height))
            Layout(box, listOf(ScreenNode(box, video = false)))
        }
        // Video plein ecran type TikTok : image recadree pour remplir l'ecran, pas d'arbre d'images.
        "plein_ecran" -> Layout(Box(0, 0, SCREEN_W, SCREEN_H), emptyList())
        // Grille type Explorer : 3 colonnes, la photo dans la premiere case.
        else -> Layout(gridCell(0), (0 until 12).map { ScreenNode(gridCell(it), video = false) })
    }

    /** Haut de la photo testee quand une autre publication (un portrait) est affichee au-dessus d'elle. */
    private const val UNDER_TOP = 1040
    private const val ABOVE_TOP = 120

    /**
     * Fil avec deux publications : un portrait de `aw` x `ah` pixels en haut, la photo testee dessous.
     * Sert a verifier que le visage d'une photo ne decide pas du genre du corps de la photo suivante.
     */
    fun layoutUnder(w: Int, h: Int, aw: Int, ah: Int): Layout {
        val above = Box(0, ABOVE_TOP, SCREEN_W, minOf(UNDER_TOP - 60, ABOVE_TOP + (ah * SCREEN_W.toFloat() / aw).roundToInt()))
        val height = (h * SCREEN_W.toFloat() / w).roundToInt()
        val box = Box(0, UNDER_TOP, SCREEN_W, minOf(SCREEN_H, UNDER_TOP + height))
        return Layout(box, listOf(ScreenNode(above, video = false), ScreenNode(box, video = false)))
    }

    /** Dessine le faux ecran decrit par `layoutUnder`. */
    fun composeUnder(img: BufferedImage, above: BufferedImage): BufferedImage {
        val geo = layoutUnder(img.width, img.height, above.width, above.height)
        val screen = BufferedImage(SCREEN_W, SCREEN_H, BufferedImage.TYPE_INT_RGB)
        val g = screen.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
        g.color = Color(250, 250, 250)
        g.fillRect(0, 0, SCREEN_W, SCREEN_H)
        g.color = Color(220, 220, 220)
        g.fillRect(0, 0, SCREEN_W, ABOVE_TOP)
        val a = geo.nodes[0].box
        // Le portrait, coupe en bas s'il est trop haut (le visage est dans sa moitie haute).
        val shown = (a.height * above.width.toFloat() / SCREEN_W).roundToInt().coerceAtMost(above.height)
        g.drawImage(above, a.left, a.top, a.right, a.bottom, 0, 0, above.width, shown, null)
        // Entre les deux publications : boutons et legende.
        g.color = Color(200, 200, 200)
        g.fillRect(40, a.bottom + 40, 360, 28)
        g.fillRect(40, a.bottom + 90, 640, 28)
        val h = (img.height * SCREEN_W.toFloat() / img.width).roundToInt()
        g.drawImage(img, 0, UNDER_TOP, SCREEN_W, UNDER_TOP + h, 0, 0, img.width, img.height, null)
        g.dispose()
        return screen
    }

    private fun gridCell(i: Int) = Box((i % 3) * 360, 360 + (i / 3) * 360, (i % 3) * 360 + 358, 360 + (i / 3) * 360 + 358)

    /** Dessine le faux ecran de telephone decrit par `layoutOf`. */
    fun compose(img: BufferedImage, layout: String, top: Int = 360): BufferedImage {
        val screen = BufferedImage(SCREEN_W, SCREEN_H, BufferedImage.TYPE_INT_RGB)
        val g = screen.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
        when (layout) {
            "fil" -> {
                // Fond clair, en-tete gris.
                g.color = Color(250, 250, 250)
                g.fillRect(0, 0, SCREEN_W, SCREEN_H)
                g.color = Color(220, 220, 220)
                g.fillRect(0, 0, SCREEN_W, 360)
                val h = (img.height * SCREEN_W.toFloat() / img.width).roundToInt()
                g.drawImage(img, 0, top, SCREEN_W, top + h, 0, 0, img.width, img.height, null)
            }
            "plein_ecran" -> {
                g.color = Color.BLACK
                g.fillRect(0, 0, SCREEN_W, SCREEN_H)
                val scale = max(SCREEN_W.toFloat() / img.width, SCREEN_H.toFloat() / img.height)
                val w = (img.width * scale).roundToInt()
                val h = (img.height * scale).roundToInt()
                val x = (SCREEN_W - w) / 2
                val y = (SCREEN_H - h) / 2
                g.drawImage(img, x, y, x + w, y + h, 0, 0, img.width, img.height, null)
            }
            else -> {
                // Les autres cases sont neutres.
                g.color = Color.WHITE
                g.fillRect(0, 0, SCREEN_W, SCREEN_H)
                for (i in 0 until 12) {
                    val cell = gridCell(i)
                    if (i == 0) {
                        val side = minOf(img.width, img.height)
                        val sx = (img.width - side) / 2
                        val sy = (img.height - side) / 2
                        g.drawImage(img, cell.left, cell.top, cell.right, cell.bottom, sx, sy, sx + side, sy + side, null)
                    } else {
                        g.color = Color(120 + i * 8, 130 + i * 6, 140 + i * 4)
                        g.fillRect(cell.left, cell.top, cell.width, cell.height)
                    }
                }
            }
        }
        g.dispose()
        return screen
    }

    fun load(f: File): BufferedImage? = try {
        ImageIO.read(f)?.let {
            val rgb = BufferedImage(it.width, it.height, BufferedImage.TYPE_INT_RGB)
            val g = rgb.createGraphics()
            g.color = Color.WHITE
            g.fillRect(0, 0, it.width, it.height)
            g.drawImage(it, 0, 0, null)
            g.dispose()
            rgb
        }
    } catch (_: Exception) {
        null
    }

    fun parseCsv(line: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var quoted = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                c == '"' && quoted && i + 1 < line.length && line[i + 1] == '"' -> { sb.append('"'); i++ }
                c == '"' -> quoted = !quoted
                c == ',' && !quoted -> { out += sb.toString(); sb.clear() }
                else -> sb.append(c)
            }
            i++
        }
        out += sb.toString()
        return out
    }

    /**
     * Applique `work` a chaque element sur plusieurs coeurs (un detecteur par fil de calcul)
     * et renvoie les resultats dans l'ordre des elements : le rapport ne depend pas du nombre de coeurs.
     */
    fun <T, R> parallel(items: List<T>, model: File, genderModel: File?, work: (T, Tools) -> R): List<R> {
        // Chaque detecteur calcule sur un seul fil : plusieurs detecteurs a plusieurs fils se genent entre eux.
        val workers = (Runtime.getRuntime().availableProcessors() * 3 / 5).coerceIn(1, 12)
        val all = ConcurrentLinkedQueue<Tools>()
        val local = ThreadLocal.withInitial { Tools(model, genderModel).also { all += it } }
        val pool = Executors.newFixedThreadPool(workers)
        try {
            return items.map { item -> pool.submit(Callable { work(item, local.get()) }) }.map { it.get() }
        } finally {
            pool.shutdown()
            all.forEach { it.close() }
        }
    }

    private fun key(prefix: String, b: Box) = "$prefix|${b.left},${b.top},${b.right},${b.bottom}"

    /**
     * Detecteur d'un ecran : resultat repris du fichier quand la zone a deja ete calculee ;
     * `screen` (dessin du faux ecran) n'est appele que s'il faut vraiment calculer.
     */
    fun detector(cache: Cache, prefix: String, tools: Tools, screen: () -> BufferedImage?) =
        RegionDetector { r -> cache.detections(key(prefix, r), screen) { tools.detector.detect(it, r) } }

    fun gender(cache: Cache, prefix: String, tools: Tools, screen: () -> BufferedImage?): FaceGender? {
        if (!tools.hasGender) return null
        return FaceGender { b -> cache.face(key("$prefix|visage", b), screen) { tools.gender!!.maleProbability(it, b) } }
    }

    /** Tous les seuils de detection decales de `d` (negatif = plus sensible), pour mesurer les marges. */
    fun shifted(c: NsfwRules.Config, d: Float) = c.lowered(-d)
}
