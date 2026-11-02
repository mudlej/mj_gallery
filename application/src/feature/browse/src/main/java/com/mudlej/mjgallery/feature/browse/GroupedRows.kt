package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

internal enum class GroupPosition { SINGLE, FIRST, MIDDLE, LAST }

internal fun groupPosition(index: Int, count: Int): GroupPosition = groupPosition(index > 0, index < count - 1)

internal fun groupPosition(joinsPrevious: Boolean, joinsNext: Boolean): GroupPosition = when {
    joinsPrevious && joinsNext -> GroupPosition.MIDDLE
    joinsPrevious -> GroupPosition.LAST
    joinsNext -> GroupPosition.FIRST
    else -> GroupPosition.SINGLE
}

private val Outer = 24.dp
private val Inner = 6.dp

internal fun GroupPosition.shape(): Shape = when (this) {
    GroupPosition.SINGLE -> RoundedCornerShape(Outer)
    GroupPosition.FIRST -> RoundedCornerShape(Outer, Outer, Inner, Inner)
    GroupPosition.MIDDLE -> RoundedCornerShape(Inner)
    GroupPosition.LAST -> RoundedCornerShape(Inner, Inner, Outer, Outer)
}
