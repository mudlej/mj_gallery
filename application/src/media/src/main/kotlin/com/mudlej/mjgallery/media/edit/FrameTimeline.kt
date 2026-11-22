package com.mudlej.mjgallery.media.edit

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

sealed class FrameTimeline {
    abstract val count: Long
    abstract val durationMs: Long

    abstract fun firstAtOrAfter(ms: Long): Long

    abstract fun startOf(frame: Long): Long

    abstract fun startPreview(startMs: Long): Long

    abstract fun endPreview(startMs: Long, endMs: Long): Long

    protected abstract fun advance(frame: Long, steps: Int): Long

    fun lastBefore(ms: Long): Long = firstAtOrAfter(ms) - 1

    fun endOf(frame: Long): Long = if (frame >= count) durationMs else startOf(frame)

    fun keptFrames(startMs: Long, endMs: Long): LongRange = firstAtOrAfter(startMs) until firstAtOrAfter(endMs)

    fun stepStart(startMs: Long, steps: Int): Long = startOf(advance(firstAtOrAfter(startMs), steps))

    fun stepEnd(endMs: Long, steps: Int): Long = endOf(advance(firstAtOrAfter(endMs), steps))
}

class ConstantRateFrames(private val frameMs: Double, override val durationMs: Long) : FrameTimeline() {
    override val count: Long = firstAtOrAfter(durationMs)

    override fun firstAtOrAfter(ms: Long): Long = ceil(ms / frameMs - EPSILON).toLong()

    override fun startOf(frame: Long): Long = if (frame <= 0) 0 else floor(frame * frameMs).toLong().coerceAtMost(durationMs)

    override fun startPreview(startMs: Long): Long = startMs

    override fun endPreview(startMs: Long, endMs: Long): Long {
        val last = firstAtOrAfter(endMs) - 1
        if (last <= 0) return startMs
        return floor(last * frameMs - SEEK_MARGIN_MS).toLong().coerceIn(startMs, max(startMs, endMs - 1))
    }

    override fun advance(frame: Long, steps: Int): Long = frame + steps

    private companion object {
        const val EPSILON = 1e-6
        const val SEEK_MARGIN_MS = 0.001
    }
}

class ListedFrames private constructor(private val starts: LongArray, override val durationMs: Long) : FrameTimeline() {
    private val heads: LongArray = (0 until starts.size).filter { it == 0 || starts[it] != starts[it - 1] }
        .map(Int::toLong).toLongArray()

    override val count: Long = starts.size.toLong()

    val steps: Int get() = heads.size

    override fun firstAtOrAfter(ms: Long): Long {
        if (ms <= 0) return 0
        if (ms > starts.last()) return count
        var low = 0
        var high = starts.lastIndex
        while (low < high) {
            val middle = (low + high) ushr 1
            if (starts[middle] >= ms) high = middle else low = middle + 1
        }
        return low.toLong()
    }

    override fun startOf(frame: Long): Long = when {
        frame <= 0 -> 0
        frame >= count -> durationMs
        else -> starts[frame.toInt()]
    }

    override fun startPreview(startMs: Long): Long = startOf(firstAtOrAfter(startMs)).coerceAtMost(durationMs)

    override fun endPreview(startMs: Long, endMs: Long): Long {
        val last = firstAtOrAfter(endMs) - 1
        if (last <= 0) return startMs
        return startOf(last).coerceIn(startMs, max(startMs, endMs - 1))
    }

    override fun advance(frame: Long, steps: Int): Long {
        val step = stepOf(frame.coerceIn(0, count))
        val target = step + steps
        return when {
            target < 0 -> 0
            target >= heads.size -> count
            else -> heads[target]
        }
    }

    private fun stepOf(frame: Long): Int {
        if (frame >= count) return heads.size
        var low = 0
        var high = heads.lastIndex
        while (low < high) {
            val middle = (low + high + 1) ushr 1
            if (heads[middle] <= frame) low = middle else high = middle - 1
        }
        return low
    }

    companion object {
        fun fromDelays(delaysMs: LongArray): ListedFrames? {
            if (delaysMs.isEmpty() || delaysMs.any { it < 0 }) return null
            val starts = LongArray(delaysMs.size)
            var elapsed = 0L
            var lastTimed = -1
            delaysMs.forEachIndexed { index, delay ->
                starts[index] = elapsed
                if (delay > 0) lastTimed = index
                elapsed = Math.addExact(elapsed, delay)
            }
            if (lastTimed < 0) return null
            for (index in lastTimed + 1 until starts.size) starts[index] = starts[lastTimed]
            return ListedFrames(starts, elapsed)
        }
    }
}
