package com.mudlej.mjgallery.design

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.dp

object MjSpacing {
    val xxs = 4.dp
    val xs = 8.dp
    val sm = 12.dp
    val md = 16.dp
    val lg = 24.dp
    val xl = 32.dp
    val xxl = 48.dp
}

object MjSizes {
    val minimumTouchTarget = 48.dp
    val preferredTouchTarget = 56.dp
    val navigationOuterMargin = 12.dp
    val navigationHorizontalMargin = 20.dp
    val navigationMaximumWidth = 384.dp
    val navigationLabelLineHeight = 13.dp
    val navigationItemGap = 4.dp
    val navigationVerticalPadding = 4.dp
    val navigationIndicatorVerticalPadding = 8.dp
    val navigationShadowElevation = 4.dp
    val navigationContainerCornerRadius = 28.dp
    val navigationIndicatorCornerRadius = 20.dp
    val focusStroke = 3.dp
    val navigationLabelMinimumWidth = 56.dp
    val gridGap = 4.dp
    val icon = 24.dp
    val navigationIcon = 20.dp
}


@Immutable
data class MjSafeInsets(
    val startDp: Float = 0f,
    val topDp: Float = 0f,
    val endDp: Float = 0f,
    val bottomDp: Float = 0f,
) {
    init {
        require(startDp >= 0f && topDp >= 0f && endDp >= 0f && bottomDp >= 0f)
    }
}

@Immutable
data class MjSeparatingHinge(
    val orientation: MjHingeOrientation,
    val startDp: Float,
    val endDp: Float,
) {
    init {
        require(startDp >= 0f)
        require(endDp >= startDp)
    }
}

enum class MjHingeOrientation { VERTICAL, HORIZONTAL }
