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
    fun `each field's other direction is the exact reverse of its default`() {
        val positions = (1L..12L).map { id ->
            TimelinePosition(id % 3 * 1_000, id % 4, MediaKey.create(volume, if (id % 2 == 0L) MediaKind.IMAGE else MediaKind.VIDEO, id).getOrNull()!!,
                size = id % 5, nameSortKey = mediaNameSortKey("n${id % 6}"))
        }
        MediaSortField.entries.forEach { field ->
            val newest = positions.sortedWith(mediaPositionComparator(field, TimelineDirection.NEWEST_FIRST))
            val oldest = positions.sortedWith(mediaPositionComparator(field, TimelineDirection.OLDEST_FIRST))
            assertEquals(newest.reversed(), oldest, field.name)
            assertEquals(positions.size, newest.toSet().size)
        }
        val bySize = positions.sortedWith(mediaPositionComparator(MediaSortField.SIZE, TimelineDirection.NEWEST_FIRST))
        assertEquals(bySize.map { it.size }.sortedDescending(), bySize.map { it.size })
        val byAdded = positions.sortedWith(mediaPositionComparator(MediaSortField.DATE_ADDED, TimelineDirection.NEWEST_FIRST))
        assertEquals(byAdded.map { it.dateAdded }.sortedDescending(), byAdded.map { it.dateAdded })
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
