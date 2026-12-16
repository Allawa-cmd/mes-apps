package com.focus.core

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.roundToInt

/** Modele homme / femme sur le visage (genderage d'InsightFace), meme pretraitement que sur le telephone. */
class JvmFaceGender(model: File) : AutoCloseable {
    private val size = 96
    private val plane = size * size
    private val env = OrtEnvironment.getEnvironment()
    private val session = env.createSession(model.absolutePath, OrtSession.SessionOptions())
    private val inputName = session.inputNames.first()
    private val tile = BufferedImage(size, size, BufferedImage.TYPE_INT_RGB)
    private val buf = FloatBuffer.allocate(3 * plane)

    fun forImage(img: BufferedImage) = FaceGender { box -> maleProbability(img, box) }

    fun maleProbability(img: BufferedImage, face: Box): Float? {
        val c = FaceRefiner.cropFor(face)
        val inter = c.intersect(Box(0, 0, img.width, img.height)) ?: return null
        val s = size.toFloat() / c.width
        val g = tile.createGraphics()
        g.color = Color.BLACK
        g.fillRect(0, 0, size, size)
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.drawImage(
            img,
            ((inter.left - c.left) * s).roundToInt(), ((inter.top - c.top) * s).roundToInt(),
            ((inter.right - c.left) * s).roundToInt(), ((inter.bottom - c.top) * s).roundToInt(),
            inter.left, inter.top, inter.right, inter.bottom, null,
        )
        g.dispose()
        val px = tile.getRGB(0, 0, size, size, null, 0, size)
        for (i in 0 until plane) {
            val p = px[i]
            buf.put(i, ((p shr 16) and 0xFF).toFloat())
            buf.put(plane + i, ((p shr 8) and 0xFF).toFloat())
            buf.put(2 * plane + i, (p and 0xFF).toFloat())
        }
        buf.rewind()
        val out = OnnxTensor.createTensor(env, buf, longArrayOf(1, 3, size.toLong(), size.toLong())).use { t ->
            session.run(mapOf(inputName to t)).use { res ->
                val fb = (res[0] as OnnxTensor).floatBuffer
                FloatArray(fb.remaining()).also { fb.get(it) }
            }
        }
        return FaceRefiner.maleFromOutput(out)
    }

    override fun close() = session.close()
}

/** Meme pretraitement que NsfwDetector (telephone) : carre noir a droite / en bas, 320 x 320, RGB / 255. */
class JvmDetector(model: File, threads: Int = 4) : AutoCloseable {
    private val size = 320
    private val plane = size * size
    private val env = OrtEnvironment.getEnvironment()
    private val session = env.createSession(model.absolutePath, OrtSession.SessionOptions().apply { setIntraOpNumThreads(threads) })
    private val inputName = session.inputNames.first()
    private val tile = BufferedImage(size, size, BufferedImage.TYPE_INT_RGB)
    private val buf = FloatBuffer.allocate(3 * plane)

    fun detect(src: BufferedImage, region: Box): List<Detection> {
        val w = region.width
        val h = region.height
        if (w < 16 || h < 16) return emptyList()
        val scale = size.toFloat() / max(w, h)
        val g = tile.createGraphics()
        g.color = Color.BLACK
        g.fillRect(0, 0, size, size)
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.drawImage(src, 0, 0, (w * scale).roundToInt(), (h * scale).roundToInt(), region.left, region.top, region.right, region.bottom, null)
        g.dispose()
        val px = tile.getRGB(0, 0, size, size, null, 0, size)
        for (i in 0 until plane) {
            val p = px[i]
            buf.put(i, ((p shr 16) and 0xFF) / 255f)
            buf.put(plane + i, ((p shr 8) and 0xFF) / 255f)
            buf.put(2 * plane + i, (p and 0xFF) / 255f)
        }
        buf.rewind()
        val raw = OnnxTensor.createTensor(env, buf, longArrayOf(1, 3, size.toLong(), size.toLong())).use { t ->
            session.run(mapOf(inputName to t)).use { res ->
                val fb = (res[0] as OnnxTensor).floatBuffer
                FloatArray(fb.remaining()).also { fb.get(it) }
            }
        }
        return YoloDecoder.postprocess(raw).map {
            Detection(it.cls, it.score, region.left + it.x1 / scale, region.top + it.y1 / scale, region.left + it.x2 / scale, region.top + it.y2 / scale)
        }.filter { it.x2 > region.left && it.y2 > region.top && it.x1 < region.right && it.y1 < region.bottom }
    }

    override fun close() = session.close()
}
