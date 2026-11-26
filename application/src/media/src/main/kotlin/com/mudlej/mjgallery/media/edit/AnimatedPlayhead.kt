package com.mudlej.mjgallery.media.edit

class AnimatedClock(val frames: ListedFrames) {
    val lastFrame: Int = (frames.count - 1).toInt()

    fun frameAt(positionMs: Long): Int = (frames.firstAtOrAfter(positionMs.coerceAtLeast(0) + 1) - 1).toInt().coerceIn(0, lastFrame)

    fun nextChange(positionMs: Long): Long = frames.startOf(frames.firstAtOrAfter(positionMs.coerceAtLeast(0) + 1))

    fun firstShown(startMs: Long): Long = frames.startPreview(startMs)

    fun lastShown(startMs: Long, endMs: Long): Long = frames.endPreview(startMs, endMs)

    fun keptEnd(endMs: Long): Long = frames.startOf(frames.firstAtOrAfter(endMs))
}

class AnimatedPlayhead(val clock: AnimatedClock, private val now: () -> Long) {
    private val durationMs = clock.frames.durationMs
    private var anchorPosition = 0L
    private var anchorTime = 0L
    private var parked = 0L
    var rangeStart = 0L
        private set
    var rangeEnd = durationMs
        private set
    var playing = false
        private set

    val positionMs: Long get() = if (playing) (anchorPosition + now() - anchorTime).coerceIn(0, durationMs) else parked

    val frame: Int get() = clock.frameAt(positionMs)

    fun setRange(startMs: Long, endMs: Long) {
        rangeEnd = endMs.coerceIn(1, durationMs)
        rangeStart = startMs.coerceIn(0, rangeEnd - 1)
    }

    fun seek(positionMs: Long) {
        val position = positionMs.coerceIn(0, durationMs)
        parked = position
        anchorPosition = position
        anchorTime = now()
    }

    fun play() {
        if (playing) return
        val first = clock.firstShown(rangeStart)
        val from = if (parked < first || parked >= clock.lastShown(rangeStart, rangeEnd)) first else parked
        anchorPosition = from
        anchorTime = now()
        playing = true
    }

    fun pause() {
        if (!playing) return
        parked = positionMs
        playing = false
    }

    fun tick(): Long? {
        if (!playing) return null
        val position = anchorPosition + now() - anchorTime
        val stop = clock.keptEnd(rangeEnd)
        if (position >= stop) {
            playing = false
            parked = clock.lastShown(rangeStart, rangeEnd)
            return null
        }
        return (minOf(clock.nextChange(position), stop) - position).coerceAtLeast(1)
    }
}
