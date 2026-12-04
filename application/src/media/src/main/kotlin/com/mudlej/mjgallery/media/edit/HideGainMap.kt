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
            each(map, place, sx, sy) { at, x, y ->
                if (place.inSource(x, y)) {
                    top[at] = index
                    if (redact) redacted.set(at)
                }
            }
        }
        places.forEachIndexed { index, place ->
            if (place.empty || place.area.style == HideStyle.REDACT) return@forEachIndexed
            val grid = HideGrid(place).also { grids[index] = it }
            val sum = DoubleArray(grid.size * FIELDS).also { sums[index] = it }
            each(map, place, sx, sy) { at, x, y ->
                if (!place.collects(x, y)) return@each
                val cell = grid.index(x, y) * FIELDS
                val value = if (redacted[at]) neutral else map.pixels[at]
                sum[cell] += ((value shr 16) and 0xff).toDouble()
                sum[cell + 1] += ((value shr 8) and 0xff).toDouble()
                sum[cell + 2] += (value and 0xff).toDouble()
                sum[cell + 3] += 1.0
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

    fun withoutRedacted(map: GainPlane, picture: PixelSize, lattice: PixelSize, recipe: EditRecipe, strokes: HideStrokes?,
        neutral: Int): GainPlane {
        val redacts = HideLayout(recipe.hides, picture, null, strokes).places.filter { !it.empty && it.area.style == HideStyle.REDACT }
        if (redacts.isEmpty()) return map
        val tx = map.width.toDouble() / picture.width
        val ty = map.height.toDouble() / picture.height
        val touched = java.util.BitSet(map.width * map.height)
        for (place in redacts) {
            val fine = place.width * place.height <= FINE_PIXELS
            val stepX = if (fine) min(1.0, 1 / tx) else picture.width.toDouble() / lattice.width
            val stepY = if (fine) min(1.0, 1 / ty) else picture.height.toDouble() / lattice.height
            val spread = if (fine) 0 else 1
            var any = false
            var y = (floor(place.top / stepY) + 0.5) * stepY
            while (y < place.bottom) {
                val j = (y * ty).toInt().coerceIn(0, map.height - 1)
                var x = (floor(place.left / stepX) + 0.5) * stepX
                while (x < place.right) {
                    if (place.inSource(x, y)) {
                        val i = (x * tx).toInt().coerceIn(0, map.width - 1)
                        for (v in max(0, j - spread)..min(map.height - 1, j + spread)) {
                            touched.set(v * map.width + max(0, i - spread), v * map.width + min(map.width - 1, i + spread) + 1)
                        }
                        any = true
                    }
                    x += stepX
                }
                y += stepY
            }
            if (!any) for (j in (place.top * ty).toInt()..min(map.height - 1, (place.bottom * ty).toInt())) {
                touched.set(j * map.width + (place.left * tx).toInt(), j * map.width + min(map.width - 1, (place.right * tx).toInt()) + 1)
            }
        }
        val out = map.pixels.copyOf()
        var at = touched.nextSetBit(0)
        while (at >= 0) {
            out[at] = neutral
            at = touched.nextSetBit(at + 1)
        }
        return GainPlane(map.width, map.height, map.channels, out)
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
    private const val FINE_PIXELS = 2_000_000.0
}
