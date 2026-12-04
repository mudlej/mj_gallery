package com.mudlej.mjgallery.media.edit

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

object HideRules {
    const val SHORT_CELLS = 8
    const val LONG_CELLS = 32
    const val MIN_CELL = 2.0
    const val GROWTH = 3.0
    const val STRENGTH_LIMIT = 100
    const val BRUSH_CELLS = 48

    fun cell(width: Double, height: Double, strength: Int): Double {
        val least = max(max(min(width, height) / SHORT_CELLS, max(width, height) / LONG_CELLS), MIN_CELL)
        return least * (1 + GROWTH * strength.coerceIn(0, STRENGTH_LIMIT) / STRENGTH_LIMIT)
    }

    fun count(length: Double, cell: Double): Int = max(1, floor(length / cell).toInt())

    fun brushCell(source: PixelSize, strength: Int): Double =
        max(min(source.width, source.height).toDouble() / BRUSH_CELLS, MIN_CELL) * (1 + GROWTH * strength.coerceIn(0, STRENGTH_LIMIT) / STRENGTH_LIMIT)
}

internal class HidePlace(val area: HideArea, source: PixelSize, private val warp: PictureWarp?, strokes: HideStrokes? = null) {
    val reach = HideStrokes.radius(area, source)
    private val stroke: StrokeReach? = strokes?.reach(area, source)
    val brushCell: Double? = if (stroke != null && area.style != HideStyle.REDACT) HideRules.brushCell(source, area.strength) else null
    val left: Double = snap(area.frame.left - reach, false).coerceIn(0.0, source.width.toDouble())
    val top: Double = snap(area.frame.top - reach, false).coerceIn(0.0, source.height.toDouble())
    val right: Double = snap(area.frame.right + reach, true).coerceIn(left, source.width.toDouble())
    val bottom: Double = snap(area.frame.bottom + reach, true).coerceIn(top, source.height.toDouble())
    val width: Double get() = right - left
    val height: Double get() = bottom - top
    val empty: Boolean get() = width <= 0.0 || height <= 0.0

    val stroked: Boolean get() = stroke != null
    private val ellipse = area.shape == EditShape.ELLIPSE
    private val cx = (left + right) / 2
    private val cy = (top + bottom) / 2
    private val ix = if (width > 0) 2 / width else 0.0
    private val iy = if (height > 0) 2 / height else 0.0
    private val m = warp?.inverse
    val warped: Boolean get() = m != null
    val color: Int = area.color or OPAQUE_BLACK

    val bounds: PlaneBox = run {
        if (warp == null) PlaneBox(left - 1, top - 1, right + 1, bottom + 1) else {
            val corners = listOf(warp.toPicture(left, top), warp.toPicture(right, top), warp.toPicture(right, bottom), warp.toPicture(left, bottom))
            PlaneBox(corners.minOf { it.x } - 1, corners.minOf { it.y } - 1, corners.maxOf { it.x } + 1, corners.maxOf { it.y } + 1)
        }
    }

    fun inSource(x: Double, y: Double): Boolean {
        if (empty) return false
        if (!ellipse) return x >= left && x < right && y >= top && y < bottom && (stroke == null || stroke.near(x, y))
        val u = (x - cx) * ix
        val v = (y - cy) * iy
        return u * u + v * v < 1.0
    }

    private fun snap(at: Double, up: Boolean): Double {
        val cell = brushCell ?: return at
        return (if (up) ceil(at / cell) else floor(at / cell)) * cell
    }

    fun collects(x: Double, y: Double): Boolean {
        if (brushCell == null) return contains(x, y)
        if (empty) return false
        val sx = sourceX(x, y)
        val sy = sourceY(x, y)
        return sx >= left && sx < right && sy >= top && sy < bottom
    }

    fun contains(x: Double, y: Double): Boolean {
        val m = m ?: return inSource(x, y)
        val w = m[6] * x + m[7] * y + m[8]
        if (w <= PictureWarp.HORIZON) return false
        return inSource((m[0] * x + m[1] * y + m[2]) / w, (m[3] * x + m[4] * y + m[5]) / w)
    }

    fun containsAround(x: Double, y: Double, margin: Double): Boolean {
        if (!contains(x, y)) return false
        if (margin == 0.0) return true
        if (stroke == null) {
            return contains(x - margin, y - margin) && contains(x + margin, y - margin) && contains(x - margin, y + margin) &&
                contains(x + margin, y + margin)
        }
        val centre = source(x, y) ?: return false
        var far = 0.0
        for (corner in 0..3) {
            val at = source(x + if (corner and 1 == 0) -margin else margin, y + if (corner < 2) -margin else margin) ?: return false
            if (at.x < left || at.x >= right || at.y < top || at.y >= bottom) return false
            far = max(far, kotlin.math.hypot(at.x - centre.x, at.y - centre.y))
        }
        return stroke.near(centre.x, centre.y, stroke.radius - far)
    }

    fun reaches(x: Double, y: Double, margin: Double): Boolean {
        val b = bounds
        if (x < b.left - margin || x > b.right + margin || y < b.top - margin || y > b.bottom + margin) return false
        val stroke = stroke ?: return true
        val centre = source(x, y) ?: return true
        var far = 0.0
        for (corner in 0..3) {
            val at = source(x + if (corner and 1 == 0) -margin else margin, y + if (corner < 2) -margin else margin) ?: return true
            far = max(far, kotlin.math.hypot(at.x - centre.x, at.y - centre.y))
        }
        return stroke.near(centre.x, centre.y, stroke.radius + far)
    }

    fun sourceX(x: Double, y: Double): Double {
        val m = m ?: return x
        return (m[0] * x + m[1] * y + m[2]) / (m[6] * x + m[7] * y + m[8])
    }

    fun sourceY(x: Double, y: Double): Double {
        val m = m ?: return y
        return (m[3] * x + m[4] * y + m[5]) / (m[6] * x + m[7] * y + m[8])
    }

    fun source(x: Double, y: Double): PlanePoint? = if (warp == null) PlanePoint(x, y) else warp.toSource(x, y)

    fun picture(x: Double, y: Double): PlanePoint = warp?.toPicture(x, y) ?: PlanePoint(x, y)

    fun crossing(from: PlanePoint, to: PlanePoint): ClosedFloatingPointRange<Double>? {
        if (empty) return null
        val dx = to.x - from.x
        val dy = to.y - from.y
        if (!ellipse) {
            var low = Double.NEGATIVE_INFINITY
            var high = Double.POSITIVE_INFINITY
            for ((p, d, a, b) in listOf(Clip(from.x, dx, left, right), Clip(from.y, dy, top, bottom))) {
                if (d == 0.0) { if (p < a || p > b) return null; continue }
                val u0 = (a - p) / d
                val u1 = (b - p) / d
                low = max(low, min(u0, u1))
                high = min(high, max(u0, u1))
            }
            return if (low <= high) low..high else null
        }
        val px = (from.x - cx) * ix
        val py = (from.y - cy) * iy
        val qx = dx * ix
        val qy = dy * iy
        val a = qx * qx + qy * qy
        val b = 2 * (px * qx + py * qy)
        val c = px * px + py * py - 1
        if (a == 0.0) return if (c <= 0) Double.NEGATIVE_INFINITY..Double.POSITIVE_INFINITY else null
        val d = b * b - 4 * a * c
        if (d < 0) return null
        val root = kotlin.math.sqrt(d)
        return (-b - root) / (2 * a)..(-b + root) / (2 * a)
    }

    private data class Clip(val p: Double, val d: Double, val a: Double, val b: Double)
}

data class PlaneBox(val left: Double, val top: Double, val right: Double, val bottom: Double)

internal class HideGrid(val place: HidePlace) {
    private val brush = place.brushCell
    private val cell = brush ?: HideRules.cell(place.width, place.height, place.area.strength)
    val columns: Int = if (brush == null) HideRules.count(place.width, cell) else max(1, ceil(place.width / cell - EDGE).toInt())
    val rows: Int = if (brush == null) HideRules.count(place.height, cell) else max(1, ceil(place.height / cell - EDGE).toInt())
    private val sx = if (brush != null) 1 / cell else if (place.width > 0) columns / place.width else 0.0
    private val sy = if (brush != null) 1 / cell else if (place.height > 0) rows / place.height else 0.0

    val size: Int get() = columns * rows

    fun index(x: Double, y: Double): Int {
        val i = ((x - place.left) * sx).toInt().coerceIn(0, columns - 1)
        val j = ((y - place.top) * sy).toInt().coerceIn(0, rows - 1)
        return j * columns + i
    }

    fun u(x: Double): Double = (x - place.left) * sx - 0.5

    fun v(y: Double): Double = (y - place.top) * sy - 0.5

    private companion object {
        const val EDGE = 1e-9
    }
}

internal class HideLayout(hides: List<HideArea>, val source: PixelSize, warp: PictureWarp?, strokes: HideStrokes? = null) {
    val places: List<HidePlace> = hides.map { HidePlace(it, source, warp, strokes) }

    fun top(x: Double, y: Double): Int {
        for (index in places.indices.reversed()) if (places[index].contains(x, y)) return index
        return -1
    }

    fun columns(place: HidePlace, frame: StageFrame, from: Int, to: Int): IntRange {
        val first = max(from, floor((place.bounds.left - frame.left) / frame.stepX - 1).toInt())
        val last = min(to, ceil((place.bounds.right - frame.left) / frame.stepX + 1).toInt())
        return first until last
    }

    fun rows(place: HidePlace, frame: StageFrame, from: Int, to: Int): IntRange {
        val first = max(from, floor((place.bounds.top - frame.top) / frame.stepY - 1).toInt())
        val last = min(to, ceil((place.bounds.bottom - frame.top) / frame.stepY + 1).toInt())
        return first until last
    }

    companion object {
        fun of(recipe: EditRecipe, source: PixelSize, strokes: HideStrokes? = null): HideLayout =
            HideLayout(recipe.hides, source, PictureWarp.of(recipe.warp, source.width, source.height), strokes)
    }
}
