package com.mudlej.mjgallery.media.edit

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

internal object VignetteStage : PictureStageFactory {
    override val slot = PictureSlot.VIGNETTE
    const val STRENGTH = 0.75
    const val INNER = 0.25
    const val OUTER = 2.25
    const val ENTRIES = 4096
    const val ONE = 4096

    override fun create(recipe: EditRecipe, picture: PixelSize): PictureStage? =
        recipe.finish.vignette.takeIf { it != 0 }?.let { Vignette(it, recipe.crop) }

    override fun key(recipe: EditRecipe): Any = recipe.finish.vignette.let { if (it == 0) 0 else it to recipe.crop }

    override fun tiles(recipe: EditRecipe, picture: PixelSize, width: Int): Long = if (recipe.finish.vignette == 0) 0 else 8L * width + 2L * width * WORKERS

    fun weights(amount: Int): IntArray = IntArray(ENTRIES) { entry ->
        val r2 = (entry + 0.5) * OUTER / ENTRIES
        val t = ((r2 - INNER) / (OUTER - INNER)).coerceIn(0.0, 1.0)
        (abs(amount) * STRENGTH * t * t * (3 - 2 * t) * ONE / 100 + 0.5).toInt()
    }

    private class Vignette(amount: Int, private val crop: EditCrop) : PictureStage {
        override val slot = PictureSlot.VIGNETTE
        private val weights = weights(amount)
        private val darken = amount > 0

        private fun entries(frame: StageFrame, across: DoubleArray, row: Int, into: ShortArray, offset: Int) {
            val v = (frame.y(row) - (crop.top + crop.bottom) / 2.0) / (crop.height / 2.0)
            val down = v * v * SCALE
            for (column in across.indices) {
                val index = across[column] + down
                into[offset + column] = (if (index >= LAST) LAST else index.toInt()).toShort()
            }
        }

        override fun on(frame: StageFrame): StageRows {
            val width = frame.width
            val across = DoubleArray(width) { val u = (frame.x(it) - (crop.left + crop.right) / 2.0) / (crop.width / 2.0); u * u * SCALE }
            val kept = frame.cache?.get(PictureSlot.VIGNETTE, listOf(crop, frame.key)) {
                ShortArray(width * frame.height).also { all -> for (row in 0 until frame.height) entries(frame, across, row, all, row * width) }
            }
            return StageRows { pixels, from, to ->
                val line = if (kept == null) ShortArray(width) else null
                for (row in from until to) {
                    val table = kept ?: line!!.also { entries(frame, across, row, it, 0) }
                    var index = if (kept == null) 0 else row * width
                    var at = row * width
                    for (column in 0 until width) {
                        val weight = weights[table[index++].toInt()]
                        if (weight != 0) pixels[at] = shade(pixels[at], weight)
                        at++
                    }
                }
            }
        }

        private fun shade(p: Int, weight: Int): Int {
            val r = (p shr 16) and 0xff
            val g = (p shr 8) and 0xff
            val b = p and 0xff
            if (darken) {
                val keep = ONE - weight
                return (p and ALPHA) or (((r * keep + HALF) shr 12) shl 16) or (((g * keep + HALF) shr 12) shl 8) or ((b * keep + HALF) shr 12)
            }
            return (p and ALPHA) or ((r + (((255 - r) * weight + HALF) shr 12)) shl 16) or
                ((g + (((255 - g) * weight + HALF) shr 12)) shl 8) or (b + (((255 - b) * weight + HALF) shr 12))
        }
    }

    private const val SCALE = ENTRIES / OUTER
    private const val LAST = ENTRIES - 1
}

internal object GrainStage : PictureStageFactory {
    override val slot = PictureSlot.GRAIN
    const val CELLS = 1600.0
    const val LEVELS = 32.0
    const val NOISE_ONE = 2048
    private const val WEIGHT_SHIFT = 14

    override fun create(recipe: EditRecipe, picture: PixelSize): PictureStage? =
        recipe.finish.grain.takeIf { it != 0 }?.let { Grain(it, recipe.finish.grainSeed, picture) }

    override fun key(recipe: EditRecipe): Any = recipe.finish.grain.let { if (it == 0) 0 else it to recipe.finish.grainSeed }

    override fun tiles(recipe: EditRecipe, picture: PixelSize, width: Int): Long = if (recipe.finish.grain == 0) 0 else 14L * width * WORKERS

    fun cell(picture: PixelSize): Double = min(picture.width, picture.height) / CELLS

    fun lattice(seed: Long, x: Int, y: Int): Double {
        var h = seed xor (x.toLong() * -0x61c8864680b583ebL) xor (y.toLong() * -0x3d4d51c2d82b14b1L)
        h = (h xor (h ushr 30)) * -0x40a7b892e31b1a47L
        h = (h xor (h ushr 27)) * -0x6b2fb644ecceee15L
        h = h xor (h ushr 31)
        return ((h ushr 40).toInt() + ((h ushr 16) and 0xffffff).toInt()) / 16_777_216.0 - 1.0
    }

    private fun correlation(lag: Double): Double {
        val t = abs(lag)
        return when {
            t <= 1 -> 2.0 / 3 - t * t + t * t * t / 2
            t <= 2 -> (2 - t) * (2 - t) * (2 - t) / 6
            else -> 0.0
        }
    }

    private fun averaged(count: Int, cell: Double): Double {
        var sum = count * correlation(0.0)
        for (lag in 1 until count) {
            val c = correlation(lag / cell)
            if (c == 0.0) break
            sum += 2.0 * (count - lag) * c
        }
        return sum / (count.toDouble() * count)
    }

    fun attenuation(step: Double, cell: Double): Double {
        if (step <= 1.0) return 1.0
        val low = step.toInt()
        val t = step - low
        val v = if (t == 0.0) averaged(low, cell) else averaged(low, cell) * (1 - t) + averaged(low + 1, cell) * t
        return v / correlation(0.0)
    }

    private class Grain(amount: Int, private val seed: Long, picture: PixelSize) : PictureStage {
        override val slot = PictureSlot.GRAIN
        private val cell = cell(picture)
        private val strength = amount / 100.0 * LEVELS

        private inner class Noise(private val frame: StageFrame) {
            private val first = (frame.x(0) / cell).toInt()
            private val cells = IntArray(frame.width)
            private val fractions = DoubleArray(frame.width)

            init {
                for (column in 0 until frame.width) {
                    val u = frame.x(column) / cell
                    val whole = u.toInt()
                    cells[column] = whole - first
                    fractions[column] = u - whole
                }
            }

            private val span = cells[frame.width - 1] + 2

            inner class Rows {
                private var upper = DoubleArray(span)
                private var lower = DoubleArray(span)
                private val line = DoubleArray(span)
                private var cached = Int.MIN_VALUE

                fun row(row: Int, into: ShortArray, offset: Int) {
                    val v = frame.y(row) / cell
                    val index = v.toInt()
                    val fv = v - index
                    if (index != cached) {
                        if (index == cached + 1) {
                            val swap = upper
                            upper = lower
                            lower = swap
                        } else for (k in 0 until span) upper[k] = lattice(seed, first + k, index)
                        for (k in 0 until span) lower[k] = lattice(seed, first + k, index + 1)
                        cached = index
                    }
                    for (k in 0 until span) line[k] = upper[k] + (lower[k] - upper[k]) * fv
                    for (column in 0 until frame.width) {
                        val k = cells[column]
                        val n = line[k] + (line[k + 1] - line[k]) * fractions[column]
                        into[offset + column] = ((n * NOISE_ONE + NOISE_ONE + 0.5).toInt() - NOISE_ONE).toShort()
                    }
                }
            }
        }

        override fun on(frame: StageFrame): StageRows {
            val width = frame.width
            val amplitude = strength * sqrt(attenuation(frame.stepX, cell) * attenuation(frame.stepY, cell))
            val weighted = IntArray(256) {
                (amplitude * (0.35 + 0.65 * 4.0 * it * (255 - it) / (255.0 * 255.0)) * (1 shl WEIGHT_SHIFT) + 0.5).toInt()
            }
            val noise = Noise(frame)
            val kept = frame.cache?.get(PictureSlot.GRAIN, listOf(seed, cell, frame.key)) {
                ShortArray(width * frame.height).also { all ->
                    val rows = noise.Rows()
                    for (row in 0 until frame.height) rows.row(row, all, row * width)
                }
            }
            val round = 1 shl (WEIGHT_SHIFT + SHIFT_NOISE - 1)
            return StageRows { pixels, from, to ->
                val rows = if (kept == null) noise.Rows() else null
                val line = if (kept == null) ShortArray(width) else null
                for (row in from until to) {
                    val table = kept ?: line!!.also { rows!!.row(row, it, 0) }
                    var index = if (kept == null) 0 else row * width
                    var at = row * width
                    for (column in 0 until width) {
                        val p = pixels[at]
                        val r = (p shr 16) and 0xff
                        val g = (p shr 8) and 0xff
                        val b = p and 0xff
                        val delta = (table[index++] * weighted[(54 * r + 183 * g + 19 * b + 128) shr 8] + round) shr (WEIGHT_SHIFT + SHIFT_NOISE)
                        if (delta != 0) {
                            pixels[at] = (p and ALPHA) or (clamp(r + delta) shl 16) or (clamp(g + delta) shl 8) or clamp(b + delta)
                        }
                        at++
                    }
                }
            }
        }
    }

    private const val SHIFT_NOISE = 11
}

private fun clamp(value: Int): Int = if (value < 0) 0 else if (value > 255) 255 else value

private const val ALPHA = -0x1000000
private const val HALF = 2048
private const val WORKERS = 4
