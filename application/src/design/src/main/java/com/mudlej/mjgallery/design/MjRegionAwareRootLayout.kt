package com.mudlej.mjgallery.design

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp

@Composable
fun MjRegionAwareRootLayout(
    layoutRegions: List<MjRootLayoutRegion>,
    ready: Boolean,
    modifier: Modifier = Modifier,
    header: @Composable () -> Unit,
    body: @Composable (
        regionIndex: Int,
        regionCount: Int,
        bottomOverlayClearanceDp: Float,
        modifier: Modifier,
    ) -> Unit,
) {
    SubcomposeLayout(modifier.fillMaxSize()) { constraints ->
        val regions = layoutRegions.filter { it.bounds.widthDp > 0f && it.bounds.heightDp > 0f }
        val headerBounds = regions.firstOrNull()?.bounds
            ?: MjLayoutBounds(0f, 0f, constraints.maxWidth / density, constraints.maxHeight / density)
        val headerPlaceable = subcompose("header") { Box(Modifier.clipToBounds()) { header() } }.single()
            .measure(Constraints(maxWidth = headerBounds.widthDp.dp.roundToPx(),
                minWidth = headerBounds.widthDp.dp.roundToPx(), maxHeight = headerBounds.heightDp.dp.roundToPx()))
        val bodyRegions = if (regions.isEmpty()) {
            listOf(MjRootLayoutRegion(
                bounds = headerBounds.copy(topDp = headerPlaceable.height / density),
                bottomOverlayClearanceDp = 0f,
            ))
        } else resolveMjBodyRegions(regions, headerPlaceable.height / density, ready)
        val bodies = bodyRegions.mapIndexed { index, region ->
            val placeable = subcompose("body:$index") {
                Box(Modifier.fillMaxSize().clipToBounds()) {
                    body(index, bodyRegions.size, region.bottomOverlayClearanceDp, Modifier.fillMaxSize())
                }
            }.single().measure(Constraints.fixed(region.bounds.widthDp.dp.roundToPx(), region.bounds.heightDp.dp.roundToPx()))
            region.bounds to placeable
        }
        layout(constraints.maxWidth, constraints.maxHeight) {
            headerPlaceable.place(headerBounds.leftDp.dp.roundToPx(), headerBounds.topDp.dp.roundToPx())
            bodies.forEach { (bounds, placeable) -> placeable.place(bounds.leftDp.dp.roundToPx(), bounds.topDp.dp.roundToPx()) }
        }
    }
}

fun resolveMjBodyRegions(
    layoutRegions: List<MjRootLayoutRegion>,
    headerHeightDp: Float,
    ready: Boolean,
): List<MjRootLayoutRegion> {
    require(headerHeightDp >= 0f)
    val minimumBodyHeightDp = MjSizes.minimumTouchTarget.value * if (ready) 2f else 1f
    val candidates = layoutRegions
        .filter { it.bounds.widthDp > 0f && it.bounds.heightDp > 0f }
        .mapIndexedNotNull { index, region ->
            val bounds = region.bounds
            val top = if (index == 0) {
                (bounds.topDp + headerHeightDp).coerceAtMost(bounds.bottomDp)
            } else {
                bounds.topDp
            }
            val bodyBounds = MjLayoutBounds(bounds.leftDp, top, bounds.rightDp, bounds.bottomDp)
            region.copy(bounds = bodyBounds)
                .takeIf {
                    it.bounds.widthDp >= MjSizes.minimumTouchTarget.value &&
                        it.bounds.heightDp >= minimumBodyHeightDp
                }
        }
    return if (ready) {
        candidates
    } else {
        candidates.maxByOrNull { it.bounds.widthDp * it.bounds.heightDp }
            ?.let(::listOf)
            .orEmpty()
    }
}
