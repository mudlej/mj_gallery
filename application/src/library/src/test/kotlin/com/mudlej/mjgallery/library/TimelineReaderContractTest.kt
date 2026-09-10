package com.mudlej.mjgallery.library

import androidx.paging.PagingData
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import kotlinx.coroutines.flow.flowOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class TimelineReaderContractTest {
    @Test
    fun `consumer fake can construct one coherent successful generation`() {
        val query = TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")
        val snapshot = TimelineReaderSnapshot(query, presentationRevision = 7, itemCount = 100)
        val position = TimelinePosition(
            timelineInstant = 1_000,
            dateAdded = 1,
            key = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, 42).getOrNull()),
        )
        val resolved = TimelineResolvedTarget(position, globalOrdinal = 41, snapshot)

        val generation = TimelineGeneration(
            snapshot,
            resolved,
            flowOf(PagingData.empty()),
        )

        assertEquals(snapshot, generation.snapshot)
        assertEquals(resolved, generation.resolvedTarget)
        assertEquals(query, generation.query)
        assertEquals(7L, generation.presentationRevision)
        assertEquals(100, generation.itemCount)
    }

    @Test
    fun `ordinal identity and generation results cannot mix snapshots`() {
        val query = TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")
        val snapshot = TimelineReaderSnapshot(query, presentationRevision = 7, itemCount = 100)
        val other = snapshot.copy(presentationRevision = 8)
        val position = TimelinePosition(
            timelineInstant = 1_000,
            dateAdded = 1,
            key = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, 42).getOrNull()),
        )

        assertEquals(41, TimelineTarget.Ordinal(41, snapshot).value)
        assertThrows<IllegalArgumentException> { TimelineTarget.Ordinal(100, snapshot) }
        assertThrows<IllegalArgumentException> {
            TimelineGeneration(
                snapshot,
                TimelineResolvedTarget(position, 41, other),
                flowOf(PagingData.empty()),
            )
        }
        assertThrows<IllegalArgumentException> {
            TimelineGeneration(snapshot, null, flowOf(PagingData.empty()))
        }
        assertThrows<IllegalArgumentException> { TimelineTarget.Fraction(Double.NaN) }
        assertThrows<IllegalArgumentException> {
            TimelineTarget.Media(position.key, position.copy(key = requireNotNull(
                MediaKey.create("external_primary", MediaKind.IMAGE, 43).getOrNull(),
            )))
        }
    }
}
