package com.mudlej.mjgallery.feature.editor

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp

@Composable
internal fun CommitButtons(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Layout(content, modifier) { measurables, constraints ->
        val gap = 12.dp.roundToPx()
        val width = constraints.maxWidth
        val half = (width - gap) / 2
        val sideBySide = measurables.size > 1 &&
            measurables.all { it.maxIntrinsicWidth(constraints.maxHeight) <= half }
        if (sideBySide) {
            val cell = Constraints.fixedWidth(half)
            val placeables = measurables.map { it.measure(cell) }
            layout(width, placeables.maxOf { it.height }) {
                placeables.forEachIndexed { index, placeable -> placeable.placeRelative(index * (half + gap), 0) }
            }
        } else {
            val full = Constraints.fixedWidth(width)
            val placeables = measurables.map { it.measure(full) }
            val height = placeables.sumOf { it.height } + gap * (placeables.size - 1).coerceAtLeast(0)
            layout(width, height) {
                var y = 0
                placeables.forEach { placeable ->
                    placeable.placeRelative(0, y)
                    y += placeable.height + gap
                }
            }
        }
    }
}
