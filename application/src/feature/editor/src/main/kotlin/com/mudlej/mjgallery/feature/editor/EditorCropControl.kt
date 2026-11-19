package com.mudlej.mjgallery.feature.editor

import com.mudlej.mjgallery.media.edit.CropAspect
import com.mudlej.mjgallery.media.edit.CropCorner
import com.mudlej.mjgallery.media.edit.CropEdge
import com.mudlej.mjgallery.media.edit.CropFrame
import com.mudlej.mjgallery.media.edit.EditGeometry
import com.mudlej.mjgallery.media.edit.EditOrientation
import com.mudlej.mjgallery.media.edit.EditRecipe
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

    val dragging: Boolean get() = dragStart != null

    fun cancelDrag() {
        dragStart = null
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
        val frame = frame(current, aspect) ?: return
        live(applyFrame(current, frame.constrained()))
        commit()
    }

    override fun cropEdge(edge: CropEdge, displayValue: Int) {
        val current = recipe() ?: return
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

    fun keepAspectValid(restored: EditRecipe) {
        val current = aspect()
        if (current != EditorAspect.FREE && frame(restored, current)?.let { it.constrained().rect == it.rect } != true) {
            chooseAspect(EditorAspect.FREE)
        }
    }

    private fun frame(recipe: EditRecipe, aspect: EditorAspect): CropFrame? {
        val source = source() ?: return null
        val size = EditGeometry.displaySize(source.width, source.height, recipe.orientation)
        val rect = EditGeometry.toDisplay(recipe.crop, source.width, source.height, recipe.orientation)
        val ratio = when (aspect) {
            EditorAspect.FREE -> null
            EditorAspect.ORIGINAL -> reduced(size.width, size.height)
            else -> CropAspect(aspect.width, aspect.height)
        }
        return CropFrame(size.width, size.height, rect, ratio, multiple)
    }

    private fun applyFrame(recipe: EditRecipe, frame: CropFrame): EditRecipe {
        val source = checkNotNull(source())
        return recipe.copy(crop = EditGeometry.toSource(frame.rect, source.width, source.height, recipe.orientation))
    }
}

private fun reduced(width: Int, height: Int): CropAspect {
    var a = width
    var b = height
    while (b != 0) { val t = a % b; a = b; b = t }
    return CropAspect(width / a, height / a)
}
