package com.mudlej.mjgallery.design

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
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
    val compactNavigationHeight = 72.dp
    val reflowedNavigationHeight = 136.dp
    val navigationOuterMargin = 12.dp
    val navigationLabelLineHeight = 16.dp
    val navigationLabelMinimumWidth = 64.dp
    val navigationItemGap = 4.dp
    val gridGap = 4.dp
    val mediaCornerRadius = 12.dp
    val focusStroke = 3.dp
    val icon = 24.dp
    val smallIcon = 18.dp
}

val MjShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(36.dp),
)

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
