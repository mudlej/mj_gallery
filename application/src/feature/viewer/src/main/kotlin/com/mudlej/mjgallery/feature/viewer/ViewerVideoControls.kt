package com.mudlej.mjgallery.feature.viewer

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.mudlej.mjgallery.media.VideoSessionEngine
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

@Composable
internal fun ViewerVideoControls(
    video: VideoSessionEngine,
    visible: Boolean,
    insets: WindowInsets,
    onShowControls: () -> Unit,
    modifier: Modifier = Modifier,
    seekStepSeconds: Int = 5,
    onToggleMute: () -> Unit = video::toggleMute,
) {
    val state by video.state.collectAsStateWithLifecycle()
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
    ViewerPlaybackControls(
        state = ViewerPlaybackControlsState(
            key = state.key,
            playing = state.playing,
            ended = state.ended,
            positionMs = state.positionMs,
            durationMs = state.durationMs,
            failed = state.failed,
            initialPlay = !state.playbackRequested,
        ),
        visible = visible,
        insets = insets,
        onTogglePlayback = { video.togglePlayback(); onShowControls() },
        onSeek = video::seek,
        modifier = modifier,
        seekStepSeconds = seekStepSeconds,
    ) {
        ViewerControlButton(
            if (state.muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
            stringResource(if (state.muted) R.string.viewer_unmute else R.string.viewer_mute),
            onClick = onToggleMute,
        )
    }
}
