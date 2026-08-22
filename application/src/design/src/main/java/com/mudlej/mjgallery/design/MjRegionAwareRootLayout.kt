package com.mudlej.mjgallery.design

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

@Composable
fun MjRegionAwareRootLayout(
    layoutRegions: List<MjLayoutBounds>,
    ready: Boolean,
    modifier: Modifier = Modifier,
    onBodyRegionsChanged: (List<MjLayoutBounds>) -> Unit = {},
    header: @Composable () -> Unit,
    body: @Composable (regionIndex: Int, regionCount: Int, modifier: Modifier) -> Unit,
) {
    val currentBodyRegionsChanged by rememberUpdatedState(onBodyRegionsChanged)
    val viableRegions = remember(layoutRegions) {
        layoutRegions.filter { it.widthDp > 0f && it.heightDp > 0f }
    }
    if (viableRegions.isEmpty()) {
        LaunchedEffect(Unit) { currentBodyRegionsChanged(emptyList()) }
        Column(modifier = modifier.fillMaxSize()) {
            header()
            body(0, 1, Modifier.weight(1f))
        }
        return
    }

    val density = LocalDensity.current
    var measuredHeaderHeightDp by remember(viableRegions) { mutableFloatStateOf(0f) }
    var headerMeasured by remember(viableRegions) { mutableStateOf(false) }
    val headerRegion = viableRegions.first()
    val bodyRegions = remember(viableRegions, measuredHeaderHeightDp, headerMeasured, ready) {
        if (headerMeasured) {
            resolveMjBodyRegions(viableRegions, measuredHeaderHeightDp, ready)
        } else {
            emptyList()
        }
    }
    LaunchedEffect(bodyRegions) {
        currentBodyRegionsChanged(bodyRegions)
    }
    DisposableEffect(Unit) {
        onDispose { currentBodyRegionsChanged(emptyList()) }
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
            body(
                index,
                bodyRegions.size,
                Modifier
                    .absoluteOffset(region.leftDp.dp, region.topDp.dp)
                    .width(region.widthDp.dp)
                    .height(region.heightDp.dp)
                    .clipToBounds(),
            )
        }
    }
}

fun resolveMjBodyRegions(
    layoutRegions: List<MjLayoutBounds>,
    headerHeightDp: Float,
    ready: Boolean,
): List<MjLayoutBounds> {
    require(headerHeightDp >= 0f)
    val minimumBodyHeightDp = MjSizes.minimumTouchTarget.value * if (ready) 2f else 1f
    val candidates = layoutRegions
        .filter { it.widthDp > 0f && it.heightDp > 0f }
        .mapIndexedNotNull { index, region ->
            val top = if (index == 0) {
                (region.topDp + headerHeightDp).coerceAtMost(region.bottomDp)
            } else {
                region.topDp
            }
            MjLayoutBounds(region.leftDp, top, region.rightDp, region.bottomDp)
                .takeIf {
                    it.widthDp >= MjSizes.minimumTouchTarget.value &&
                        it.heightDp >= minimumBodyHeightDp
                }
        }
    return if (ready) {
        candidates
    } else {
        candidates.maxByOrNull { it.widthDp * it.heightDp }?.let { listOf(it) }.orEmpty()
    }
}
