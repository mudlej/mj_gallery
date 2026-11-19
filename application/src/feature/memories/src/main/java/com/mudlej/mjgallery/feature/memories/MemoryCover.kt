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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.media.PreviewRenderer
import com.mudlej.mjgallery.media.PreviewRequest
import com.mudlej.mjgallery.media.PreviewSource
import com.mudlej.mjgallery.media.PreviewStatus

private const val COVER_FADE_MILLIS = 150
private const val COVER_MAX_DECODE_EDGE_PX = 2048

@Composable
internal fun MemoryCover(tile: MediaTile?, longEdge: Dp, renderer: PreviewRenderer, modifier: Modifier = Modifier) {
    val edgePx = with(LocalDensity.current) { longEdge.roundToPx() }.coerceIn(1, COVER_MAX_DECODE_EDGE_PX)
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest).clearAndSetSemantics {}) {
        if (tile != null) key(tile.key) { CoverImage(tile, edgePx, renderer) }
    }
}

private enum class CoverReveal { PENDING, CACHED, LOADED }

@Composable
private fun CoverImage(tile: MediaTile, edgePx: Int, renderer: PreviewRenderer) {
    var reveal by remember(tile.generationModified, tile.size) { mutableStateOf(CoverReveal.PENDING) }
    val firstFrame = remember(tile.generationModified, tile.size) { FirstFrame() }
    val fade = remember(tile.generationModified, tile.size) { Animatable(0f) }
    LaunchedEffect(firstFrame) {
        withFrameNanos { }
        firstFrame.drawn = true
    }
    LaunchedEffect(reveal) { if (reveal == CoverReveal.LOADED) fade.animateTo(1f, tween(COVER_FADE_MILLIS)) }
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
                if (event.status == PreviewStatus.SUCCESS && reveal == CoverReveal.PENDING) {
                    reveal = if (firstFrame.drawn) CoverReveal.LOADED else CoverReveal.CACHED
                }
            },
            allowRetry = false,
            showFailure = false,
        ),
        Modifier.fillMaxSize().graphicsLayer { alpha = if (reveal == CoverReveal.CACHED) 1f else fade.value },
    )
}

private class FirstFrame {
    var drawn = false
}
