package com.mudlej.mjgallery.feature.viewer

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mudlej.mjgallery.media.AnimatedMediaEngine

@Composable
internal fun ViewerGifControls(
    gif: AnimatedMediaEngine,
    visible: Boolean,
    modifier: Modifier = Modifier,
    webp: Boolean = false,
) {
    val state by gif.state.collectAsStateWithLifecycle()
    ViewerPlaybackControls(
        state = ViewerPlaybackControlsState(
            key = state.key,
            playing = state.playing,
            ended = state.ended,
            positionMs = state.positionMs,
            durationMs = state.durationMs,
            failed = state.failure != null,
        ),
        visible = visible,
        onTogglePlayback = gif::togglePlayback,
        onSeek = gif::seek,
        modifier = modifier,
    ) {
        Text(
            text = stringResource(if (webp) R.string.viewer_webp_label else R.string.viewer_gif_label),
            color = Color.White,
            style = MaterialTheme.typography.labelLarge,
        )
    }
}
