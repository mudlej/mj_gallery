package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import android.os.Looper
import android.os.SystemClock
import java.io.Closeable
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.android.awaitFrame
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal fun interface AnimatedPictures {
    fun picture(index: Int): IntArray?
}

@OptIn(ExperimentalCoroutinesApi::class)
internal class AnimatedPreviewSession(
    private val width: Int,
    private val height: Int,
    private val pictures: AnimatedPictures,
    private val strip: () -> AnimatedPictures,
    override val frames: ListedFrames,
    override val source: AnimatedSource,
    private val file: Closeable,
) : AnimatedEditSession {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val worker: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1)
    private val playhead = AnimatedPlayhead(AnimatedClock(frames), SystemClock::elapsedRealtime)
    private val state = MutableStateFlow(PreviewPlayback())
    override val playback: StateFlow<PreviewPlayback> = state.asStateFlow()
    private val shown = MutableStateFlow<AnimatedFrame?>(null)
    override val frame: StateFlow<AnimatedFrame?> = shown.asStateFlow()
    private val wanted = MutableStateFlow(0)
    private val buffers = arrayOfNulls<Bitmap>(3)
    private var turn = 0
    private var ticking: Job? = null
    @Volatile private var closed = false

    init {
        scope.launch(worker) { wanted.collect(::render) }
        publish()
    }

    private suspend fun render(index: Int) {
        if (closed) return
        val pixels = pictures.picture(index) ?: return
        val bitmap = buffers[turn] ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { buffers[turn] = it }
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
        turn = (turn + 1) % buffers.size
        currentCoroutineContext().ensureActive()
        shown.value = AnimatedFrame(bitmap, index)
        withContext(Dispatchers.Main) {
            state.value = state.value.copy(ready = true)
            withTimeoutOrNull(FRAME_WAIT_MS) { awaitFrame() }
        }
    }

    private fun publish() {
        state.value = PreviewPlayback(playhead.positionMs, playhead.playing, state.value.ready)
        wanted.value = playhead.frame
    }

    override fun setRange(startMs: Long, endMs: Long) = onMain { playhead.setRange(startMs, endMs) }

    override fun seekTo(positionMs: Long) = onMain {
        playhead.seek(positionMs)
        publish()
    }

    override fun play() = onMain {
        if (playhead.playing) return@onMain
        playhead.play()
        publish()
        ticking?.cancel()
        ticking = scope.launch {
            while (true) {
                val wait = playhead.tick()
                publish()
                delay(wait ?: break)
            }
        }
    }

    override fun pause() = onMain {
        ticking?.cancel()
        ticking = null
        playhead.pause()
        publish()
    }

    override suspend fun thumbnails(timesUs: List<Long>, heightPx: Int): List<Bitmap> {
        if (timesUs.isEmpty() || heightPx <= 0 || closed) return emptyList()
        return withContext(Dispatchers.Default) {
            val clock = AnimatedClock(frames)
            val strip = strip()
            val thumbWidth = max(1, (heightPx.toDouble() * width / height).roundToInt())
            val full = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val made = ArrayList<Bitmap>(timesUs.size)
            try {
                for (time in timesUs) {
                    currentCoroutineContext().ensureActive()
                    val pixels = strip.picture(clock.frameAt(time / 1000)) ?: break
                    full.setPixels(pixels, 0, width, 0, 0, width, height)
                    made += Bitmap.createScaledBitmap(full, thumbWidth, heightPx, true)
                }
                made
            } catch (failure: Throwable) {
                made.forEach(Bitmap::recycle)
                if (failure is CancellationException || failure !is RuntimeException) throw failure
                emptyList()
            } finally {
                full.recycle()
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        scope.cancel()
        shown.value = null
        CoroutineScope(worker).launch { runCatching { file.close() } }
    }

    private inline fun onMain(crossinline block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            if (!closed) block()
        } else {
            scope.launch { if (!closed) block() }
        }
    }

    private companion object {
        const val FRAME_WAIT_MS = 50L
    }
}
