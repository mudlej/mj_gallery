package com.mudlej.mjgallery.media.edit

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal object CropBounds {
    private const val FLAT = 1e-12

    fun fits(bounds: List<HalfPlane>, r: EditCrop): Boolean = bounds.all { plane ->
        plane.contains(r.left.toDouble(), r.top.toDouble()) && plane.contains(r.right.toDouble(), r.top.toDouble()) &&
            plane.contains(r.left.toDouble(), r.bottom.toDouble()) && plane.contains(r.right.toDouble(), r.bottom.toDouble())
    }

    fun scale(bounds: List<HalfPlane>, cx: Double, cy: Double, hw: Double, hh: Double, width: Int, height: Int): Double {
        var scale = min(min(cx / hw, (width - cx) / hw), min(cy / hh, (height - cy) / hh))
        for (plane in bounds) {
            val reach = abs(plane.a) * hw + abs(plane.b) * hh
            if (reach > FLAT) scale = min(scale, plane.slack(cx, cy) / reach)
        }
        return scale
    }

    fun edgeLimit(bounds: List<HalfPlane>, edge: CropEdge, r: EditCrop): Double {
        var limit = when (edge) {
            CropEdge.LEFT, CropEdge.TOP -> Double.NEGATIVE_INFINITY
            CropEdge.RIGHT, CropEdge.BOTTOM -> Double.POSITIVE_INFINITY
        }
        for (plane in bounds) {
            val horizontal = edge == CropEdge.LEFT || edge == CropEdge.RIGHT
            val along = if (horizontal) plane.a else plane.b
            val lower = edge == CropEdge.LEFT || edge == CropEdge.TOP
            if (if (lower) along >= -FLAT else along <= FLAT) continue
            val ends = if (horizontal) listOf(r.top, r.bottom) else listOf(r.left, r.right)
            for (end in ends) {
                val bound = (plane.c - (if (horizontal) plane.b else plane.a) * end) / along
                limit = if (lower) max(limit, bound) else min(limit, bound)
            }
        }
        return limit
    }

    fun growth(bounds: List<HalfPlane>, corners: List<DoubleArray>): Double {
        var limit = Double.POSITIVE_INFINITY
        for (plane in bounds) for (corner in corners) {
            val rate = plane.a * corner[2] + plane.b * corner[3]
            if (rate > FLAT) limit = min(limit, plane.slack(corner[0], corner[1]) / rate)
        }
        return limit
    }

    fun lockedEdge(bounds: List<HalfPlane>, edge: CropEdge, r: EditCrop, ratio: Double): Double {
        val cx = (r.left + r.right) / 2.0
        val cy = (r.top + r.bottom) / 2.0
        val half = ratio / 2
        val corners = when (edge) {
            CropEdge.LEFT -> listOf(doubleArrayOf(r.right.toDouble(), cy, -1.0, -half), doubleArrayOf(r.right.toDouble(), cy, -1.0, half),
                doubleArrayOf(r.right.toDouble(), cy, 0.0, -half), doubleArrayOf(r.right.toDouble(), cy, 0.0, half))
            CropEdge.RIGHT -> listOf(doubleArrayOf(r.left.toDouble(), cy, 1.0, -half), doubleArrayOf(r.left.toDouble(), cy, 1.0, half),
                doubleArrayOf(r.left.toDouble(), cy, 0.0, -half), doubleArrayOf(r.left.toDouble(), cy, 0.0, half))
            CropEdge.TOP -> listOf(doubleArrayOf(cx, r.bottom.toDouble(), -0.5, -ratio), doubleArrayOf(cx, r.bottom.toDouble(), 0.5, -ratio),
                doubleArrayOf(cx, r.bottom.toDouble(), -0.5, 0.0), doubleArrayOf(cx, r.bottom.toDouble(), 0.5, 0.0))
            CropEdge.BOTTOM -> listOf(doubleArrayOf(cx, r.top.toDouble(), -0.5, ratio), doubleArrayOf(cx, r.top.toDouble(), 0.5, ratio),
                doubleArrayOf(cx, r.top.toDouble(), -0.5, 0.0), doubleArrayOf(cx, r.top.toDouble(), 0.5, 0.0))
        }
        return growth(bounds, corners)
    }

    fun lockedCorner(bounds: List<HalfPlane>, x: Double, y: Double, sx: Double, sy: Double, ratio: Double): Double = growth(bounds,
        listOf(doubleArrayOf(x, y, sx, 0.0), doubleArrayOf(x, y, 0.0, sy * ratio), doubleArrayOf(x, y, sx, sy * ratio)))

    fun shift(bounds: List<HalfPlane>, r: EditCrop, dx: Double, dy: Double): Pair<Double, Double> {
        fun corners(ox: Double, oy: Double, mx: Double, my: Double) = listOf(r.left to r.top, r.right to r.top, r.left to r.bottom,
            r.right to r.bottom).map { (x, y) -> doubleArrayOf(x + ox, y + oy, mx, my) }
        val t = growth(bounds, corners(0.0, 0.0, dx, dy)).coerceIn(0.0, 1.0)
        var x = t * dx
        var y = t * dy
        val sx = growth(bounds, corners(x, y, dx - x, 0.0)).coerceIn(0.0, 1.0)
        x += sx * (dx - x)
        val sy = growth(bounds, corners(x, y, 0.0, dy - y)).coerceIn(0.0, 1.0)
        y += sy * (dy - y)
        return x to y
    }
}
