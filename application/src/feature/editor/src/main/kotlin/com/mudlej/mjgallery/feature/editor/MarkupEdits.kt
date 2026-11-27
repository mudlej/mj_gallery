package com.mudlej.mjgallery.feature.editor

import com.mudlej.mjgallery.media.edit.ContentHash
import com.mudlej.mjgallery.media.edit.EditGeometry
import com.mudlej.mjgallery.media.edit.EditOrientation
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.EditShape
import com.mudlej.mjgallery.media.edit.EditWarp
import com.mudlej.mjgallery.media.edit.ImagePoint
import com.mudlej.mjgallery.media.edit.ImageRect
import com.mudlej.mjgallery.media.edit.LineMark
import com.mudlej.mjgallery.media.edit.MarkFonts
import com.mudlej.mjgallery.media.edit.MarkItem
import com.mudlej.mjgallery.media.edit.MarkTextAlign
import com.mudlej.mjgallery.media.edit.PictureMark
import com.mudlej.mjgallery.media.edit.PictureWarp
import com.mudlej.mjgallery.media.edit.PixelSize
import com.mudlej.mjgallery.media.edit.PlanePoint
import com.mudlej.mjgallery.media.edit.ShapeMark
import com.mudlej.mjgallery.media.edit.StrokeMark
import com.mudlej.mjgallery.media.edit.TextExtent
import com.mudlej.mjgallery.media.edit.TextLook
import com.mudlej.mjgallery.media.edit.TextMark
import com.mudlej.mjgallery.media.edit.textBox
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

internal class MarkView(val source: PixelSize, private val orientation: EditOrientation, warp: EditWarp) {
    private val warped = PictureWarp.of(warp, source.width, source.height)

    fun toDisplay(x: Double, y: Double): PlanePoint {
        val picture = warped?.toPicture(x, y) ?: PlanePoint(x, y)
        return EditGeometry.toDisplay(picture.x, picture.y, source.width, source.height, orientation)
    }

    fun toSource(x: Double, y: Double): PlanePoint? {
        val picture = EditGeometry.toSource(x, y, source.width, source.height, orientation)
        return if (warped == null) picture else warped.toSource(picture.x, picture.y)
    }

    fun fromPicture(x: Double, y: Double): PlanePoint = warped?.toSource(x, y) ?: PlanePoint(x, y)

    val turnedSize: PixelSize get() = EditGeometry.displaySize(source.width, source.height, orientation)

    fun turned(box: ImageRect): ImageRect = rect(box) { x, y -> EditGeometry.toDisplay(x, y, source.width, source.height, orientation) }

    fun unturned(box: ImageRect): ImageRect = rect(box) { x, y -> EditGeometry.toSource(x, y, source.width, source.height, orientation) }

    private fun rect(box: ImageRect, map: (Double, Double) -> PlanePoint): ImageRect {
        val a = map(box.left.toDouble(), box.top.toDouble())
        val b = map(box.right.toDouble(), box.bottom.toDouble())
        return ImageRect(min(a.x, b.x).toFloat(), min(a.y, b.y).toFloat(), max(a.x, b.x).toFloat(), max(a.y, b.y).toFloat())
    }

    fun sourceScale(at: PlanePoint): Double {
        val a = toDisplay(at.x - 1, at.y)
        val b = toDisplay(at.x + 1, at.y)
        return 2 / max(1e-9, hypot(b.x - a.x, b.y - a.y))
    }
}

internal object MarkupEdits {
    const val MIN_SIZE = 2f
    const val MIN_TEXT_SIZE = 0.008f
    const val TEXT_SIZE = 0.06f
    const val EMOJI_SIZE = 0.12f
    const val PICTURE_SHARE = 0.4f

    fun nextId(recipe: EditRecipe): Long = (recipe.marks.maxOfOrNull { it.id } ?: 0L) + 1

    fun added(recipe: EditRecipe, mark: MarkItem): EditRecipe = recipe.copy(marks = recipe.marks + mark)

    fun removed(recipe: EditRecipe, id: Long): EditRecipe = recipe.copy(marks = recipe.marks.filterNot { it.id == id })

    fun centre(recipe: EditRecipe, view: MarkView): ImagePoint {
        val crop = recipe.crop
        val at = view.fromPicture((crop.left + crop.right) / 2.0, (crop.top + crop.bottom) / 2.0)
        return ImagePoint(at.x.toFloat(), at.y.toFloat())
    }

    fun emoji(id: Long, body: ContentHash, recipe: EditRecipe, view: MarkView, color: Int): TextMark =
        TextMark(id, body, centre(recipe, view), EMOJI_SIZE, color, MarkFonts.SANS, TextLook.PLAIN, MarkTextAlign.CENTER, recipe.orientation)

    fun picture(id: Long, content: ContentHash, pixels: PixelSize, recipe: EditRecipe, view: MarkView): PictureMark {
        val centre = centre(recipe, view)
        val scale = PICTURE_SHARE * min(recipe.crop.width, recipe.crop.height) / max(pixels.width, pixels.height) / 2
        val swaps = recipe.orientation.swapsAxes
        val w = (if (swaps) pixels.height else pixels.width) * scale
        val h = (if (swaps) pixels.width else pixels.height) * scale
        return PictureMark(id, content, ImageRect(centre.x - w, centre.y - h, centre.x + w, centre.y + h), pixels, recipe.orientation)
    }

    fun proportional(from: ImageRect, to: ImageRect): ImageRect {
        if (from.width <= 0f || from.height <= 0f) return to
        val rx = to.width / from.width
        val ry = to.height / from.height
        val changedX = abs(rx - 1f) > SAME
        val changedY = abs(ry - 1f) > SAME
        if (!changedX && !changedY) return ImageRect(to.left, to.top, to.left + from.width, to.top + from.height)
        val ratio = max(if (changedX && changedY) max(rx, ry) else if (changedX) rx else ry, MIN_SIZE / min(from.width, from.height))
        val w = from.width * ratio
        val h = from.height * ratio
        fun start(a: Float, b: Float, fromA: Float, fromB: Float, size: Float): Float {
            val keepsA = a == fromA || a == fromB
            val keepsB = b == fromA || b == fromB
            return if (keepsA && !keepsB) a else if (keepsB && !keepsA) b - size else (a + b - size) / 2
        }
        val left = start(to.left, to.right, from.left, from.right, w)
        val top = start(to.top, to.bottom, from.top, from.bottom, h)
        return ImageRect(left, top, left + w, top + h)
    }

    fun replaced(recipe: EditRecipe, mark: MarkItem): EditRecipe = recipe.copy(marks = recipe.marks.map { if (it.id == mark.id) mark else it })

    fun reordered(recipe: EditRecipe, id: Long, up: Boolean): EditRecipe {
        val index = recipe.marks.indexOfFirst { it.id == id }
        val other = if (up) index + 1 else index - 1
        if (index < 0 || other !in recipe.marks.indices) return recipe
        val marks = recipe.marks.toMutableList()
        marks[index] = marks[other].also { marks[other] = marks[index] }
        return recipe.copy(marks = marks)
    }

    fun box(mark: MarkItem, picture: PixelSize, extent: TextExtent?): ImageRect? = when (mark) {
        is StrokeMark -> mark.bounds
        is LineMark -> ImageRect(min(mark.start.x, mark.end.x), min(mark.start.y, mark.end.y), max(mark.start.x, mark.end.x),
            max(mark.start.y, mark.end.y))
        is ShapeMark -> mark.frame
        is PictureMark -> mark.frame
        is TextMark -> extent?.let { mark.textBox(it, picture) }
    }

    fun reframed(mark: MarkItem, from: ImageRect, to: ImageRect): MarkItem {
        fun x(value: Float) = if (from.width <= 0f) value + to.left - from.left else to.left + (value - from.left) * to.width / from.width
        fun y(value: Float) = if (from.height <= 0f) value + to.top - from.top else to.top + (value - from.top) * to.height / from.height
        fun point(p: ImagePoint) = ImagePoint(x(p.x), y(p.y))
        fun rect(r: ImageRect) = ImageRect(x(r.left), y(r.top), x(r.right), y(r.bottom))
        return when (mark) {
            is StrokeMark -> mark.copy(bounds = rect(mark.bounds))
            is LineMark -> mark.copy(start = point(mark.start), end = point(mark.end))
            is ShapeMark -> mark.copy(frame = rect(mark.frame))
            is PictureMark -> mark.copy(frame = proportional(mark.frame, to))
            is TextMark -> mark.copy(center = ImagePoint((to.left + to.right) / 2, (to.top + to.bottom) / 2),
                size = max(MIN_TEXT_SIZE, mark.size * diagonalRatio(from, to)))
        }
    }

    private fun diagonalRatio(from: ImageRect, to: ImageRect): Float {
        val a = hypot(from.width.toDouble(), from.height.toDouble())
        return if (a > 0) (hypot(to.width.toDouble(), to.height.toDouble()) / a).toFloat() else 1f
    }

    fun moved(mark: MarkItem, box: ImageRect, dx: Float, dy: Float): MarkItem =
        reframed(mark, box, ImageRect(box.left + dx, box.top + dy, box.right + dx, box.bottom + dy))

    fun scaled(box: ImageRect, factor: Float): ImageRect {
        val cx = (box.left + box.right) / 2
        val cy = (box.top + box.bottom) / 2
        val hw = if (box.width <= 0f) 0f else max(MIN_SIZE, box.width * factor) / 2
        val hh = if (box.height <= 0f) 0f else max(MIN_SIZE, box.height * factor) / 2
        return ImageRect(cx - hw, cy - hh, cx + hw, cy + hh)
    }

    fun edge(box: ImageRect, edge: MarkEdge, value: Float): ImageRect = when (edge) {
        MarkEdge.LEFT -> box.copy(left = min(value, box.right - MIN_SIZE))
        MarkEdge.RIGHT -> box.copy(right = max(value, box.left + MIN_SIZE))
        MarkEdge.TOP -> box.copy(top = min(value, box.bottom - MIN_SIZE))
        MarkEdge.BOTTOM -> box.copy(bottom = max(value, box.top + MIN_SIZE))
    }

    fun hit(recipe: EditRecipe, picture: PixelSize, at: PlanePoint, reach: Double, extent: (TextMark) -> TextExtent?): MarkItem? =
        recipe.marks.lastOrNull { mark ->
            val half = when (mark) {
                is StrokeMark -> mark.width
                is LineMark -> mark.width
                is ShapeMark -> mark.width
                is TextMark, is PictureMark -> 0f
            } * min(picture.width, picture.height) / 2.0
            when (mark) {
                is LineMark -> segment(at, mark.start, mark.end) <= reach + half
                is ShapeMark -> shaped(mark, at, reach + half)
                else -> box(mark, picture, (mark as? TextMark)?.let(extent))?.let { inside(it, at, reach + half) } == true
            }
        }

    private fun inside(box: ImageRect, at: PlanePoint, reach: Double) =
        at.x >= box.left - reach && at.x <= box.right + reach && at.y >= box.top - reach && at.y <= box.bottom + reach

    private fun shaped(mark: ShapeMark, at: PlanePoint, r: Double): Boolean = when (mark.shape) {
        EditShape.RECTANGLE -> {
            val frame = mark.frame
            val grown = inside(frame, at, r)
            val holed = frame.width > 2 * r && frame.height > 2 * r
            grown && !(holed && at.x > frame.left + r && at.x < frame.right - r && at.y > frame.top + r && at.y < frame.bottom - r)
        }
        EditShape.ELLIPSE -> {
            val cx = (mark.frame.left + mark.frame.right) / 2.0
            val cy = (mark.frame.top + mark.frame.bottom) / 2.0
            val rx = mark.frame.width / 2.0
            val ry = mark.frame.height / 2.0
            val outer = sq((at.x - cx) / (rx + r)) + sq((at.y - cy) / (ry + r)) <= 1.0
            val hole = rx > r && ry > r
            outer && (!hole || sq((at.x - cx) / (rx - r)) + sq((at.y - cy) / (ry - r)) >= 1.0)
        }
        EditShape.STROKE -> false
    }

    private fun sq(value: Double) = value * value

    private fun segment(at: PlanePoint, a: ImagePoint, b: ImagePoint): Double {
        val dx = (b.x - a.x).toDouble()
        val dy = (b.y - a.y).toDouble()
        val length2 = dx * dx + dy * dy
        val t = if (length2 == 0.0) 0.0 else (((at.x - a.x) * dx + (at.y - a.y) * dy) / length2).coerceIn(0.0, 1.0)
        return hypot(at.x - a.x - t * dx, at.y - a.y - t * dy)
    }

    fun thinned(points: List<ImagePoint>, spacing: Float): List<ImagePoint> {
        if (points.size <= 2) return points
        val kept = ArrayList<ImagePoint>(points.size)
        kept += points.first()
        for (i in 1 until points.size - 1) {
            val last = kept.last()
            if (abs(points[i].x - last.x) + abs(points[i].y - last.y) >= spacing) kept += points[i]
        }
        kept += points.last()
        return kept
    }
}

private const val SAME = 1e-4f

internal enum class MarkEdge { LEFT, RIGHT, TOP, BOTTOM }
