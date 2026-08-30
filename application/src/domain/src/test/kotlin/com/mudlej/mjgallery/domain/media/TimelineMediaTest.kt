package com.mudlej.mjgallery.domain.media

import arrow.core.Either
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.Test

class TimelineMediaTest {
    @Test
    fun `every access vector reports denial and partiality exactly`() {
        MediaGrant.entries.forEach { images ->
            MediaGrant.entries.forEach { videos ->
                val scope = MediaAccessScope(images, videos)
                assertEquals(images == MediaGrant.DENIED && videos == MediaGrant.DENIED, scope.bothDenied)
                assertEquals(images != MediaGrant.FULL || videos != MediaGrant.FULL, scope.isPartial)
                assertEquals(images == MediaGrant.DENIED, scope.imagesDenied)
                assertEquals(videos == MediaGrant.DENIED, scope.videosDenied)
                assertEquals(images == MediaGrant.SELECTED || videos == MediaGrant.SELECTED, scope.hasSelectedAccess)
            }
        }
    }

    @Test
    fun `timeline instant uses taken then added and clamps multiplication overflow`() {
        assertEquals(9_001L, timelineInstant(9_001L, 5L))
        assertEquals(5_000L, timelineInstant(0L, 5L))
        assertEquals(Long.MAX_VALUE, timelineInstant(0L, Long.MAX_VALUE))
        assertThrows<IllegalArgumentException> { timelineInstant(-1L, 0L) }
        assertThrows<IllegalArgumentException> { timelineInstant(0L, -1L) }
    }

    @Test
    fun `timeline index requires contiguous days covering the full item count`() {
        val index = TimelineIndex(
            itemCount = 5,
            days = listOf(
                TimelineDay(startIndex = 0, itemCount = 3, timelineInstant = 20),
                TimelineDay(startIndex = 3, itemCount = 2, timelineInstant = 10),
            ),
        )
        assertEquals(5, index.itemCount)
        assertEquals(listOf(0, 3), index.days.map(TimelineDay::startIndex))
        assertThrows<IllegalArgumentException> {
            TimelineIndex(
                itemCount = 5,
                days = listOf(TimelineDay(startIndex = 1, itemCount = 4, timelineInstant = 10)),
            )
        }
    }

    @Test
    fun `timeline comparator applies every SQL tie breaker without losing long precision`() {
        val rows = listOf(
            position(10, 8, "b", MediaKind.IMAGE, Long.MAX_VALUE),
            position(11, 7, "z", MediaKind.VIDEO, 1),
            position(10, 9, "z", MediaKind.VIDEO, 1),
            position(10, 8, "a", MediaKind.VIDEO, 1),
            position(10, 8, "a", MediaKind.IMAGE, 1),
            position(10, 8, "a", MediaKind.IMAGE, Long.MAX_VALUE),
        )
        assertEquals(
            listOf(1L, 1L, Long.MAX_VALUE, 1L, 1L, Long.MAX_VALUE),
            rows.sortedWith(TimelinePositionComparator).map { it.key.mediaStoreId },
        )
        assertTrue(TimelinePositionComparator.compare(rows[5], rows[4]) < 0)
        assertFalse(TimelinePositionComparator.compare(rows[4], rows[5]) < 0)
    }

    private fun position(instant: Long, added: Long, volume: String, kind: MediaKind, id: Long) =
        TimelinePosition(instant, added, (MediaKey.create(volume, kind, id) as Either.Right).value)
}
