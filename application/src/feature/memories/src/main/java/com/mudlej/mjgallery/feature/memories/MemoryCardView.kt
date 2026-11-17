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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
import com.mudlej.mjgallery.design.MjMediaOverlay
import com.mudlej.mjgallery.design.MjSizes
import com.mudlej.mjgallery.library.MemoryCard
import com.mudlej.mjgallery.media.PreviewRenderer
import kotlin.coroutines.coroutineContext

private val CardShape = RoundedCornerShape(28.dp)
private val PillColor = Color.Black.copy(alpha = 0.45f)
private val ScrimColor = Color.Black.copy(alpha = 0.70f)
private val SecondaryText = Color.White.copy(alpha = 0.85f)
private val ProgressTrack = Color.White.copy(alpha = 0.30f)
private val PlayGlyph = Color(0xFF1C1B1F)
private val PillInset = 12.dp
private val ProgressStroke = 3.dp
private val ProgressBottomGap = 8.dp
private val EdgeHairline = Color.White.copy(alpha = 0.10f)
private val PressSpring = spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium)
private const val PRESSED_SCALE = 0.98f
private const val SCRIM_SHARE = 0.60f
private const val WRAPPING_FONT_SCALE = 1.15f

@Composable
internal fun MemoryCardView(
    card: MemoryCard,
    labels: MemoryCardLabels,
    hero: Boolean,
    width: Dp,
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
        MemoryMosaic(card.covers, width, height, renderer, Modifier.matchParentSize())
        Box(
            Modifier.matchParentSize().drawWithCache {
                val scrimTop = size.height * (1f - SCRIM_SHARE)
                val scrim = Brush.verticalGradient(listOf(Color.Transparent, ScrimColor), startY = scrimTop, endY = size.height)
                val stroke = ProgressStroke.toPx()
                val inset = (if (hero) 20.dp else 16.dp).toPx()
                val lineTop = size.height - ProgressBottomGap.toPx() - stroke
                val lineWidth = (size.width - 2 * inset).coerceAtLeast(0f)
                val cap = CornerRadius(stroke / 2)
                val hairline = 1.dp.toPx()
                val corner = CornerRadius(28.dp.toPx() - hairline / 2)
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
            Row(Modifier.fillMaxWidth().padding(PillInset), verticalAlignment = Alignment.Top) {
                Box(Modifier.weight(1f)) {
                    when (card.mark()) {
                        MemoryMark.CONTINUE -> OverlayPill(labels.status.orEmpty())
                        MemoryMark.SEEN -> OverlayPill(labels.status.orEmpty(), Icons.Rounded.Check)
                        MemoryMark.NONE -> Unit
                    }
                }
                Spacer(Modifier.width(8.dp))
                OverlayPill(labels.count)
            }
            MemoryCardCaption(labels, hero)
        }
    }
}

@Composable
private fun MemoryCardCaption(labels: MemoryCardLabels, hero: Boolean) {
    val wraps = LocalDensity.current.fontScale > WRAPPING_FONT_SCALE
    Row(
        modifier = Modifier.fillMaxWidth().padding(if (hero) 20.dp else 16.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = labels.milestone,
                style = if (hero) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleLarge,
                color = MjMediaOverlay.content,
                maxLines = if (wraps) 2 else 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = labels.date,
                style = MaterialTheme.typography.bodyMedium,
                color = SecondaryText,
                maxLines = if (wraps) 2 else 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(12.dp))
        PlayBadge(if (hero) 48.dp else 40.dp)
    }
}

@Composable
private fun PlayBadge(size: Dp) {
    Box(Modifier.size(size).background(MjMediaOverlay.content, CircleShape), contentAlignment = Alignment.Center) {
        Icon(Icons.Rounded.PlayArrow, null, tint = PlayGlyph, modifier = Modifier.size(size * 0.58f))
    }
}

@Composable
private fun OverlayPill(text: String, icon: ImageVector? = null) {
    Row(
        modifier = Modifier.background(PillColor, CircleShape).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (icon != null) Icon(icon, null, tint = MjMediaOverlay.content, modifier = Modifier.size(14.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = MjMediaOverlay.content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
