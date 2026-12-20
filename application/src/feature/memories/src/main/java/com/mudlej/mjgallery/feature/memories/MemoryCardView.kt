package com.mudlej.mjgallery.feature.memories

import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjCorners
import com.mudlej.mjgallery.design.MjMediaOverlay
import com.mudlej.mjgallery.design.MjSizes
import com.mudlej.mjgallery.library.MemoryCard
import com.mudlej.mjgallery.media.PreviewRenderer

internal const val MEMORY_CARD_SCRIM_ALPHA = 0.62f
internal const val MEMORY_CARD_PROGRESS_TRACK_ALPHA = 0.53f
private val CardShape = RoundedCornerShape(MjCorners.cover)
private val WrappedPillShape = RoundedCornerShape(14.dp)
private val ScrimColor = Color.Black.copy(alpha = MEMORY_CARD_SCRIM_ALPHA)
private val SecondaryText = MjMediaOverlay.content.copy(alpha = 0.85f)
private val ProgressTrack = MjMediaOverlay.content.copy(alpha = MEMORY_CARD_PROGRESS_TRACK_ALPHA)
private val CardInset = 16.dp
private val PillInset = 12.dp
private val PillGap = 4.dp
private val ScrimFade = 24.dp
private val ProgressStroke = 3.dp
private val ProgressBottomGap = 10.dp
private const val PRESSED_SCALE = 0.95f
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
    val press by animateFloatAsState(
        targetValue = if (pressed) PRESSED_SCALE else 1f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "memory-card-press",
    )
    val progress = card.progressFraction()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val focusRing = if (focused) Modifier.border(MjSizes.focusStroke, MaterialTheme.colorScheme.primary, CardShape) else Modifier
    var captionHeight by remember { mutableIntStateOf(0) }
    Box(
        modifier
            .fillMaxWidth()
            .heightIn(min = height)
            .graphicsLayer {
                scaleX = press
                scaleY = press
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
                onDrawBehind {
                    drawRect(scrim, topLeft = Offset(0f, scrimTop), size = Size(size.width, size.height - scrimTop))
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
                    MemoryMark.CONTINUE -> CardPill(labels.status.orEmpty())
                    MemoryMark.SEEN -> CardPill(labels.status.orEmpty(), Icons.Rounded.Check)
                    MemoryMark.NONE -> Unit
                }
                CardPill(labels.count)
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
        modifier = modifier.fillMaxWidth().padding(start = CardInset, end = CardInset, top = 12.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        Text(
            text = labels.milestone,
            style = MaterialTheme.typography.titleMediumEmphasized,
            color = MjMediaOverlay.content,
            maxLines = 2,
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
private fun CardPill(text: String, icon: ImageVector? = null) {
    val wraps = LocalDensity.current.fontScale > WRAPPING_FONT_SCALE
    Row(
        modifier = Modifier.background(MjMediaOverlay.container, if (wraps) WrappedPillShape else CircleShape)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (icon != null) Icon(icon, null, tint = MjMediaOverlay.content, modifier = Modifier.size(14.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelMediumEmphasized,
            color = MjMediaOverlay.content,
            maxLines = if (wraps) 2 else 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
