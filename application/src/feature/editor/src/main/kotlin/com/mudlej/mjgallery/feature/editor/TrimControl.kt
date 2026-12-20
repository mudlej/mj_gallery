package com.mudlej.mjgallery.feature.editor

import android.graphics.Bitmap
import com.mudlej.mjgallery.media.edit.FrameTimeline
import com.mudlej.mjgallery.media.edit.TrimPreview
import com.mudlej.mjgallery.media.edit.stripTimesUs
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

interface TrimActions {
    fun togglePlay()
    fun scrub(ms: Long)
    fun setStart(ms: Long)
    fun setEnd(ms: Long)
    fun stepStart(frames: Int)
    fun stepEnd(frames: Int)
    fun startAtPlayhead()
    fun endAtPlayhead()
    fun commitTrim()
    fun loadThumbnails(count: Int, heightPx: Int)
}

data class TrimSpan(val startMs: Long, val endMs: Long) {
    val lengthMs: Long get() = endMs - startMs
}

internal class TrimControl(
    private val scope: CoroutineScope,
    private val preview: () -> TrimPreview?,
    private val frames: () -> FrameTimeline?,
    private val minimumMs: () -> Long,
    private val span: () -> TrimSpan?,
    private val locked: () -> Boolean,
    private val live: (TrimSpan) -> Unit,
    private val commit: () -> Unit,
    private val minimumSteps: Int = 0,
    private val limits: () -> TrimSpan? = { null },
) : TrimActions {
    private val mutableThumbnails = MutableStateFlow<List<Bitmap>?>(null)
    val thumbnails: StateFlow<List<Bitmap>?> = mutableThumbnails.asStateFlow()
    private var thumbnailLoad: Job? = null

    override fun loadThumbnails(count: Int, heightPx: Int) {
        val current = preview() ?: return
        if (thumbnailLoad != null || count <= 0 || heightPx <= 0) return
        thumbnailLoad = scope.launch {
            try {
                mutableThumbnails.value = current.thumbnails(stripTimesUs(current.durationMs, count), heightPx)
            } catch (cancelled: CancellationException) {
                thumbnailLoad = null
                throw cancelled
            } catch (_: RuntimeException) {
                mutableThumbnails.value = emptyList()
            } catch (_: OutOfMemoryError) {
                mutableThumbnails.value = emptyList()
            }
        }
    }

    override fun togglePlay() {
        val current = preview() ?: return
        if (current.playback.value.playing) current.pause() else current.play()
    }

    override fun scrub(ms: Long) {
        val timeline = frames() ?: return
        preview()?.seekTo(ms.coerceIn(0, timeline.durationMs))
    }

    override fun setStart(ms: Long) = moveStart(ms)

    override fun setEnd(ms: Long) = moveEnd(ms)

    override fun stepStart(frames: Int) {
        val timeline = frames() ?: return
        val current = span() ?: return
        moveStart(timeline.stepStart(current.startMs, frames))
    }

    override fun stepEnd(frames: Int) {
        val timeline = frames() ?: return
        val current = span() ?: return
        moveEnd(timeline.stepEnd(current.endMs, frames))
    }

    override fun startAtPlayhead() {
        val current = preview() ?: return
        if (locked()) return
        current.pause()
        moveStart(current.playback.value.positionMs)
        commit()
    }

    override fun endAtPlayhead() {
        val current = preview() ?: return
        if (locked()) return
        current.pause()
        moveEnd(current.playback.value.positionMs)
        commit()
    }

    override fun commitTrim() = commit()

    private fun moveStart(ms: Long) {
        val timeline = frames() ?: return
        val current = span() ?: return
        if (locked()) return
        val latest = if (minimumSteps > 0) timeline.stepStart(current.endMs, -minimumSteps) else current.endMs - minimumMs()
        val lowest = limits()?.startMs ?: 0L
        val start = ms.coerceIn(lowest, latest.coerceAtLeast(lowest))
        if (start == current.startMs) return
        live(current.copy(startMs = start))
        preview()?.seekTo(timeline.startPreview(start))
    }

    private fun moveEnd(ms: Long) {
        val timeline = frames() ?: return
        val current = span() ?: return
        if (locked()) return
        val duration = limits()?.endMs ?: timeline.durationMs
        val earliest = if (minimumSteps > 0) timeline.stepEnd(current.startMs, minimumSteps) else current.startMs + minimumMs()
        val end = ms.coerceIn(earliest.coerceAtMost(duration), duration)
        if (end == current.endMs) return
        live(current.copy(endMs = end))
        preview()?.seekTo(timeline.endPreview(current.startMs, end))
    }
}
