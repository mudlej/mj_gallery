package com.mudlej.mjgallery.feature.editor

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class TrimFramesTest {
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
        fun shownAfterSeek(ms: Long) = firstAtOrAfter(ms)
    }

    @ParameterizedTest(name = "{0}/{1} fps")
    @CsvSource("24000, 1001", "24, 1", "25, 1", "30000, 1001", "30, 1", "50, 1", "60000, 1001", "60, 1")
    fun `frame steps never skip or repeat, undo exactly, and match what the export keeps`(num: Long, den: Long) {
        val rate = Rate(num, den)
        val duration = 100_000L
        val frames = TrimFrames(rate.frameMs, duration)
        val count = rate.firstAtOrAfter(duration)
        assertTrue((0 until count).all { rate.atOrAfter(it, 0) } && !rate.before(count, duration))
        assertEquals(count, frames.count)
        for (ms in 0L..3_000L) {
            assertEquals(rate.firstAtOrAfter(ms), frames.firstKept(ms), "first kept at $ms")
            assertEquals(rate.firstAtOrAfter(ms), frames.firstDropped(ms), "first dropped at $ms")
        }
        listOf(0L, 7L, 1_234L).forEach { origin ->
            var start = frames.startOf(frames.firstKept(origin))
            var end = frames.endOf(frames.firstDropped(origin + 20_000))
            repeat(500) {
                val k = frames.firstKept(start)
                val nextStart = frames.stepStart(start, 1)
                assertEquals(k + 1, frames.firstKept(nextStart), "start step from $start")
                assertEquals(start, frames.stepStart(nextStart, -1), "start back from $nextStart")
                assertEquals(k + 1, rate.firstAtOrAfter(nextStart))
                assertEquals(k + 1, rate.shownAfterSeek(frames.startPreview(nextStart)), "start preview at $nextStart")
                start = nextStart
                val m = frames.firstDropped(end)
                val nextEnd = frames.stepEnd(end, 1)
                assertEquals(m + 1, frames.firstDropped(nextEnd), "end step from $end")
                assertEquals(end, frames.stepEnd(nextEnd, -1), "end back from $nextEnd")
                end = nextEnd
                if (start < end) {
                    assertEquals(frames.firstDropped(end) - frames.firstKept(start), rate.kept(start, end, count))
                    val shown = rate.shownAfterSeek(frames.endPreview(start, end))
                    assertEquals(frames.firstDropped(end) - 1, shown, "end preview for $start..$end")
                }
            }
        }
    }

    @ParameterizedTest(name = "{0}/{1} fps")
    @CsvSource("24000, 1001", "30, 1", "60000, 1001")
    fun `the end steps onto the exact duration and never past it`(num: Long, den: Long) {
        val rate = Rate(num, den)
        val duration = 10_007L
        val frames = TrimFrames(rate.frameMs, duration)
        val last = frames.stepEnd(duration, -1)
        assertTrue(last < duration)
        assertEquals(duration, frames.stepEnd(last, 1))
        assertEquals(duration, frames.stepEnd(duration, 3))
        assertEquals(0, frames.stepStart(0, -4))
        assertEquals(rate.kept(0, duration, frames.count), frames.count)
    }
}
