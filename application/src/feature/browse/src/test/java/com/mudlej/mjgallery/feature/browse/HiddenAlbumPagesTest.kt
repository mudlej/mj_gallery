package com.mudlej.mjgallery.feature.browse

import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelineDirection
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class HiddenAlbumPagesTest {
    private val day = 86_400_000L
    private val first = LocalDate.of(2026, 11, 1).toEpochDay()

    private fun tile(id: Long, dayOffset: Long, hour: Long = 1) = MediaTile(
        requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()), "$id.jpg", "image/jpeg",
        1, 1, 0, (first + dayOffset) * day + hour * 3_600_000L, 1, 1, 1)

    @Test
    fun `the album groups into its date taken days newest first`() {
        val items = listOf(tile(1, 2, 3), tile(2, 2, 2), tile(3, 0, 5), tile(4, 0, 4), tile(5, 0, 3))
        val pages = hiddenAlbumPages(items, ZoneOffset.UTC)

        assertEquals(items, pages.pages.map { it.media })
        assertEquals((0..4).toList(), pages.pages.map { it.globalOrdinal })
        assertEquals(listOf(true, false, true, false, false), pages.pages.map { it.startsEpochDay })
        assertEquals(listOf(first to 3, first + 2 to 2), (0 until pages.days.size).map { pages.days.epochDay(it) to pages.days.count(it) })
        assertEquals(5, pages.days.itemCount)
        assertEquals(2, pages.ordinalOf(items[2].key))
    }

    @Test
    fun `content out of date order is put in the album order instead of failing`() {
        val items = listOf(tile(1, 0), tile(2, 3), tile(3, 1))
        assertEquals(listOf(2L, 3L, 1L), hiddenAlbumPages(items, ZoneOffset.UTC).pages.map { it.media.key.mediaStoreId })
    }

    @Test
    fun `a change keeps the first visible item in place`() {
        val before = listOf(tile(1, 3), tile(2, 2), tile(3, 1, 4), tile(4, 1, 3), tile(5, 1, 2), tile(6, 1, 1), tile(7, 0))
        val old = layout(before)
        val line = old.navigation.lineAt(4)
        val after = layout(listOf(tile(8, 4)) + before.filterNot { it.key.mediaStoreId == 2L })

        val (carried, offset) = carriedHiddenAlbumLine(old, after, line, -12)

        assertEquals(after.navigation.lineAt(after.pages.ordinalOf(before[4].key)), carried)
        assertEquals(12, offset)
        val header = old.navigation.lineAt(2, header = true)
        assertEquals(after.navigation.lineAt(after.pages.ordinalOf(before[2].key), header = true),
            carriedHiddenAlbumLine(old, after, header, 0).first)
    }

    @Test
    fun `an anchor that left the album falls back to the same position`() {
        val before = listOf(tile(1, 2), tile(2, 1), tile(3, 0))
        val old = layout(before)
        val after = layout(before.dropLast(1))
        assertEquals(after.navigation.lineAt(1), carriedHiddenAlbumLine(old, after, old.navigation.lineAt(2), 0).first)
    }

    private fun layout(items: List<MediaTile>): HiddenAlbumLayout {
        val pages = hiddenAlbumPages(items, ZoneOffset.UTC)
        return HiddenAlbumLayout(pages, TimelineNavigation(pages.days, TimelineDirection.NEWEST_FIRST, 2, 100f, 500f, 4f, 4f,
            40f, 4f))
    }
}
