package com.mudlej.mjgallery.media.edit

import kotlin.math.max
import kotlin.math.min

internal object MarkGainMap {
    const val EXACT_PIXELS = 8_000_000L
    private const val BAND_ROWS = 256

    fun target(picture: PixelSize): PixelSize {
        val pixels = picture.width.toLong() * picture.height
        if (pixels <= EXACT_PIXELS) return picture
        val scale = kotlin.math.sqrt(EXACT_PIXELS.toDouble() / pixels)
        return PixelSize(max(1, (picture.width * scale).toInt()), max(1, (picture.height * scale).toInt()))
    }

    fun local(recipe: EditRecipe): Boolean = recipe.marks.isNotEmpty() || recipe.hides.isNotEmpty()

    fun exact(map: GainPlane, picture: PixelSize, target: PixelSize, recipe: EditRecipe, set: MarkSet?, strokes: HideStrokes?,
        neutral: Int, warp: PictureWarp? = null): GainPlane {
        if (!local(recipe)) return map
        val size = PixelSize(max(map.width, target.width), max(map.height, target.height))
        val scaled = GainMapResampler.scaled(HideGainMap.withoutRedacted(map, picture, size, recipe, strokes, neutral), size.width, size.height)
        HideGainMap.apply(scaled, picture, recipe, strokes, neutral)
        val placed = if (warp == null) scaled
            else GainMapResampler.warped(scaled, picture.width, picture.height, EditCrop(0, 0, picture.width, picture.height), warp)
        if (set != null) cover(placed, picture, recipe, set, neutral)
        return placed
    }

    fun cover(map: GainPlane, picture: PixelSize, recipe: EditRecipe, set: MarkSet, neutral: Int) {
        val stage = MarksStage.create(recipe, picture, StageInputs(marks = set)) ?: return
        val stepX = picture.width.toDouble() / map.width
        val stepY = picture.height.toDouble() / map.height
        val band = IntArray(map.width * min(BAND_ROWS, map.height))
        var top = 0
        while (top < map.height) {
            val rows = min(BAND_ROWS, map.height - top)
            java.util.Arrays.fill(band, 0, map.width * rows, 0)
            stage.on(StageFrame(0.0, top * stepY, stepX, stepY, map.width, rows, picture, recipe.crop)).apply(band, 0, rows)
            for (i in 0 until map.width * rows) {
                val alpha = band[i] ushr 24
                if (alpha == 0) continue
                val at = top * map.width + i
                map.pixels[at] = mixed(map.pixels[at], neutral, alpha, map.channels)
            }
            top += rows
        }
    }

    private fun mixed(gain: Int, neutral: Int, alpha: Int, channels: Int): Int {
        if (alpha >= 255) return neutral
        fun channel(shift: Int) = (((gain shr shift) and 0xff) * (255 - alpha) + ((neutral shr shift) and 0xff) * alpha + 127) / 255
        if (channels == 1) return channel(0)
        return OPAQUE_BLACK or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }
}
