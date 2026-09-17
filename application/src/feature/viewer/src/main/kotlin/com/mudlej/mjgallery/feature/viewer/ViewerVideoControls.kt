package com.mudlej.mjgallery.feature.viewer

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Forward5
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Replay5
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.DpSize
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.mudlej.mjgallery.media.ViewerVideo
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

@Composable
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
internal fun ViewerVideoControls(
    video: ViewerVideo,
    visible: Boolean,
    onShowControls: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by video.state.collectAsStateWithLifecycle()
    var scrub by remember(state.key, visible) { mutableStateOf<Long?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(state.key, state.playing, visible, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (visible) video.sample()
            if (visible && state.playing) while (isActive) {
                video.sample()
                delay(100)
            }
        }
    }
    val seekLabel = stringResource(R.string.viewer_seek)
    val elapsed = DateUtils.formatElapsedTime((scrub ?: state.positionMs) / 1000)
    val duration = DateUtils.formatElapsedTime(state.durationMs / 1000)
    val time = stringResource(R.string.viewer_playback_time, elapsed, duration)
    val timeStyle = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum", textDirection = TextDirection.Ltr)
    val seekable = state.durationMs > 0 && !state.failed
    val buttons = IconButtonDefaults.iconButtonColors(
        contentColor = Color.White, disabledContentColor = Color.White.copy(alpha = 0.38f))
    val sliderColors = SliderDefaults.colors(
        thumbColor = Color.White, activeTrackColor = Color.White,
        inactiveTrackColor = Color.White.copy(alpha = 0.32f))
    val sliderInteraction = remember { MutableInteractionSource() }
    val showControls = visible && state.playbackRequested
    Box(modifier) {
        if (visible || !state.playbackRequested) Column(
            Modifier.align(if (showControls) Alignment.BottomCenter else Alignment.Center).fillMaxWidth()
                .background(if (showControls) Color.Black.copy(alpha = 0.85f) else Color.Transparent)
                .padding(horizontal = 16.dp).padding(bottom = if (showControls) 4.dp else 0.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (showControls) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(elapsed, color = Color.White, style = timeStyle)
                    Slider(
                        value = (scrub ?: state.positionMs).coerceIn(0, state.durationMs.coerceAtLeast(1)).toFloat(),
                        onValueChange = { scrub = it.toLong() },
                        onValueChangeFinished = { scrub?.let(video::seek); scrub = null },
                        valueRange = 0f..state.durationMs.coerceAtLeast(1).toFloat(),
                        enabled = seekable,
                        colors = sliderColors,
                        interactionSource = sliderInteraction,
                        thumb = { SliderDefaults.Thumb(sliderInteraction, colors = sliderColors,
                            enabled = seekable, thumbSize = DpSize(12.dp, 12.dp)) },
                        track = { SliderDefaults.Track(it, Modifier.height(4.dp), colors = sliderColors,
                            enabled = seekable, thumbTrackGapSize = 0.dp, drawStopIndicator = null) },
                        modifier = Modifier.weight(1f).semantics { contentDescription = seekLabel; stateDescription = time },
                    )
                    Text(duration, color = Color.White, style = timeStyle)
                }
                if (state.failed) Text(stringResource(R.string.viewer_load_failed), color = Color.White,
                    modifier = Modifier.padding(bottom = 16.dp))
            }
            Box(Modifier.fillMaxWidth()) {
                Row(Modifier.align(Alignment.Center).padding(horizontal = if (showControls) 48.dp else 0.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (showControls) IconButton(onClick = { video.seek(state.positionMs - 5_000) },
                        enabled = seekable, colors = buttons, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Default.Replay5, stringResource(R.string.viewer_rewind), Modifier.size(24.dp))
                    }
                    FilledIconButton(onClick = { video.togglePlayback(); onShowControls() },
                        modifier = Modifier.size(if (showControls) 56.dp else 72.dp),
                        colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color.White, contentColor = Color.Black)) {
                        Icon(when { state.ended -> Icons.Default.Replay; state.playing -> Icons.Default.Pause; else -> Icons.Default.PlayArrow },
                            stringResource(when { state.ended -> R.string.viewer_replay; state.playing -> R.string.viewer_pause; else -> R.string.viewer_play }),
                            Modifier.size(if (showControls) 32.dp else 40.dp))
                    }
                    if (showControls) IconButton(onClick = { video.seek(state.positionMs + 5_000) },
                        enabled = seekable, colors = buttons, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Default.Forward5, stringResource(R.string.viewer_forward), Modifier.size(24.dp))
                    }
                }
                if (showControls) IconButton(onClick = video::toggleMute, colors = buttons,
                    modifier = Modifier.align(Alignment.CenterEnd).size(48.dp)) {
                    Icon(if (state.muted) Icons.Default.VolumeOff else Icons.Default.VolumeUp,
                        stringResource(if (state.muted) R.string.viewer_unmute else R.string.viewer_mute))
                }
            }
        }
    }
}
