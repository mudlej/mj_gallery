package com.mudlej.mjgallery.feature.memories

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjTooltip

const val MEMORY_STORY_COUNTER_TEST_TAG = "memory-story-counter"

private val Disabled = Color.White.copy(alpha = 0.38f)
private val PlayGlyph = Color(0xFF1C1B1F)
private val TopScrim = Color.Black.copy(alpha = 0.55f)
private val BottomScrim = Color.Black.copy(alpha = 0.6f)
private val ScrimFade = 48.dp
private val ControlsWidth = 560.dp
private val NoProgress: () -> Float = { 0f }

private fun Modifier.storyScrim(color: Color, top: Boolean): Modifier = drawBehind {
    val fade = ScrimFade.toPx()
    drawRect(color)
    val (from, to, edge) = if (top) Triple(color, Color.Transparent, size.height) else Triple(Color.Transparent, color, -fade)
    drawRect(Brush.verticalGradient(listOf(from, to), startY = edge, endY = edge + fade), Offset(0f, edge), Size(size.width, fade))
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun MemoryStoryHeader(
    state: MemoryStoryState,
    labels: MemoryStoryLabels,
    progress: () -> Float,
    onToggleMute: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val insets = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)
        .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
    Column(modifier.fillMaxWidth().storyScrim(TopScrim, top = true).windowInsetsPadding(insets).padding(top = 8.dp)) {
        MemoryStoryProgress(
            ordinal = state.ordinal,
            count = state.count,
            running = state.advancing,
            visit = state.visit,
            description = labels.position,
            progress = if (state.unavailable) NoProgress else progress,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = labels.milestone,
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = labels.dateTime,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = labels.counter,
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                color = Color.White,
                maxLines = 1,
                modifier = Modifier.padding(start = 12.dp, end = 4.dp).testTag(MEMORY_STORY_COUNTER_TEST_TAG),
            )
            if (state.kind == StoryMediaKind.VIDEO && !state.unavailable) {
                StoryIconButton(
                    icon = if (state.muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                    label = stringRes(if (state.muted) R.string.memories_story_unmute else R.string.memories_story_mute),
                    onClick = onToggleMute,
                )
            }
            StoryIconButton(Icons.Rounded.Close, stringRes(R.string.memories_story_close), onClick = onClose)
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun MemoryStoryControls(
    state: MemoryStoryState,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onTogglePlay: () -> Unit,
    onShare: () -> Unit,
    onOpenInViewer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val insets = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)
        .only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val present = state.item != null
    val actionable = present && !state.unavailable
    Box(
        modifier.fillMaxWidth().storyScrim(BottomScrim, top = false).windowInsetsPadding(insets).padding(bottom = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.widthIn(max = ControlsWidth).fillMaxWidth().padding(horizontal = 4.dp)) {
            StoryIconButton(
                Icons.Rounded.Share, stringRes(R.string.memories_story_share), onClick = onShare,
                enabled = actionable, modifier = Modifier.align(Alignment.CenterStart),
            )
            Row(
                modifier = Modifier.align(Alignment.Center),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StoryIconButton(
                    Icons.Rounded.SkipPrevious, stringRes(R.string.memories_story_previous), onClick = onPrevious,
                    enabled = present, iconSize = 28.dp, mirrored = rtl,
                )
                StoryPlayButton(state.playing, actionable, onTogglePlay)
                StoryIconButton(
                    Icons.Rounded.SkipNext, stringRes(R.string.memories_story_next), onClick = onNext,
                    enabled = present, iconSize = 28.dp, mirrored = rtl,
                )
            }
            StoryIconButton(
                Icons.AutoMirrored.Rounded.OpenInNew, stringRes(R.string.memories_story_open_in_viewer), onClick = onOpenInViewer,
                enabled = actionable, modifier = Modifier.align(Alignment.CenterEnd),
            )
        }
    }
}

@Composable
private fun StoryPlayButton(playing: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val label = stringRes(if (playing) R.string.memories_story_pause else R.string.memories_story_play)
    Box(Modifier.storyControl(label, enabled, onClick)) {
        MjTooltip(label) {
            Box(
                Modifier.size(56.dp).clip(CircleShape).background(if (enabled) Color.White else Disabled)
                    .clickable(
                        enabled = enabled,
                        role = Role.Button,
                        interactionSource = null,
                        indication = ripple(color = PlayGlyph),
                        onClick = onClick,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null, Modifier.size(28.dp), tint = PlayGlyph)
            }
        }
    }
}

@Composable
private fun StoryIconButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    iconSize: Dp = 24.dp,
    mirrored: Boolean = false,
) {
    Box(modifier.storyControl(label, enabled, onClick)) {
        MjTooltip(label) {
            IconButton(
                onClick = onClick,
                enabled = enabled,
                modifier = Modifier.size(48.dp),
                colors = IconButtonDefaults.iconButtonColors(contentColor = Color.White, disabledContentColor = Disabled),
            ) {
                Icon(icon, null, Modifier.size(iconSize).graphicsLayer { scaleX = if (mirrored) -1f else 1f })
            }
        }
    }
}

private fun Modifier.storyControl(label: String, enabled: Boolean, onClick: () -> Unit): Modifier = clearAndSetSemantics {
    contentDescription = label
    role = Role.Button
    if (enabled) onClick { onClick(); true } else disabled()
}

@Composable
private fun stringRes(id: Int): String = androidx.compose.ui.res.stringResource(id)
