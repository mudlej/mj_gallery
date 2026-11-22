package com.mudlej.mjgallery.media.edit

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class FrameTimelineTest {
    private class LegacyTrimFrames(private val frameMs: Double, private val durationMs: Long) {
        val count: Long = firstDropped(durationMs)
        fun firstKept(startMs: Long): Long = ceil(startMs / frameMs - 1e-6).toLong()
        fun firstDropped(endMs: Long): Long = ceil(endMs / frameMs - 1e-6).toLong()
        fun startOf(frame: Long): Long = if (frame <= 0) 0 else floor(frame * frameMs).toLong().coerceAtMost(durationMs)
        fun endOf(frame: Long): Long = if (frame >= count) durationMs else max(0L, floor(frame * frameMs).toLong())
        fun stepStart(startMs: Long, frames: Int): Long = startOf(firstKept(startMs) + frames)
        fun stepEnd(endMs: Long, frames: Int): Long = endOf(firstDropped(endMs) + frames)
        fun endPreview(startMs: Long, endMs: Long): Long {
            val last = firstDropped(endMs) - 1
            if (last <= 0) return startMs
            return floor(last * frameMs - 0.001).toLong().coerceIn(startMs, max(startMs, endMs - 1))
        }
    }

    private class Rate(val num: Long, val den: Long) {
        val frameMs = 1000.0 * den / num
        fun atOrAfter(frame: Long, ms: Long) = frame * 1000 * den >= ms * num
        fun before(frame: Long, ms: Long) = frame * 1000 * den < ms * num
        fun firstAtOrAfter(ms: Long): Long = (ms * num + 1000 * den - 1) / (1000 * den)
        fun kept(start: Long, end: Long, count: Long): Long {
            val low = (start * num / (1000 * den) - 2).coerceAtLeast(0)
            val high = (end * num / (1000 * den) + 2).coerceAtMost(count - 1)
            return (low..high).count { atOrAfter(it, start) && before(it, end) }.toLong()
        }
    }

    @ParameterizedTest(name = "{0} ms frames over {1} ms")
    @CsvSource("41.708333333333336, 100000", "33.36666666666667, 10007", "16.683333333333334, 3000", "40.0, 4000",
        "33.333333333333336, 10000", "20.0, 1999", "1000.0, 3500", "16.666666666666668, 60000", "7.5, 1234")
    fun `the constant rate table answers exactly as the editor did before`(frameMs: Double, durationMs: Long) {
        val legacy = LegacyTrimFrames(frameMs, durationMs)
        val table = ConstantRateFrames(frameMs, durationMs)
        assertEquals(legacy.count, table.count)
        for (ms in -5L..durationMs + 5) {
            assertEquals(legacy.firstKept(ms), table.firstAtOrAfter(ms), "first at or after $ms")
            for (steps in intArrayOf(-3, -1, 1, 4)) {
                assertEquals(legacy.stepStart(ms, steps), table.stepStart(ms, steps), "start step $steps from $ms")
                assertEquals(legacy.stepEnd(ms, steps), table.stepEnd(ms, steps), "end step $steps from $ms")
            }
            assertEquals(legacy.endPreview(0, ms), table.endPreview(0, ms), "end preview to $ms")
            assertEquals(legacy.endPreview(ms / 3, ms), table.endPreview(ms / 3, ms), "end preview ${ms / 3} to $ms")
            assertEquals(ms, table.startPreview(ms))
        }
        for (frame in -3L..legacy.count + 3) {
            assertEquals(legacy.startOf(frame), table.startOf(frame), "start of $frame")
            assertEquals(legacy.endOf(frame), table.endOf(frame), "end of $frame")
        }
    }

    @ParameterizedTest(name = "{0}/{1} fps")
    @CsvSource("24000, 1001", "24, 1", "25, 1", "30000, 1001", "30, 1", "50, 1", "60000, 1001", "60, 1")
    fun `frame steps never skip or repeat, undo exactly, and match what the export keeps`(num: Long, den: Long) {
        val rate = Rate(num, den)
        val duration = 100_000L
        val frames = ConstantRateFrames(rate.frameMs, duration)
        val count = rate.firstAtOrAfter(duration)
        assertTrue((0 until count).all { rate.atOrAfter(it, 0) } && !rate.before(count, duration))
        assertEquals(count, frames.count)
        for (ms in 0L..3_000L) assertEquals(rate.firstAtOrAfter(ms), frames.firstAtOrAfter(ms), "first at or after $ms")
        listOf(0L, 7L, 1_234L).forEach { origin ->
            var start = frames.startOf(frames.firstAtOrAfter(origin))
            var end = frames.endOf(frames.firstAtOrAfter(origin + 20_000))
            repeat(500) {
                val k = frames.firstAtOrAfter(start)
                val nextStart = frames.stepStart(start, 1)
                assertEquals(k + 1, frames.firstAtOrAfter(nextStart), "start step from $start")
                assertEquals(start, frames.stepStart(nextStart, -1), "start back from $nextStart")
                assertEquals(k + 1, rate.firstAtOrAfter(frames.startPreview(nextStart)), "start preview at $nextStart")
                start = nextStart
                val m = frames.firstAtOrAfter(end)
                val nextEnd = frames.stepEnd(end, 1)
                assertEquals(m + 1, frames.firstAtOrAfter(nextEnd), "end step from $end")
                assertEquals(end, frames.stepEnd(nextEnd, -1), "end back from $nextEnd")
                end = nextEnd
                if (start < end) {
                    assertEquals(frames.keptFrames(start, end).count().toLong(), rate.kept(start, end, count))
                    assertEquals(frames.lastBefore(end), rate.firstAtOrAfter(frames.endPreview(start, end)), "end preview")
                }
            }
        }
    }

    @Test
    fun `listed frames keep the first frame at or after the start and drop from the end`() {
        val frames = ListedFrames.fromDelays(longArrayOf(100, 40, 60, 200))!!
        assertEquals(4, frames.count)
        assertEquals(400, frames.durationMs)
        assertEquals(listOf(0L, 100L, 140L, 200L), (0L..3L).map(frames::startOf))
        assertEquals(0, frames.firstAtOrAfter(0))
        assertEquals(1, frames.firstAtOrAfter(1))
        assertEquals(1, frames.firstAtOrAfter(100))
        assertEquals(2, frames.firstAtOrAfter(101))
        assertEquals(3, frames.firstAtOrAfter(200))
        assertEquals(4, frames.firstAtOrAfter(201))
        assertEquals(4, frames.firstAtOrAfter(400))
        assertEquals(1L..2L, frames.keptFrames(60, 200))
        assertEquals(0L..3L, frames.keptFrames(0, 400))
        assertEquals(2, frames.lastBefore(200))
        assertEquals(140, frames.stepStart(100, 1))
        assertEquals(0, frames.stepStart(100, -5))
        assertEquals(400, frames.stepEnd(200, 1))
        assertEquals(200, frames.stepEnd(400, -1))
        assertEquals(140, frames.stepEnd(150, -1))
        assertEquals(140, frames.startPreview(101))
        assertEquals(140, frames.endPreview(0, 200))
        assertEquals(200, frames.endPreview(0, 400))
    }

    @Test
    fun `a frame without time of its own is never cut away from the frame it is drawn under`() {
        val frames = ListedFrames.fromDelays(longArrayOf(0, 100, 0, 0, 50, 100, 0))!!
        assertEquals(7, frames.count)
        assertEquals(250, frames.durationMs)
        assertEquals(3, frames.steps)
        assertEquals(listOf(0L, 0L, 100L, 100L, 100L, 150L, 150L), (0L..6L).map(frames::startOf))
        assertEquals(2, frames.firstAtOrAfter(1))
        assertEquals(5, frames.firstAtOrAfter(101))
        assertEquals(7, frames.firstAtOrAfter(151))
        assertEquals(100, frames.stepStart(0, 1))
        assertEquals(150, frames.stepStart(0, 2))
        assertEquals(250, frames.stepStart(0, 3))
        assertEquals(100, frames.stepStart(150, -1))
        assertEquals(150, frames.stepEnd(250, -1))
        assertEquals(250, frames.stepEnd(150, 1))
        var position = 0L
        val visited = mutableListOf(position)
        while (position < frames.durationMs) {
            position = frames.stepStart(position, 1)
            visited += position
        }
        assertEquals(listOf(0L, 100L, 150L, 250L), visited)
        assertEquals(0L..6L, frames.keptFrames(0, 250))
        assertEquals(2L..6L, frames.keptFrames(1, 250))
        assertEquals(100, frames.endPreview(0, 150))
    }

    @Test
    fun `listed frames refuse an empty list, negative times and a cycle without time`() {
        assertNull(ListedFrames.fromDelays(longArrayOf()))
        assertNull(ListedFrames.fromDelays(longArrayOf(0, 0)))
        assertNull(ListedFrames.fromDelays(longArrayOf(10, -1)))
        val single = ListedFrames.fromDelays(longArrayOf(70))!!
        assertEquals(1, single.count)
        assertEquals(1, single.firstAtOrAfter(1))
        assertEquals(70, single.stepEnd(0, 1))
    }

    @Test
    fun `strip times are the middles of equal parts`() {
        assertEquals(listOf(1_250_000L, 3_750_000L, 6_250_000L, 8_750_000L), stripTimesUs(10_000, 4))
        assertEquals(listOf(0L), stripTimesUs(0, 1))
        assertEquals(emptyList<Long>(), stripTimesUs(10_000, 0))
    }
}
