package com.mudlej.mjgallery.media.edit

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

const val CROP_MIN_SIZE = 32

data class CropAspect(val width: Int, val height: Int) {
    init {
        require(width > 0 && height > 0)
    }

    fun inverted() = CropAspect(height, width)
}

enum class CropEdge { LEFT, TOP, RIGHT, BOTTOM }

enum class CropCorner { TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

data class CropFrame(
    val width: Int,
    val height: Int,
    val rect: EditCrop,
    val aspect: CropAspect? = null,
    val multiple: Int = 1,
) {
    init {
        require(multiple >= 1 && width >= multiple && height >= multiple)
        require(rect.left >= 0 && rect.top >= 0 && rect.right <= width && rect.bottom <= height)
        require(rect.width > 0 && rect.height > 0)
    }

    val minWidth: Int get() = minSide(width)
    val minHeight: Int get() = minSide(height)

    fun full(): CropFrame {
        val target = aspect
        if (target == null) return place(floorMultiple(width), floorMultiple(height), width, height)
        val w = widths(width, height).last
        return place(w, locked(w, height, target), width, height)
    }

    fun withAspect(ratio: CropAspect?): CropFrame = copy(aspect = ratio).constrained()

    fun constrained(): CropFrame {
        val target = aspect
        val cx = rect.left + rect.right
        val cy = rect.top + rect.bottom
        if (target == null) {
            return place(span(rect.width, width, minWidth), span(rect.height, height, minHeight), cx, cy)
        }
        val w = widths(width, height).clampValue(roundMultiple(rect.width.toDouble()))
        return place(w, locked(w, height, target), cx, cy)
    }

    fun moveEdge(edge: CropEdge, value: Int): CropFrame {
        val base = constrained()
        val r = base.rect
        val target = aspect ?: return when (edge) {
            CropEdge.LEFT -> base.framed(r.right - base.span(r.right - value, r.right, minWidth), r.top, r.right, r.bottom)
            CropEdge.RIGHT -> base.framed(r.left, r.top, r.left + base.span(value - r.left, width - r.left, minWidth), r.bottom)
            CropEdge.TOP -> base.framed(r.left, r.bottom - base.span(r.bottom - value, r.bottom, minHeight), r.right, r.bottom)
            CropEdge.BOTTOM -> base.framed(r.left, r.top, r.right, r.top + base.span(value - r.top, height - r.top, minHeight))
        }
        val cx = r.left + r.right
        val cy = r.top + r.bottom
        return when (edge) {
            CropEdge.LEFT -> {
                val w = widths(r.right, height).clampValue(roundMultiple((r.right - value).toDouble()))
                val h = locked(w, height, target)
                base.framed(r.right - w, centred(cy, h, height), r.right, centred(cy, h, height) + h)
            }
            CropEdge.RIGHT -> {
                val w = widths(width - r.left, height).clampValue(roundMultiple((value - r.left).toDouble()))
                val h = locked(w, height, target)
                base.framed(r.left, centred(cy, h, height), r.left + w, centred(cy, h, height) + h)
            }
            CropEdge.TOP -> {
                val w = widths(width, r.bottom).clampValue(roundMultiple(widthFor((r.bottom - value).toDouble(), target)))
                val h = locked(w, r.bottom, target)
                base.framed(centred(cx, w, width), r.bottom - h, centred(cx, w, width) + w, r.bottom)
            }
            CropEdge.BOTTOM -> {
                val w = widths(width, height - r.top).clampValue(roundMultiple(widthFor((value - r.top).toDouble(), target)))
                val h = locked(w, height - r.top, target)
                base.framed(centred(cx, w, width), r.top, centred(cx, w, width) + w, r.top + h)
            }
        }
    }

    fun moveCorner(corner: CropCorner, x: Int, y: Int): CropFrame {
        val horizontal = if (corner == CropCorner.TOP_LEFT || corner == CropCorner.BOTTOM_LEFT) CropEdge.LEFT else CropEdge.RIGHT
        val vertical = if (corner == CropCorner.TOP_LEFT || corner == CropCorner.TOP_RIGHT) CropEdge.TOP else CropEdge.BOTTOM
        val target = aspect ?: return moveEdge(horizontal, x).moveEdge(vertical, y)
        val r = constrained().rect
        val anchorX = if (horizontal == CropEdge.LEFT) r.right else r.left
        val anchorY = if (vertical == CropEdge.TOP) r.bottom else r.top
        val wantW = if (horizontal == CropEdge.LEFT) anchorX - x else x - anchorX
        val wantH = if (vertical == CropEdge.TOP) anchorY - y else y - anchorY
        val maxW = if (horizontal == CropEdge.LEFT) anchorX else width - anchorX
        val maxH = if (vertical == CropEdge.TOP) anchorY else height - anchorY
        val w = widths(maxW, maxH).clampValue(roundMultiple(max(wantW.toDouble(), widthFor(wantH.toDouble(), target))))
        val h = locked(w, maxH, target)
        val left = if (horizontal == CropEdge.LEFT) anchorX - w else anchorX
        val top = if (vertical == CropEdge.TOP) anchorY - h else anchorY
        return framed(left, top, left + w, top + h)
    }

    fun moveBy(dx: Int, dy: Int): CropFrame {
        val r = constrained().rect
        val left = (r.left.toLong() + dx).coerceIn(0L, (width - r.width).toLong()).toInt()
        val top = (r.top.toLong() + dy).coerceIn(0L, (height - r.height).toLong()).toInt()
        return framed(left, top, left + r.width, top + r.height)
    }

    private fun framed(left: Int, top: Int, right: Int, bottom: Int) = copy(rect = EditCrop(left, top, right, bottom))

    private fun place(w: Int, h: Int, doubledCentreX: Int, doubledCentreY: Int): CropFrame {
        val left = centred(doubledCentreX, w, width)
        val top = centred(doubledCentreY, h, height)
        return framed(left, top, left + w, top + h)
    }

    private fun centred(doubledCentre: Int, size: Int, bound: Int) = Math.floorDiv(doubledCentre - size, 2).coerceIn(0, max(0, bound - size))

    private fun span(want: Int, available: Int, minimum: Int) = clampSize(roundMultiple(want.toDouble()), minimum, floorMultiple(available))

    private fun clampSize(value: Int, low: Int, high: Int) = if (low > high) high else value.coerceIn(low, high)

    private fun minSide(side: Int) = min(ceilMultiple(min(CROP_MIN_SIZE, side)), floorMultiple(side))

    private fun floorMultiple(value: Int) = value / multiple * multiple

    private fun ceilMultiple(value: Int) = (value + multiple - 1) / multiple * multiple

    private fun roundMultiple(value: Double): Int {
        return (floor(value / multiple + 0.5) * multiple).coerceIn(-1e9, 1e9).toInt()
    }

    private fun widthFor(height: Double, target: CropAspect) = height * target.width / target.height

    private fun locked(w: Int, maxHeight: Int, target: CropAspect) =
        min(dependent(w, target), floorMultiple(maxHeight)).coerceAtLeast(multiple)

    private fun dependent(w: Int, target: CropAspect): Int {
        val denominator = 2L * target.width * multiple
        val steps = (2L * w * target.height + target.width.toLong() * multiple) / denominator
        return (steps * multiple).toInt()
    }

    private fun widths(maxWidth: Int, maxHeight: Int): IntRange {
        val target = checkNotNull(aspect)
        val widest = floorMultiple(maxWidth)
        val estimate = ((maxHeight.toLong() + multiple) * target.width / target.height).coerceAtMost(widest.toLong()).toInt()
        var high = floorMultiple(estimate)
        while (high > multiple && dependent(high, target) > maxHeight) high -= multiple
        while (high + multiple <= widest && dependent(high + multiple, target) <= maxHeight) high += multiple
        high = max(high, multiple)
        val lowEstimate = (max(0, minHeight - multiple).toLong() * target.width / target.height).coerceAtMost(high.toLong()).toInt()
        var low = max(minWidth, floorMultiple(lowEstimate))
        while (low < high && dependent(low, target) < minHeight) low += multiple
        return min(low, high)..high
    }

    private fun IntRange.clampValue(value: Int) = value.coerceIn(first, last)
}
