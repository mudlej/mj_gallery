package com.mudlej.mjgallery.feature.browse

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.ViewerReturnOutcome
import kotlinx.coroutines.delay

@Composable
internal fun viewerReturnGlowKey(state: ViewerReturnPlacementState?): MediaKey? {
    var highlighted by remember { mutableStateOf<Pair<String, MediaKey>?>(null) }
    LaunchedEffect(state?.request?.id, state?.receipt) {
        val resolved = state?.takeIf {
            it.receipt?.outcome == ViewerReturnOutcome.PLACED && it.key == it.request.position.key
        }
        val key = resolved?.key
        if (key != null) {
            highlighted = resolved.request.id to key
            delay(2_200)
            if (highlighted?.first == resolved.request.id) highlighted = null
        } else if (state?.receipt == null) highlighted = null
    }
    return highlighted?.second
}

internal fun viewerReturnScrollOffset(
    rowTop: Int?,
    rowBottom: Int?,
    viewportStart: Int,
    viewportEnd: Int,
    rowHeight: Int,
): Int? {
    if (rowTop != null && rowBottom != null && rowTop >= viewportStart && rowBottom <= viewportEnd) return null
    val centeredTop = viewportStart + (viewportEnd - viewportStart - rowHeight).coerceAtLeast(0) / 2
    return -centeredTop
}

internal fun Modifier.viewerReturnGlow(glowing: Boolean, color: Color): Modifier = if (!glowing) this else
    drawWithCache {
        val inset = 6.dp.toPx()
        val topLeft = Offset(inset, inset)
        val frameSize = Size((size.width - 2 * inset).coerceAtLeast(0f), (size.height - 2 * inset).coerceAtLeast(0f))
        val radius = CornerRadius(8.dp.toPx())
        onDrawWithContent {
            drawContent()
            drawRoundRect(Color.Black, topLeft, frameSize, radius, alpha = 0.36f, style = Stroke(16.dp.toPx()))
            drawRoundRect(color, topLeft, frameSize, radius, alpha = 0.65f, style = Stroke(10.dp.toPx()))
            drawRoundRect(Color.White, topLeft, frameSize, radius, style = Stroke(4.dp.toPx()))
        }
    }
