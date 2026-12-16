package com.focus.core

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Rectangle en pixels entiers (gauche/haut inclus, droite/bas exclus), sans dependance Android. */
data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val area: Long get() = if (isEmpty()) 0L else width.toLong() * height
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2

    fun isEmpty() = width <= 0 || height <= 0

    fun intersect(o: Box): Box? {
        val l = max(left, o.left)
        val t = max(top, o.top)
        val r = min(right, o.right)
        val b = min(bottom, o.bottom)
        return if (l < r && t < b) Box(l, t, r, b) else null
    }

    fun intersects(o: Box) = left < o.right && o.left < right && top < o.bottom && o.top < bottom

    fun union(o: Box) = Box(min(left, o.left), min(top, o.top), max(right, o.right), max(bottom, o.bottom))

    fun contains(x: Int, y: Int) = x >= left && x < right && y >= top && y < bottom

    fun contains(o: Box) = o.left >= left && o.top >= top && o.right <= right && o.bottom <= bottom

    /** Agrandit de `f` x la taille de chaque cote, puis reste dans `within`. */
    fun expand(f: Float, within: Box): Box {
        val dx = (width * f).roundToInt()
        val dy = (height * f).roundToInt()
        return Box(left - dx, top - dy, right + dx, bottom + dy).intersect(within) ?: this
    }

    fun iou(o: Box): Float {
        val i = intersect(o) ?: return 0f
        val union = area + o.area - i.area
        return if (union <= 0L) 0f else i.area.toFloat() / union
    }

    companion object {
        fun of(d: Detection) = Box(d.x1.roundToInt(), d.y1.roundToInt(), d.x2.roundToInt(), d.y2.roundToInt())

        /** Carre de cote `size` centre sur (cx, cy), recale pour rester dans `within`. */
        fun squareAround(cx: Int, cy: Int, size: Int, within: Box): Box {
            val s = min(size, min(within.width, within.height))
            var l = cx - s / 2
            var t = cy - s / 2
            l = l.coerceIn(within.left, within.right - s)
            t = t.coerceIn(within.top, within.bottom - s)
            return Box(l, t, l + s, t + s)
        }

        /** Fusionne les rectangles qui se touchent. */
        fun merge(boxes: List<Box>): List<Box> {
            val list = boxes.filter { !it.isEmpty() }.toMutableList()
            var merged = true
            while (merged) {
                merged = false
                outer@ for (i in list.indices) {
                    for (j in i + 1 until list.size) {
                        if (list[i].intersects(list[j])) {
                            list[i] = list[i].union(list[j])
                            list.removeAt(j)
                            merged = true
                            break@outer
                        }
                    }
                }
            }
            return list
        }
    }
}
