package com.mudlej.mjgallery.media.edit

import kotlin.math.max
import kotlin.math.min

internal object NoiseStage : PictureStageFactory {
    override val slot = PictureSlot.NOISE
    const val RADIUS = 1.0 / 1000
    const val SIGMA = 0.2

    fun radius(picture: PixelSize): Double = max(1.0, min(picture.width, picture.height) * RADIUS)

    override fun create(recipe: EditRecipe, picture: PixelSize): PictureStage? =
        recipe.detail.noiseReduction.takeIf { it > 0 }?.let { Noise(it, radius(picture)) }

    override fun key(recipe: EditRecipe): Any = recipe.detail.noiseReduction

    override fun tiles(recipe: EditRecipe, picture: PixelSize, width: Int): Long {
        if (recipe.detail.noiseReduction == 0) return 0
        val box = BoxRadius.of(radius(picture))
        val wide = width + 4 * box.reach
        return DETAIL_WORKERS * (BoxRadius.bytes(box, 6, wide) + BoxRadius.bytes(box, 5, wide))
    }

    private class Noise(amount: Int, private val radius: Double) : NeighbourStage {
        override val slot = PictureSlot.NOISE
        private val eps = (4 * SIGMA * amount).let { it * it }

        override fun halo(step: Double): Int = 2 * BoxRadius.of(radius / step).reach

        override suspend fun filter(input: IntArray, output: IntArray, frame: StageFrame, inner: EditCrop) {
            val box = BoxRadius.of(radius / frame.stepX)
            if (box.isIdentity) return copyRows(input, output, frame.width, inner)
            val masked = anyTransparent(input, frame.width * frame.height)
            parallelRows(inner.height, frame.width) { from, to ->
                GuidedRows(input, output, frame.width, frame.height, box, masked, eps).run(inner.top + from, inner.top + to)
            }
        }
    }
}

private class GuidedRows(private val input: IntArray, private val output: IntArray, private val width: Int, height: Int,
    box: BoxRadius, private val masked: Boolean, private val eps: Double) {
    private val m = if (masked) 1 else 0
    private val c1 = 5 + m
    private val c2 = 4 + m
    private val full = box.weight.toLong() * box.weight
    private var started = false

    private val means = BoxSums(width, height, c1, box) { row, into, offset ->
        var at = offset
        var p = row * width
        for (x in 0 until width) {
            val px = input[p++]
            val r = (px shr 16) and 0xff
            val g = (px shr 8) and 0xff
            val b = px and 0xff
            val y = (54 * r + 183 * g + 19 * b + 32) shr 6
            if (masked) {
                val k = if (px ushr 24 == 0) 0 else 1
                into[at] = k
                into[at + 1] = y * k
                into[at + 2] = y * y * k
                into[at + 3] = r * k
                into[at + 4] = g * k
                into[at + 5] = b * k
            } else {
                into[at] = y
                into[at + 1] = y * y
                into[at + 2] = r
                into[at + 3] = g
                into[at + 4] = b
            }
            at += c1
        }
    }

    private val gains = BoxSums(width, height, c2, box) { row, into, offset ->
        if (!started) {
            means.begin(row)
            started = true
        }
        val s = means.next()
        var at = offset
        var base = 0
        var p = row * width
        for (x in 0 until width) {
            val d = if (masked) s[base] else full
            if (d == 0L || masked && input[p] ushr 24 == 0) {
                for (c in 0 until c2) into[at + c] = 0
            } else {
                val ny = s[base + m]
                val v = (s[base + m + 1] * d - ny * ny).toDouble()
                val dd = d.toDouble()
                val a = (4096.0 * v / (v + eps * dd * dd) + 0.5).toInt()
                val scale = (4096 - a) / (256.0 * dd)
                if (masked) into[at] = 1
                into[at + m] = a
                into[at + m + 1] = (s[base + m + 2] * scale + 0.5).toInt()
                into[at + m + 2] = (s[base + m + 3] * scale + 0.5).toInt()
                into[at + m + 3] = (s[base + m + 4] * scale + 0.5).toInt()
            }
            at += c2
            base += c1
            p++
        }
    }

    fun run(from: Int, to: Int) {
        gains.begin(from)
        for (y in from until to) {
            val s = gains.next()
            var base = 0
            var p = y * width
            for (x in 0 until width) {
                val px = input[p]
                if (!masked || px ushr 24 != 0) {
                    val inv = 1.0 / (4096.0 * (if (masked) s[base] else full))
                    val na = s[base + m]
                    val r = clampLevel((((na * ((px shr 16) and 0xff) + 256 * s[base + m + 1])) * inv + 0.5).toInt())
                    val g = clampLevel((((na * ((px shr 8) and 0xff) + 256 * s[base + m + 2])) * inv + 0.5).toInt())
                    val b = clampLevel((((na * (px and 0xff) + 256 * s[base + m + 3])) * inv + 0.5).toInt())
                    output[p] = (px and ALPHA_MASK) or (r shl 16) or (g shl 8) or b
                } else output[p] = px
                base += c2
                p++
            }
        }
    }
}

internal object SharpnessStage : PictureStageFactory {
    override val slot = PictureSlot.SHARPNESS
    const val RADIUS = 1.0 / 1500
    const val STRENGTH = 2.0

    fun radius(picture: PixelSize): Double = max(1.0, min(picture.width, picture.height) * RADIUS)

    override fun create(recipe: EditRecipe, picture: PixelSize): PictureStage? =
        recipe.detail.sharpness.takeIf { it > 0 }?.let { Sharpness(it, radius(picture)) }

    override fun key(recipe: EditRecipe): Any = recipe.detail.sharpness

    override fun tiles(recipe: EditRecipe, picture: PixelSize, width: Int): Long {
        if (recipe.detail.sharpness == 0) return 0
        val box = BoxRadius.of(radius(picture))
        return DETAIL_WORKERS * BoxRadius.bytes(box, 2, width + 2 * box.reach)
    }

    private class Sharpness(amount: Int, private val radius: Double) : NeighbourStage {
        override val slot = PictureSlot.SHARPNESS
        private val gain = STRENGTH * amount / 100 / 64

        override fun halo(step: Double): Int = BoxRadius.of(radius / step).reach

        override suspend fun filter(input: IntArray, output: IntArray, frame: StageFrame, inner: EditCrop) {
            val box = BoxRadius.of(radius / frame.stepX)
            val width = frame.width
            val height = frame.height
            if (box.isIdentity) return copyRows(input, output, width, inner)
            val masked = anyTransparent(input, width * height)
            val m = if (masked) 1 else 0
            val full = box.weight.toLong() * box.weight
            parallelRows(inner.height, width) { from, to ->
                val sums = BoxSums(width, height, 1 + m, box) { row, into, offset ->
                    var p = row * width
                    var at = offset
                    for (x in 0 until width) {
                        val px = input[p++]
                        if (masked) {
                            val k = if (px ushr 24 == 0) 0 else 1
                            into[at] = k
                            into[at + 1] = luma64(px) * k
                            at += 2
                        } else into[at++] = luma64(px)
                    }
                }
                sums.begin(inner.top + from)
                for (y in inner.top + from until inner.top + to) {
                    val s = sums.next()
                    var p = y * width
                    var base = 0
                    for (x in 0 until width) {
                        val px = input[p]
                        val d = if (masked) s[base] else full
                        if (px ushr 24 == 0 || d == 0L) output[p] = px
                        else {
                            val change = gain * (luma64(px) * d - s[base + m]) / d
                            val delta = if (change >= 0) (change + 0.5).toInt() else -((0.5 - change).toInt())
                            output[p] = if (delta == 0) px else (px and ALPHA_MASK) or (clampLevel(((px shr 16) and 0xff) + delta) shl 16) or
                                (clampLevel(((px shr 8) and 0xff) + delta) shl 8) or clampLevel((px and 0xff) + delta)
                        }
                        base += 1 + m
                        p++
                    }
                }
            }
        }
    }
}

private fun copyRows(input: IntArray, output: IntArray, width: Int, inner: EditCrop) =
    System.arraycopy(input, inner.top * width, output, inner.top * width, inner.height * width)

internal const val DETAIL_WORKERS = 4L
private const val ALPHA_MASK = -0x1000000
