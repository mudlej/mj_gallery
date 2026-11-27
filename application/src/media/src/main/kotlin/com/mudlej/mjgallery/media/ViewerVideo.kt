@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.mudlej.mjgallery.media

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.SURFACE_TYPE_SURFACE_VIEW
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaTile
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ViewerVideoState(
    val key: MediaKey? = null,
    val playing: Boolean = false,
    val firstFrame: Boolean = false,
    val ended: Boolean = false,
    val muted: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val failed: Boolean = false,
    val playbackRequested: Boolean = false,
    val playWhenReady: Boolean = false,
    val firstFrames: Int = 0,
)

@Singleton
internal class ViewerVideoFactory @Inject constructor(
    @ApplicationContext private val context: Context,
) : VideoSessionEngineFactory {
    private val positions = VideoPositions(DurableVideoPositions(
        { File(context.noBackupFilesDir, "viewer-video-positions") }, Dispatchers.IO.limitedParallelism(1).asExecutor()))
    override fun create(): VideoSessionEngine = ViewerVideo(context, positions)
}

internal class ViewerVideo(context: Context, private val positions: VideoPositions) : VideoSessionEngine {
    private val player = ExoPlayer.Builder(context.applicationContext).build()
    private val mutableState = MutableStateFlow(ViewerVideoState())
    override val state = mutableState.asStateFlow()
    private var selected: MediaTile? = null
    private var foreground = false
    private var closed = false
    private val audio = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build()
    private var listener: Player.Listener? = null
    private val callbacks = MediaCallbackFence()
    private val main = context.mainExecutor
    private var resume = VideoResumePolicy.UNTIL_EXIT

    init {
        player.setAudioAttributes(audio, false)
        player.setHandleAudioBecomingNoisy(true)
        player.repeatMode = Player.REPEAT_MODE_OFF
    }

    override fun setResumePolicy(policy: VideoResumePolicy) {
        resume = policy
        positions.choose(policy)
    }

    override fun select(source: MediaTile?) {
        if (closed || source == selected) return
        pause()
        callbacks.advance()
        listener?.let(player::removeListener)
        listener = null
        player.clearMediaItems()
        selected = source
        mutableState.value = ViewerVideoState(key = source?.key, muted = state.value.muted,
            positionMs = source?.let { positions.start(resume, it.key, it.durationMillis) } ?: 0,
            durationMs = source?.durationMillis ?: 0,
            firstFrames = state.value.firstFrames)
        if (source != null) {
            val identity = "${source.key}|${source.generationModified}|${source.size}"
            val generation = callbacks.generation
            val observer = object : Player.Listener {
                private fun current() = callbacks.accepts(generation) && player.currentMediaItem?.mediaId == identity
                override fun onEvents(player: Player, events: Player.Events) { if (current()) sample() }
                override fun onRenderedFirstFrame() {
                    if (current()) mutableState.value = state.value.copy(firstFrame = true, firstFrames = state.value.firstFrames + 1)
                }
                override fun onPlayerError(error: PlaybackException) {
                    if (current()) mutableState.value = state.value.copy(failed = true, playing = false)
                }
            }
            listener = observer
            player.addListener(observer)
            player.setMediaItem(MediaItem.Builder().setUri(source.viewerUri()).setMediaId(identity).build(), state.value.positionMs)
            player.prepare()
            if (resume == VideoResumePolicy.REMEMBER && !positions.durableReady) positions.whenDurableReady(main) {
                val stored = positions.start(resume, source.key, source.durationMillis)
                if (!closed && callbacks.accepts(generation) && stored > player.currentPosition) {
                    player.seekTo(stored)
                    sample()
                }
            }
        }
    }

    override fun setForeground(active: Boolean) {
        foreground = active
        if (!active) pause()
        else if (!closed && selected != null && player.playbackState == Player.STATE_IDLE) player.prepare()
    }

    override fun trimMemory() {
        if (!closed && !foreground) { pause(); player.stop() }
    }

    override fun togglePlayback() {
        if (closed || !foreground || selected == null) return
        if (player.isPlaying) pause() else {
            mutableState.value = state.value.copy(playbackRequested = true)
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
            if (state.value.failed) {
                mutableState.value = state.value.copy(failed = false)
                player.prepare()
            }
            player.setAudioAttributes(audio, !state.value.muted)
            player.play()
        }
    }

    override fun toggleMute() {
        if (closed) return
        val muted = !state.value.muted
        mutableState.value = state.value.copy(muted = muted)
        player.volume = if (muted) 0f else 1f
        player.setAudioAttributes(audio, !muted && player.playWhenReady && foreground)
    }

    override fun seek(position: Long) {
        if (closed) return
        val end = state.value.durationMs
        player.seekTo(if (end > 0) position.coerceIn(0, end) else position.coerceAtLeast(0))
        sample()
    }

    override fun sample() {
        if (closed) return
        mutableState.value = state.value.copy(
            playing = player.isPlaying,
            playWhenReady = player.playWhenReady,
            ended = player.playbackState == Player.STATE_ENDED,
            positionMs = player.currentPosition.coerceAtLeast(0),
            durationMs = player.duration.takeIf { it >= 0 } ?: state.value.durationMs,
        )
    }

    override fun pause() {
        if (closed) return
        player.pause()
        player.setAudioAttributes(audio, false)
        selected?.let {
            positions.record(resume, it.key,
                if (player.playbackState == Player.STATE_ENDED) 0 else player.currentPosition.coerceAtLeast(0))
        }
        sample()
    }

    @Composable
    override fun Surface(modifier: Modifier, shutter: @Composable () -> Unit) {
        ContentFrame(player, modifier = modifier, surfaceType = SURFACE_TYPE_SURFACE_VIEW,
            contentScale = ContentScale.Fit, shutter = shutter)
    }

    override fun close() {
        if (closed) return
        pause()
        closed = true
        callbacks.close()
        listener?.let(player::removeListener)
        listener = null
        player.release()
    }
}
