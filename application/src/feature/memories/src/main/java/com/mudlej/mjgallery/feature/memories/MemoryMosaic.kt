package com.mudlej.mjgallery.feature.memories

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.media.PreviewRenderer
import com.mudlej.mjgallery.media.PreviewRequest
import com.mudlej.mjgallery.media.PreviewSource
import com.mudlej.mjgallery.media.PreviewStatus

private val MosaicGap = 2.dp
private const val TILE_FADE_MILLIS = 150
private const val TILE_MAX_DECODE_EDGE_PX = 2048

@Composable
internal fun MemoryMosaic(
    covers: List<MediaTile>,
    width: Dp,
    height: Dp,
    renderer: PreviewRenderer,
    modifier: Modifier = Modifier,
) {
    val shown = covers.take(MOSAIC_MAX_TILES)
    val density = LocalDensity.current
    val gapPx = with(density) { MosaicGap.roundToPx() }
    val widthPx = with(density) { width.roundToPx() }.coerceAtLeast(1)
    val heightPx = with(density) { height.roundToPx() }.coerceAtLeast(1)
    val nominal = remember(shown.size, widthPx, heightPx, gapPx) { mosaicCells(shown.size, widthPx, heightPx, gapPx) }
    Layout(
        modifier = modifier.clearAndSetSemantics {},
        content = {
            shown.forEachIndexed { index, tile ->
                key(tile.key) { MemoryTile(tile, nominal[index].longEdge.coerceIn(1, TILE_MAX_DECODE_EDGE_PX), renderer) }
            }
        },
    ) { measurables, constraints ->
        val cells = if (constraints.maxWidth == widthPx && constraints.maxHeight == heightPx) nominal
            else mosaicCells(measurables.size, constraints.maxWidth.coerceAtLeast(1), constraints.maxHeight.coerceAtLeast(1), gapPx)
        val placeables = measurables.mapIndexed { index, measurable ->
            measurable.measure(Constraints.fixed(cells[index].width, cells[index].height))
        }
        layout(constraints.maxWidth, constraints.maxHeight) {
            placeables.forEachIndexed { index, placeable -> placeable.placeRelative(cells[index].left, cells[index].top) }
        }
    }
}

private enum class TileReveal { PENDING, CACHED, LOADED }

@Composable
private fun MemoryTile(tile: MediaTile, edgePx: Int, renderer: PreviewRenderer) {
    var reveal by remember(tile.generationModified, tile.size) { mutableStateOf(TileReveal.PENDING) }
    val firstFrame = remember(tile.generationModified, tile.size) { FirstFrame() }
    val fade = remember(tile.generationModified, tile.size) { Animatable(0f) }
    LaunchedEffect(firstFrame) {
        withFrameNanos { }
        firstFrame.drawn = true
    }
    LaunchedEffect(reveal) { if (reveal == TileReveal.LOADED) fade.animateTo(1f, tween(TILE_FADE_MILLIS)) }
    Box(Modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
        renderer(
            PreviewRequest(
                source = PreviewSource(
                    key = tile.key,
                    generationModified = tile.generationModified,
                    sourceSize = tile.size,
                    actualEdgePx = edgePx,
                    readContext = tile.readContext,
                ),
                contentDescription = "",
                failureDescription = "",
                onEvent = { event ->
                    if (event.status == PreviewStatus.SUCCESS && reveal == TileReveal.PENDING) {
                        reveal = if (firstFrame.drawn) TileReveal.LOADED else TileReveal.CACHED
                    }
                },
                allowRetry = false,
                showFailure = false,
            ),
            Modifier.fillMaxSize().graphicsLayer { alpha = if (reveal == TileReveal.CACHED) 1f else fade.value },
        )
    }
}

private class FirstFrame {
    var drawn = false
}
