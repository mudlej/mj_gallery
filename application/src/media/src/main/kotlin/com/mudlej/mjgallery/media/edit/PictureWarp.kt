package com.mudlej.mjgallery.media.edit

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

data class PlanePoint(val x: Double, val y: Double)

data class HalfPlane(val a: Double, val b: Double, val c: Double) {
    fun slack(x: Double, y: Double): Double = c - a * x - b * y

    fun contains(x: Double, y: Double): Boolean = slack(x, y) >= -INSIDE_TOLERANCE

    companion object {
        const val INSIDE_TOLERANCE = 1e-6
    }
}

class PictureWarp internal constructor(val warp: EditWarp, val width: Int, val height: Int) {
    internal val forward = DoubleArray(9)
    internal val inverse = DoubleArray(9)

    init {
        val radians = warp.straighten / 10.0 * StrictMath.PI / 180.0
        val cos = StrictMath.cos(radians)
        val sin = StrictMath.sin(radians)
        val cx = width / 2.0
        val cy = height / 2.0
        val half = StrictMath.sqrt(width.toDouble() * width + height.toDouble() * height) / 2
        val gx = -PERSPECTIVE * warp.horizontal / LIMIT / half
        val gy = PERSPECTIVE * warp.vertical / LIMIT / half
        val r0 = doubleArrayOf(cos, -sin, -cos * cx + sin * cy)
        val r1 = doubleArrayOf(sin, cos, -sin * cx - cos * cy)
        val r2 = DoubleArray(3) { gx * r0[it] + gy * r1[it] + if (it == 2) 1.0 else 0.0 }
        for (i in 0..2) {
            forward[i] = r0[i] + cx * r2[i]
            forward[3 + i] = r1[i] + cy * r2[i]
            forward[6 + i] = r2[i]
        }
        invert(forward, inverse)
    }

    fun toPicture(x: Double, y: Double): PlanePoint = apply(forward, x, y) ?: PlanePoint(Double.NaN, Double.NaN)

    fun toSource(x: Double, y: Double): PlanePoint? = apply(inverse, x, y)

    val quad: List<PlanePoint> = listOf(toPicture(0.0, 0.0), toPicture(width.toDouble(), 0.0),
        toPicture(width.toDouble(), height.toDouble()), toPicture(0.0, height.toDouble()))

    val edges: List<HalfPlane> = quad.indices.map { index ->
        val p = quad[index]
        val q = quad[(index + 1) % 4]
        var a = q.y - p.y
        var b = p.x - q.x
        val length = StrictMath.sqrt(a * a + b * b)
        a /= length
        b /= length
        val plane = HalfPlane(a, b, a * p.x + b * p.y)
        if (plane.slack(width / 2.0, height / 2.0) < 0) HalfPlane(-a, -b, -plane.c) else plane
    }

    fun contains(rect: EditCrop): Boolean = edges.all { plane ->
        plane.contains(rect.left.toDouble(), rect.top.toDouble()) && plane.contains(rect.right.toDouble(), rect.top.toDouble()) &&
            plane.contains(rect.left.toDouble(), rect.bottom.toDouble()) && plane.contains(rect.right.toDouble(), rect.bottom.toDouble())
    }

    fun matrix(): FloatArray = FloatArray(9) { (forward[it] / forward[8]).toFloat() }

    internal fun sourceArea(rect: EditCrop): EditCrop {
        var minX = Double.POSITIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY
        for ((x, y) in listOf(rect.left to rect.top, rect.right to rect.top, rect.left to rect.bottom, rect.right to rect.bottom)) {
            val point = toSource(x.toDouble(), y.toDouble()) ?: return EditCrop(0, 0, width, height)
            minX = min(minX, point.x)
            minY = min(minY, point.y)
            maxX = max(maxX, point.x)
            maxY = max(maxY, point.y)
        }
        val left = clampIndex(floor(minX - 0.5) - TAP_MARGIN_BEFORE, width - 1)
        val top = clampIndex(floor(minY - 0.5) - TAP_MARGIN_BEFORE, height - 1)
        val right = clampIndex(floor(maxX - 0.5) + TAP_MARGIN_AFTER, width).coerceAtLeast(left + 1)
        val bottom = clampIndex(floor(maxY - 0.5) + TAP_MARGIN_AFTER, height).coerceAtLeast(top + 1)
        return EditCrop(left, top, right, bottom)
    }

    private fun clampIndex(value: Double, high: Int): Int = value.coerceIn(0.0, high.toDouble()).toInt()

    companion object {
        const val PERSPECTIVE = 0.3
        const val LIMIT = 100
        private const val TAP_MARGIN_BEFORE = 2
        private const val TAP_MARGIN_AFTER = 5

        fun of(warp: EditWarp, width: Int, height: Int): PictureWarp? = if (warp.isIdentity) null else PictureWarp(warp, width, height)

        fun relative(from: EditWarp, to: EditWarp, width: Int, height: Int): FloatArray? {
            if (from == to) return null
            val result = DoubleArray(9)
            val target = of(to, width, height)?.forward ?: IDENTITY
            val back = of(from, width, height)?.inverse ?: IDENTITY
            for (row in 0..2) for (column in 0..2) {
                result[row * 3 + column] = (0..2).sumOf { target[row * 3 + it] * back[it * 3 + column] }
            }
            return FloatArray(9) { (result[it] / result[8]).toFloat() }
        }

        fun shown(warp: EditWarp, orientation: EditOrientation): EditWarp {
            var x = -warp.horizontal
            var y = warp.vertical
            if (orientation.mirrored) x = -x
            repeat(orientation.quarterTurns) { x = -y.also { y = x } }
            return EditWarp(if (orientation.mirrored) -warp.straighten else warp.straighten, y, -x)
        }

        fun unshown(shown: EditWarp, orientation: EditOrientation): EditWarp {
            var x = -shown.horizontal
            var y = shown.vertical
            repeat(orientation.quarterTurns) { y = -x.also { x = y } }
            if (orientation.mirrored) x = -x
            return EditWarp(if (orientation.mirrored) -shown.straighten else shown.straighten, y, -x)
        }

        private val IDENTITY = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)

        private fun apply(m: DoubleArray, x: Double, y: Double): PlanePoint? {
            val w = m[6] * x + m[7] * y + m[8]
            if (w <= HORIZON) return null
            return PlanePoint((m[0] * x + m[1] * y + m[2]) / w, (m[3] * x + m[4] * y + m[5]) / w)
        }

        private fun invert(m: DoubleArray, out: DoubleArray) {
            val a = m[4] * m[8] - m[5] * m[7]
            val b = m[5] * m[6] - m[3] * m[8]
            val c = m[3] * m[7] - m[4] * m[6]
            val det = m[0] * a + m[1] * b + m[2] * c
            check(abs(det) > 1e-12)
            out[0] = a / det
            out[1] = (m[2] * m[7] - m[1] * m[8]) / det
            out[2] = (m[1] * m[5] - m[2] * m[4]) / det
            out[3] = b / det
            out[4] = (m[0] * m[8] - m[2] * m[6]) / det
            out[5] = (m[2] * m[3] - m[0] * m[5]) / det
            out[6] = c / det
            out[7] = (m[1] * m[6] - m[0] * m[7]) / det
            out[8] = (m[0] * m[4] - m[1] * m[3]) / det
            val scale = out[8]
            for (i in 0..8) out[i] /= scale
        }

        internal const val HORIZON = 1e-9
    }
}
