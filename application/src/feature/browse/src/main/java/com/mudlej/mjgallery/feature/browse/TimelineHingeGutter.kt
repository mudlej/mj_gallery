package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.LocalMjVerticalHinge
import com.mudlej.mjgallery.design.MjVerticalHinge
import kotlin.math.roundToInt

internal data class TimelineGutter(
    val columns: Int,
    val startColumns: Int,
    val startWidthPx: Int,
    val endWidthPx: Int,
    val tileEdgePx: Int,
    val gapPx: Int,
) {
    fun columnAt(xFromStart: Float, contentWidthPx: Int): Int {
        val step = (tileEdgePx + gapPx).toFloat()
        val endGroupStart = contentWidthPx - ((columns - startColumns) * step - gapPx)
        return if (xFromStart < endGroupStart - gapPx) (xFromStart / step).toInt().coerceIn(0, startColumns - 1)
        else (startColumns + ((xFromStart - endGroupStart) / step).toInt()).coerceIn(startColumns, columns - 1)
    }
}

internal fun resolveTimelineGutter(
    hinge: MjVerticalHinge?,
    widthPx: Int,
    columns: Int,
    paddingPx: Int,
    gapPx: Int,
    density: Float,
    layoutDirection: LayoutDirection,
): TimelineGutter? {
    if (hinge == null || columns < 2) return null
    val leftWidth = (hinge.leftDp * density).toInt() - paddingPx
    val rightWidth = widthPx - paddingPx - (hinge.rightDp * density).roundToInt()
    if (leftWidth <= 0 || rightWidth <= 0) return null
    val (start, end) = if (layoutDirection == LayoutDirection.Ltr) leftWidth to rightWidth else rightWidth to leftWidth
    val startColumns = (columns * start.toFloat() / (start + end)).roundToInt().coerceIn(1, columns - 1)
    val endColumns = columns - startColumns
    val edge = minOf((start - (startColumns - 1) * gapPx) / startColumns, (end - (endColumns - 1) * gapPx) / endColumns)
    if (edge <= 0) return null
    return TimelineGutter(columns, startColumns, start, end, edge, gapPx)
}

@Composable
internal fun TimelineBeforeHinge(modifier: Modifier, active: Boolean, content: @Composable (Modifier) -> Unit) {
    val hinge = LocalMjVerticalHinge.current
    if (hinge == null || !active) {
        content(modifier)
        return
    }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    BoxWithConstraints(modifier.fillMaxSize()) {
        val startWidth: Dp = if (rtl) maxWidth - hinge.rightDp.dp else hinge.leftDp.dp
        Box(Modifier.align(Alignment.TopStart).width(startWidth.coerceAtLeast(0.dp)).fillMaxHeight()) {
            content(Modifier.fillMaxSize())
        }
    }
}
