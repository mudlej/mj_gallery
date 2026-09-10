package com.mudlej.mjgallery.feature.browse

import androidx.paging.PagingData
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.library.TimelineGeneration
import com.mudlej.mjgallery.library.TimelineReader
import com.mudlej.mjgallery.library.TimelineReaderCounters
import com.mudlej.mjgallery.library.TimelineReaderSnapshot
import com.mudlej.mjgallery.library.TimelineResolvedTarget
import com.mudlej.mjgallery.library.TimelineTarget
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TimelineReaderConsumerFakeTest {
    @Test
    fun `consumer fake constructs public successful reader values directly`() = runBlocking {
        val query = TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")
        val generation = requireNotNull(ConsumerFake().open(query).getOrNull())

        assertEquals(query, generation.snapshot.query)
        assertEquals(42L, generation.resolvedTarget?.position?.key?.mediaStoreId)
        assertEquals(41, generation.resolvedTarget?.globalOrdinal)
    }

    private class ConsumerFake : TimelineReader {
        override suspend fun open(
            query: TimelineQuery,
            target: TimelineTarget,
        ) = generation(query).right()

        override suspend fun prepareNavigation(query: TimelineQuery) =
            TimelineDayIndex.Builder(7, query.timeZoneId).apply { append(0, 100) }.build().right()

        override fun counters() = TimelineReaderCounters(0, 0, 0, 0, 0, 0, 0, 0, 0)

        private fun generation(query: TimelineQuery): TimelineGeneration {
            val snapshot = TimelineReaderSnapshot(query, presentationRevision = 7, itemCount = 100)
            val position = TimelinePosition(
                timelineInstant = 1_000,
                dateAdded = 1,
                key = requireNotNull(
                    MediaKey.create("external_primary", MediaKind.IMAGE, 42).getOrNull(),
                ),
            )
            return TimelineGeneration(
                snapshot,
                TimelineResolvedTarget(position, globalOrdinal = 41, snapshot),
                flowOf(PagingData.empty()),
            )
        }
    }
}
