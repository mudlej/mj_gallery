package com.mudlej.mjgallery.feature.browse

import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.media.PREVIEW_VIEWPORT_MAX_CANDIDATES
import com.mudlej.mjgallery.media.PreviewViewportDirection
import java.time.LocalDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TimelineLocalLayoutTest {
    @Test
    fun `page values alone create finite day headers and stable media slots`() {
        val values = listOf(
            item(40, epochDay = 20, startsDay = true),
            item(41, epochDay = 20, startsDay = false),
            item(42, epochDay = 19, startsDay = true),
        )

        val layout = layout(values, globalItemCount = 25_000)

        assertTrue(layout.revisionMatches)
        assertEquals(
            listOf("h20", "m40", "m41", "h19", "m42"),
            layout.slots.map { slot ->
                when (slot) {
                    is TimelineLocalSlot.Header -> "h${slot.epochDay}"
                    is TimelineLocalSlot.Media -> "m${slot.item.globalOrdinal}"
                    is TimelineLocalSlot.LeadingCells -> "leading${slot.count}"
                }
            },
        )
        assertEquals(2, layout.mediaSlot(values[1].media.key))
        assertEquals(values[1], layout.mediaAtSlot(2))
    }

    @Test
    fun `dropped leading page does not invent a header for a continued day`() {
        val values = listOf(
            item(50_000, epochDay = 30, startsDay = false),
            item(50_001, epochDay = 29, startsDay = true),
        )

        val layout = layout(values, globalItemCount = 100_000)

        assertTrue(layout.slots.first() is TimelineLocalSlot.Media)
        assertEquals(3, layout.slots.size)
    }

    @Test
    fun `mixed revisions and noncontiguous ordinals are never current placeholders`() {
        val mismatch = layout(
            listOf(item(10), item(11).copy(presentationRevision = 8)),
            globalItemCount = 25_000,
        )
        val gap = layout(listOf(item(10), item(12)), globalItemCount = 25_000)

        assertFalse(mismatch.revisionMatches)
        assertTrue(mismatch.slots.isEmpty())
        assertNull(mismatch.mediaSlot(item(10).media.key))
        assertFalse(gap.revisionMatches)
        assertTrue(gap.slots.isEmpty())
    }

    @Test
    fun `global counts do not change work for a fixed three hundred value window`() {
        listOf(25_000, 100_000).forEach { globalCount ->
            val values = CountingPageList(300) { localIndex ->
                item(globalCount / 2 + localIndex, startsDay = localIndex % 10 == 0)
            }

            val layout = layout(values, globalItemCount = globalCount)

            assertTrue(layout.revisionMatches)
            assertEquals(330, layout.slots.size)
            assertEquals(300, values.accessCount)
            assertEquals(300, layout.slots.count { it is TimelineLocalSlot.Media })
        }
    }

    @Test
    fun `local geometry truthfully rejects only a window beyond the transient cap`() {
        val accepted = layout(
            List(TIMELINE_LOCAL_MEDIA_LIMIT) { index -> item(index) },
            globalItemCount = 25_000,
        )
        val oversizedValues = CountingPageList(TIMELINE_LOCAL_MEDIA_LIMIT + 1, ::item)
        val loading = layout(oversizedValues, globalItemCount = 25_000)

        assertTrue(accepted.revisionMatches)
        assertFalse(loading.revisionMatches)
        assertTrue(loading.slots.isEmpty())
        assertEquals(0, oversizedValues.accessCount)
    }

    @Test
    fun `prefetch candidates follow direction and remain outside the visible window`() {
        val values = List(40) { index -> item(index) }
        val layout = layout(values, globalItemCount = 25_000)
        val visible = setOf(10, 11, 12)

        assertEquals(
            listOf(13, 14, 15, 16, 17, 18),
            layout.prefetchCandidates(
                visible,
                PreviewViewportDirection.FORWARD,
                limit = 6,
            ).map { it.globalOrdinal },
        )
        assertEquals(
            listOf(9, 8, 7, 6, 5, 4),
            layout.prefetchCandidates(
                visible,
                PreviewViewportDirection.BACKWARD,
                limit = 6,
            ).map { it.globalOrdinal },
        )
    }

    @Test
    fun `farther page candidates use a bounded small rendition while the next page retains tile size`() {
        val values = List(TIMELINE_LOCAL_MEDIA_LIMIT) { index -> item(index) }
        val local = layout(values, globalItemCount = 25_000)
        val selected = local.prefetchCandidates(setOf(0, 1, 2), PreviewViewportDirection.FORWARD,
            PREVIEW_VIEWPORT_MAX_CANDIDATES)
            .map { it.media.toPreviewSource(480) }
        val pageSize = pagePrefetchUnits(1_440f, 480f, 12f, columns = 3)
        val tiered = selectViewportPrefetchSources(selected.map(::ViewportPrefetchCandidate), nearUnits = pageSize)

        assertEquals(9, pageSize)
        assertEquals(selected.size, tiered.size)
        assertTrue(tiered.size > pageSize && tiered.size <= TIMELINE_LOCAL_MEDIA_LIMIT)
        assertEquals(List(pageSize) { 480 }, tiered.take(pageSize).map { it.actualEdgePx })
        assertEquals(List(selected.size - pageSize) { 128 },
            tiered.drop(pageSize).map { it.actualEdgePx })
        assertEquals(selected.map { it.key }, tiered.map { it.key })
        assertEquals(selected.map { it.generationModified }, tiered.map { it.generationModified })
        assertEquals(64, selectViewportPrefetchSources(selected.take(2).map {
            ViewportPrefetchCandidate(it.copy(actualEdgePx = 64))
        }, 0).first().actualEdgePx)
    }

    @Test
    fun `ordinal progress is exact at start midpoint and end without floating identity`() {
        assertEquals(0, resolveTimelineOrdinalProgress(0, 100_000).value)
        assertEquals(499_994, resolveTimelineOrdinalProgress(49_999, 100_000).value)
        assertEquals(1_000_000, resolveTimelineOrdinalProgress(99_999, 100_000).value)
        assertEquals(0, resolveTimelineOrdinalProgress(0, 1).value)
    }

    @Test
    fun `same revision window remains renderable but cannot place for another generation`() {
        val values = listOf(item(40, startsDay = true), item(41))
        val replacement = GENERATION.copy(generationId = 2L)

        val oldWindow = TimelineLocalLayout(
            values = values.asPagingItems(GENERATION),
            expectedRevision = 7,
            expectedGenerationIdentity = replacement,
            globalItemCount = 25_000,
        )
        val replacementWindow = TimelineLocalLayout(
            values = values.asPagingItems(replacement),
            expectedRevision = 7,
            expectedGenerationIdentity = replacement,
            globalItemCount = 25_000,
        )

        assertTrue(oldWindow.revisionMatches)
        assertFalse(oldWindow.generationMatches)
        assertEquals(2, oldWindow.slots.count { it is TimelineLocalSlot.Media })
        assertTrue(replacementWindow.generationMatches)
    }

    @Test
    fun `sparse headers remain actual page dates not synthetic placeholders`() {
        val august30 = LocalDate.of(2026, 8, 30).toEpochDay()
        val august12 = LocalDate.of(2026, 8, 12).toEpochDay()
        val july4 = LocalDate.of(2026, 7, 4).toEpochDay()
        val january2 = LocalDate.of(2026, 1, 2).toEpochDay()
        val layout = layout(
            listOf(
                item(40, august30, startsDay = true),
                item(41, august12, startsDay = true),
                item(42, july4, startsDay = true),
                item(43, january2, startsDay = true),
            ),
            globalItemCount = 25_000,
        )

        assertEquals(
            listOf(august30, august12, july4, january2),
            layout.slots.filterIsInstance<TimelineLocalSlot.Header>().map { it.epochDay },
        )
    }

    @Test
    fun `a window beginning mid day preserves global row alignment and key mapping`() {
        val active = LocalDate.of(2026, 8, 30).toEpochDay()
        val index = TimelineDayIndex.Builder(7, "UTC").apply { append(active, 100) }.build()
        val navigation = TimelineNavigation(index, TimelineDirection.NEWEST_FIRST, 3, 115f, 436f, 4f, 4f, 40f, 4f)
        val first = item(40, active)
        val aligned = layout(listOf(first, item(41, active), item(42, active)), 100).aligned(navigation)
        assertEquals(TimelineLocalSlot.LeadingCells(1), aligned.slots.first())
        assertEquals(1, aligned.mediaSlot(first.media.key))
        assertEquals(first, aligned.mediaAtSlot(1))
    }

    private fun layout(
        values: List<TimelinePageItem>,
        globalItemCount: Int,
    ) = TimelineLocalLayout(
        values = values.asPagingItems(GENERATION),
        expectedRevision = 7,
        expectedGenerationIdentity = GENERATION,
        globalItemCount = globalItemCount,
    )

    private fun List<TimelinePageItem>.asPagingItems(
        generationIdentity: TimelineGenerationIdentity,
    ): List<TimelinePagingItem> = object : AbstractList<TimelinePagingItem>() {
        override val size: Int = this@asPagingItems.size

        override fun get(index: Int) = TimelinePagingItem(
            generationIdentity,
            this@asPagingItems[index],
        )
    }

    private fun item(
        ordinal: Int,
        epochDay: Long = 20,
        startsDay: Boolean = false,
    ): TimelinePageItem {
        val key = requireNotNull(
            MediaKey.create(
                "external_primary",
                MediaKind.IMAGE,
                ordinal.toLong() + 1,
            ).getOrNull(),
        )
        val tile = MediaTile(
            key = key,
            displayName = ordinal.toString(),
            mimeType = "image/jpeg",
            width = 10,
            height = 10,
            durationMillis = 0,
            timelineInstant = ordinal.toLong() + 1,
            dateAdded = ordinal.toLong() + 1,
            generationModified = 1,
            size = 1,
        )
        return TimelinePageItem(
            media = tile,
            position = TimelinePosition(tile.timelineInstant, tile.dateAdded, key),
            globalOrdinal = ordinal,
            presentationRevision = 7,
            epochDay = epochDay,
            startsEpochDay = startsDay,
        )
    }

    private class CountingPageList(
        override val size: Int,
        private val valueAt: (Int) -> TimelinePageItem,
    ) : AbstractList<TimelinePageItem>() {
        var accessCount = 0

        override fun get(index: Int): TimelinePageItem {
            accessCount += 1
            return valueAt(index)
        }
    }

    private companion object {
        val GENERATION = TimelineGenerationIdentity(
            1L,
            TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC"),
        )
    }
}
