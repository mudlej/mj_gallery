package com.mudlej.mjgallery.feature.browse

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

internal const val CORNER_TOP_START = 1
internal const val CORNER_TOP_END = 2
internal const val CORNER_BOTTOM_START = 4
internal const val CORNER_BOTTOM_END = 8

internal val TIMELINE_DAY_BLOCK_RADIUS = 20.dp

internal fun timelineTileCorners(row: Int, rows: Int, column: Int, columns: Int, lastRowCount: Int, splitAt: Int = 0): Int {
    if (splitAt !in 1 until columns) return blockCorners(row, rows, column, columns, lastRowCount)
    if (column < splitAt) return blockCorners(row, rows, column, splitAt, minOf(lastRowCount, splitAt))
    val trailing = lastRowCount - splitAt
    return if (trailing > 0) blockCorners(row, rows, column - splitAt, columns - splitAt, trailing)
    else blockCorners(row, rows - 1, column - splitAt, columns - splitAt, columns - splitAt)
}

private fun blockCorners(row: Int, rows: Int, column: Int, columns: Int, lastRowCount: Int): Int {
    if (rows <= 0 || row !in 0 until rows) return 0
    val last = rows - 1
    var mask = 0
    if (row == 0 && column == 0) mask = mask or CORNER_TOP_START
    if (row == 0 && column == (if (rows == 1) lastRowCount else columns) - 1) mask = mask or CORNER_TOP_END
    if (row == last && column == 0) mask = mask or CORNER_BOTTOM_START
    if (row == last && column == lastRowCount - 1) mask = mask or CORNER_BOTTOM_END
    if (lastRowCount < columns && row == last - 1 && column == columns - 1) mask = mask or CORNER_BOTTOM_END
    return mask
}

internal fun Modifier.timelineDayBlockCorners(mask: Int, page: Color, radius: Dp = TIMELINE_DAY_BLOCK_RADIUS): Modifier =
    if (mask == 0) this else drawWithCache {
        val r = radius.toPx().coerceAtMost(minOf(size.width, size.height) / 2f)
        val ltr = layoutDirection == LayoutDirection.Ltr
        val path = Path()
        fun wedge(left: Boolean, top: Boolean) {
            val x = if (left) 0f else size.width
            val y = if (top) 0f else size.height
            val cx = if (left) r else size.width - r
            val cy = if (top) r else size.height - r
            val start = when {
                left && top -> 180f
                !left && top -> 270f
                !left -> 0f
                else -> 90f
            }
            path.moveTo(x, y)
            path.lineTo(if (left == top) x else cx, if (left == top) cy else y)
            path.arcTo(Rect(cx - r, cy - r, cx + r, cy + r), start, 90f, false)
            path.close()
        }
        if (mask and CORNER_TOP_START != 0) wedge(left = ltr, top = true)
        if (mask and CORNER_TOP_END != 0) wedge(left = !ltr, top = true)
        if (mask and CORNER_BOTTOM_START != 0) wedge(left = ltr, top = false)
        if (mask and CORNER_BOTTOM_END != 0) wedge(left = !ltr, top = false)
        onDrawWithContent {
            drawContent()
            drawPath(path, page)
        }
    }
