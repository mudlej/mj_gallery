package com.mudlej.mjgallery.media.edit

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

internal object MarkCovers {
    fun of(recipe: EditRecipe, source: PixelSize, set: MarkSet?): List<OutputCover> {
        if (recipe.marks.isEmpty()) return emptyList()
        val shorter = min(source.width, source.height).toFloat()
        val whole = ImageRect(0f, 0f, source.width.toFloat(), source.height.toFloat())
        val rects = recipe.marks.map { mark ->
            when (mark) {
                is StrokeMark -> mark.bounds.grown(mark.width * shorter)
                is ShapeMark -> mark.frame.grown(mark.width * shorter)
                is LineMark -> {
                    val box = ImageRect(min(mark.start.x, mark.end.x), min(mark.start.y, mark.end.y),
                        max(mark.start.x, mark.end.x), max(mark.start.y, mark.end.y))
                    val length = hypot(abs(mark.end.x - mark.start.x), abs(mark.end.y - mark.start.y))
                    box.grown(mark.width * shorter + if (mark.arrow) 0.45f * length + mark.width * shorter else 0f)
                }
                is TextMark -> set?.texts?.get(mark.body)?.second?.let { mark.textBox(it, source).grown(mark.size * shorter) } ?: whole
            }
        }
        val areas = rects.mapIndexed { index, rect -> HideArea(-1L - index, EditShape.RECTANGLE, rect, HideStyle.REDACT) }
        return HideCovers.of(recipe.copy(hides = areas), source)
    }

    private fun ImageRect.grown(by: Float): ImageRect {
        val pad = by + MARGIN
        return ImageRect(left - pad, top - pad, right + pad, bottom + pad)
    }

    private const val MARGIN = 3f
}
