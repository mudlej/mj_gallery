package com.mudlej.mjgallery.feature.browse

import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import java.time.LocalDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class TimelineSemanticNavigationTest {
    @Test
    fun `millionth fraction rejects floating and out of range seam values`() {
        assertEquals(0f, TimelineFractionMillionths(0).asProgress())
        assertEquals(1f, TimelineFractionMillionths(1_000_000).asProgress())
        assertThrows(IllegalArgumentException::class.java) { TimelineFractionMillionths(-1) }
        assertThrows(IllegalArgumentException::class.java) { TimelineFractionMillionths(1_000_001) }
    }

    @Test
    fun `date action skips unpopulated calendar days`() {
        val august30 = LocalDate.of(2026, 8, 30).toEpochDay()
        val august12 = LocalDate.of(2026, 8, 12).toEpochDay()
        val index = TimelineDayIndex.Builder(7, "UTC").apply { append(august12, 1); append(august30, 1) }.build()
        val navigation = TimelineNavigation(index, TimelineDirection.NEWEST_FIRST, 3, 115f, 436f, 4f, 4f, 40f, 4f)

        assertEquals(
            august12,
            navigation.epochDay(navigation.move(TimelineScrollInteractionMode.DAY, 0, 1).first),
        )
    }

    @Test
    fun `precision lanes retain hysteresis and allow direct finite date targeting`() {
        assertEquals(
            TimelineScrollInteractionMode.HANDLE,
            resolveTimelineScrollInteractionMode(
                TimelineScrollInteractionMode.HANDLE,
                21f,
                16f,
                84f,
                168f,
                6f,
            ),
        )
        assertEquals(
            TimelineScrollInteractionMode.YEAR,
            resolveTimelineScrollInteractionMode(
                TimelineScrollInteractionMode.HANDLE,
                22f,
                16f,
                84f,
                168f,
                6f,
            ),
        )
        assertEquals(
            TimelineScrollInteractionMode.DAY,
            resolveTimelineScrollInteractionMode(
                TimelineScrollInteractionMode.HANDLE,
                174f,
                16f,
                84f,
                168f,
                6f,
            ),
        )
    }

    @Test
    fun `physical vertical movement follows query chronology without RTL input`() {
        assertEquals(
            -1,
            resolveTimelineChronologicalStopDelta(TimelineDirection.NEWEST_FIRST, 1),
        )
        assertEquals(
            1,
            resolveTimelineChronologicalStopDelta(TimelineDirection.OLDEST_FIRST, 1),
        )
        assertEquals(
            1,
            resolveTimelineChronologicalStopDelta(TimelineDirection.NEWEST_FIRST, -1),
        )
        assertEquals(
            -1,
            resolveTimelineChronologicalStopDelta(TimelineDirection.OLDEST_FIRST, -1),
        )
    }
}
