package com.mudlej.mjgallery.media.edit

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

object HideLive {
    fun render(pixels: IntArray, width: Int, height: Int, cell: Double, style: HideStyle): IntArray {
        require(width > 0 && height > 0 && pixels.size >= width * height && cell > 0)
        val columns = max(1, ceil(width / cell - EDGE).toInt())
        val rows = max(1, ceil(height / cell - EDGE).toInt())
        val sums = DoubleArray(columns * rows * FIELDS)
        for (y in 0 until height) {
            val j = min(rows - 1, (y / cell).toInt())
            for (x in 0 until width) {
                val value = pixels[y * width + x]
                val at = (j * columns + min(columns - 1, (x / cell).toInt())) * FIELDS
                val a = (value ushr 24).toDouble()
                sums[at] += a
                sums[at + 1] += a * ((value shr 16) and 0xff)
                sums[at + 2] += a * ((value shr 8) and 0xff)
                sums[at + 3] += a * (value and 0xff)
                sums[at + 4] += 1.0
            }
        }
        val out = IntArray(width * height)
        if (style == HideStyle.PIXELATE) {
            val means = IntArray(columns * rows) { colour(sums, it * FIELDS) }
            for (y in 0 until height) {
                val j = min(rows - 1, (y / cell).toInt())
                for (x in 0 until width) out[y * width + x] = means[j * columns + min(columns - 1, (x / cell).toInt())]
            }
            return out
        }
        val row = DoubleArray(columns * FIELDS)
        val taps = DoubleArray(FIELDS)
        for (y in 0 until height) {
            java.util.Arrays.fill(row, 0.0)
            val v = (y + 0.5) / cell - 0.5
            val j = (v + 2).toInt() - 2
            for (dy in 0..3) {
                val r = j - 1 + dy
                if (r < 0 || r >= rows) continue
                val w = bSpline(v - j, dy)
                var at = r * columns * FIELDS
                for (i in row.indices) row[i] += w * sums[at++]
            }
            for (x in 0 until width) {
                val u = (x + 0.5) / cell - 0.5
                val i = (u + 2).toInt() - 2
                java.util.Arrays.fill(taps, 0.0)
                for (dx in 0..3) {
                    val c = i - 1 + dx
                    if (c < 0 || c >= columns) continue
                    val w = bSpline(u - i, dx)
                    for (f in 0 until FIELDS) taps[f] += w * row[c * FIELDS + f]
                }
                out[y * width + x] = colour(taps, 0)
            }
        }
        return out
    }

    private fun colour(s: DoubleArray, at: Int): Int {
        val alpha = s[at]
        val count = s[at + 4]
        if (alpha <= 0.0 || count <= 0.0) return 0
        fun level(value: Double) = (value + 0.5).toInt().coerceIn(0, 255)
        return (level(alpha / count) shl 24) or (level(s[at + 1] / alpha) shl 16) or (level(s[at + 2] / alpha) shl 8) or level(s[at + 3] / alpha)
    }

    private const val FIELDS = 5
    private const val EDGE = 1e-9
}

internal fun bSpline(t: Double, tap: Int): Double {
    val s = 1 - t
    return when (tap) {
        0 -> s * s * s / 6
        1 -> (3 * t * t * t - 6 * t * t + 4) / 6
        2 -> (-3 * t * t * t + 3 * t * t + 3 * t + 1) / 6
        else -> t * t * t / 6
    }
}
