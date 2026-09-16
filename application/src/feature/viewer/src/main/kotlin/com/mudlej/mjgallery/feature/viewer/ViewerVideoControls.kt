package com.mudlej.mjgallery.feature.viewer

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.mudlej.mjgallery.media.ViewerVideo
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

@Composable
internal fun ViewerVideoControls(video: ViewerVideo, modifier: Modifier = Modifier) {
    val state by video.state.collectAsStateWithLifecycle()
    var scrub by remember(state.key) { mutableStateOf<Long?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(state.playing, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (state.playing) while (isActive) {
                video.sample()
                delay(100)
            }
        }
    }
    val seekLabel = stringResource(R.string.viewer_seek)
    Column(modifier.background(Color.Black.copy(alpha = 0.85f)).padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(DateUtils.formatElapsedTime((scrub ?: state.positionMs) / 1000))
            Text(DateUtils.formatElapsedTime(state.durationMs / 1000))
        }
        Slider(
            value = (scrub ?: state.positionMs).coerceIn(0, state.durationMs.coerceAtLeast(1)).toFloat(),
            onValueChange = { scrub = it.toLong() },
            onValueChangeFinished = { scrub?.let(video::seek); scrub = null },
            valueRange = 0f..state.durationMs.coerceAtLeast(1).toFloat(),
            modifier = Modifier.semantics { contentDescription = seekLabel },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            IconButton(onClick = { video.seek(state.positionMs - 10_000) }) {
                Icon(Icons.Default.Replay10, stringResource(R.string.viewer_rewind))
            }
            IconButton(onClick = video::togglePlayback) {
                Icon(when { state.ended -> Icons.Default.Replay; state.playing -> Icons.Default.Pause; else -> Icons.Default.PlayArrow },
                    stringResource(when { state.ended -> R.string.viewer_replay; state.playing -> R.string.viewer_pause; else -> R.string.viewer_play }))
            }
            IconButton(onClick = { video.seek(state.positionMs + 10_000) }) {
                Icon(Icons.Default.Forward10, stringResource(R.string.viewer_forward))
            }
            IconButton(onClick = video::toggleMute) {
                Icon(if (state.muted) Icons.Default.VolumeOff else Icons.Default.VolumeUp,
                    stringResource(if (state.muted) R.string.viewer_unmute else R.string.viewer_mute))
            }
        }
        if (state.failed) Text(stringResource(R.string.viewer_load_failed))
    }
}
