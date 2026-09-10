package com.mudlej.mjgallery.feature.browse

import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import java.time.LocalDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TimelineRound2ContractTest {
    @Test
    fun `paging may temporarily exceed max size without making loaded content unusable`() {
        val loaded = List(TIMELINE_LOCAL_MEDIA_LIMIT) { index -> item(index) }

        val layout = TimelineLocalLayout(
            values = loaded.map { TimelinePagingItem(GENERATION, it) },
            expectedRevision = REVISION,
            expectedGenerationIdentity = GENERATION,
            globalItemCount = 100_000,
        )

        assertTrue(layout.revisionMatches)
        assertEquals(TIMELINE_LOCAL_MEDIA_LIMIT, layout.slots.count { it is TimelineLocalSlot.Media })
        assertEquals(loaded.last(), layout.mediaAtSlot(TIMELINE_LOCAL_MEDIA_LIMIT - 1))
    }

    @Test
    fun `paging beyond the bounded transient cap becomes truthful loading instead of crashing`() {
        val layout = TimelineLocalLayout(
            values = List(TIMELINE_LOCAL_MEDIA_LIMIT + 1) { index ->
                TimelinePagingItem(GENERATION, item(index))
            },
            expectedRevision = REVISION,
            expectedGenerationIdentity = GENERATION,
            globalItemCount = 100_000,
        )

        assertEquals(false, layout.revisionMatches)
        assertTrue(layout.slots.isEmpty())
    }

    @Test
    fun `actual movement clamps only at the complete month edge even for overflowing deltas`() {
        val selected = LocalDate.of(2026, 8, 30).toEpochDay()
        val earlier = LocalDate.of(2026, 8, 12).toEpochDay()
        val index = TimelineDayIndex.Builder(7, "UTC").apply { append(earlier, 1); append(selected, 1) }.build()
        val navigation = TimelineNavigation(index, TimelineDirection.OLDEST_FIRST, 3, 115f, 436f, 4f, 4f, 40f, 4f)

        assertEquals(
            earlier,
            navigation.epochDay(navigation.move(TimelineScrollInteractionMode.DAY, 1, Int.MIN_VALUE).first),
        )
        assertEquals(
            selected,
            navigation.epochDay(navigation.move(TimelineScrollInteractionMode.DAY, 1, Int.MAX_VALUE).first),
        )
    }

    private fun item(ordinal: Int): TimelinePageItem {
        val key = requireNotNull(
            MediaKey.create("external_primary", MediaKind.IMAGE, ordinal.toLong() + 1).getOrNull(),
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
            epochDay = LocalDate.of(2026, 8, 31).toEpochDay(),
            startsEpochDay = false,
        )
    }

    private companion object {
        const val REVISION = 11L
        val GENERATION = TimelineGenerationIdentity(
            1L,
            TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC"),
        )
    }
}
