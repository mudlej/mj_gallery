package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import kotlin.math.max
import kotlinx.coroutines.flow.StateFlow

data class PreviewPlayback(val positionMs: Long = 0, val playing: Boolean = false, val ready: Boolean = false)

interface TrimPreview {
    val durationMs: Long
    val playback: StateFlow<PreviewPlayback>

    fun seekTo(positionMs: Long)

    fun play()

    fun pause()

    suspend fun thumbnails(timesUs: List<Long>, heightPx: Int): List<Bitmap>
}

fun stripTimesUs(durationMs: Long, count: Int): List<Long> {
    val durationUs = durationMs * 1000
    return List(count.coerceAtLeast(0)) { index -> (durationUs * (2L * index + 1) / (2L * count)).coerceIn(0, max(0, durationUs - 1)) }
}
