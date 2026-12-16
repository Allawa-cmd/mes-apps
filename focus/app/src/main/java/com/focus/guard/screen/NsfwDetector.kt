package com.focus.guard.screen

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.util.Log
import com.focus.core.Box
import com.focus.core.Detection
import com.focus.core.YoloDecoder
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

fun Box.toRect() = Rect(left, top, right, bottom)

/**
 * IA NudeNet 320n executee sur le telephone (ONNX Runtime).
 * Pretraitement identique a nudenet.py et au banc d'essai PC : carre complete en noir
 * a droite / en bas, 320x320, RGB / 255. A utiliser depuis un seul thread.
 *
 * Deux reglages du meme modele, memes resultats :
 *  - courant (2 fils) : pour revoir une page deja vue (video qui continue), ou la batterie compte plus que la vitesse ;
 *  - presse (4 fils) : pour une page nouvelle (apres un defilement, une video suivante), ou chaque dixieme de seconde
 *    est du temps pendant lequel l'image reste nette.
 * Mesure sur un S23+ (19 nov. 2026, grille TikTok) : 73 ms par passage a 2 fils, 57 ms a 4. Essayes aussi, sans gain :
 * le moteur accelere d'Android (NNAPI, 70 ms), le moteur standard sans XNNPACK (91 ms), des fils qui tournent a vide
 * entre deux calculs (51 a 79 ms selon la chauffe), un seul fil pour le moteur standard (137 ms).
 *
 * 1.8 : rien n'est plus alloue a chaque passage. L'image d'entree est preparee dans un tableau puis copiee d'un bloc
 * (avant : 307 200 ecritures une a une dans la memoire de l'IA), et l'IA ecrit son resultat directement dans une zone
 * gardee d'un passage a l'autre (avant : deux copies de 185 Ko par passage, a ramasser ensuite). Memes nombres en
 * entree et en sortie, donc memes detections. Si ce telephone refuse la sortie gardee, retour a la facon d'avant.
 */
class NsfwDetector(ctx: Context) : Closeable {
    companion object {
        const val SIZE = 320
        private const val PLANE = SIZE * SIZE
        private const val THREADS = 2
        private const val RUSH_THREADS = 4
        private const val TAG = "FocusModel"
        private val SHAPE = longArrayOf(1, 3, SIZE.toLong(), SIZE.toLong())

        /** Chaque niveau de couleur (0 a 255) divise par 255, calcule une fois : exactement les nombres d'avant. */
        private val LEVELS = FloatArray(256) { it / 255f }
    }

    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val rush: OrtSession?
    private val inputName: String
    private val input: FloatBuffer = ByteBuffer.allocateDirect(4 * 3 * PLANE).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val planes = FloatArray(3 * PLANE)
    private val pixels = IntArray(PLANE)

    /**
     * Entree et sortie gardees d'un passage a l'autre (voir en tete). La sortie est preparee apres le premier passage,
     * a la taille que l'IA a vraiment rendue ; null tant qu'elle ne l'est pas, ou si ce telephone l'a refusee.
     */
    private var inTensor: OnnxTensor? = null
    private var outName: String? = null
    private var outBuf: FloatBuffer? = null
    private var outTensor: OnnxTensor? = null
    private var outArray: FloatArray? = null
    private var pinTried = false
    private val tile = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(tile)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val src = Rect()
    private val dst = RectF()

    var lastInferenceMs = 0L
        private set

    init {
        val bytes = ctx.assets.open("nudenet_320n.onnx").use { it.readBytes() }
        session = create(bytes, THREADS)
        inputName = session.inputNames.first()
        // (Sans lui, tout passe par le reglage courant : plus lent, jamais faux.)
        rush = try {
            create(bytes, RUSH_THREADS)
        } catch (t: Throwable) {
            Log.w(TAG, "Reglage presse indisponible", t)
            null
        }
    }

    private fun create(bytes: ByteArray, threads: Int): OrtSession = try {
        options(threads, xnnpack = true).use { env.createSession(bytes, it) }
    } catch (t: Throwable) {
        // Moteur accelere refuse par ce telephone : moteur standard, plus lent mais toujours disponible.
        Log.w(TAG, "XNNPACK indisponible, moteur CPU standard", t)
        options(threads, xnnpack = false).use { env.createSession(bytes, it) }
    }

    private fun options(threads: Int, xnnpack: Boolean): OrtSession.SessionOptions {
        val opts = OrtSession.SessionOptions()
        opts.setIntraOpNumThreads(threads)
        opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        // Batterie : entre deux calculs, les fils de l'IA s'endorment au lieu de tourner a vide en attendant la suite.
        try {
            opts.addConfigEntry("session.intra_op.allow_spinning", "0")
        } catch (_: Throwable) {
        }
        if (xnnpack) {
            try {
                opts.addXnnpack(mapOf("intra_op_num_threads" to threads.toString()))
            } catch (_: Throwable) {
                // XNNPACK indisponible : moteur CPU standard.
            }
        }
        return opts
    }

    /**
     * Analyse la zone `region` de `bitmap`. Renvoie les detections en coordonnees de `bitmap`.
     * `hurry` : page nouvelle, reglage presse (voir en tete).
     */
    fun detect(bitmap: Bitmap, region: Box, hurry: Boolean = false): List<Detection> {
        val w = region.width
        val h = region.height
        if (w < 16 || h < 16) return emptyList()
        val scale = SIZE.toFloat() / maxOf(w, h)
        canvas.drawColor(Color.BLACK)
        src.set(region.left, region.top, region.right, region.bottom)
        dst.set(0f, 0f, w * scale, h * scale)
        canvas.drawBitmap(bitmap, src, dst, paint)
        tile.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)
        val levels = LEVELS
        val planes = planes
        for (i in 0 until PLANE) {
            val p = pixels[i]
            planes[i] = levels[(p shr 16) and 0xFF]
            planes[PLANE + i] = levels[(p shr 8) and 0xFF]
            planes[2 * PLANE + i] = levels[p and 0xFF]
        }
        input.clear()
        input.put(planes)
        input.rewind()
        val t0 = SystemClock.elapsedRealtime()
        val engine = if (hurry) rush ?: session else session
        val raw = infer(engine)
        lastInferenceMs = SystemClock.elapsedRealtime() - t0
        // Retour dans les coordonnees de l'image source (on ignore la bande noire de remplissage).
        return YoloDecoder.postprocess(raw).map {
            Detection(
                it.cls, it.score,
                region.left + it.x1 / scale, region.top + it.y1 / scale,
                region.left + it.x2 / scale, region.top + it.y2 / scale,
            )
        }.filter { it.x2 > region.left && it.y2 > region.top && it.x1 < region.right && it.y1 < region.bottom }
    }

    /**
     * Un passage de l'IA sur l'image deja posee dans `input`. Le tableau rendu est reutilise au passage suivant :
     * il est lu tout de suite (YoloDecoder en tire des detections a part).
     */
    private fun infer(engine: OrtSession): FloatArray {
        val pin = outTensor
        val inT = inTensor
        val name = outName
        val buf = outBuf
        val arr = outArray
        if (pin != null && inT != null && name != null && buf != null && arr != null) {
            try {
                // (Le resultat ne possede pas la sortie gardee : le fermer ne la ferme pas.)
                engine.run(mapOf(inputName to inT), mapOf(name to pin)).use { }
                buf.rewind()
                buf.get(arr)
                return arr
            } catch (t: Throwable) {
                // Refus imprevu : la facon d'avant, pour ce passage et les suivants. Jamais d'analyse perdue pour ca.
                Log.w(TAG, "Sortie gardee refusee, retour a la copie a chaque passage", t)
                releasePinned()
            }
        }
        return OnnxTensor.createTensor(env, input, SHAPE).use { tensor ->
            engine.run(mapOf(inputName to tensor)).use { result ->
                val out = result.get(0) as OnnxTensor
                val fb = out.floatBuffer
                val copy = FloatArray(fb.remaining()).also { fb.get(it) }
                if (!pinTried) {
                    pinTried = true
                    preparePinned(out.info.shape, copy.size)
                }
                copy
            }
        }
    }

    /** Prepare l'entree et la sortie gardees, a la forme de la sortie que l'IA vient de rendre. */
    private fun preparePinned(shape: LongArray, count: Int) {
        try {
            val name = session.outputNames.first()
            if (shape.isEmpty() || shape.any { it <= 0 } || shape.fold(1L) { a, b -> a * b } != count.toLong()) return
            val buf = ByteBuffer.allocateDirect(4 * count).order(ByteOrder.nativeOrder()).asFloatBuffer()
            outTensor = OnnxTensor.createTensor(env, buf, shape)
            inTensor = OnnxTensor.createTensor(env, input, SHAPE)
            outBuf = buf
            outArray = FloatArray(count)
            outName = name
        } catch (t: Throwable) {
            Log.w(TAG, "Sortie gardee indisponible", t)
            releasePinned()
        }
    }

    private fun releasePinned() {
        try {
            outTensor?.close()
        } catch (_: Throwable) {
        }
        try {
            inTensor?.close()
        } catch (_: Throwable) {
        }
        outTensor = null
        inTensor = null
        outBuf = null
        outArray = null
        outName = null
    }

    override fun close() {
        releasePinned()
        try {
            session.close()
        } catch (_: Throwable) {
        }
        try {
            rush?.close()
        } catch (_: Throwable) {
        }
        tile.recycle()
    }
}
