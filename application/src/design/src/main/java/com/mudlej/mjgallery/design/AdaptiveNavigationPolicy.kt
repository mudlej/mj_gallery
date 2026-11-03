package com.mudlej.mjgallery.design

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.LayoutDirection

enum class MjWindowWidthClass {
    COMPACT,
    MEDIUM,
    EXPANDED,
}


fun resolveMjWindowWidthClass(widthDp: Float): MjWindowWidthClass {
    require(widthDp > 0f)
    return when {
        widthDp < 600f -> MjWindowWidthClass.COMPACT
        widthDp < 840f -> MjWindowWidthClass.MEDIUM
        else -> MjWindowWidthClass.EXPANDED
    }
}

enum class MjNavigationLayout { BOTTOM_ROW, BOTTOM_REFLOW }

@Immutable
data class MjLayoutBounds(
    val leftDp: Float,
    val topDp: Float,
    val rightDp: Float,
    val bottomDp: Float,
) {
    init {
        require(leftDp >= 0f && topDp >= 0f)
        require(rightDp >= leftDp && bottomDp >= topDp)
    }

    val widthDp: Float get() = rightDp - leftDp
    val heightDp: Float get() = bottomDp - topDp
}

@Immutable
data class MjRootLayoutRegion(
    val bounds: MjLayoutBounds,
    val bottomOverlayClearanceDp: Float,
) {
    init {
        require(bottomOverlayClearanceDp >= 0f)
    }
}

@Immutable
data class MjNavigationDecision(
    val windowWidthClass: MjWindowWidthClass,
    val layout: MjNavigationLayout,
    val safeBounds: MjLayoutBounds,
    val paneBounds: MjLayoutBounds,
    val navigationBounds: MjLayoutBounds,
    val contentBounds: MjLayoutBounds,
    val contentRegions: List<MjRootLayoutRegion>,
    val navigationItemHeightDp: Float,
)

fun resolveMjNavigationLayout(
    widthDp: Float,
    heightDp: Float,
    fontScale: Float,
    layoutDirection: LayoutDirection,
    safeInsets: MjSafeInsets,
    hinge: MjSeparatingHinge?,
    minimumItemHeightDp: Float = 0f,
): MjNavigationDecision {
    require(widthDp > 0f && heightDp > 0f && fontScale > 0f)
    val safeLeft = if (layoutDirection == LayoutDirection.Ltr) safeInsets.startDp else safeInsets.endDp
    val safeRight = widthDp - if (layoutDirection == LayoutDirection.Ltr) safeInsets.endDp else safeInsets.startDp
    val safeBounds = MjLayoutBounds(
        leftDp = safeLeft.coerceAtMost(widthDp),
        topDp = safeInsets.topDp.coerceAtMost(heightDp),
        rightDp = safeRight.coerceIn(safeLeft.coerceAtMost(widthDp), widthDp),
        bottomDp = (heightDp - safeInsets.bottomDp).coerceIn(safeInsets.topDp.coerceAtMost(heightDp), heightDp),
    )
    val hingeSafeRegions = splitHingeSafeRegions(safeBounds, hinge, layoutDirection)
    val pane = selectNavigationPane(hingeSafeRegions, hinge)
    val itemHeight = maxOf(
        MjSizes.minimumTouchTarget.value,
        minimumItemHeightDp,
        MjSizes.navigationItemVerticalPadding.value * 2f +
            MjSizes.navigationIcon.value +
            MjSizes.navigationLabelGap.value +
            MjSizes.navigationLabelLineHeight.value * fontScale,
    )
    val margin = MjSizes.navigationOuterMargin.value
    val horizontalMargin = MjSizes.navigationHorizontalMargin.value
    val maximumNavigationWidth = MjSizes.navigationMaximumWidth.value
    val availableNavigationWidth = (pane.widthDp - horizontalMargin * 2f).coerceAtLeast(0f)
    val destinationCount = MjRootDestination.entries.size
    val oneRowWidth = MjSizes.navigationLabelMinimumWidth.value * fontScale * destinationCount +
        MjSizes.navigationVerticalPadding.value * 2f + MjSizes.navigationItemGap.value * (destinationCount - 1)
    val layout = if (fontScale >= 1.8f || pane.widthDp < 360f || oneRowWidth > availableNavigationWidth) {
        MjNavigationLayout.BOTTOM_REFLOW
    } else {
        MjNavigationLayout.BOTTOM_ROW
    }
    val navigationWidth = when (layout) {
        MjNavigationLayout.BOTTOM_ROW -> minOf(
            availableNavigationWidth,
            maxOf(minOf(availableNavigationWidth, maximumNavigationWidth), oneRowWidth),
        )
        MjNavigationLayout.BOTTOM_REFLOW -> minOf(availableNavigationWidth, maximumNavigationWidth)
    }
    val navigationLeft = pane.leftDp + (pane.widthDp - navigationWidth) / 2f
    val rowCount = if (layout == MjNavigationLayout.BOTTOM_REFLOW) 2 else 1
    val navigationHeight =
        itemHeight * rowCount +
            MjSizes.navigationItemGap.value * (rowCount - 1) +
            MjSizes.navigationVerticalPadding.value * 2f
    val navigationTop = (pane.bottomDp - margin - navigationHeight).coerceAtLeast(pane.topDp)
    val navigation = MjLayoutBounds(
        leftDp = navigationLeft,
        topDp = navigationTop,
        rightDp = navigationLeft + navigationWidth,
        bottomDp = (navigationTop + navigationHeight).coerceAtMost(pane.bottomDp),
    )
    val content = MjLayoutBounds(
        leftDp = pane.leftDp,
        topDp = pane.topDp,
        rightDp = pane.rightDp,
        bottomDp = (navigation.topDp - margin).coerceAtLeast(pane.topDp),
    )
    val contentRegions = hingeSafeRegions.map { region ->
        MjRootLayoutRegion(
            bounds = region,
            bottomOverlayClearanceDp = if (region == pane) {
                region.bottomDp - navigation.topDp + MjSpacing.sm.value
            } else {
                0f
            },
        )
    }
    return MjNavigationDecision(
        windowWidthClass = resolveMjWindowWidthClass(widthDp),
        layout = layout,
        safeBounds = safeBounds,
        paneBounds = pane,
        navigationBounds = navigation,
        contentBounds = content,
        contentRegions = contentRegions,
        navigationItemHeightDp = itemHeight,
    )
}

private fun splitHingeSafeRegions(
    safeBounds: MjLayoutBounds,
    hinge: MjSeparatingHinge?,
    layoutDirection: LayoutDirection,
): List<MjLayoutBounds> {
    if (hinge == null) return listOf(safeBounds)
    return when (hinge.orientation) {
        MjHingeOrientation.VERTICAL -> {
            if (hinge.endDp <= safeBounds.leftDp || hinge.startDp >= safeBounds.rightDp) {
                return listOf(safeBounds)
            }
            val left = MjLayoutBounds(
                safeBounds.leftDp,
                safeBounds.topDp,
                hinge.startDp.coerceIn(safeBounds.leftDp, safeBounds.rightDp),
                safeBounds.bottomDp,
            )
            val right = MjLayoutBounds(
                hinge.endDp.coerceIn(safeBounds.leftDp, safeBounds.rightDp),
                safeBounds.topDp,
                safeBounds.rightDp,
                safeBounds.bottomDp,
            )
            if (layoutDirection == LayoutDirection.Ltr) listOf(left, right) else listOf(right, left)
        }
        MjHingeOrientation.HORIZONTAL -> {
            if (hinge.endDp <= safeBounds.topDp || hinge.startDp >= safeBounds.bottomDp) {
                return listOf(safeBounds)
            }
            listOf(
                MjLayoutBounds(
                    safeBounds.leftDp,
                    safeBounds.topDp,
                    safeBounds.rightDp,
                    hinge.startDp.coerceIn(safeBounds.topDp, safeBounds.bottomDp),
                ),
                MjLayoutBounds(
                    safeBounds.leftDp,
                    hinge.endDp.coerceIn(safeBounds.topDp, safeBounds.bottomDp),
                    safeBounds.rightDp,
                    safeBounds.bottomDp,
                ),
            )
        }
    }
}

private fun selectNavigationPane(
    regions: List<MjLayoutBounds>,
    hinge: MjSeparatingHinge?,
): MjLayoutBounds {
    if (regions.size == 1) return regions.single()
    if (hinge?.orientation == MjHingeOrientation.HORIZONTAL) return regions.last()
    val first = regions.first()
    val second = regions.last()
    return if (first.widthDp >= second.widthDp) first else second
}
