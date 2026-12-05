@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.mudlej.mjgallery.media

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.SURFACE_TYPE_SURFACE_VIEW
import coil3.request.ImageRequest
import me.saket.telephoto.zoomable.ZoomSpec
import me.saket.telephoto.zoomable.coil3.ZoomableAsyncImage
import me.saket.telephoto.zoomable.rememberZoomableImageState
import me.saket.telephoto.zoomable.rememberZoomableState

data class OutsideMediaLabels(
    val image: String,
    val video: String,
    val play: String,
    val pause: String,
    val failed: String,
)

@Composable
fun OutsideMedia(
    uri: Uri,
    mimeType: String?,
    labels: OutsideMediaLabels,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (mimeType?.startsWith("video/") == true) {
        OutsideVideo(uri, labels, onTap, modifier)
    } else {
        val context = LocalContext.current
        ZoomableAsyncImage(
            model = ImageRequest.Builder(context).data(uri).build(),
            contentDescription = labels.image,
            state = rememberZoomableImageState(rememberZoomableState(ZoomSpec(maxZoomFactor = 8f))),
            contentScale = ContentScale.Fit,
            modifier = modifier.fillMaxSize().background(Color.Black).testTag("outside-image"),
            onClick = { onTap() },
        )
    }
}

@Composable
private fun OutsideVideo(
    uri: Uri,
    labels: OutsideMediaLabels,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val player = remember(uri) {
        ExoPlayer.Builder(context.applicationContext).build().apply {
            setMediaItem(MediaItem.fromUri(uri))
            repeatMode = Player.REPEAT_MODE_OFF
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(player) {
        onDispose { player.release() }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { player.pause() }
    var playing by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                failed = true
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    Box(
        modifier.fillMaxSize().background(Color.Black)
            .semantics { contentDescription = labels.video }
            .clickable(interactionSource = null, indication = null) { onTap() },
        contentAlignment = Alignment.Center,
    ) {
        ContentFrame(
            player,
            modifier = Modifier.fillMaxSize(),
            surfaceType = SURFACE_TYPE_SURFACE_VIEW,
            contentScale = ContentScale.Fit,
        )
        if (failed) {
            Text(labels.failed, color = Color.White)
        } else {
            FilledTonalIconButton(
                onClick = {
                    if (player.isPlaying) {
                        player.pause()
                    } else {
                        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                        player.play()
                    }
                },
                modifier = Modifier.size(64.dp).testTag("outside-play"),
            ) {
                Icon(
                    if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (playing) labels.pause else labels.play,
                )
            }
        }
    }
}
