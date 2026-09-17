package com.mudlej.mjgallery.feature.viewer

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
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
    onShowControls: () -> Unit,
    modifier: Modifier = Modifier,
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
        onTogglePlayback = { video.togglePlayback(); onShowControls() },
        onSeek = video::seek,
        modifier = modifier,
    ) {
        IconButton(onClick = video::toggleMute,
            colors = IconButtonDefaults.iconButtonColors(
                contentColor = Color.White, disabledContentColor = Color.White.copy(alpha = 0.38f)),
            modifier = Modifier.size(48.dp)) {
            Icon(if (state.muted) Icons.Default.VolumeOff else Icons.Default.VolumeUp,
                stringResource(if (state.muted) R.string.viewer_unmute else R.string.viewer_mute))
        }
    }
}
