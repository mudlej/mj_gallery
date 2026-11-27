package com.mudlej.mjgallery.feature.viewer

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mudlej.mjgallery.media.AnimatedMediaEngine

@Composable
internal fun ViewerGifControls(
    gif: AnimatedMediaEngine,
    visible: Boolean,
    insets: WindowInsets,
    modifier: Modifier = Modifier,
    webp: Boolean = false,
    seekStepSeconds: Int = 5,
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
            initialPlay = state.awaitingPlay,
        ),
        visible = visible,
        insets = insets,
        onTogglePlayback = gif::togglePlayback,
        onSeek = gif::seek,
        modifier = modifier,
        seekStepSeconds = seekStepSeconds,
    ) {
        ViewerControlLabel(stringResource(if (webp) R.string.viewer_webp_label else R.string.viewer_gif_label))
    }
}
