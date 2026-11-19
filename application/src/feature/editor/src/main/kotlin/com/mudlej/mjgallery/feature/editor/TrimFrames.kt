package com.mudlej.mjgallery.feature.editor

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

internal class TrimFrames(private val frameMs: Double, private val durationMs: Long) {
    val count: Long = firstDropped(durationMs)

    fun firstKept(startMs: Long): Long = ceil(startMs / frameMs - EPSILON).toLong()

    fun firstDropped(endMs: Long): Long = ceil(endMs / frameMs - EPSILON).toLong()

    fun startOf(frame: Long): Long = if (frame <= 0) 0 else floor(frame * frameMs).toLong().coerceAtMost(durationMs)

    fun endOf(frame: Long): Long = if (frame >= count) durationMs else max(0L, floor(frame * frameMs).toLong())

    fun stepStart(startMs: Long, frames: Int): Long = startOf(firstKept(startMs) + frames)

    fun stepEnd(endMs: Long, frames: Int): Long = endOf(firstDropped(endMs) + frames)

    fun startPreview(startMs: Long): Long = startMs

    fun endPreview(startMs: Long, endMs: Long): Long {
        val last = firstDropped(endMs) - 1
        if (last <= 0) return startMs
        return floor(last * frameMs - SEEK_MARGIN_MS).toLong().coerceIn(startMs, max(startMs, endMs - 1))
    }

    private companion object {
        const val EPSILON = 1e-6
        const val SEEK_MARGIN_MS = 0.001
    }
}
