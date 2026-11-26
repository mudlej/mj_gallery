package com.mudlej.mjgallery.feature.editor

import com.mudlej.mjgallery.media.edit.CropAspect
import com.mudlej.mjgallery.media.edit.CropCorner
import com.mudlej.mjgallery.media.edit.CropEdge
import com.mudlej.mjgallery.media.edit.CropFrame
import com.mudlej.mjgallery.media.edit.EditGeometry
import com.mudlej.mjgallery.media.edit.EditOrientation
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.EditWarp
import com.mudlej.mjgallery.media.edit.PictureWarp
import com.mudlej.mjgallery.media.edit.PlanePoint
import com.mudlej.mjgallery.media.edit.PixelSize
import kotlin.math.roundToInt

interface CropActions {
    fun rotateLeft()
    fun rotateRight()
    fun flipHorizontal()
    fun flipVertical()
    fun setAspect(aspect: EditorAspect)
    fun cropEdge(edge: CropEdge, displayValue: Int)
    fun nudgeEdge(edge: CropEdge, deltaPx: Int)
    fun cropDrag(handle: CropHandle, dx: Float, dy: Float)
    fun commitCrop()
}

internal class CropControl(
    private val multiple: Int,
    private val source: () -> PixelSize?,
    private val recipe: () -> EditRecipe?,
    private val aspect: () -> EditorAspect,
    private val chooseAspect: (EditorAspect) -> Unit,
    private val live: (EditRecipe) -> Unit,
    private val commit: () -> Unit,
) : CropActions {
    private var dragStart: CropFrame? = null
    private var anchor: Pair<EditWarp, EditCrop>? = null

    val dragging: Boolean get() = dragStart != null

    fun cancelDrag() {
        dragStart = null
        anchor = null
    }

    fun setWarp(shown: EditWarp) {
        val current = recipe() ?: return
        val source = source() ?: return
        if (dragStart != null) return
        val wanted = PictureWarp.unshown(shown, current.orientation)
        val warp = EditWarp(wanted.straighten.coerceIn(-EditWarp.STRAIGHTEN_LIMIT, EditWarp.STRAIGHTEN_LIMIT),
            wanted.vertical.coerceIn(-PictureWarp.LIMIT, PictureWarp.LIMIT), wanted.horizontal.coerceIn(-PictureWarp.LIMIT, PictureWarp.LIMIT))
        if (warp == current.warp) return
        val (from, crop) = anchor ?: (current.warp to current.crop).also { anchor = it }
        val moved = current.copy(warp = warp, crop = followed(crop, from, warp, source))
        val frame = frame(moved, aspect()) ?: return
        live(applyFrame(moved, frame.constrained()))
    }

    private fun followed(crop: EditCrop, from: EditWarp, to: EditWarp, source: PixelSize): EditCrop {
        val cx = (crop.left + crop.right) / 2.0
        val cy = (crop.top + crop.bottom) / 2.0
        val point = PictureWarp.of(from, source.width, source.height)?.toSource(cx, cy) ?: PlanePoint(cx, cy)
        val centre = PictureWarp.of(to, source.width, source.height)?.toPicture(point.x, point.y) ?: point
        val left = (centre.x - crop.width / 2.0).roundToInt().coerceIn(0, source.width - crop.width)
        val top = (centre.y - crop.height / 2.0).roundToInt().coerceIn(0, source.height - crop.height)
        return EditCrop(left, top, left + crop.width, top + crop.height)
    }

    fun inside(recipe: EditRecipe, width: Int, height: Int): EditRecipe {
        val source = PixelSize(width, height)
        val frame = frame(recipe, EditorAspect.FREE, source) ?: return recipe
        return if (frame.inside) recipe else applyFrame(recipe, frame.fitted(), source)
    }

    override fun rotateLeft() = orient(true) { it.rotatedCounterClockwise() }

    override fun rotateRight() = orient(true) { it.rotatedClockwise() }

    override fun flipHorizontal() = orient(false) { it.flippedHorizontally() }

    override fun flipVertical() = orient(false) { it.flippedVertically() }

    private fun orient(turn: Boolean, change: (EditOrientation) -> EditOrientation) {
        val current = recipe() ?: return
        if (dragStart != null) return
        if (turn) chooseAspect(aspect().rotated)
        live(current.copy(orientation = change(current.orientation)))
        commit()
    }

    override fun setAspect(aspect: EditorAspect) {
        val current = recipe() ?: return
        if (dragStart != null) return
        chooseAspect(aspect)
        anchor = null
        val frame = frame(current, aspect) ?: return
        live(applyFrame(current, frame.constrained()))
        commit()
    }

    override fun cropEdge(edge: CropEdge, displayValue: Int) {
        val current = recipe() ?: return
        anchor = null
        val frame = frame(current, aspect()) ?: return
        live(applyFrame(current, frame.moveEdge(edge, displayValue)))
    }

    override fun nudgeEdge(edge: CropEdge, deltaPx: Int) {
        val current = recipe() ?: return
        val rect = frame(current, EditorAspect.FREE)?.rect ?: return
        val value = when (edge) {
            CropEdge.LEFT -> rect.left
            CropEdge.TOP -> rect.top
            CropEdge.RIGHT -> rect.right
            CropEdge.BOTTOM -> rect.bottom
        }
        cropEdge(edge, value + deltaPx)
    }

    override fun cropDrag(handle: CropHandle, dx: Float, dy: Float) {
        val current = recipe() ?: return
        anchor = null
        val start = dragStart ?: frame(current, aspect())?.constrained()?.also { dragStart = it } ?: return
        val x = dx.roundToInt()
        val y = dy.roundToInt()
        val r = start.rect
        val moved = when (handle) {
            CropHandle.MOVE -> start.moveBy(x, y)
            CropHandle.LEFT -> start.moveEdge(CropEdge.LEFT, r.left + x)
            CropHandle.RIGHT -> start.moveEdge(CropEdge.RIGHT, r.right + x)
            CropHandle.TOP -> start.moveEdge(CropEdge.TOP, r.top + y)
            CropHandle.BOTTOM -> start.moveEdge(CropEdge.BOTTOM, r.bottom + y)
            CropHandle.TOP_LEFT -> start.moveCorner(CropCorner.TOP_LEFT, r.left + x, r.top + y)
            CropHandle.TOP_RIGHT -> start.moveCorner(CropCorner.TOP_RIGHT, r.right + x, r.top + y)
            CropHandle.BOTTOM_LEFT -> start.moveCorner(CropCorner.BOTTOM_LEFT, r.left + x, r.bottom + y)
            CropHandle.BOTTOM_RIGHT -> start.moveCorner(CropCorner.BOTTOM_RIGHT, r.right + x, r.bottom + y)
        }
        live(applyFrame(current, moved))
    }

    override fun commitCrop() {
        dragStart = null
        commit()
    }

    private fun frame(recipe: EditRecipe, aspect: EditorAspect, size: PixelSize? = source()): CropFrame? {
        val source = size ?: return null
        val display = EditGeometry.displaySize(source.width, source.height, recipe.orientation)
        val rect = EditGeometry.toDisplay(recipe.crop, source.width, source.height, recipe.orientation)
        val ratio = when (aspect) {
            EditorAspect.FREE -> null
            EditorAspect.ORIGINAL -> reduced(display.width, display.height)
            else -> CropAspect(aspect.width, aspect.height)
        }
        val bounds = PictureWarp.of(recipe.warp, source.width, source.height)?.edges.orEmpty()
            .map { EditGeometry.toDisplay(it, source.width, source.height, recipe.orientation) }
        return CropFrame(display.width, display.height, rect, ratio, multiple, bounds)
    }

    private fun applyFrame(recipe: EditRecipe, frame: CropFrame, size: PixelSize? = source()): EditRecipe {
        val source = checkNotNull(size)
        return recipe.copy(crop = EditGeometry.toSource(frame.rect, source.width, source.height, recipe.orientation))
    }
}

private fun reduced(width: Int, height: Int): CropAspect {
    var a = width
    var b = height
    while (b != 0) { val t = a % b; a = b; b = t }
    return CropAspect(width / a, height / a)
}
