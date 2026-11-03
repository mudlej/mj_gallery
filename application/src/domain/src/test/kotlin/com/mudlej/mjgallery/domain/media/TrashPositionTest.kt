package com.mudlej.mjgallery.domain.media

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TrashPositionTest {
    @Test fun `unknown dates stay last and key ties are stable in both directions`() {
        fun position(date: Long?, id: Long) = TrashPosition(date, requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()))
        val positions = listOf(position(null, 4), position(100, 3), position(200, 2), position(100, 1), position(null, 0))
        assertEquals(listOf(2L, 1L, 3L, 0L, 4L), positions.sortedWith(trashPositionComparator(TimelineDirection.NEWEST_FIRST)).map { it.key.mediaStoreId })
        assertEquals(listOf(1L, 3L, 2L, 0L, 4L), positions.sortedWith(trashPositionComparator(TimelineDirection.OLDEST_FIRST)).map { it.key.mediaStoreId })
    }
}
