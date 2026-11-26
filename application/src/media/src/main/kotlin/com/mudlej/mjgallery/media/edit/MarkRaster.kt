package com.mudlej.mjgallery.media.edit

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

internal object MarkRaster {
    const val ONE = 4096
    private const val SHIFT = 12

    fun coverage(distance: Double, radius: Double): Int {
        val share = min(distance + 0.5, radius) - max(distance - 0.5, -radius)
        if (share <= 0.0) return 0
        if (share >= 1.0) return ONE
        return (share * ONE + 0.5).toInt()
    }

    fun paint(shape: InkShape, pixels: IntArray, width: Int, from: Int, to: Int, cover: Cover) {
        val top = max(from, floor(shape.top).toInt())
        val bottom = min(to, ceil(shape.bottom).toInt() + 1)
        val left = max(0, floor(shape.left).toInt())
        val right = min(width, ceil(shape.right).toInt() + 1)
        if (top >= bottom || left >= right) return
        val span = right - left
        cover.prepare(span * (bottom - top), bottom - top)
        for (line in shape.lines) {
            val points = line.points
            val count = line.count
            if (count == 1) segment(points[0], points[1], points[0], points[1], shape.radius, left, right, top, bottom, cover, span)
            for (i in 0 until count - 1) {
                segment(points[2 * i], points[2 * i + 1], points[2 * i + 2], points[2 * i + 3], shape.radius, left, right, top, bottom, cover, span)
            }
            if (line.closed && count > 2) {
                segment(points[2 * count - 2], points[2 * count - 1], points[0], points[1], shape.radius, left, right, top, bottom, cover, span)
            }
        }
        val buffer = cover.values
        for (row in top until bottom) {
            val first = cover.low[row - top]
            val last = cover.high[row - top]
            var at = (row - top) * span + first - left
            var index = row * width + first
            for (column in first..last) {
                val c = buffer[at]
                if (c != 0) {
                    pixels[index] = blend(pixels[index], shape.color, (c * shape.opacity + (ONE shr 1)) shr SHIFT)
                    buffer[at] = 0
                }
                at++
                index++
            }
        }
    }

    private fun segment(ax: Double, ay: Double, bx: Double, by: Double, radius: Double, left: Int, right: Int, top: Int, bottom: Int,
        cover: Cover, span: Int) {
        val reach = radius + 0.5
        val dx = bx - ax
        val dy = by - ay
        val length2 = dx * dx + dy * dy
        val rowFrom = max(top, floor(min(ay, by) - reach).toInt())
        val rowTo = min(bottom - 1, ceil(max(ay, by) + reach).toInt())
        if (rowFrom > rowTo) return
        val minX = min(ax, bx) - reach
        val maxX = max(ax, bx) + reach
        val length = Math.sqrt(length2)
        val buffer = cover.values
        for (row in rowFrom..rowTo) {
            val y = row.toDouble()
            var x0 = minX
            var x1 = maxX
            if (dy != 0.0) {
                val nx = -dy / length
                val ny = dx / length
                val a = (reach - (y - ay) * ny) / nx + ax
                val b = (-reach - (y - ay) * ny) / nx + ax
                var low = min(a, b)
                var high = max(a, b)
                val ha = reach * reach - (y - ay) * (y - ay)
                if (ha >= 0) {
                    val w = Math.sqrt(ha)
                    low = min(low, ax - w)
                    high = max(high, ax + w)
                }
                val hb = reach * reach - (y - by) * (y - by)
                if (hb >= 0) {
                    val w = Math.sqrt(hb)
                    low = min(low, bx - w)
                    high = max(high, bx + w)
                }
                x0 = max(x0, low)
                x1 = min(x1, high)
            } else if (kotlin.math.abs(y - ay) > reach) continue
            val from = max(left, floor(x0).toInt() - 1)
            val to = min(right - 1, ceil(x1).toInt() + 1)
            if (from > to) continue
            val slot = row - top
            if (from < cover.low[slot]) cover.low[slot] = from
            if (to > cover.high[slot]) cover.high[slot] = to
            var at = slot * span + from - left
            for (column in from..to) {
                val px = column.toDouble()
                var qx = ax
                var qy = ay
                if (length2 > 0.0) {
                    val t = (((px - ax) * dx + (y - ay) * dy) / length2).coerceIn(0.0, 1.0)
                    qx = ax + t * dx
                    qy = ay + t * dy
                }
                val ex = px - qx
                val ey = y - qy
                val c = coverage(Math.sqrt(ex * ex + ey * ey), radius)
                if (c > buffer[at]) buffer[at] = c
                at++
            }
        }
    }

    fun blend(under: Int, color: Int, alpha: Int): Int {
        if (alpha <= 0) return under
        val da = under ushr 24
        val a = alpha.coerceAtMost(ONE)
        val keep = da * (ONE - a)
        val total = 255 * a + keep
        if (total == 0) return 0
        val half = total shr 1
        fun channel(shift: Int): Int = (((color shr shift) and 0xff) * 255 * a + ((under shr shift) and 0xff) * keep + half) / total
        return (((total + (ONE shr 1)) shr SHIFT) shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    fun composite(tile: IntArray, tileWidth: Int, left: Int, tileTop: Int, pixels: IntArray, width: Int, from: Int, to: Int) {
        val start = max(0, left)
        val end = min(width, left + tileWidth)
        for (row in from until to) {
            var at = (row - tileTop) * tileWidth + start - left
            var index = row * width + start
            for (column in start until end) {
                val p = tile[at++]
                val a = p ushr 24
                if (a != 0) pixels[index] = blend(pixels[index], p, (a * ONE + 127) / 255)
                index++
            }
        }
    }

    class Cover {
        var values = IntArray(0)
            private set
        var low = IntArray(0)
            private set
        var high = IntArray(0)
            private set

        fun prepare(size: Int, rows: Int) {
            if (values.size < size) values = IntArray(size)
            if (low.size < rows) {
                low = IntArray(rows)
                high = IntArray(rows)
            }
            java.util.Arrays.fill(low, 0, rows, Int.MAX_VALUE)
            java.util.Arrays.fill(high, 0, rows, -1)
        }
    }
}
