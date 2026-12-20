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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.SURFACE_TYPE_SURFACE_VIEW
import coil3.ImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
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
    val imageFailed: String,
)

enum class OutsideVideoStart { TAP, AUTOPLAY_MUTED, AUTOPLAY_SOUND }

internal data class OutsideVideoStartState(
    val playWhenReady: Boolean,
    val muted: Boolean,
) {
    val handlesAudioFocus: Boolean get() = playWhenReady && !muted
}

internal fun OutsideVideoStart.startState(): OutsideVideoStartState = when (this) {
    OutsideVideoStart.TAP -> OutsideVideoStartState(playWhenReady = false, muted = false)
    OutsideVideoStart.AUTOPLAY_MUTED -> OutsideVideoStartState(playWhenReady = true, muted = true)
    OutsideVideoStart.AUTOPLAY_SOUND -> OutsideVideoStartState(playWhenReady = true, muted = false)
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface OutsideImageLoaderEntryPoint {
    fun imageLoader(): ImageLoader
}

@Composable
fun OutsideMedia(
    uri: Uri,
    mimeType: String?,
    labels: OutsideMediaLabels,
    videoStart: OutsideVideoStart,
    onTapLabel: String,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (mimeType?.startsWith("video/") == true) {
        OutsideVideo(uri, labels, videoStart, onTapLabel, onTap, modifier)
    } else {
        OutsideImage(uri, labels, onTapLabel, onTap, modifier)
    }
}

@Composable
private fun OutsideImage(
    uri: Uri,
    labels: OutsideMediaLabels,
    onTapLabel: String,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val loader = remember(context) {
        EntryPointAccessors.fromApplication(context.applicationContext, OutsideImageLoaderEntryPoint::class.java).imageLoader()
    }
    var failed by remember(uri) { mutableStateOf(false) }
    val request = remember(context, uri) {
        ImageRequest.Builder(context)
            .data(uri)
            .diskCachePolicy(CachePolicy.DISABLED)
            .listener(
                onError = { _, _ -> failed = true },
                onSuccess = { _, _ -> failed = false },
            )
            .build()
    }
    Box(
        modifier.fillMaxSize().background(Color.Black).testTag("outside-image").clearAndSetSemantics {
            contentDescription = if (failed) labels.imageFailed else labels.image
            role = Role.Image
            onClick(onTapLabel) { onTap(); true }
        },
        contentAlignment = Alignment.Center,
    ) {
        ZoomableAsyncImage(
            model = request,
            imageLoader = loader,
            contentDescription = null,
            state = rememberZoomableImageState(rememberZoomableState(ZoomSpec(maxZoomFactor = 8f))),
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
            onClick = { onTap() },
        )
        if (failed) Text(labels.imageFailed, color = Color.White)
    }
}

@Composable
private fun OutsideVideo(
    uri: Uri,
    labels: OutsideMediaLabels,
    videoStart: OutsideVideoStart,
    onTapLabel: String,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val start = remember(videoStart) { videoStart.startState() }
    val muted = start.muted
    val audio = remember {
        AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build()
    }
    val player = remember(uri, start, audio) {
        ExoPlayer.Builder(context.applicationContext).build().apply {
            setAudioAttributes(audio, false)
            setHandleAudioBecomingNoisy(true)
            setMediaItem(MediaItem.fromUri(uri))
            repeatMode = Player.REPEAT_MODE_OFF
            volume = if (muted) 0f else 1f
            prepare()
            if (start.playWhenReady) {
                setAudioAttributes(audio, start.handlesAudioFocus)
                playWhenReady = true
            }
        }
    }
    DisposableEffect(player) {
        onDispose { player.release() }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        player.pause()
        player.setAudioAttributes(audio, false)
    }
    var playing by remember(uri) { mutableStateOf(false) }
    var failed by remember(uri) { mutableStateOf(false) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                failed = true
                playing = false
            }
        }
        player.addListener(listener)
        playing = player.isPlaying
        onDispose { player.removeListener(listener) }
    }
    Box(
        modifier.fillMaxSize().background(Color.Black)
            .clickable(interactionSource = null, indication = null, onClickLabel = onTapLabel) { onTap() }
            .semantics { contentDescription = labels.video },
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
                        player.setAudioAttributes(audio, false)
                    } else {
                        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                        player.setAudioAttributes(audio, true)
                        player.volume = 1f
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
