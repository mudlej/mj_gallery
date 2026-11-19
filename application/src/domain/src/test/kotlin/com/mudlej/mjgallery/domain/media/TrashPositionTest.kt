package com.mudlej.mjgallery.domain.media

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class TrashPositionTest {
    private fun key(id: Long, volume: String = "external_primary", kind: MediaKind = MediaKind.IMAGE) =
        requireNotNull(MediaKey.create(volume, kind, id).getOrNull())

    private fun position(id: Long, deleted: Long? = null, expires: Long? = null, taken: Long = 0, size: Long = 0, name: String = "") =
        TrashPosition(deleted, key(id), expires, taken, size, mediaNameSortKey(name))

    private fun List<TrashPosition>.order(field: TrashSortField, direction: TimelineDirection) =
        sortedWith(trashPositionComparator(field, direction)).map { it.key.mediaStoreId }

    @Test fun `unknown dates stay last and key ties are stable in both directions`() {
        val positions = listOf(position(4), position(3, 100), position(2, 200), position(1, 100), position(0))
        assertEquals(listOf(2L, 1L, 3L, 0L, 4L), positions.sortedWith(trashPositionComparator(TimelineDirection.NEWEST_FIRST)).map { it.key.mediaStoreId })
        assertEquals(listOf(1L, 3L, 2L, 0L, 4L), positions.sortedWith(trashPositionComparator(TimelineDirection.OLDEST_FIRST)).map { it.key.mediaStoreId })
        assertEquals(positions.order(TrashSortField.DATE_DELETED, TimelineDirection.NEWEST_FIRST),
            positions.sortedWith(trashPositionComparator(TimelineDirection.NEWEST_FIRST)).map { it.key.mediaStoreId })
    }

    @Test fun `expiring soonest keeps unknown expiry last in both directions`() {
        val positions = listOf(position(5), position(4, expires = 300), position(3, expires = 100), position(2, expires = 300),
            position(1))
        assertEquals(listOf(3L, 2L, 4L, 1L, 5L), positions.order(TrashSortField.EXPIRING, TimelineDirection.NEWEST_FIRST))
        assertEquals(listOf(2L, 4L, 3L, 1L, 5L), positions.order(TrashSortField.EXPIRING, TimelineDirection.OLDEST_FIRST))
    }

    @Test fun `date taken size and name order by their value and break ties by key in both directions`() {
        val taken = listOf(position(3, taken = 10), position(2, taken = 30), position(1, taken = 10))
        assertEquals(listOf(2L, 1L, 3L), taken.order(TrashSortField.DATE_TAKEN, TimelineDirection.NEWEST_FIRST))
        assertEquals(listOf(1L, 3L, 2L), taken.order(TrashSortField.DATE_TAKEN, TimelineDirection.OLDEST_FIRST))
        val sizes = listOf(position(3, size = 5), position(2, size = 9), position(1, size = 5))
        assertEquals(listOf(2L, 1L, 3L), sizes.order(TrashSortField.SIZE, TimelineDirection.NEWEST_FIRST))
        assertEquals(listOf(1L, 3L, 2L), sizes.order(TrashSortField.SIZE, TimelineDirection.OLDEST_FIRST))
        val names = listOf(position(4, name = "img10.jpg"), position(3, name = "IMG2.jpg"), position(2, name = "b.jpg"),
            position(1, name = "img2.jpg"))
        assertEquals(listOf(2L, 1L, 3L, 4L), names.order(TrashSortField.NAME, TimelineDirection.NEWEST_FIRST))
        assertEquals(listOf(4L, 1L, 3L, 2L), names.order(TrashSortField.NAME, TimelineDirection.OLDEST_FIRST))
    }

    @Test fun `the key tie break follows the column order sqlite compares`() {
        val positions = listOf(TrashPosition(1, key(1, kind = MediaKind.VIDEO)), TrashPosition(1, key(2, volume = "a")),
            TrashPosition(1, key(3)), TrashPosition(1, key(2)))
        for (field in TrashSortField.entries) for (direction in TimelineDirection.entries) {
            assertEquals(listOf(2L, 2L, 3L, 1L), positions.order(field, direction), "$field $direction")
        }
    }

    @Test fun `a tile position carries every value an order compares`() {
        val tile = MediaTile(key(7), "Photo 12.jpg", "image/jpeg", 1, 1, 0, 1234, 1, 1, 99)
        assertEquals(TrashPosition(55, key(7), 66, 1234, 99, mediaNameSortKey("Photo 12.jpg")), tile.toTrashPosition(55, 66))
    }

    @Test fun `saved fields round trip including unknown values`() {
        for (saved in listOf(position(1, 100, 200, 300, 400, "a"), position(2))) {
            assertEquals(saved, trashPositionFromSaved(saved.savedFields(), saved.key))
        }
        assertNull(trashPositionFromSaved(listOf("x", "-", "0", "0", ""), key(1)))
        assertNull(trashPositionFromSaved(listOf("-", "-", "0"), key(1)))
    }
}
