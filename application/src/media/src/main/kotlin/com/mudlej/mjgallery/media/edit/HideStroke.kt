package com.mudlej.mjgallery.media.edit

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

internal class HideStrokes(val points: Map<ContentHash, FloatArray>, val missing: Boolean) {
    fun reach(area: HideArea, source: PixelSize): StrokeReach? {
        if (area.shape != EditShape.STROKE) return null
        return StrokeReach(points[area.points ?: return null] ?: return null, area.frame, radius(area, source))
    }

    companion object {
        fun radius(area: HideArea, source: PixelSize): Double =
            if (area.shape != EditShape.STROKE) 0.0 else max(MIN_RADIUS, area.width.toDouble() * min(source.width, source.height) / 2)

        private const val MIN_RADIUS = 0.5
    }
}

internal class HideStrokeLibrary(private val contents: EditContents) {
    private val kept = HashMap<ContentHash, FloatArray>()

    suspend fun of(recipe: EditRecipe): HideStrokes? {
        val strokes = recipe.hides.filter { it.shape == EditShape.STROKE }
        if (strokes.isEmpty()) return null
        val points = HashMap<ContentHash, FloatArray>()
        var missing = false
        for (area in strokes) {
            val hash = area.points
            val read = hash?.let { kept[it] ?: contents.read(it)?.let(StrokePoints::decode)?.also { decoded -> kept[hash] = decoded } }
            if (hash == null || read == null) missing = true else points[hash] = read
        }
        return HideStrokes(points, missing)
    }
}

internal class StrokeReach(fractions: FloatArray, frame: ImageRect, val radius: Double) {
    private val count = fractions.size / 2
    private val xs = DoubleArray(count) { frame.left + fractions[2 * it].toDouble() * frame.width }
    private val ys = DoubleArray(count) { frame.top + fractions[2 * it + 1].toDouble() * frame.height }
    private val segments = max(1, count - 1)
    private val pad = radius + SLACK
    private val left = xs.min() - pad
    private val top = ys.min() - pad
    private val square = max(pad, max(xs.max() - xs.min(), ys.max() - ys.min()) / SQUARES + pad / SQUARES)
    private val columns = floor((xs.max() + pad - left) / square).toInt() + 1
    private val rows = floor((ys.max() + pad - top) / square).toInt() + 1
    private val starts = IntArray(columns * rows + 1)
    private val listed: IntArray

    init {
        each { _, square -> starts[square + 1]++ }
        for (i in 1 until starts.size) starts[i] += starts[i - 1]
        listed = IntArray(starts.last())
        val next = starts.copyOf()
        each { segment, square -> listed[next[square]++] = segment }
    }

    private inline fun each(visit: (segment: Int, square: Int) -> Unit) {
        for (segment in 0 until segments) {
            val end = min(segment + 1, count - 1)
            val i0 = column(min(xs[segment], xs[end]) - pad)
            val i1 = column(max(xs[segment], xs[end]) + pad)
            val j0 = row(min(ys[segment], ys[end]) - pad)
            val j1 = row(max(ys[segment], ys[end]) + pad)
            for (j in j0..j1) for (i in i0..i1) visit(segment, j * columns + i)
        }
    }

    private fun column(x: Double) = floor((x - left) / square).toInt().coerceIn(0, columns - 1)

    private fun row(y: Double) = floor((y - top) / square).toInt().coerceIn(0, rows - 1)

    fun near(x: Double, y: Double, reach: Double = radius): Boolean {
        if (reach < 0.0) return false
        val limit = reach * reach
        if (reach > pad) return (0 until segments).any { within(it, x, y, limit) }
        val i = floor((x - left) / square).toInt()
        val j = floor((y - top) / square).toInt()
        if (i < 0 || j < 0 || i >= columns || j >= rows) return false
        val at = j * columns + i
        for (k in starts[at] until starts[at + 1]) if (within(listed[k], x, y, limit)) return true
        return false
    }

    private fun within(segment: Int, x: Double, y: Double, limit: Double): Boolean {
        val end = min(segment + 1, count - 1)
        val ax = xs[segment]
        val ay = ys[segment]
        val dx = xs[end] - ax
        val dy = ys[end] - ay
        val length = dx * dx + dy * dy
        val t = if (length <= 0.0) 0.0 else (((x - ax) * dx + (y - ay) * dy) / length).coerceIn(0.0, 1.0)
        val px = x - ax - t * dx
        val py = y - ay - t * dy
        return px * px + py * py <= limit
    }

    fun boxes(): List<ImageRect> {
        val cuts = if (count == 1) 1 else max(1, PIECES / segments)
        val pieces = segments * cuts
        val perBox = (pieces + PIECES - 1) / PIECES
        fun x(piece: Int) = xs[piece / cuts] + (xs[min(piece / cuts + 1, count - 1)] - xs[piece / cuts]) * (piece % cuts) / cuts
        fun y(piece: Int) = ys[piece / cuts] + (ys[min(piece / cuts + 1, count - 1)] - ys[piece / cuts]) * (piece % cuts) / cuts
        return (0 until pieces step perBox).map { from ->
            val to = min(pieces, from + perBox)
            var l = Double.POSITIVE_INFINITY
            var t = Double.POSITIVE_INFINITY
            var r = Double.NEGATIVE_INFINITY
            var b = Double.NEGATIVE_INFINITY
            for (piece in from..to) {
                val px = if (piece == pieces) xs[count - 1] else x(piece)
                val py = if (piece == pieces) ys[count - 1] else y(piece)
                l = min(l, px); t = min(t, py); r = max(r, px); b = max(b, py)
            }
            ImageRect(floor(l - radius - 1).toFloat(), floor(t - radius - 1).toFloat(), ceil(r + radius + 1).toFloat(), ceil(b + radius + 1).toFloat())
        }
    }

    private companion object {
        const val SQUARES = 256
        const val SLACK = 24.0
        const val PIECES = 32
    }
}
