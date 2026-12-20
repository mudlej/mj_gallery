package com.mudlej.mjgallery.feature.memories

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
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
import com.mudlej.mjgallery.design.MjMediaOverlay
import com.mudlej.mjgallery.design.MjPlayPauseButton
import com.mudlej.mjgallery.design.MjTooltip

const val MEMORY_STORY_COUNTER_TEST_TAG = "memory-story-counter"

private val Disabled = MjMediaOverlay.content.copy(alpha = 0.38f)
private val StepContainer = MjMediaOverlay.content.copy(alpha = 0.16f)
internal const val MEMORY_STORY_TOP_SCRIM_ALPHA = 0.55f
private const val BOTTOM_SCRIM_ALPHA = 0.6f
private const val HEADER_REFLOW_FONT_SCALE = 1.3f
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
    menu: @Composable () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val insets = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)
        .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
    val scrim = MaterialTheme.colorScheme.scrim.copy(alpha = MEMORY_STORY_TOP_SCRIM_ALPHA)
    val fontScale = maxOf(LocalDensity.current.fontScale, LocalConfiguration.current.fontScale)
    val largeText = fontScale > HEADER_REFLOW_FONT_SCALE
    Column(modifier.fillMaxWidth().storyScrim(scrim, top = true).windowInsetsPadding(insets).padding(top = 8.dp)) {
        MemoryStoryProgress(
            ordinal = state.ordinal,
            count = state.count,
            running = state.advancing,
            visit = state.visit,
            description = labels.position,
            progress = if (state.unavailable) NoProgress else progress,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
        Spacer(Modifier.height(8.dp))
        if (largeText) {
            Column(Modifier.fillMaxWidth().padding(start = 12.dp)) {
                StoryHeaderTitle(labels, Modifier.fillMaxWidth().padding(end = 4.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    StoryCounter(labels.counter, Modifier.weight(1f))
                    StoryMuteButton(state, onToggleMute)
                    menu()
                    StoryIconButton(Icons.Rounded.Close, stringRes(R.string.memories_story_close), onClick = onClose)
                }
            }
        } else {
            Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                StoryHeaderTitle(labels, Modifier.weight(1f))
                StoryCounter(labels.counter, Modifier.padding(start = 12.dp))
                StoryMuteButton(state, onToggleMute)
                menu()
                StoryIconButton(Icons.Rounded.Close, stringRes(R.string.memories_story_close), onClick = onClose)
            }
        }
    }
}

@Composable
private fun StoryHeaderTitle(labels: MemoryStoryLabels, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(
            text = labels.milestone,
            style = MaterialTheme.typography.titleLargeEmphasized,
            color = MjMediaOverlay.content,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = labels.dateTime,
            style = MaterialTheme.typography.bodyMedium,
            color = MjMediaOverlay.content,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun StoryCounter(counter: String, modifier: Modifier = Modifier) {
    Text(
        text = counter,
        style = MaterialTheme.typography.labelLargeEmphasized.copy(fontFeatureSettings = "tnum"),
        color = MjMediaOverlay.content,
        maxLines = 1,
        modifier = modifier.padding(end = 4.dp).testTag(MEMORY_STORY_COUNTER_TEST_TAG),
    )
}

@Composable
private fun StoryMuteButton(state: MemoryStoryState, onToggleMute: () -> Unit) {
    if (state.kind == StoryMediaKind.VIDEO && !state.unavailable) {
        StoryIconButton(
            icon = if (state.muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
            label = stringRes(if (state.muted) R.string.memories_story_unmute else R.string.memories_story_mute),
            onClick = onToggleMute,
        )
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
    val scrim = MaterialTheme.colorScheme.scrim.copy(alpha = BOTTOM_SCRIM_ALPHA)
    Box(
        modifier.fillMaxWidth().storyScrim(scrim, top = false).windowInsetsPadding(insets).padding(bottom = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.widthIn(max = ControlsWidth).fillMaxWidth().padding(horizontal = 4.dp)) {
            StoryIconButton(
                Icons.Rounded.Share, stringRes(R.string.memories_story_share), onClick = onShare,
                enabled = actionable, modifier = Modifier.align(Alignment.CenterStart),
            )
            Row(
                modifier = Modifier.align(Alignment.Center),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StoryIconButton(
                    Icons.Rounded.SkipPrevious, stringRes(R.string.memories_story_previous), onClick = onPrevious,
                    enabled = present, iconSize = 28.dp, mirrored = rtl, container = StepContainer,
                )
                StoryPlayButton(state.playing, actionable, onTogglePlay)
                StoryIconButton(
                    Icons.Rounded.SkipNext, stringRes(R.string.memories_story_next), onClick = onNext,
                    enabled = present, iconSize = 28.dp, mirrored = rtl, container = StepContainer,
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
        MjTooltip(label) { MjPlayPauseButton(playing, onClick, label, enabled = enabled) }
    }
}

@Composable
internal fun StoryIconButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    iconSize: Dp = 24.dp,
    mirrored: Boolean = false,
    container: Color = Color.Transparent,
) {
    Box(modifier.storyControl(label, enabled, onClick)) {
        MjTooltip(label) {
            IconButton(
                onClick = onClick,
                shapes = IconButtonDefaults.shapes(),
                enabled = enabled,
                modifier = Modifier.size(48.dp),
                colors = IconButtonDefaults.iconButtonColors(
                    containerColor = container,
                    contentColor = MjMediaOverlay.content,
                    disabledContainerColor = container,
                    disabledContentColor = Disabled,
                ),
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
