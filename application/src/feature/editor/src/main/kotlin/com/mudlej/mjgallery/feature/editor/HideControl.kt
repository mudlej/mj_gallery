package com.mudlej.mjgallery.feature.editor

import com.mudlej.mjgallery.media.edit.CropEdge
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditGeometry
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.EditShape
import com.mudlej.mjgallery.media.edit.HideArea
import com.mudlej.mjgallery.media.edit.HideStyle
import com.mudlej.mjgallery.media.edit.ImageRect
import com.mudlej.mjgallery.media.edit.OPAQUE_BLACK
import com.mudlej.mjgallery.media.edit.PictureWarp
import com.mudlej.mjgallery.media.edit.PixelSize
import com.mudlej.mjgallery.media.edit.PlanePoint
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

    fun nextId(recipe: EditRecipe): Long = (recipe.hides.maxOfOrNull { it.id } ?: 0L) + 1

    fun added(recipe: EditRecipe, source: PixelSize, shape: EditShape, id: Long, style: HideStyle = HideStyle.REDACT, strength: Int = 0,
        color: Int = OPAQUE_BLACK): EditRecipe {
        val crop = recipe.crop
        val warp = PictureWarp.of(recipe.warp, source.width, source.height)
        val centre = warp?.toSource((crop.left + crop.right) / 2.0, (crop.top + crop.bottom) / 2.0)
            ?: PlanePoint((crop.left + crop.right) / 2.0, (crop.top + crop.bottom) / 2.0)
        val side = max(min(MIN_SIZE, min(source.width, source.height)), min(crop.width, crop.height) / 3)
        val left = (centre.x - side / 2.0).roundToInt().coerceIn(0, max(0, source.width - side))
        val top = (centre.y - side / 2.0).roundToInt().coerceIn(0, max(0, source.height - side))
        val area = HideArea(id, shape, ImageRect(left.toFloat(), top.toFloat(), (left + side).toFloat(), (top + side).toFloat()),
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
        EditGeometry.toDisplay(whole(area.frame), source.width, source.height, recipe.orientation)

    fun fromDisplay(rect: EditCrop, source: PixelSize, recipe: EditRecipe): ImageRect =
        EditGeometry.toSource(rect, source.width, source.height, recipe.orientation).let {
            ImageRect(it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat())
        }

    private fun whole(frame: ImageRect) = EditCrop(frame.left.roundToInt(), frame.top.roundToInt(), frame.right.roundToInt(), frame.bottom.roundToInt())

    fun edge(rect: EditCrop, edge: CropEdge, value: Int, bounds: PixelSize): EditCrop {
        val least = min(MIN_SIZE, min(bounds.width, bounds.height))
        return when (edge) {
            CropEdge.LEFT -> rect.copy(left = value.coerceIn(0, rect.right - least))
            CropEdge.RIGHT -> rect.copy(right = value.coerceIn(rect.left + least, bounds.width))
            CropEdge.TOP -> rect.copy(top = value.coerceIn(0, rect.bottom - least))
            CropEdge.BOTTOM -> rect.copy(bottom = value.coerceIn(rect.top + least, bounds.height))
        }
    }

    fun dragged(start: EditCrop, handle: CropHandle, dx: Int, dy: Int, bounds: PixelSize): EditCrop = when (handle) {
        CropHandle.MOVE -> {
            val x = (start.left + dx).coerceIn(0, max(0, bounds.width - start.width))
            val y = (start.top + dy).coerceIn(0, max(0, bounds.height - start.height))
            EditCrop(x, y, x + start.width, y + start.height)
        }
        CropHandle.LEFT -> edge(start, CropEdge.LEFT, start.left + dx, bounds)
        CropHandle.RIGHT -> edge(start, CropEdge.RIGHT, start.right + dx, bounds)
        CropHandle.TOP -> edge(start, CropEdge.TOP, start.top + dy, bounds)
        CropHandle.BOTTOM -> edge(start, CropEdge.BOTTOM, start.bottom + dy, bounds)
        CropHandle.TOP_LEFT -> edge(edge(start, CropEdge.LEFT, start.left + dx, bounds), CropEdge.TOP, start.top + dy, bounds)
        CropHandle.TOP_RIGHT -> edge(edge(start, CropEdge.RIGHT, start.right + dx, bounds), CropEdge.TOP, start.top + dy, bounds)
        CropHandle.BOTTOM_LEFT -> edge(edge(start, CropEdge.LEFT, start.left + dx, bounds), CropEdge.BOTTOM, start.bottom + dy, bounds)
        CropHandle.BOTTOM_RIGHT -> edge(edge(start, CropEdge.RIGHT, start.right + dx, bounds), CropEdge.BOTTOM, start.bottom + dy, bounds)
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

    fun outline(area: HideArea): List<PlanePoint> {
        val f = area.frame
        if (area.shape == EditShape.RECTANGLE) {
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
        const val SIDE_POINTS = 4
    }
}
