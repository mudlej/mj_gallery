package com.mudlej.mjgallery.domain.media

import java.nio.charset.StandardCharsets
import java.time.ZoneId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MediaSortTest {
    private val volume = "external_primary"

    @Test
    fun `names sort in natural order whatever their case, padding or digit script`() {
        val names = listOf("IMG_10.jpg", "img_2.jpg", "IMG_0002.jpg", "IMG_1.jpg", "b.png", "A.png", "IMG_٣.jpg", "IMG_100.jpg")
        val sorted = names.sortedWith { a, b -> compareNameSortKeys(mediaNameSortKey(a), mediaNameSortKey(b)) }
        assertEquals(listOf("A.png", "b.png", "IMG_1.jpg", "img_2.jpg", "IMG_0002.jpg", "IMG_٣.jpg", "IMG_10.jpg", "IMG_100.jpg"), sorted)
        assertEquals(mediaNameSortKey("img_2.jpg"), mediaNameSortKey("IMG_0002.jpg"))
        assertEquals(mediaNameSortKey("IMG_2.jpg"), mediaNameSortKey("IMG_٢.jpg"))
    }

    @Test
    fun `every key leads with the version, including an empty name`() {
        assertEquals(NAME_SORT_KEY_VERSION, mediaNameSortKey(""))
        listOf("a", "0", "😀", "\uD83D").forEach { assertTrue(mediaNameSortKey(it).startsWith(NAME_SORT_KEY_VERSION)) }
        assertTrue(compareNameSortKeys("", mediaNameSortKey("")) < 0)
    }

    @Test
    fun `the version is one character, so every key of an older version compares below it`() {
        assertEquals(1, NAME_SORT_KEY_VERSION.length)
        val older = (Char.MIN_VALUE until NAME_SORT_KEY_VERSION[0]).map { "${it}zzzz" }
        assertTrue(older.all { compareNameSortKeys(it, NAME_SORT_KEY_VERSION) < 0 })
        assertTrue(compareNameSortKeys(mediaNameSortKey("a"), NAME_SORT_KEY_VERSION) > 0)
    }

    @Test
    fun `code point order matches the UTF-8 byte order SQLite compares`() {
        val names = listOf("a", "ａ", "😀", "�", "z", "é", "a1", "a01b", "a" + "9".repeat(120), "x\uD83Dy", "")
        val keys = names.map(::mediaNameSortKey)
        val byCodePoint = keys.sortedWith(::compareNameSortKeys)
        val byBytes = keys.sortedWith { a, b ->
            val x = a.toByteArray(StandardCharsets.UTF_8)
            val y = b.toByteArray(StandardCharsets.UTF_8)
            java.util.Arrays.compareUnsigned(x, y)
        }
        assertEquals(byBytes, byCodePoint)
        assertEquals(mediaNameSortKey("x\uD83Dy"), String(mediaNameSortKey("x\uD83Dy").toByteArray(StandardCharsets.UTF_8)))
    }

    @Test
    fun `long digit runs cap their length and leading zeros drop`() {
        assertEquals(NAME_SORT_KEY_VERSION + "a991" + "0".repeat(119), mediaNameSortKey("a1" + "0".repeat(119)))
        assertEquals(NAME_SORT_KEY_VERSION + "00", mediaNameSortKey("000"))
        assertEquals(NAME_SORT_KEY_VERSION + "0212x011", mediaNameSortKey("12X0001"))
    }

    @Test
    fun `each field orders its items as expected in both directions`() {
        val positions = (1L..12L).map { id ->
            TimelinePosition(id % 3 * 1_000, id % 4, MediaKey.create(volume, if (id % 2 == 0L) MediaKind.IMAGE else MediaKind.VIDEO, id).getOrNull()!!,
                size = id % 5, nameSortKey = mediaNameSortKey("n${id % 6}"))
        }
        val expected = mapOf(
            MediaSortField.DATE_TAKEN to (
                listOf(11L, 2L, 5L, 8L, 7L, 10L, 1L, 4L, 3L, 6L, 9L, 12L) to
                    listOf(12L, 9L, 6L, 3L, 4L, 1L, 10L, 7L, 8L, 5L, 2L, 11L)
                ),
            MediaSortField.DATE_ADDED to (
                listOf(11L, 7L, 3L, 2L, 10L, 6L, 5L, 1L, 9L, 8L, 4L, 12L) to
                    listOf(12L, 4L, 8L, 9L, 1L, 5L, 6L, 10L, 2L, 3L, 7L, 11L)
                ),
            MediaSortField.NAME to (
                listOf(12L, 6L, 7L, 1L, 8L, 2L, 9L, 3L, 10L, 4L, 11L, 5L) to
                    listOf(5L, 11L, 4L, 10L, 3L, 9L, 2L, 8L, 1L, 7L, 6L, 12L)
                ),
            MediaSortField.SIZE to (
                listOf(9L, 4L, 3L, 8L, 7L, 2L, 12L, 1L, 11L, 6L, 5L, 10L) to
                    listOf(10L, 5L, 6L, 11L, 1L, 12L, 2L, 7L, 8L, 3L, 4L, 9L)
                ),
        )
        MediaSortField.entries.forEach { field ->
            val (newest, oldest) = expected.getValue(field)
            assertEquals(newest, positions.sortedWith(mediaPositionComparator(field, TimelineDirection.NEWEST_FIRST))
                .map { it.key.mediaStoreId }, "$field newest")
            assertEquals(oldest, positions.sortedWith(mediaPositionComparator(field, TimelineDirection.OLDEST_FIRST))
                .map { it.key.mediaStoreId }, "$field oldest")
        }
    }

    @Test
    fun `date added name and size tie breaks follow each field's key order`() {
        fun position(id: Long, volumeName: String, kind: MediaKind, instant: Long, added: Long, size: Long, name: String) =
            TimelinePosition(instant, added, requireNotNull(MediaKey.create(volumeName, kind, id).getOrNull()),
                size = size, nameSortKey = mediaNameSortKey(name))
        fun ids(positions: List<TimelinePosition>, field: MediaSortField, direction: TimelineDirection) =
            positions.sortedWith(mediaPositionComparator(field, direction)).map { it.key.mediaStoreId }

        val added = listOf(
            position(1, "a", MediaKind.VIDEO, instant = 100, added = 50, size = 0, name = ""),
            position(2, "a", MediaKind.IMAGE, instant = 100, added = 50, size = 0, name = ""),
            position(3, "a", MediaKind.IMAGE, instant = 100, added = 50, size = 0, name = ""),
            position(4, "b", MediaKind.IMAGE, instant = 100, added = 50, size = 0, name = ""),
            position(5, "a", MediaKind.IMAGE, instant = 200, added = 50, size = 0, name = ""),
            position(6, "z", MediaKind.IMAGE, instant = 100, added = 60, size = 0, name = ""),
        )
        assertEquals(listOf(6L, 5L, 3L, 2L, 1L, 4L), ids(added, MediaSortField.DATE_ADDED, TimelineDirection.NEWEST_FIRST))
        assertEquals(listOf(4L, 1L, 2L, 3L, 5L, 6L), ids(added, MediaSortField.DATE_ADDED, TimelineDirection.OLDEST_FIRST))

        val named = listOf(
            position(1, "a", MediaKind.VIDEO, instant = 0, added = 0, size = 0, name = "same"),
            position(2, "a", MediaKind.IMAGE, instant = 0, added = 0, size = 0, name = "same"),
            position(3, "a", MediaKind.IMAGE, instant = 0, added = 0, size = 0, name = "same"),
            position(4, "b", MediaKind.IMAGE, instant = 0, added = 0, size = 0, name = "same"),
            position(5, "a", MediaKind.IMAGE, instant = 0, added = 0, size = 0, name = "zzz"),
            position(6, "z", MediaKind.IMAGE, instant = 0, added = 0, size = 0, name = "aaa"),
        )
        assertEquals(listOf(6L, 3L, 2L, 1L, 4L, 5L), ids(named, MediaSortField.NAME, TimelineDirection.NEWEST_FIRST))
        assertEquals(listOf(5L, 4L, 1L, 2L, 3L, 6L), ids(named, MediaSortField.NAME, TimelineDirection.OLDEST_FIRST))

        val sized = listOf(
            position(1, "a", MediaKind.VIDEO, instant = 0, added = 0, size = 10, name = ""),
            position(2, "a", MediaKind.IMAGE, instant = 0, added = 0, size = 10, name = ""),
            position(3, "a", MediaKind.IMAGE, instant = 0, added = 0, size = 10, name = ""),
            position(4, "b", MediaKind.IMAGE, instant = 0, added = 0, size = 10, name = ""),
            position(5, "a", MediaKind.IMAGE, instant = 0, added = 0, size = 20, name = ""),
            position(6, "z", MediaKind.IMAGE, instant = 0, added = 0, size = 5, name = ""),
        )
        assertEquals(listOf(5L, 4L, 1L, 2L, 3L, 6L), ids(sized, MediaSortField.SIZE, TimelineDirection.NEWEST_FIRST))
        assertEquals(listOf(6L, 3L, 2L, 1L, 4L, 5L), ids(sized, MediaSortField.SIZE, TimelineDirection.OLDEST_FIRST))
    }

    @Test
    fun `date added groups by its own day in seconds and ungrouped orders share one section`() {
        val key = MediaKey.create(volume, MediaKind.IMAGE, 1).getOrNull()!!
        val position = TimelinePosition(0, 86_400L * 3 + 10, key)
        val utc = ZoneId.of("UTC")
        assertEquals(3L, MediaSortField.DATE_ADDED.sectionDay(position, utc))
        assertEquals(0L, MediaSortField.DATE_TAKEN.sectionDay(position, utc))
        val lateNight = TimelinePosition(86_400_000L * 5 - 1, 0, key)
        assertEquals(4L, MediaSortField.DATE_TAKEN.sectionDay(lateNight, ZoneId.of("Asia/Tokyo")))
        assertEquals(4L, MediaSortField.DATE_TAKEN.sectionDay(lateNight, ZoneId.of("America/Los_Angeles")))
        assertEquals("UTC", MediaSortField.DATE_TAKEN.dayZoneId("Asia/Tokyo"))
        assertEquals("Asia/Tokyo", MediaSortField.DATE_ADDED.dayZoneId("Asia/Tokyo"))
        assertEquals(UNGROUPED_SECTION_DAY, MediaSortField.NAME.sectionDay(position, utc))
        assertEquals(UNGROUPED_SECTION_DAY, MediaSortField.SIZE.sectionDay(position, utc))
        assertTrue(MediaSortField.DATE_ADDED.grouped && !MediaSortField.NAME.grouped && !MediaSortField.SIZE.grouped)
    }

    @Test
    fun `a tile's position carries only what its order compares`() {
        val tile = MediaTile(MediaKey.create(volume, MediaKind.IMAGE, 1).getOrNull()!!, "IMG_2.jpg", "image/jpeg",
            1, 1, 0, 5, 6, 7, 99)
        assertEquals(TimelinePosition(5, 6, tile.key), tile.position(MediaSortField.DATE_TAKEN))
        assertEquals(TimelinePosition(5, 6, tile.key), tile.position(MediaSortField.DATE_ADDED))
        assertEquals(TimelinePosition(5, 6, tile.key, size = 99), tile.position(MediaSortField.SIZE))
        assertEquals(TimelinePosition(5, 6, tile.key, nameSortKey = mediaNameSortKey("IMG_2.jpg")), tile.position(MediaSortField.NAME))
    }
}
