package com.mudlej.mjgallery.feature.editor

import com.mudlej.mjgallery.media.edit.CropEdge
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditGeometry
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.EditShape
import com.mudlej.mjgallery.media.edit.HideArea
import com.mudlej.mjgallery.media.edit.HideStyle
import com.mudlej.mjgallery.media.edit.ImagePoint
import com.mudlej.mjgallery.media.edit.ImageRect
import com.mudlej.mjgallery.media.edit.OPAQUE_BLACK
import com.mudlej.mjgallery.media.edit.PictureWarp
import com.mudlej.mjgallery.media.edit.PixelSize
import com.mudlej.mjgallery.media.edit.PlanePoint
import com.mudlej.mjgallery.media.edit.StrokePoints
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal enum class HideColor(val argb: Int) {
    BLACK(OPAQUE_BLACK), GREY(0xff808080.toInt()), WHITE(-1);

    companion object {
        fun of(argb: Int): HideColor? = entries.firstOrNull { it.argb == argb }
    }
}

internal object HideAreas {
    const val MIN_SIZE = 8

    const val BRUSH = 0.06f

    fun radius(area: HideArea, source: PixelSize): Float =
        if (area.shape == EditShape.STROKE) area.width * min(source.width, source.height) / 2 else 0f

    fun reach(area: HideArea, source: PixelSize): Int = ceil(radius(area, source)).toInt()

    fun least(area: HideArea, source: PixelSize, bounds: PixelSize): Int =
        if (area.shape == EditShape.STROKE) 2 * reach(area, source) + 1 else min(MIN_SIZE, min(bounds.width, bounds.height))

    fun box(area: HideArea, source: PixelSize): ImageRect {
        val r = radius(area, source)
        return ImageRect(area.frame.left - r, area.frame.top - r, area.frame.right + r, area.frame.bottom + r)
    }

    fun brushed(id: Long, points: List<ImagePoint>, style: HideStyle, strength: Int, color: Int, width: Float = BRUSH): Pair<HideArea, ByteArray>? {
        if (points.isEmpty()) return null
        val path = StrokePoints.bounds(points)
        fun span(from: Float, to: Float): Pair<Float, Float> {
            val low = floor(from)
            val high = ceil(to)
            return if (high > low) low to high else low - 0.5f to low + 0.5f
        }
        val (left, right) = span(path.left, path.right)
        val (top, bottom) = span(path.top, path.bottom)
        val frame = ImageRect(left, top, right, bottom)
        return HideArea(id, EditShape.STROKE, frame, style, strength, color, width = width) to StrokePoints.encode(points, frame)
    }

    fun hit(area: HideArea, x: Double, y: Double, source: PixelSize, path: FloatArray?): Boolean {
        val f = area.frame
        return when (area.shape) {
            EditShape.RECTANGLE -> x in f.left..f.right && y in f.top..f.bottom
            EditShape.ELLIPSE -> {
                val u = (x - (f.left + f.right) / 2) / (f.width / 2)
                val v = (y - (f.top + f.bottom) / 2) / (f.height / 2)
                u * u + v * v <= 1
            }
            EditShape.STROKE -> {
                val r = radius(area, source).toDouble()
                if (x < f.left - r || x > f.right + r || y < f.top - r || y > f.bottom + r) return false
                if (path == null || path.size < 2) return true
                var ax = f.left + path[0] * f.width.toDouble()
                var ay = f.top + path[1] * f.height.toDouble()
                var index = 2
                do {
                    val last = index >= path.size
                    val bx = if (last) ax else f.left + path[index] * f.width.toDouble()
                    val by = if (last) ay else f.top + path[index + 1] * f.height.toDouble()
                    val dx = bx - ax
                    val dy = by - ay
                    val length = dx * dx + dy * dy
                    val t = if (length <= 0.0) 0.0 else (((x - ax) * dx + (y - ay) * dy) / length).coerceIn(0.0, 1.0)
                    val px = x - ax - t * dx
                    val py = y - ay - t * dy
                    if (px * px + py * py <= r * r) return true
                    ax = bx
                    ay = by
                    index += 2
                } while (index < path.size)
                false
            }
        }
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

    fun nextId(recipe: EditRecipe): Long = (recipe.hides.maxOfOrNull { it.id } ?: 0L) + 1

    fun added(recipe: EditRecipe, source: PixelSize, shape: EditShape, id: Long, style: HideStyle = HideStyle.BLUR, strength: Int = 0,
        color: Int = OPAQUE_BLACK): EditRecipe {
        val crop = recipe.crop
        val warp = PictureWarp.of(recipe.warp, source.width, source.height)
        val centre = warp?.toSource((crop.left + crop.right) / 2.0, (crop.top + crop.bottom) / 2.0)
            ?: PlanePoint((crop.left + crop.right) / 2.0, (crop.top + crop.bottom) / 2.0)
        val side = max(min(MIN_SIZE, min(source.width, source.height)), min(crop.width, crop.height) / 3)
        val left = (centre.x - side / 2.0).roundToInt().coerceIn(0, max(0, source.width - side))
        val top = (centre.y - side / 2.0).roundToInt().coerceIn(0, max(0, source.height - side))
        val drawn = if (shape == EditShape.STROKE) EditShape.RECTANGLE else shape
        val area = HideArea(id, drawn, ImageRect(left.toFloat(), top.toFloat(), (left + side).toFloat(), (top + side).toFloat()),
            style, strength, color)
        return recipe.copy(hides = recipe.hides + area)
    }

    fun drawn(recipe: EditRecipe, area: HideArea): EditRecipe =
        if (recipe.hides.any { it.id == area.id }) changed(recipe, area.id) { area } else recipe.copy(hides = recipe.hides + area)

    fun spanned(fromX: Double, fromY: Double, toX: Double, toY: Double, bounds: PixelSize): EditCrop {
        val least = min(MIN_SIZE, min(bounds.width, bounds.height))
        val left = min(fromX, toX).roundToInt().coerceIn(0, bounds.width - least)
        val top = min(fromY, toY).roundToInt().coerceIn(0, bounds.height - least)
        val right = max(fromX, toX).roundToInt().coerceIn(left + least, bounds.width)
        val bottom = max(fromY, toY).roundToInt().coerceIn(top + least, bounds.height)
        return EditCrop(left, top, right, bottom)
    }

    fun removed(recipe: EditRecipe, id: Long): EditRecipe = recipe.copy(hides = recipe.hides.filterNot { it.id == id })

    fun moved(recipe: EditRecipe, id: Long, by: Int): EditRecipe {
        val index = recipe.hides.indexOfFirst { it.id == id }
        if (index < 0) return recipe
        val target = (index + by).coerceIn(0, recipe.hides.lastIndex)
        if (target == index) return recipe
        val list = recipe.hides.toMutableList()
        list.add(target, list.removeAt(index))
        return recipe.copy(hides = list)
    }

    fun changed(recipe: EditRecipe, id: Long, change: (HideArea) -> HideArea): EditRecipe =
        recipe.copy(hides = recipe.hides.map { if (it.id == id) change(it) else it })

    fun display(area: HideArea, source: PixelSize, recipe: EditRecipe): EditCrop =
        EditGeometry.toDisplay(whole(box(area, source)), source.width, source.height, recipe.orientation)

    fun placed(area: HideArea, rect: EditCrop, source: PixelSize, recipe: EditRecipe): HideArea {
        val box = fromDisplay(rect, source, recipe)
        val r = min(radius(area, source), min(box.width, box.height) / 2)
        return area.copy(frame = ImageRect(box.left + r, box.top + r, box.right - r, box.bottom - r))
    }

    fun fromDisplay(rect: EditCrop, source: PixelSize, recipe: EditRecipe): ImageRect =
        EditGeometry.toSource(rect, source.width, source.height, recipe.orientation).let {
            ImageRect(it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat())
        }

    private fun whole(frame: ImageRect) = EditCrop(frame.left.roundToInt(), frame.top.roundToInt(), frame.right.roundToInt(), frame.bottom.roundToInt())

    class Limits(val bounds: PixelSize, val least: Int = min(MIN_SIZE, min(bounds.width, bounds.height)), val reach: Int = 0) {
        companion object {
            fun of(area: HideArea, source: PixelSize, bounds: PixelSize) = Limits(bounds, least(area, source, bounds), reach(area, source))
        }
    }

    fun edge(rect: EditCrop, edge: CropEdge, value: Int, limits: Limits): EditCrop {
        val least = limits.least
        val reach = limits.reach
        return when (edge) {
            CropEdge.LEFT -> rect.copy(left = value.coerceIn(min(-reach, rect.right - least), rect.right - least))
            CropEdge.RIGHT -> rect.copy(right = value.coerceIn(rect.left + least, max(rect.left + least, limits.bounds.width + reach)))
            CropEdge.TOP -> rect.copy(top = value.coerceIn(min(-reach, rect.bottom - least), rect.bottom - least))
            CropEdge.BOTTOM -> rect.copy(bottom = value.coerceIn(rect.top + least, max(rect.top + least, limits.bounds.height + reach)))
        }
    }

    fun edge(rect: EditCrop, edge: CropEdge, value: Int, bounds: PixelSize): EditCrop = edge(rect, edge, value, Limits(bounds))

    fun dragged(start: EditCrop, handle: CropHandle, dx: Int, dy: Int, bounds: PixelSize): EditCrop = dragged(start, handle, dx, dy, Limits(bounds))

    fun dragged(start: EditCrop, handle: CropHandle, dx: Int, dy: Int, limits: Limits): EditCrop = when (handle) {
        CropHandle.MOVE -> {
            val reach = limits.reach
            val x = (start.left + dx).coerceIn(-reach, max(-reach, limits.bounds.width + reach - start.width))
            val y = (start.top + dy).coerceIn(-reach, max(-reach, limits.bounds.height + reach - start.height))
            EditCrop(x, y, x + start.width, y + start.height)
        }
        CropHandle.LEFT -> edge(start, CropEdge.LEFT, start.left + dx, limits)
        CropHandle.RIGHT -> edge(start, CropEdge.RIGHT, start.right + dx, limits)
        CropHandle.TOP -> edge(start, CropEdge.TOP, start.top + dy, limits)
        CropHandle.BOTTOM -> edge(start, CropEdge.BOTTOM, start.bottom + dy, limits)
        CropHandle.TOP_LEFT -> edge(edge(start, CropEdge.LEFT, start.left + dx, limits), CropEdge.TOP, start.top + dy, limits)
        CropHandle.TOP_RIGHT -> edge(edge(start, CropEdge.RIGHT, start.right + dx, limits), CropEdge.TOP, start.top + dy, limits)
        CropHandle.BOTTOM_LEFT -> edge(edge(start, CropEdge.LEFT, start.left + dx, limits), CropEdge.BOTTOM, start.bottom + dy, limits)
        CropHandle.BOTTOM_RIGHT -> edge(edge(start, CropEdge.RIGHT, start.right + dx, limits), CropEdge.BOTTOM, start.bottom + dy, limits)
    }
}

internal class HidePlacement(private val source: PixelSize, private val recipe: EditRecipe, private val fit: PreviewFit) {
    private val warp = PictureWarp.of(recipe.warp, source.width, source.height)
    private val orientation = recipe.orientation

    fun screen(x: Double, y: Double): PlanePoint {
        val picture = warp?.toPicture(x, y) ?: PlanePoint(x, y)
        val display = EditGeometry.toDisplay(picture.x, picture.y, source.width, source.height, orientation)
        return PlanePoint(fit.originX + display.x * fit.scale, fit.originY + display.y * fit.scale)
    }

    fun screenOfDisplay(x: Double, y: Double): PlanePoint {
        val upright = EditGeometry.toSource(x, y, source.width, source.height, orientation)
        return screen(upright.x, upright.y)
    }

    fun display(x: Float, y: Float): PlanePoint? {
        val shown = EditGeometry.toSource(((x - fit.originX) / fit.scale).toDouble(), ((y - fit.originY) / fit.scale).toDouble(),
            source.width, source.height, orientation)
        val upright = warp?.toSource(shown.x, shown.y) ?: shown
        return EditGeometry.toDisplay(upright.x, upright.y, source.width, source.height, orientation)
    }

    fun path(area: HideArea, path: FloatArray): List<PlanePoint> {
        val count = path.size / 2
        val step = max(1, (count + PATH_POINTS - 1) / PATH_POINTS)
        val f = area.frame
        return ((0 until count step step) + (count - 1)).distinct().map {
            screen(f.left + path[2 * it] * f.width.toDouble(), f.top + path[2 * it + 1] * f.height.toDouble())
        }
    }

    fun outline(area: HideArea): List<PlanePoint> {
        val f = if (area.shape == EditShape.STROKE) HideAreas.box(area, source) else area.frame
        if (area.shape != EditShape.ELLIPSE) {
            return edges(listOf(f.left to f.top, f.right to f.top, f.right to f.bottom, f.left to f.bottom)
                .map { (x, y) -> PlanePoint(x.toDouble(), y.toDouble()) })
        }
        val cx = (f.left + f.right) / 2.0
        val cy = (f.top + f.bottom) / 2.0
        return (0 until ELLIPSE_POINTS).map {
            val t = 2 * Math.PI * it / ELLIPSE_POINTS
            screen(cx + kotlin.math.cos(t) * f.width / 2, cy + kotlin.math.sin(t) * f.height / 2)
        }
    }

    private fun edges(corners: List<PlanePoint>): List<PlanePoint> = corners.indices.flatMap { index ->
        val a = corners[index]
        val b = corners[(index + 1) % corners.size]
        (0 until SIDE_POINTS).map { step -> screen(a.x + (b.x - a.x) * step / SIDE_POINTS, a.y + (b.y - a.y) * step / SIDE_POINTS) }
    }

    fun handles(rect: EditCrop): Map<CropHandle, PlanePoint> {
        val l = rect.left.toDouble()
        val t = rect.top.toDouble()
        val r = rect.right.toDouble()
        val b = rect.bottom.toDouble()
        val mx = (l + r) / 2
        val my = (t + b) / 2
        return mapOf(CropHandle.TOP_LEFT to screenOfDisplay(l, t), CropHandle.TOP to screenOfDisplay(mx, t),
            CropHandle.TOP_RIGHT to screenOfDisplay(r, t), CropHandle.RIGHT to screenOfDisplay(r, my),
            CropHandle.BOTTOM_RIGHT to screenOfDisplay(r, b), CropHandle.BOTTOM to screenOfDisplay(mx, b),
            CropHandle.BOTTOM_LEFT to screenOfDisplay(l, b), CropHandle.LEFT to screenOfDisplay(l, my))
    }

    private companion object {
        const val ELLIPSE_POINTS = 72
        const val PATH_POINTS = 400
        const val SIDE_POINTS = 4
    }
}
