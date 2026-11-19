package com.mudlej.mjgallery.library

import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelineDirection
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class AlbumDayOrdinalTest {
    private val days = TimelineDayIndex.Builder(1, "UTC").apply {
        append(10, 2)
        append(11, 3)
        append(12, 5)
    }.build()

    @Test
    fun `newest first counts the items on later days`() {
        assertEquals(listOf(0, 5, 8), listOf(12L, 11L, 10L).map { days.displayOrdinal(it, TimelineDirection.NEWEST_FIRST) })
    }

    @Test
    fun `oldest first mirrors the same days by counting the items on earlier days`() {
        assertEquals(listOf(0, 2, 5), listOf(10L, 11L, 12L).map { days.displayOrdinal(it, TimelineDirection.OLDEST_FIRST) })
    }

    @Test
    fun `a day without items resolves to the next shown item and stays inside the album`() {
        val sparse = TimelineDayIndex.Builder(1, "UTC").apply {
            append(10, 2)
            append(14, 3)
        }.build()
        assertEquals(3, sparse.displayOrdinal(12, TimelineDirection.NEWEST_FIRST))
        assertEquals(2, sparse.displayOrdinal(12, TimelineDirection.OLDEST_FIRST))
        assertEquals(0, sparse.displayOrdinal(20, TimelineDirection.NEWEST_FIRST))
        assertEquals(4, sparse.displayOrdinal(20, TimelineDirection.OLDEST_FIRST))
        assertEquals(4, sparse.displayOrdinal(1, TimelineDirection.NEWEST_FIRST))
        assertEquals(0, sparse.displayOrdinal(1, TimelineDirection.OLDEST_FIRST))
    }
}
