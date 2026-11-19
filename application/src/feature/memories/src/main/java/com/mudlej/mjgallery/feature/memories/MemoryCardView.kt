package com.mudlej.mjgallery.feature.memories

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjMediaOverlay
import com.mudlej.mjgallery.design.MjSizes
import com.mudlej.mjgallery.library.MemoryCard
import com.mudlej.mjgallery.media.PreviewRenderer
import kotlin.coroutines.coroutineContext

private val CardCorner = 20.dp
private val CardShape = RoundedCornerShape(CardCorner)
private val PillShape = RoundedCornerShape(12.dp)
private val ScrimColor = Color.Black.copy(alpha = 0.62f)
private val SecondaryText = Color.White.copy(alpha = 0.85f)
private val ProgressTrack = Color.White.copy(alpha = 0.30f)
private val EdgeHairline = Color.White.copy(alpha = 0.10f)
private val CardInset = 12.dp
private val PillInset = 8.dp
private val PillGap = 4.dp
private val ScrimFade = 24.dp
private val ProgressStroke = 2.dp
private val ProgressBottomGap = 6.dp
private val PressSpring = spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium)
private const val PRESSED_SCALE = 0.97f
private const val SCRIM_SHARE = 0.50f
private const val WRAPPING_FONT_SCALE = 1.15f

@Composable
internal fun MemoryCardView(
    card: MemoryCard,
    labels: MemoryCardLabels,
    height: Dp,
    renderer: PreviewRenderer,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    val press = remember { Animatable(1f) }
    LaunchedEffect(pressed) {
        val animated = (coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f) > 0f
        if (animated) press.animateTo(if (pressed) PRESSED_SCALE else 1f, PressSpring) else press.snapTo(1f)
    }
    val progress = card.progressFraction()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val focusRing = if (focused) Modifier.border(MjSizes.focusStroke, MaterialTheme.colorScheme.primary, CardShape) else Modifier
    var captionHeight by remember { mutableIntStateOf(0) }
    Box(
        modifier
            .fillMaxWidth()
            .heightIn(min = height)
            .graphicsLayer {
                scaleX = press.value
                scaleY = press.value
                shape = CardShape
                clip = true
            }
            .then(focusRing)
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                onClickLabel = stringResource(R.string.memories_play),
                role = Role.Button,
                onClick = onOpen,
            )
            .clearAndSetSemantics { contentDescription = labels.description },
    ) {
        MemoryCover(card.cover, height, renderer, Modifier.matchParentSize())
        Box(
            Modifier.matchParentSize().drawWithCache {
                val solidTop = (size.height - captionHeight).coerceIn(0f, size.height)
                val scrimTop = minOf(size.height * (1f - SCRIM_SHARE), solidTop - ScrimFade.toPx()).coerceAtLeast(0f)
                val scrim = Brush.verticalGradient(listOf(Color.Transparent, ScrimColor), startY = scrimTop, endY = solidTop)
                val stroke = ProgressStroke.toPx()
                val inset = CardInset.toPx()
                val lineTop = size.height - ProgressBottomGap.toPx() - stroke
                val lineWidth = (size.width - 2 * inset).coerceAtLeast(0f)
                val cap = CornerRadius(stroke / 2)
                val hairline = 1.dp.toPx()
                val corner = CornerRadius(CardCorner.toPx() - hairline / 2)
                onDrawBehind {
                    drawRect(scrim, topLeft = Offset(0f, scrimTop), size = Size(size.width, size.height - scrimTop))
                    drawRoundRect(
                        EdgeHairline,
                        topLeft = Offset(hairline / 2, hairline / 2),
                        size = Size(size.width - hairline, size.height - hairline),
                        cornerRadius = corner,
                        style = Stroke(hairline),
                    )
                    if (progress != null) {
                        val filled = (lineWidth * progress).coerceAtLeast(stroke)
                        drawRoundRect(ProgressTrack, Offset(inset, lineTop), Size(lineWidth, stroke), cap)
                        drawRoundRect(
                            MjMediaOverlay.content,
                            Offset(if (rtl) inset + lineWidth - filled else inset, lineTop),
                            Size(filled, stroke),
                            cap,
                        )
                    }
                }
            },
        )
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(min = height),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            MemoryCardMarks(Modifier.fillMaxWidth().padding(PillInset)) {
                when (card.mark()) {
                    MemoryMark.CONTINUE -> OverlayPill(labels.status.orEmpty())
                    MemoryMark.SEEN -> OverlayPill(labels.status.orEmpty(), Icons.Rounded.Check)
                    MemoryMark.NONE -> Unit
                }
                OverlayPill(labels.count)
            }
            MemoryCardCaption(labels, Modifier.onSizeChanged { captionHeight = it.height })
        }
    }
}

@Composable
private fun MemoryCardMarks(modifier: Modifier, content: @Composable () -> Unit) {
    Layout(content, modifier) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val placeables = measurables.map { it.measure(loose) }
        val count = placeables.last()
        val status = placeables.dropLast(1).firstOrNull()
        val gap = PillGap.roundToPx()
        val width = constraints.maxWidth
        val wraps = status != null && status.width + gap + count.width > width
        val height = if (wraps) status!!.height + gap + count.height else maxOf(status?.height ?: 0, count.height)
        layout(width, height) {
            status?.placeRelative(0, 0)
            count.placeRelative(width - count.width, if (wraps) status!!.height + gap else 0)
        }
    }
}

@Composable
private fun MemoryCardCaption(labels: MemoryCardLabels, modifier: Modifier) {
    val lines = if (LocalDensity.current.fontScale > WRAPPING_FONT_SCALE) 2 else 1
    Column(
        modifier = modifier.fillMaxWidth().padding(start = CardInset, end = CardInset, top = CardInset, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        Text(
            text = labels.milestone,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MjMediaOverlay.content,
            maxLines = lines,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = labels.date,
            style = MaterialTheme.typography.bodySmall,
            color = SecondaryText,
            maxLines = lines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun OverlayPill(text: String, icon: ImageVector? = null) {
    val lines = if (LocalDensity.current.fontScale > WRAPPING_FONT_SCALE) 2 else 1
    Row(
        modifier = Modifier.background(MjMediaOverlay.container, PillShape).padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        if (icon != null) Icon(icon, null, tint = MjMediaOverlay.content, modifier = Modifier.size(12.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MjMediaOverlay.content,
            maxLines = lines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
