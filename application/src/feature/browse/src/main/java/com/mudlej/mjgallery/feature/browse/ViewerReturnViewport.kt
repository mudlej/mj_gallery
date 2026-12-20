package com.mudlej.mjgallery.feature.browse

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import android.graphics.Matrix
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.State
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.SweepGradientShader
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.ViewerReturnOutcome
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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
    headerOffset: Int = 0,
): Int? {
    val usableEnd = viewportEnd - headerOffset
    if (rowTop != null && rowBottom != null && rowTop >= viewportStart && rowBottom <= usableEnd) return null
    val centeredTop = viewportStart + (usableEnd - viewportStart - rowHeight).coerceAtLeast(0) / 2
    return -centeredTop
}

val LocalLastViewedMedia = staticCompositionLocalOf<State<MediaKey?>> { mutableStateOf(null) }

@Composable
internal fun LastViewedLabel(modifier: Modifier = Modifier) {
    Text(
        text = stringResource(R.string.browse_last_viewed),
        color = Color.White,
        style = MaterialTheme.typography.labelSmall,
        maxLines = 1,
        overflow = TextOverflow.Clip,
        modifier = modifier
            .padding(4.dp)
            .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(6.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp)
            .testTag("timeline-last-viewed")
            .clearAndSetSemantics {},
    )
}

internal fun Modifier.viewerReturnGlow(glowing: Boolean, color: Color): Modifier =
    if (!glowing) this else this then ReturnSweepElement(color)

internal const val RETURN_SWEEP_MILLIS = 1_500

private data class ReturnSweepElement(val color: Color) : ModifierNodeElement<ReturnSweepNode>() {
    override fun create() = ReturnSweepNode(color)
    override fun update(node: ReturnSweepNode) {
        node.color = color
        node.invalidateDraw()
    }
}

private class ReturnSweepNode(var color: Color) : Modifier.Node(), DrawModifierNode {
    private var progress = 0f
    private val rotation = Matrix()

    override fun onAttach() {
        coroutineScope.launch {
            animate(0f, 1f, animationSpec = tween(RETURN_SWEEP_MILLIS, easing = LinearEasing)) { value, _ ->
                progress = value
                invalidateDraw()
            }
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        val p = progress
        if (p <= 0f || p >= 1f) return
        val fade = minOf(1f, p / 0.12f, (1f - p) / 0.3f)
        val center = Offset(size.width / 2f, size.height / 2f)
        val light = lerp(color, Color.White, 0.6f)
        val shader = SweepGradientShader(center,
            listOf(Color.Transparent, Color.Transparent, light, Color.White, Color.Transparent),
            listOf(0f, 0.55f, 0.9f, 0.99f, 1f))
        rotation.setRotate(360f * FastOutSlowInEasing.transform(p) - 135f, center.x, center.y)
        shader.setLocalMatrix(rotation)
        val brush = ShaderBrush(shader)
        val radius = CornerRadius(8.dp.toPx())
        val glow = 6.dp.toPx()
        val line = 2.5.dp.toPx()
        drawRoundRect(light, Offset(line / 2, line / 2), Size(size.width - line, size.height - line), radius,
            alpha = 0.25f * fade, style = Stroke(line))
        drawRoundRect(brush, Offset(glow / 2, glow / 2), Size(size.width - glow, size.height - glow), radius,
            alpha = 0.45f * fade, style = Stroke(glow))
        drawRoundRect(brush, Offset(line / 2, line / 2), Size(size.width - line, size.height - line), radius,
            alpha = fade, style = Stroke(line))
    }
}
