package com.mudlej.mjgallery.media.edit

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

internal class LookBase(val pixels: IntArray, val frame: StageFrame) {
    suspend fun render(recipe: EditRecipe): IntArray {
        val stages = PICTURE_STAGES.filter { !it.slot.preColour }.mapNotNull { it.create(recipe, frame.picture) }
        val spare = if (stages.any { it is NeighbourStage }) IntArray(pixels.size) else null
        val result = runStages(stages, IntArray(pixels.size), frame, spare, pixels)
        return EditGeometry.orient(result, frame.width, frame.height, recipe.orientation)
    }

    companion object {
        fun of(source: IntArray, width: Int, height: Int, picture: PixelSize, crop: EditCrop, side: Int): LookBase {
            val square = min(crop.width, crop.height).toDouble()
            val left = crop.left + (crop.width - square) / 2
            val top = crop.top + (crop.height - square) / 2
            val stepX = picture.width.toDouble() / width
            val stepY = picture.height.toDouble() / height
            val size = max(1, min(side, floor(min(square / stepX, square / stepY)).toInt()))
            val step = square / size
            val columns = IntArray(size + 1) { edge(left + it * step, stepX, width) }
            val rows = IntArray(size + 1) { edge(top + it * step, stepY, height) }
            val pixels = IntArray(size * size)
            for (j in 0 until size) {
                val y0 = min(rows[j], height - 1)
                val y1 = max(y0 + 1, rows[j + 1])
                for (i in 0 until size) {
                    val x0 = min(columns[i], width - 1)
                    val x1 = max(x0 + 1, columns[i + 1])
                    pixels[j * size + i] = mean(source, width, height, x0, x1, y0, y1)
                }
            }
            return LookBase(pixels, StageFrame(left, top, step, step, size, size, picture, crop))
        }

        private fun edge(at: Double, step: Double, count: Int): Int = ceil(at / step - 0.5).toInt().coerceIn(0, count)

        private fun mean(source: IntArray, width: Int, height: Int, x0: Int, x1: Int, y0: Int, y1: Int): Int {
            var a = 0L
            var r = 0L
            var g = 0L
            var b = 0L
            var count = 0L
            for (y in y0 until min(y1, height)) for (x in x0 until min(x1, width)) {
                val p = source[y * width + x]
                val alpha = (p ushr 24).toLong()
                a += alpha
                r += alpha * ((p shr 16) and 0xff)
                g += alpha * ((p shr 8) and 0xff)
                b += alpha * (p and 0xff)
                count++
            }
            if (a == 0L) return 0
            val outAlpha = ((a + count / 2) / count).toInt()
            return (outAlpha shl 24) or (((r + a / 2) / a).toInt() shl 16) or (((g + a / 2) / a).toInt() shl 8) or ((b + a / 2) / a).toInt()
        }
    }
}
