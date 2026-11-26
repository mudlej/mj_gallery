package com.mudlej.mjgallery.media.edit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AnimatedPlayheadTest {
    private val frames = checkNotNull(ListedFrames.fromDelays(longArrayOf(100, 50, 0, 200, 100, 100)))
    private val clock = AnimatedClock(frames)
    private var now = 1_000L
    private val playhead = AnimatedPlayhead(clock) { now }

    @Test
    fun `a position shows the last frame whose step started at or before it`() {
        val shown = listOf(0L, 99L, 100L, 149L, 150L, 349L, 350L, 449L, 450L, 549L, 550L, 9_999L, -5L).map(clock::frameAt)
        assertEquals(listOf(0, 0, 1, 1, 3, 3, 4, 4, 5, 5, 5, 5, 0), shown)
        assertEquals(listOf(100L, 150L, 350L, 350L, 550L, 550L), listOf(0L, 120L, 150L, 200L, 450L, 600L).map(clock::nextChange))
    }

    @Test
    fun `the trim panel's seeks land on the first and the last kept frame`() {
        assertEquals(1, clock.frameAt(frames.startPreview(60)))
        assertEquals(3, clock.frameAt(frames.startPreview(140)))
        assertEquals(3, clock.frameAt(frames.endPreview(0, 350)))
        assertEquals(4, clock.frameAt(frames.endPreview(0, 351)))
        assertEquals(4, clock.frameAt(frames.endPreview(0, 450)))
        assertEquals(350L, clock.keptEnd(350))
        assertEquals(450L, clock.keptEnd(351))
        assertEquals(550L, clock.keptEnd(551))
    }

    @Test
    fun `play runs on the delays and pauses on the last kept frame`() {
        playhead.setRange(100, 450)
        playhead.play()
        assertEquals(100L, playhead.positionMs)
        assertEquals(1, playhead.frame)
        assertEquals(50L, playhead.tick())
        now += 50
        assertEquals(3, playhead.frame)
        assertEquals(200L, playhead.tick())
        now += 230
        assertEquals(4, playhead.frame)
        assertEquals(70L, playhead.tick())
        now += 70
        assertNull(playhead.tick())
        assertFalse(playhead.playing)
        assertEquals(350L, playhead.positionMs)
        assertEquals(4, playhead.frame)
    }

    @Test
    fun `play from the end or outside the range starts again at the first kept frame`() {
        playhead.setRange(100, 450)
        playhead.seek(350)
        playhead.play()
        assertEquals(100L, playhead.positionMs)
        playhead.pause()
        playhead.seek(20)
        playhead.play()
        assertEquals(100L, playhead.positionMs)
        playhead.pause()
        playhead.seek(200)
        playhead.play()
        assertEquals(200L, playhead.positionMs)
        now += 40
        playhead.pause()
        assertEquals(240L, playhead.positionMs)
        assertNull(playhead.tick())
    }

    @Test
    fun `a seek while playing continues from there and the range is clamped`() {
        playhead.play()
        now += 30
        playhead.seek(400)
        assertTrue(playhead.playing)
        now += 20
        assertEquals(420L, playhead.positionMs)
        playhead.setRange(-10, 10_000)
        assertEquals(0L, playhead.rangeStart)
        assertEquals(550L, playhead.rangeEnd)
        playhead.setRange(600, 700)
        assertEquals(549L, playhead.rangeStart)
        assertEquals(550L, playhead.rangeEnd)
    }
}
