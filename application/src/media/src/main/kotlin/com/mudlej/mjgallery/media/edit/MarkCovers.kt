package com.mudlej.mjgallery.media.edit

import kotlin.math.max
import kotlin.math.min

internal object MarkCovers {
    fun of(recipe: EditRecipe, source: PixelSize, set: MarkSet?): List<OutputCover> {
        if (recipe.marks.isEmpty()) return emptyList()
        val shorter = min(source.width, source.height).toFloat()
        val whole = ImageRect(0f, 0f, source.width.toFloat(), source.height.toFloat())
        val rects = recipe.marks.flatMap { mark ->
            when (mark) {
                is TextMark -> set?.texts?.get(mark.body to mark.font)?.second?.let { mark.textBox(it, source).grown(mark.size * shorter) }
                    ?.let { listOf(it) } ?: listOf(whole)
                is StrokeMark -> {
                    val points = set?.points?.get(mark.points)
                    if (points == null) listOf(mark.bounds.grown(mark.width * shorter))
                    else covers(mark, mark.width, source, points, shorter)
                }
                is LineMark -> covers(mark, mark.width, source, null, shorter)
                is ShapeMark -> covers(mark, mark.width, source, null, shorter)
                is PictureMark -> listOf(mark.frame.grown(0f))
            }
        }
        val areas = rects.mapIndexed { index, rect -> HideArea(-1L - index, EditShape.RECTANGLE, rect, HideStyle.REDACT) }
        return HideCovers.of(recipe.copy(hides = areas), source)
    }

    private fun covers(mark: MarkItem, width: Float, source: PixelSize, points: FloatArray?, shorter: Float): List<ImageRect> =
        MarkShapes.lines(mark, source, points).flatMap { line -> runs(line).map { it.grown(width * shorter) } }

    private fun runs(line: InkLine): List<ImageRect> {
        val count = line.count
        if (count == 0) return emptyList()
        val segments = if (count == 1) 0 else count - 1 + if (line.closed) 1 else 0
        if (segments == 0) return listOf(box(line.points[0], line.points[1], line.points[0], line.points[1]))
        if (segments >= RUNS) {
            val perRun = (segments + RUNS - 1) / RUNS
            return (0 until segments step perRun).map { from ->
                var box = box(line.points[2 * from], line.points[2 * from + 1], line.points[2 * from], line.points[2 * from + 1])
                for (segment in from until min(segments, from + perRun)) {
                    val next = if (segment + 1 < count) segment + 1 else 0
                    val end = box(line.points[2 * segment], line.points[2 * segment + 1], line.points[2 * next], line.points[2 * next + 1])
                    box = ImageRect(min(box.left, end.left), min(box.top, end.top), max(box.right, end.right), max(box.bottom, end.bottom))
                }
                box
            }
        }
        val pieces = RUNS / segments
        return (0 until segments).flatMap { segment ->
            val next = if (segment + 1 < count) segment + 1 else 0
            val ax = line.points[2 * segment]
            val ay = line.points[2 * segment + 1]
            val dx = line.points[2 * next] - ax
            val dy = line.points[2 * next + 1] - ay
            (0 until pieces).map { piece ->
                val from = piece.toDouble() / pieces
                val to = (piece + 1.0) / pieces
                box(ax + dx * from, ay + dy * from, ax + dx * to, ay + dy * to)
            }
        }
    }

    private fun box(ax: Double, ay: Double, bx: Double, by: Double) =
        ImageRect(min(ax, bx).toFloat(), min(ay, by).toFloat(), max(ax, bx).toFloat(), max(ay, by).toFloat())

    private fun ImageRect.grown(by: Float): ImageRect {
        val pad = by + MARGIN
        return ImageRect(left - pad, top - pad, right + pad, bottom + pad)
    }

    private const val MARGIN = 3f
    private const val RUNS = 32
}
