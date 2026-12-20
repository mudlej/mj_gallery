package com.mudlej.mjgallery.design

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.sin

const val MjSeekTrackInactiveAlpha = 0.69f
const val MjSeekScrimTrackInactiveAlpha = 0.56f

@Composable
fun MjPlayPauseButton(
    playing: Boolean,
    onClick: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
    size: Dp = 64.dp,
    container: Color = MaterialTheme.colorScheme.primary,
    content: Color = MaterialTheme.colorScheme.onPrimary,
    enabled: Boolean = true,
    icon: ImageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
) {
    val morph by animateFloatAsState(
        targetValue = if (playing) 1f else 0f,
        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "play",
    )
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val press by animateFloatAsState(
        targetValue = if (pressed) 0.9f else 1f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "press",
    )
    Box(
        modifier
            .size(size)
            .graphicsLayer {
                scaleX = press
                scaleY = press
            }
            .mjMorphBackground(MjShape.CIRCLE, MjShape.SQUIRCLE, { morph }, { if (enabled) container else container.copy(alpha = 0.38f) })
            .clip(CircleShape)
            .clickable(interaction, ripple(), enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(size * 0.5f), tint = content)
    }
}

private val SeekHeight = 28.dp
private val SeekStroke = 4.dp
private val SeekWave = 3.dp
private val SeekWavelength = 28.dp
private val SeekGap = 6.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MjSeekBar(
    positionMs: Long,
    durationMs: Long,
    onScrub: (Long) -> Unit,
    onScrubFinished: () -> Unit,
    modifier: Modifier = Modifier,
    playing: Boolean = false,
    enabled: Boolean = true,
    active: Color = MaterialTheme.colorScheme.primary,
    inactive: Color = active.copy(alpha = MjSeekTrackInactiveAlpha),
) {
    val span = durationMs.coerceAtLeast(1)
    val slider = remember(span) { SliderState(trackRange = 0f..span.toFloat()) }
    slider.value = positionMs.coerceIn(0, span).toFloat()
    val interaction = remember { MutableInteractionSource() }
    val dragged by interaction.collectIsDraggedAsState()
    val waving = playing && enabled && !dragged
    val amplitude by animateFloatAsState(
        targetValue = if (waving) 1f else 0f,
        animationSpec = MaterialTheme.motionScheme.slowEffectsSpec(),
        label = "wave",
    )
    var phase by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(waving) {
        if (!waving || coroutineContext[MotionDurationScale]?.scaleFactor == 0f) return@LaunchedEffect
        val origin = withFrameNanos { it }
        while (true) withFrameNanos { phase = ((it - origin) / 1_400_000_000f) % 1f }
    }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val wave = remember { Path() }
    val tone = if (enabled) active else active.copy(alpha = 0.38f)
    Slider(
        state = slider,
        onValueChange = { onScrub(it.toLong()) },
        onValueChangeFinished = onScrubFinished,
        modifier = modifier,
        enabled = enabled,
        interactionSource = interaction,
        thumb = {
            Canvas(Modifier.size(SeekStroke * 3, SeekHeight)) {
                val pill = if (dragged) Size(6.dp.toPx(), size.height) else Size(SeekStroke.toPx(), 20.dp.toPx())
                drawRoundRect(
                    tone,
                    Offset(center.x - pill.width / 2, center.y - pill.height / 2),
                    pill,
                    CornerRadius(pill.width / 2),
                )
            }
        },
        track = { state ->
            Canvas(Modifier.fillMaxWidth().height(SeekHeight)) {
                val range = state.trackRange
                val fraction = ((state.value - range.start) / (range.endInclusive - range.start)).coerceIn(0f, 1f)
                val stroke = SeekStroke.toPx()
                val gap = SeekGap.toPx()
                val played = size.width * fraction
                fun x(distance: Float) = if (rtl) size.width - distance else distance
                val y = size.height / 2
                if (played + gap < size.width - stroke / 2) drawLine(
                    inactive, Offset(x(played + gap), y), Offset(x(size.width - stroke / 2), y), stroke, StrokeCap.Round,
                )
                val end = played - gap
                if (end <= stroke / 2) return@Canvas
                val height = SeekWave.toPx() * amplitude
                if (height < 0.5f) {
                    drawLine(tone, Offset(x(stroke / 2), y), Offset(x(end), y), stroke, StrokeCap.Round)
                    return@Canvas
                }
                val length = SeekWavelength.toPx()
                wave.rewind()
                var distance = stroke / 2
                wave.moveTo(x(distance), y + height * sin(2 * PI * (distance / length - phase)).toFloat())
                while (distance < end) {
                    distance = (distance + 3f).coerceAtMost(end)
                    wave.lineTo(x(distance), y + height * sin(2 * PI * (distance / length - phase)).toFloat())
                }
                drawPath(wave, tone, style = Stroke(stroke, cap = StrokeCap.Round))
            }
        },
    )
}
