package com.mudlej.mjgallery.feature.browse

import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Round3TimelineWindowTest {
    @Test
    fun `every finite paging window above three hundred through the cap remains usable`() {
        listOf(301, 359, 360, 419, TIMELINE_LOCAL_MEDIA_LIMIT).forEach { size ->
            val values = List(size) { ordinal -> item(ordinal, startsDay = ordinal % 37 == 0) }

            val layout = TimelineLocalLayout(
                values.asPagingItems(),
                REVISION,
                GENERATION,
                globalItemCount = 100_000,
            )

            assertTrue(layout.revisionMatches, "size=$size")
            assertEquals(
                values,
                layout.slots.filterIsInstance<TimelineLocalSlot.Media>().map { it.item },
                "size=$size",
            )
            assertEquals(values.last(), layout.mediaAtSlot(requireNotNull(layout.mediaSlot(values.last().media.key))))
        }
    }

    @Test
    fun `first window beyond the cap is rejected without exposing partial geometry`() {
        val values = CountingPageList(TIMELINE_LOCAL_MEDIA_LIMIT + 1)

        val layout = TimelineLocalLayout(
            values.asPagingItems(),
            REVISION,
            GENERATION,
            globalItemCount = 100_000,
        )

        assertFalse(layout.revisionMatches)
        assertTrue(layout.slots.isEmpty())
        assertEquals(0, values.accessCount)
    }

    private fun item(ordinal: Int, startsDay: Boolean = false): TimelinePageItem {
        val key = requireNotNull(
            MediaKey.create("external_primary", MediaKind.IMAGE, ordinal + 1L).getOrNull(),
        )
        val tile = MediaTile(
            key = key,
            displayName = "media-$ordinal",
            mimeType = "image/jpeg",
            width = 10,
            height = 10,
            durationMillis = 0,
            timelineInstant = 100_000L - ordinal,
            dateAdded = 100_000L - ordinal,
            generationModified = 1,
            size = 1,
        )
        return TimelinePageItem(
            media = tile,
            position = TimelinePosition(tile.timelineInstant, tile.dateAdded, key),
            globalOrdinal = ordinal,
            presentationRevision = REVISION,
            epochDay = 20_000L - ordinal / 37,
            startsEpochDay = startsDay,
        )
    }

    private fun List<TimelinePageItem>.asPagingItems(): List<TimelinePagingItem> =
        object : AbstractList<TimelinePagingItem>() {
            override val size: Int = this@asPagingItems.size

            override fun get(index: Int) = TimelinePagingItem(
                GENERATION,
                this@asPagingItems[index],
            )
        }

    private inner class CountingPageList(override val size: Int) : AbstractList<TimelinePageItem>() {
        var accessCount = 0

        override fun get(index: Int): TimelinePageItem {
            accessCount += 1
            return item(index)
        }
    }

    private companion object {
        const val REVISION = 11L
        val GENERATION = TimelineGenerationIdentity(
            1L,
            TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC"),
        )
    }
}
