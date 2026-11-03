package com.mudlej.mjgallery.domain.media

import arrow.core.Either
import java.time.LocalDate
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
        assertEquals(5_000L, timelineInstant(-1L, 5L))
        assertEquals(5_000L, timelineInstant(-86_400_000L, 5L))
        assertEquals(0L, timelineInstant(0L, -1L))
    }

    @Test
    fun `compact index counts cover the full item count without ordinal gaps`() {
        val index = TimelineDayIndex.Builder(1, "UTC").apply { append(10, 3); append(20, 2) }.build()
        assertEquals(5, index.itemCount)
        assertEquals(listOf(3, 2), (0 until index.size).map(index::count))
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

    @Test
    fun `oldest order reverses every term of the complete tuple`() {
        val rows = listOf(
            position(10, 8, "b", MediaKind.IMAGE, Long.MAX_VALUE),
            position(11, 7, "z", MediaKind.VIDEO, 1),
            position(10, 9, "z", MediaKind.VIDEO, 2),
            position(10, 8, "a", MediaKind.VIDEO, 3),
            position(10, 8, "a", MediaKind.IMAGE, 4),
            position(10, 8, "a", MediaKind.IMAGE, Long.MAX_VALUE),
        )
        val newest = rows.sortedWith(timelinePositionComparator(TimelineDirection.NEWEST_FIRST))
        val oldest = rows.sortedWith(timelinePositionComparator(TimelineDirection.OLDEST_FIRST))

        assertEquals(newest.asReversed(), oldest)
        assertEquals(
            listOf(Long.MAX_VALUE, 3L, 4L, Long.MAX_VALUE, 2L, 1L),
            oldest.map { it.key.mediaStoreId },
        )
    }

    @Test
    fun `timeline query rejects invalid time zone identity`() {
        val query = TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")
        assertEquals("UTC", query.zoneId().id)
        assertThrows<IllegalArgumentException> { TimelineQuery(TimelineDirection.NEWEST_FIRST, "") }
        assertThrows<java.time.DateTimeException> {
            TimelineQuery(TimelineDirection.NEWEST_FIRST, "Not/AZone")
        }
    }

    @Test
    fun `compact metadata preserves every populated day and count`() {
        val selected = LocalDate.of(2026, 8, 12)
        val actualDates = listOf(
            LocalDate.of(2023, 12, 31),
            LocalDate.of(2024, 6, 1),
            LocalDate.of(2025, 12, 1),
            LocalDate.of(2026, 1, 2),
            LocalDate.of(2026, 7, 4),
            selected,
            LocalDate.of(2026, 8, 30),
            LocalDate.of(2027, 3, 1),
            LocalDate.of(2028, 5, 1),
            LocalDate.of(2029, 1, 1),
        )

        val index = TimelineDayIndex.Builder(7, "UTC").apply {
            actualDates.forEach { append(it.toEpochDay(), 12) }
        }.build()
        assertEquals(actualDates, (0 until index.size).map { LocalDate.ofEpochDay(index.epochDay(it)) })
        assertEquals(120, index.itemCount)
        assertEquals(7L, index.presentationRevision)
        assertEquals("UTC", index.timeZoneId)
    }

    @Test
    fun `compact metadata binary search never invents missing days`() {
        val august12 = LocalDate.of(2026, 8, 12).toEpochDay()
        val august30 = LocalDate.of(2026, 8, 30).toEpochDay()
        val july4 = LocalDate.of(2026, 7, 4).toEpochDay()
        val previousYear = LocalDate.of(2025, 12, 1).toEpochDay()
        val nextYear = LocalDate.of(2027, 3, 1).toEpochDay()
        val actual = listOf(
            august30,
            august12,
            july4,
            previousYear,
            nextYear,
        )
        val index = TimelineDayIndex.Builder(7, "UTC").apply { actual.sorted().forEach { append(it, 1) } }.build()
        actual.forEach { assertEquals(it, index.epochDay(index.indexOf(it))) }
        assertTrue(index.indexOf(august30 - 1) < 0)
        assertEquals(index.indexOf(august30), index.lowerBound(august30 - 1))
    }

    @Test
    fun `compact metadata builder validates and does not mutate published arrays`() {
        val selected = LocalDate.of(2026, 8, 12).toEpochDay()
        val laterSameYear = LocalDate.of(2026, 9, 1).toEpochDay()
        val builder = TimelineDayIndex.Builder(7, "UTC")
        builder.append(selected, 2)
        val published = builder.build()
        builder.append(selected, 3)
        builder.append(laterSameYear, 1)
        assertEquals(1, published.size)
        assertEquals(2, published.count(0))
        assertEquals(6, builder.build().itemCount)
        assertThrows<IllegalArgumentException> { builder.append(selected - 1, 1) }
        assertThrows<IllegalArgumentException> { builder.append(laterSameYear, 0) }
    }

    @Test
    fun `compact metadata retains one hundred thousand distinct days`() {
        val index = TimelineDayIndex.Builder(8, "Asia/Riyadh").apply { repeat(100_000) { append(it.toLong(), 1) } }.build()
        assertEquals(100_000, index.size)
        assertEquals(100_000, index.itemCount)
        assertEquals(99_999, index.indexOf(99_999L))
    }

    private fun position(instant: Long, added: Long, volume: String, kind: MediaKind, id: Long) =
        TimelinePosition(instant, added, (MediaKey.create(volume, kind, id) as Either.Right).value)
}
