package com.mudlej.mjgallery.integration

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.IntRect
import com.mudlej.mjgallery.design.MjLayoutBounds
import com.mudlej.mjgallery.design.MjNavigationDecision
import com.mudlej.mjgallery.design.MjRootLayoutRegion
import com.mudlej.mjgallery.navigation.AppNavKey
import com.mudlej.mjgallery.navigation.FolderKey
import com.mudlej.mjgallery.navigation.RootKey
import kotlin.math.roundToInt

internal data class AppRouteLayout(
    val sceneBounds: MjLayoutBounds,
    val paneBounds: MjLayoutBounds,
    val rootRegions: List<MjRootLayoutRegion>,
    val folderRegions: List<MjRootLayoutRegion>,
) {
    fun boundsFor(route: AppNavKey?): MjLayoutBounds =
        if (route is RootKey || route is FolderKey) sceneBounds else paneBounds

    fun localBoundsFor(route: AppNavKey): MjLayoutBounds = boundsFor(route).relativeTo(sceneBounds)
}

internal fun resolveAppRouteLayout(decision: MjNavigationDecision): AppRouteLayout {
    val regions = decision.contentRegions.map { it.copy(bounds = it.bounds.relativeTo(decision.safeBounds)) }
    return AppRouteLayout(
        sceneBounds = decision.safeBounds,
        paneBounds = decision.paneBounds,
        rootRegions = regions,
        folderRegions = regions.map { it.copy(bottomOverlayClearanceDp = 0f) },
    )
}

private fun MjLayoutBounds.contains(other: MjLayoutBounds): Boolean =
    other.leftDp >= leftDp && other.topDp >= topDp && other.rightDp <= rightDp && other.bottomDp <= bottomDp

private fun MjLayoutBounds.relativeTo(parent: MjLayoutBounds): MjLayoutBounds {
    require(parent.contains(this)) { "A route region must be inside its host before translation" }
    return MjLayoutBounds(leftDp - parent.leftDp, topDp - parent.topDp, rightDp - parent.leftDp, bottomDp - parent.topDp)
}

internal fun MjLayoutBounds.toPixels(density: Float): IntRect = IntRect(
    (leftDp * density).roundToInt(), (topDp * density).roundToInt(),
    (rightDp * density).roundToInt(), (bottomDp * density).roundToInt(),
)

internal fun Modifier.clipToRouteRegions(regions: List<IntRect>, translationX: () -> Int = { 0 }): Modifier =
    if (regions.isEmpty()) this else drawWithContent {
        val x = translationX()
        regions.forEach { region ->
            clipRect((region.left - x).toFloat(), region.top.toFloat(), (region.right - x).toFloat(), region.bottom.toFloat()) {
                this@drawWithContent.drawContent()
            }
        }
    }
