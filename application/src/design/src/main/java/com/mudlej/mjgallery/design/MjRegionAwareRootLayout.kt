package com.mudlej.mjgallery.design

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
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
    val viableRegions = remember(layoutRegions) {
        layoutRegions.filter { it.bounds.widthDp > 0f && it.bounds.heightDp > 0f }
    }
    if (viableRegions.isEmpty()) {
        Column(modifier = modifier.fillMaxSize()) {
            header()
            body(0, 1, 0f, Modifier.weight(1f))
        }
        return
    }

    val density = LocalDensity.current
    var measuredHeaderHeightDp by remember(viableRegions) { mutableFloatStateOf(0f) }
    var headerMeasured by remember(viableRegions) { mutableStateOf(false) }
    val headerRegion = viableRegions.first().bounds
    val bodyRegions = remember(viableRegions, measuredHeaderHeightDp, headerMeasured, ready) {
        if (headerMeasured) {
            resolveMjBodyRegions(viableRegions, measuredHeaderHeightDp, ready)
        } else {
            emptyList()
        }
    }

    Box(modifier = modifier.fillMaxSize(), contentAlignment = AbsoluteAlignment.TopLeft) {
        Box(
            modifier = Modifier
                .absoluteOffset(headerRegion.leftDp.dp, headerRegion.topDp.dp)
                .width(headerRegion.widthDp.dp)
                .heightIn(max = headerRegion.heightDp.dp)
                .clipToBounds()
                .onSizeChanged { size ->
                    measuredHeaderHeightDp = size.height / density.density
                    headerMeasured = true
                },
        ) {
            header()
        }
        bodyRegions.forEachIndexed { index, region ->
            val bounds = region.bounds
            body(
                index,
                bodyRegions.size,
                region.bottomOverlayClearanceDp,
                Modifier
                    .absoluteOffset(bounds.leftDp.dp, bounds.topDp.dp)
                    .width(bounds.widthDp.dp)
                    .height(bounds.heightDp.dp)
                    .clipToBounds(),
            )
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
