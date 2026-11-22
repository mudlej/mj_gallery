package com.mudlej.mjgallery.media.edit

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.PlayerMessage
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

@OptIn(UnstableApi::class)
internal class VideoPreviewSession(
    context: Context,
    private val uri: Uri,
    override val source: VideoSource,
) : VideoEditSession {
    private val context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val players = MutableStateFlow<ExoPlayer?>(null)
    private val state = MutableStateFlow(VideoPlayback())
    override val playback: StateFlow<VideoPlayback> = state.asStateFlow()
    private val audio = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build()
    private var rangeStart = 0L
    private var rangeEnd = source.durationMs
    private var muted = false
    private var volume = VIDEO_FULL_VOLUME
    private var parked = 0L
    private var pinned: Long? = null
    private var message: PlayerMessage? = null
    private var closed = false
    var volumeProcessor: VolumeProcessor? = null
        private set

    private val ticker = object : Runnable {
        override fun run() {
            sample()
            if (players.value?.isPlaying == true) main.postDelayed(this, TICK_MS)
        }
    }

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = sample()

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            main.removeCallbacks(ticker)
            if (isPlaying) pinned = null
            if (isPlaying) main.postDelayed(ticker, TICK_MS)
        }
    }

    init {
        check(Looper.myLooper() == Looper.getMainLooper())
        create(0)
    }

    private fun create(position: Long) {
        val processor = VolumeProcessor(boost())
        val player = ExoPlayer.Builder(context, Renderers(context, processor)).build()
        player.setSeekParameters(SeekParameters.EXACT)
        player.setAudioAttributes(audio, true)
        player.repeatMode = Player.REPEAT_MODE_OFF
        player.volume = level()
        volumeProcessor = processor
        player.addListener(listener)
        player.setMediaItem(MediaItem.fromUri(uri), position)
        player.prepare()
        players.value = player
        arm(player)
        pinned = position
        state.value = VideoPlayback(positionMs = position)
    }

    private fun arm(player: ExoPlayer) {
        message?.cancel()
        message = if (rangeEnd < source.durationMs) {
            player.createMessage { _, _ -> atRangeEnd() }
                .setLooper(Looper.getMainLooper())
                .setPosition(rangeEnd)
                .setDeleteAfterDelivery(false)
                .send()
        } else null
    }

    private fun atRangeEnd() {
        val player = players.value ?: return
        if (closed || !player.playWhenReady) return
        player.pause()
        val last = lastRetained()
        if (player.currentPosition != last) player.seekTo(last)
        pinned = last
        state.value = state.value.copy(positionMs = last, playing = false)
    }

    private fun position(player: ExoPlayer): Long =
        pinned?.takeUnless { player.isPlaying } ?: player.currentPosition.coerceIn(0, source.durationMs)

    private fun lastRetained() = max(rangeStart, rangeEnd - ceil(source.frameDurationMs).toLong())

    private fun sample() {
        val player = players.value ?: return
        state.value = VideoPlayback(
            positionMs = position(player),
            playing = player.isPlaying,
            ready = player.playbackState == Player.STATE_READY,
        )
    }

    override fun setRange(startMs: Long, endMs: Long) = onMain {
        val end = endMs.coerceIn(1, source.durationMs)
        rangeStart = startMs.coerceIn(0, end - 1)
        rangeEnd = end
        players.value?.let(::arm)
    }

    override fun seekTo(positionMs: Long) = onMain {
        val player = players.value ?: return@onMain
        val position = positionMs.coerceIn(0, source.durationMs)
        player.seekTo(position)
        pinned = position
        state.value = state.value.copy(positionMs = position)
    }

    override fun play() = onMain {
        val player = players.value ?: return@onMain
        val position = player.currentPosition
        if (player.playbackState == Player.STATE_ENDED || position < rangeStart || position >= lastRetained()) {
            player.seekTo(rangeStart)
            pinned = rangeStart
            state.value = state.value.copy(positionMs = rangeStart)
        }
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        player.play()
    }

    override fun pause() = onMain {
        players.value?.pause()
        sample()
    }

    override fun setAudio(muted: Boolean, volume: Int) = onMain {
        this.muted = muted
        this.volume = volume.coerceIn(0, VIDEO_MAX_VOLUME)
        volumeProcessor?.gain = boost()
        players.value?.volume = level()
    }

    private fun boost() = volumeGain(max(volume, VIDEO_FULL_VOLUME))

    private fun level() = if (muted) 0f else volumeGain(min(volume, VIDEO_FULL_VOLUME))

    override suspend fun suspendForExport() = withContext(Dispatchers.Main.immediate) { park() }

    override fun resumeAfterExport() = onMain {
        if (players.value == null) create(parked)
    }

    override suspend fun thumbnails(count: Int, heightPx: Int): List<Bitmap> {
        if (count <= 0 || heightPx <= 0 || closed) return emptyList()
        return withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            val frames = ArrayList<Bitmap>(count)
            try {
                retriever.setDataSource(context, uri)
                val width = max(1, (heightPx.toDouble() * source.width / source.height).roundToInt())
                val durationUs = source.durationMs * 1000
                for (index in 0 until count) {
                    currentCoroutineContext().ensureActive()
                    val time = (durationUs * (2L * index + 1) / (2L * count)).coerceIn(0, max(0, durationUs - 1))
                    val frame = retriever.getScaledFrameAtTime(time, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, width, heightPx)
                        ?: retriever.getScaledFrameAtTime(time, MediaMetadataRetriever.OPTION_CLOSEST, width, heightPx)
                    frame?.let(frames::add)
                }
                frames
            } catch (failure: Throwable) {
                frames.forEach(Bitmap::recycle)
                if (failure is CancellationException || failure !is RuntimeException) throw failure
                emptyList()
            } finally {
                runCatching { retriever.release() }
            }
        }
    }

    @Composable
    override fun Frame(modifier: Modifier) {
        val player by players.collectAsState()
        val current = player
        if (current == null) {
            Box(modifier)
        } else {
            ContentFrame(current, modifier = modifier, surfaceType = SURFACE_TYPE_TEXTURE_VIEW, contentScale = ContentScale.FillBounds,
                keepContentOnReset = true)
        }
    }

    override fun close() = onMain {
        if (closed) return@onMain
        park()
        closed = true
    }

    private fun park() {
        val player = players.value ?: return
        main.removeCallbacks(ticker)
        player.pause()
        parked = position(player)
        message?.cancel()
        message = null
        player.removeListener(listener)
        players.value = null
        volumeProcessor = null
        player.release()
        state.value = VideoPlayback(positionMs = parked)
    }

    private inline fun onMain(crossinline block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            if (!closed) block()
        } else {
            main.post { if (!closed) block() }
        }
    }

    private class Renderers(context: Context, private val processor: VolumeProcessor) : DefaultRenderersFactory(context) {
        override fun buildAudioSink(context: Context, enableFloatOutput: Boolean,
            enableAudioOutputPlaybackParams: Boolean): AudioSink =
            DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
                .setAudioProcessors(arrayOf(processor))
                .build()
    }

    private companion object {
        const val TICK_MS = 150L
    }
}
