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
import com.focus.core.Box
import com.focus.core.FaceRefiner
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Modele homme / femme sur le visage (genderage d'InsightFace, 1,3 Mo), execute sur le telephone.
 * Corrige NudeNet qui prend souvent les hommes aux cheveux longs (David Laid, Zyzz...) pour des femmes.
 * Meme pretraitement que le banc d'essai PC : carre 1,5 x le visage, 96 x 96, RGB 0-255.
 * A utiliser depuis un seul thread.
 */
class FaceGenderClassifier(ctx: Context) : Closeable {
    private companion object {
        const val SIZE = 96
        const val PLANE = SIZE * SIZE
    }

    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val inputName: String
    private val input: FloatBuffer = ByteBuffer.allocateDirect(4 * 3 * PLANE).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val planes = FloatArray(3 * PLANE)
    private val pixels = IntArray(PLANE)
    private val tile = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(tile)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    init {
        val bytes = ctx.assets.open("genderage.onnx").use { it.readBytes() }
        session = OrtSession.SessionOptions().use { opts ->
            opts.setIntraOpNumThreads(1)
            env.createSession(bytes, opts)
        }
        inputName = session.inputNames.first()
    }

    fun maleProbability(bitmap: Bitmap, face: Box): Float? {
        val c = FaceRefiner.cropFor(face)
        val inter = c.intersect(Box(0, 0, bitmap.width, bitmap.height)) ?: return null
        val s = SIZE.toFloat() / c.width
        canvas.drawColor(Color.BLACK)
        canvas.drawBitmap(
            bitmap,
            Rect(inter.left, inter.top, inter.right, inter.bottom),
            Rect(
                ((inter.left - c.left) * s).toInt(), ((inter.top - c.top) * s).toInt(),
                ((inter.right - c.left) * s).toInt(), ((inter.bottom - c.top) * s).toInt(),
            ),
            paint,
        )
        tile.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)
        // (Prepare dans un tableau puis copie d'un bloc : memes nombres qu'une ecriture a la fois, en plus rapide.)
        val planes = planes
        for (i in 0 until PLANE) {
            val p = pixels[i]
            planes[i] = ((p shr 16) and 0xFF).toFloat()
            planes[PLANE + i] = ((p shr 8) and 0xFF).toFloat()
            planes[2 * PLANE + i] = (p and 0xFF).toFloat()
        }
        input.clear()
        input.put(planes)
        input.rewind()
        val out = OnnxTensor.createTensor(env, input, longArrayOf(1, 3, SIZE.toLong(), SIZE.toLong())).use { t ->
            session.run(mapOf(inputName to t)).use { res ->
                val fb = (res.get(0) as OnnxTensor).floatBuffer
                FloatArray(fb.remaining()).also { fb.get(it) }
            }
        }
        return FaceRefiner.maleFromOutput(out)
    }

    override fun close() {
        try {
            session.close()
        } catch (_: Throwable) {
        }
        tile.recycle()
    }
}
