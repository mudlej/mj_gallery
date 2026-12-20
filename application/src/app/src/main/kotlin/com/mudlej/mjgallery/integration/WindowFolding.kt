package com.mudlej.mjgallery.integration

import android.app.Activity
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import com.mudlej.mjgallery.design.MjHingeOrientation
import com.mudlej.mjgallery.design.MjLayoutBounds
import com.mudlej.mjgallery.design.MjNavigationDecision
import com.mudlej.mjgallery.design.MjSafeInsets
import com.mudlej.mjgallery.design.MjSeparatingHinge
import com.mudlej.mjgallery.design.resolveMjNavigationLayout

internal fun resolveAppWindowLayout(
    widthDp: Float,
    heightDp: Float,
    fontScale: Float,
    layoutDirection: LayoutDirection,
    safeInsets: MjSafeInsets,
    hinge: MjSeparatingHinge?,
    transferBarHeightDp: Float = 0f,
    minimumItemHeightDp: Float = 0f,
): MjNavigationDecision = resolveMjNavigationLayout(
    widthDp = widthDp.coerceAtLeast(1f),
    heightDp = (heightDp - (transferBarHeightDp - safeInsets.bottomDp).coerceAtLeast(0f)).coerceAtLeast(1f),
    fontScale = fontScale,
    layoutDirection = layoutDirection,
    safeInsets = safeInsets,
    hinge = hinge,
    minimumItemHeightDp = minimumItemHeightDp,
)

@Composable
internal fun rememberFoldingFeature(activity: Activity): FoldingFeature? =
    produceState<FoldingFeature?>(initialValue = null, activity) {
        WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity).collect { layout ->
            value = layout.displayFeatures.filterIsInstance<FoldingFeature>()
                .firstOrNull(FoldingFeature::isSeparating)
        }
    }.value

@Composable
internal fun windowSafeInsets(): MjSafeInsets {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val insets = WindowInsets.safeDrawing
    val left = insets.getLeft(density, direction) / density.density
    val right = insets.getRight(density, direction) / density.density
    return MjSafeInsets(
        startDp = if (direction == LayoutDirection.Ltr) left else right,
        topDp = insets.getTop(density) / density.density,
        endDp = if (direction == LayoutDirection.Ltr) right else left,
        bottomDp = insets.getBottom(density) / density.density,
    )
}

internal fun FoldingFeature.asSeparatingHinge(density: Float): MjSeparatingHinge? {
    val hingeOrientation = when (orientation) {
        FoldingFeature.Orientation.VERTICAL -> MjHingeOrientation.VERTICAL
        FoldingFeature.Orientation.HORIZONTAL -> MjHingeOrientation.HORIZONTAL
        else -> return null
    }
    return MjSeparatingHinge(
        orientation = hingeOrientation,
        startDp = (if (hingeOrientation == MjHingeOrientation.VERTICAL) bounds.left else bounds.top) / density,
        endDp = (if (hingeOrientation == MjHingeOrientation.VERTICAL) bounds.right else bounds.bottom) / density,
    )
}

@Composable
internal fun hingeSafeContentRegion(activity: Activity, widthDp: Float, heightDp: Float): MjLayoutBounds =
    resolveAppWindowLayout(
        widthDp = widthDp,
        heightDp = heightDp,
        fontScale = LocalConfiguration.current.fontScale,
        layoutDirection = LocalLayoutDirection.current,
        safeInsets = windowSafeInsets(),
        hinge = rememberFoldingFeature(activity)?.asSeparatingHinge(LocalDensity.current.density),
    ).contentRegions.first().bounds
