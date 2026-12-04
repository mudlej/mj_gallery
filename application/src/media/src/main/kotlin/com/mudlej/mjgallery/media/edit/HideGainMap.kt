package com.mudlej.mjgallery.media.edit

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

internal object HideGainMap {
    fun apply(map: GainPlane, picture: PixelSize, recipe: EditRecipe, strokes: HideStrokes?, neutral: Int) {
        if (recipe.hides.isEmpty()) return
        val places = HideLayout(recipe.hides, picture, null, strokes).places
        val sx = picture.width.toDouble() / map.width
        val sy = picture.height.toDouble() / map.height
        val top = IntArray(map.width * map.height) { -1 }
        val redacted = java.util.BitSet(map.width * map.height)
        val grids = arrayOfNulls<HideGrid>(places.size)
        val sums = arrayOfNulls<DoubleArray>(places.size)
        places.forEachIndexed { index, place ->
            if (place.empty) return@forEachIndexed
            val redact = place.area.style == HideStyle.REDACT
            val grid = if (redact) null else HideGrid(place).also { grids[index] = it }
            val sum = grid?.let { DoubleArray(it.size * FIELDS) }.also { sums[index] = it }
            each(map, place, sx, sy) { at, x, y ->
                if (grid != null && sum != null && place.collects(x, y)) {
                    val cell = grid.index(x, y) * FIELDS
                    val value = if (redacted[at]) neutral else map.pixels[at]
                    sum[cell] += ((value shr 16) and 0xff).toDouble()
                    sum[cell + 1] += ((value shr 8) and 0xff).toDouble()
                    sum[cell + 2] += (value and 0xff).toDouble()
                    sum[cell + 3] += 1.0
                }
                if (place.inSource(x, y)) {
                    top[at] = index
                    if (redact) redacted.set(at)
                }
            }
        }
        val taps = DoubleArray(FIELDS)
        places.forEachIndexed { index, place ->
            if (place.empty) return@forEachIndexed
            val grid = grids[index]
            val sum = sums[index]
            val pixelate = place.area.style == HideStyle.PIXELATE
            each(map, place, sx, sy) { at, x, y ->
                if (top[at] != index) return@each
                if (grid == null || sum == null) {
                    map.pixels[at] = neutral
                    return@each
                }
                java.util.Arrays.fill(taps, 0.0)
                if (pixelate) {
                    val cell = grid.index(x, y) * FIELDS
                    for (f in 0 until FIELDS) taps[f] = sum[cell + f]
                } else {
                    val u = grid.u(x)
                    val v = grid.v(y)
                    val i = (u + 2).toInt() - 2
                    val j = (v + 2).toInt() - 2
                    for (dy in 0..3) {
                        val row = j - 1 + dy
                        if (row < 0 || row >= grid.rows) continue
                        val wy = bSpline(v - j, dy)
                        for (dx in 0..3) {
                            val column = i - 1 + dx
                            if (column < 0 || column >= grid.columns) continue
                            val w = wy * bSpline(u - i, dx)
                            val cell = (row * grid.columns + column) * FIELDS
                            for (f in 0 until FIELDS) taps[f] += w * sum[cell + f]
                        }
                    }
                }
                map.pixels[at] = if (taps[3] <= 0.0) neutral else pack(taps, map.channels)
            }
        }
    }

    private inline fun each(map: GainPlane, place: HidePlace, sx: Double, sy: Double, visit: (at: Int, x: Double, y: Double) -> Unit) {
        val left = max(0, floor(place.left / sx - 1).toInt())
        val right = min(map.width, ceil(place.right / sx + 1).toInt())
        val top = max(0, floor(place.top / sy - 1).toInt())
        val bottom = min(map.height, ceil(place.bottom / sy + 1).toInt())
        for (j in top until bottom) {
            val y = (j + 0.5) * sy
            for (i in left until right) visit(j * map.width + i, (i + 0.5) * sx, y)
        }
    }

    private fun pack(taps: DoubleArray, channels: Int): Int {
        fun level(sum: Double) = floor(sum / taps[3] + 0.5).toInt().coerceIn(0, 255)
        if (channels == 1) return level(taps[2])
        return OPAQUE_BLACK or (level(taps[0]) shl 16) or (level(taps[1]) shl 8) or level(taps[2])
    }

    private const val FIELDS = 4
}
