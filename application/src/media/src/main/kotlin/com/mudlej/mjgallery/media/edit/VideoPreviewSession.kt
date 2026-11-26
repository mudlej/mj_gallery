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
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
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
    private val hdr: Boolean = false,
) : VideoEditSession {
    private val context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val players = MutableStateFlow<ExoPlayer?>(null)
    private val state = MutableStateFlow(PreviewPlayback())
    override val playback: StateFlow<PreviewPlayback> = state.asStateFlow()
    private val audio = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build()
    private var parts = listOf(VideoRange(0, source.durationMs))
    private val rangeStart get() = parts.first().startMs
    private val rangeEnd get() = parts.last().endMs
    private var muted = false
    private var volume = VIDEO_FULL_VOLUME
    private var speed = VideoSpeed.NORMAL
    private val tones = VideoPreviewTone()
    private var parked = 0L
    private var pinned: Long? = null
    private var messages: List<PlayerMessage> = emptyList()
    private var closed = false
    @Volatile private var shownUs = C.TIME_UNSET
    private val frameTimes = VideoFrameMetadataListener { presentationTimeUs, _, _, _ -> shownUs = presentationTimeUs }
    var volumeProcessor: VolumeProcessor? = null
        private set

    internal var audioChain: PreviewAudioChain? = null
        private set

    private val ticker = object : Runnable {
        override fun run() {
            sample()
            if (players.value?.isPlaying == true) main.postDelayed(this, tickMs())
        }
    }

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = sample()

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            main.removeCallbacks(ticker)
            if (isPlaying) pinned = null
            if (isPlaying) main.postDelayed(ticker, tickMs())
        }
    }

    private fun tickMs() = (TICK_MS / speed.factor).roundToLong().coerceIn(MIN_TICK_MS, TICK_MS)

    init {
        check(Looper.myLooper() == Looper.getMainLooper())
        create(0)
    }

    private fun create(position: Long) {
        val processor = VolumeProcessor(boost())
        val chain = PreviewAudioChain(processor)
        val player = ExoPlayer.Builder(context, tones.renderers(context, Renderers(context, chain), hdr)).build()
        player.setSeekParameters(SeekParameters.EXACT)
        player.setAudioAttributes(audio, true)
        player.repeatMode = Player.REPEAT_MODE_OFF
        player.volume = level()
        player.setPlaybackSpeed(speed.factor.toFloat())
        volumeProcessor = processor
        audioChain = chain
        player.addListener(listener)
        shownUs = C.TIME_UNSET
        player.setVideoFrameMetadataListener(frameTimes)
        tones.attach(player)
        player.setMediaItem(MediaItem.fromUri(uri), position)
        player.prepare()
        players.value = player
        arm(player)
        pinned = position
        state.value = PreviewPlayback(positionMs = position)
    }

    private fun arm(player: ExoPlayer) {
        messages.forEach(PlayerMessage::cancel)
        messages = parts.mapIndexedNotNull { index, part ->
            val next = parts.getOrNull(index + 1)
            if (next == null && part.endMs >= source.durationMs) return@mapIndexedNotNull null
            player.createMessage { _, _ -> if (next == null) atRangeEnd() else atPartEnd(next) }
                .setLooper(Looper.getMainLooper())
                .setPosition(part.endMs)
                .setDeleteAfterDelivery(false)
                .send()
        }
    }

    private fun atPartEnd(next: VideoRange) {
        val player = players.value ?: return
        if (closed || !player.playWhenReady) return
        player.seekTo(next.startMs)
        sample()
    }

    private fun atRangeEnd() {
        val player = players.value ?: return
        if (closed || !player.playWhenReady) return
        player.pause()
        stoppedPastEndMs = player.currentPosition - rangeEnd
        val last = lastRetained()
        if (player.currentPosition != last) player.seekTo(last)
        pinned = last
        state.value = state.value.copy(positionMs = last, playing = false)
    }

    private fun position(player: ExoPlayer): Long {
        pinned?.takeUnless { player.isPlaying }?.let { return it }
        val position = player.currentPosition.coerceIn(0, source.durationMs)
        if (!player.isPlaying || parts.any { position in it.startMs until it.endMs }) return position
        return parts.firstOrNull { it.startMs > position }?.startMs ?: position
    }

    internal val playerPositionMs: Long? get() = players.value?.currentPosition

    internal var stoppedPastEndMs: Long? = null
        private set

    private fun lastRetained() = max(parts.last().startMs, rangeEnd - ceil(source.frameDurationMs).toLong())

    private fun sample() {
        val player = players.value ?: return
        state.value = PreviewPlayback(
            positionMs = position(player),
            playing = player.isPlaying,
            ready = player.playbackState == Player.STATE_READY,
        )
    }

    override fun setParts(parts: List<VideoRange>) = onMain {
        val kept = keptRanges(parts.mapNotNull { part ->
            val end = part.endMs.coerceIn(1, source.durationMs)
            VideoRange(part.startMs.coerceIn(0, end - 1), end)
        })
        if (kept.isEmpty()) return@onMain
        this.parts = kept
        players.value?.let(::arm)
    }

    override fun seekTo(positionMs: Long) = onMain {
        val player = players.value ?: return@onMain
        val position = positionMs.coerceIn(0, source.durationMs)
        if (position != player.currentPosition) shownUs = C.TIME_UNSET
        player.seekTo(position)
        pinned = position
        state.value = state.value.copy(positionMs = position)
    }

    override fun play() = onMain {
        val player = players.value ?: return@onMain
        val position = player.currentPosition
        val inside = parts.any { position >= it.startMs && position < it.endMs }
        val from = when {
            player.playbackState == Player.STATE_ENDED || position < rangeStart || position >= lastRetained() -> rangeStart
            !inside -> parts.first { it.startMs > position }.startMs
            else -> null
        }
        if (from != null) {
            if (from != position) shownUs = C.TIME_UNSET
            player.seekTo(from)
            pinned = from
            state.value = state.value.copy(positionMs = from)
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

    override fun setSpeed(speed: VideoSpeed) = onMain {
        if (this.speed == speed) return@onMain
        this.speed = speed
        players.value?.setPlaybackSpeed(speed.factor.toFloat())
    }

    override fun setTone(tone: ToneColor) = onMain {
        val player = players.value
        when {
            !tones.set(tone) || player == null -> Unit
            !tones.drawn(player) -> {
                val playing = player.playWhenReady
                park()
                create(parked)
                if (playing) play()
            }
            else -> tones.update(player)
        }
    }

    internal val previewPlayer: ExoPlayer? get() = players.value

    private fun boost() = volumeGain(max(volume, VIDEO_FULL_VOLUME))

    private fun level() = if (muted) 0f else volumeGain(min(volume, VIDEO_FULL_VOLUME))

    override suspend fun shownFrameUs(): Long? {
        repeat(SHOWN_WAIT_STEPS) {
            if (closed) return null
            shownUs.takeIf { it != C.TIME_UNSET && players.value != null }?.let { return it }
            delay(SHOWN_WAIT_MS)
        }
        return null
    }

    override suspend fun suspendForExport() = withContext(Dispatchers.Main.immediate) { park() }

    override fun resumeAfterExport() = onMain {
        if (players.value == null) create(parked)
    }

    override suspend fun thumbnails(timesUs: List<Long>, heightPx: Int): List<Bitmap> {
        if (timesUs.isEmpty() || heightPx <= 0 || closed) return emptyList()
        return withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            val frames = ArrayList<Bitmap>(timesUs.size)
            try {
                retriever.setDataSource(context, uri)
                val width = max(1, (heightPx.toDouble() * source.width / source.height).roundToInt())
                val durationUs = source.durationMs * 1000
                for (requested in timesUs) {
                    currentCoroutineContext().ensureActive()
                    val time = requested.coerceIn(0, max(0, durationUs - 1))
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
        messages.forEach(PlayerMessage::cancel)
        messages = emptyList()
        player.removeListener(listener)
        player.clearVideoFrameMetadataListener(frameTimes)
        shownUs = C.TIME_UNSET
        players.value = null
        volumeProcessor = null
        audioChain = null
        player.release()
        state.value = PreviewPlayback(positionMs = parked)
    }

    private inline fun onMain(crossinline block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            if (!closed) block()
        } else {
            main.post { if (!closed) block() }
        }
    }

    private class Renderers(context: Context, private val chain: PreviewAudioChain) : DefaultRenderersFactory(context) {
        override fun buildAudioSink(context: Context, enableFloatOutput: Boolean,
            enableAudioOutputPlaybackParams: Boolean): AudioSink =
            DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioOutputPlaybackParameters(false)
                .setAudioProcessorChain(chain)
                .build()
    }

    private companion object {
        const val TICK_MS = 150L
        const val MIN_TICK_MS = 40L
        const val SHOWN_WAIT_MS = 20L
        const val SHOWN_WAIT_STEPS = 150
    }
}
