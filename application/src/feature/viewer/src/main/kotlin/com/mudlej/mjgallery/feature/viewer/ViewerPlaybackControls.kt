package com.mudlej.mjgallery.feature.viewer

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Forward5
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Replay5
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjPlayPauseButton
import com.mudlej.mjgallery.design.MjSeekBar
import com.mudlej.mjgallery.design.MjSeekScrimTrackInactiveAlpha
import com.mudlej.mjgallery.design.MjSizes
import com.mudlej.mjgallery.design.MjTooltip

internal data class ViewerPlaybackControlsState(
    val key: Any?,
    val playing: Boolean = false,
    val ended: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val failed: Boolean = false,
    val initialPlay: Boolean = false,
)

internal fun ViewerPlaybackControlsState.showsCenteredTarget(visible: Boolean): Boolean =
    initialPlay || failed && !visible

@Composable
internal fun ViewerPlaybackControls(
    state: ViewerPlaybackControlsState,
    visible: Boolean,
    insets: WindowInsets,
    onTogglePlayback: () -> Unit,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
    seekStepSeconds: Int = 5,
    trailingControl: @Composable () -> Unit,
) {
    var scrub by remember(state.key, visible) { mutableStateOf<Long?>(null) }
    val seekable = state.durationMs > 0 && !state.failed
    Box(modifier) {
        when {
            visible && !state.initialPlay -> CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(CONTROLS_SCRIM)
                        .windowInsetsPadding(insets.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                        .padding(start = 16.dp, end = 16.dp, top = SCRIM_FADE, bottom = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val seekLabel = stringResource(R.string.viewer_seek)
                    val elapsed = DateUtils.formatElapsedTime((scrub ?: state.positionMs) / 1000)
                    val duration = DateUtils.formatElapsedTime(state.durationMs / 1000)
                    val time = stringResource(R.string.viewer_playback_time, elapsed, duration)
                    val timeStyle = MaterialTheme.typography.labelLarge.copy(
                        fontFeatureSettings = "tnum", textDirection = TextDirection.Ltr)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(elapsed, color = Color.White, style = timeStyle)
                        MjSeekBar(
                            positionMs = scrub ?: state.positionMs,
                            durationMs = state.durationMs,
                            onScrub = { scrub = it },
                            onScrubFinished = { scrub?.let(onSeek); scrub = null },
                            modifier = Modifier.weight(1f).semantics { contentDescription = seekLabel; stateDescription = time },
                            playing = state.playing && !state.ended,
                            enabled = seekable,
                            inactive = Color.White.copy(alpha = MjSeekScrimTrackInactiveAlpha),
                        )
                        Text(duration, color = Color.White, style = timeStyle)
                    }
                    if (state.failed) PlaybackFailure()
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Spacer(Modifier.weight(1f))
                        ViewerControlButton(seekIcon(seekStepSeconds, forward = false),
                            pluralStringResource(R.plurals.viewer_rewind, seekStepSeconds, seekStepSeconds),
                            enabled = seekable) { onSeek(seekTarget(state.positionMs, seekStepSeconds, forward = false)) }
                        PlaybackToggle(state, PLAY_SIZE, onTogglePlayback)
                        ViewerControlButton(seekIcon(seekStepSeconds, forward = true),
                            pluralStringResource(R.plurals.viewer_forward, seekStepSeconds, seekStepSeconds),
                            enabled = seekable) { onSeek(seekTarget(state.positionMs, seekStepSeconds, forward = true)) }
                        Box(Modifier.weight(1f).heightIn(min = MjSizes.minimumTouchTarget),
                            contentAlignment = Alignment.CenterEnd) {
                            trailingControl()
                        }
                    }
                }
            }
            state.showsCenteredTarget(visible) -> Column(
                Modifier.align(Alignment.Center).windowInsetsPadding(insets).padding(horizontal = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (state.failed) PlaybackFailure()
                PlaybackToggle(state, INITIAL_PLAY_SIZE, onTogglePlayback)
            }
        }
    }
}

internal fun seekTarget(positionMs: Long, seconds: Int, forward: Boolean): Long =
    positionMs + (if (forward) seconds else -seconds) * 1_000L

internal fun seekIcon(seconds: Int, forward: Boolean): ImageVector = when (seconds) {
    5 -> if (forward) Icons.Rounded.Forward5 else Icons.Rounded.Replay5
    10 -> if (forward) Icons.Rounded.Forward10 else Icons.Rounded.Replay10
    else -> if (forward) Icons.Rounded.FastForward else Icons.Rounded.FastRewind
}

@Composable
private fun PlaybackToggle(state: ViewerPlaybackControlsState, size: Dp, onClick: () -> Unit) {
    val playing = state.playing && !state.ended
    MjPlayPauseButton(
        playing = playing,
        onClick = onClick,
        contentDescription = stringResource(when {
            state.ended -> R.string.viewer_replay
            state.playing -> R.string.viewer_pause
            else -> R.string.viewer_play
        }),
        size = size,
        icon = when {
            state.ended -> Icons.Rounded.Replay
            state.playing -> Icons.Rounded.Pause
            else -> Icons.Rounded.PlayArrow
        },
    )
}

@Composable
private fun PlaybackFailure() {
    Text(stringResource(R.string.viewer_load_failed), color = Color.White, textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 16.dp))
}

@Composable
internal fun ViewerControlButton(icon: ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    MjTooltip(label) {
        FilledTonalIconButton(onClick = onClick, shapes = IconButtonDefaults.shapes(), enabled = enabled,
            colors = IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = CONTROL_CONTAINER, contentColor = Color.White,
                disabledContainerColor = CONTROL_CONTAINER.copy(alpha = 0.08f),
                disabledContentColor = Color.White.copy(alpha = 0.38f))) {
            Icon(icon, label)
        }
    }
}

@Composable
internal fun ViewerControlLabel(text: String) {
    Text(text, color = Color.White, style = MaterialTheme.typography.labelMediumEmphasized, maxLines = 1,
        modifier = Modifier.background(CONTROL_CONTAINER, CircleShape).padding(horizontal = 10.dp, vertical = 4.dp))
}

private val PLAY_SIZE = 64.dp
private val INITIAL_PLAY_SIZE = 88.dp
private val SCRIM_FADE = 40.dp
private val CONTROL_CONTAINER = Color.White.copy(alpha = 0.16f)
private val CONTROLS_SCRIM = Brush.verticalGradient(
    0f to Color.Transparent,
    0.3f to Color.Black.copy(alpha = 0.6f),
    1f to Color.Black.copy(alpha = 0.88f),
)
