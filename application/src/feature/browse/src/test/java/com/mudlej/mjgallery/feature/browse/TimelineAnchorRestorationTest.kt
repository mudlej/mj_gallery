package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import arrow.core.Either
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.TimelineGeneration
import com.mudlej.mjgallery.library.TimelineReader
import com.mudlej.mjgallery.library.TimelineReaderCounters
import com.mudlej.mjgallery.library.TimelineReaderFailure
import com.mudlej.mjgallery.library.TimelineReaderSnapshot
import com.mudlej.mjgallery.library.TimelineResolvedTarget
import com.mudlej.mjgallery.library.TimelineTarget
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class TimelineAnchorRestorationTest {
    companion object {
        init {
            System.setProperty("kotlinx.coroutines.fast.service.loader", "false")
        }
    }

    private val full = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
    private val query = TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")

    @Test
    fun `restored start anchor stays at start when a new item arrives`() = runBlocking {
        val first = position(42)
        val saved = SavedStateHandle()
        saved.writeTimelineAnchor(TimelineViewportAnchor(first, 7, 0,
            TimelineGenerationIdentity(9, query), globalOrdinal = 0))
        assertEquals(true, saved.get<Boolean>(SAVED_AT_START))
        val library = MutableStateFlow<LibraryState>(LibraryState.Ready(full, 100, 7))
        val reader = Reader(library, first)
        val model = TimelineViewModel(library, reader, saved)
        try {
            val restored = model.awaitContent(1)
            assertEquals(listOf<TimelineTarget>(TimelineTarget.Start), reader.targets)
            assertEquals(0, restored.settledPlacement?.position?.globalOrdinal)

            library.value = LibraryState.Ready(full, 101, 8)
            val reopened = model.awaitContent(2)
            assertEquals(TimelineTarget.Start, reader.targets.last())
            assertEquals(0, reopened.settledPlacement?.position?.globalOrdinal)
        } finally {
            model.viewModelScope.cancel()
        }
    }

    @Test
    fun `restored scrolled anchor returns to its item`() = runBlocking {
        val item = position(40)
        val saved = SavedStateHandle()
        val anchor = TimelineViewportAnchor(item, 7, -19, TimelineGenerationIdentity(9, query), globalOrdinal = 5)
        saved.writeTimelineAnchor(anchor)
        assertEquals(anchor.copy(globalOrdinal = null), saved.readTimelineAnchor())
        val library = MutableStateFlow<LibraryState>(LibraryState.Ready(full, 100, 7))
        val reader = Reader(library, item)
        val model = TimelineViewModel(library, reader, saved)
        try {
            val restored = model.awaitContent(1)
            assertEquals(listOf<TimelineTarget>(TimelineTarget.Media(item.key, item)), reader.targets)
            assertEquals(item.key, restored.settledPlacement?.position?.position?.key)
            assertEquals(-19, restored.settledPlacement?.pixelOffset)
        } finally {
            model.viewModelScope.cancel()
        }
    }

    @Test
    fun `legacy anchor without a saved ordinal restores to its item`() = runBlocking {
        val item = position(40)
        val anchor = TimelineViewportAnchor(item, 7, -19, TimelineGenerationIdentity(9, query))
        val saved = SavedStateHandle()
        saved.writeTimelineAnchor(anchor)
        saved.remove<Boolean>(SAVED_AT_START)
        assertEquals(anchor, saved.readTimelineAnchor())
        val library = MutableStateFlow<LibraryState>(LibraryState.Ready(full, 100, 7))
        val reader = Reader(library, item)
        val model = TimelineViewModel(library, reader, saved)
        try {
            model.awaitContent(1)
            assertEquals(listOf<TimelineTarget>(TimelineTarget.Media(item.key, item)), reader.targets)
        } finally {
            model.viewModelScope.cancel()
        }
    }

    private suspend fun TimelineViewModel.awaitContent(generation: Long): TimelineScreenState.Content =
        withTimeout(5_000) {
            presentation.first { it.generationId == generation && it.state is TimelineScreenState.Content }
                .state as TimelineScreenState.Content
        }

    private inner class Reader(
        private val library: MutableStateFlow<LibraryState>,
        private val first: TimelinePosition,
    ) : TimelineReader {
        val targets = mutableListOf<TimelineTarget>()

        override suspend fun open(
            query: TimelineQuery,
            target: TimelineTarget,
        ): Either<TimelineReaderFailure, TimelineGeneration> {
            targets += target
            val ready = library.value as LibraryState.Ready
            val snapshot = TimelineReaderSnapshot(query, ready.presentationRevision, ready.itemCount)
            val resolved = when (target) {
                is TimelineTarget.Media -> TimelineResolvedTarget(target.fallbackPosition, 1, snapshot)
                else -> TimelineResolvedTarget(first, 0, snapshot)
            }
            return TimelineGeneration(snapshot, resolved, flowOf(PagingData.empty())).right()
        }

        override suspend fun prepareNavigation(query: TimelineQuery): Either<TimelineReaderFailure, TimelineDayIndex> {
            val ready = library.value as LibraryState.Ready
            return TimelineDayIndex.Builder(ready.presentationRevision, query.dayZoneId).apply {
                append(0, ready.itemCount)
            }.build().right()
        }

        override fun counters() = TimelineReaderCounters(0, 0, 0, 0, 0, 0, 0, 0, 0)
    }

    private fun position(id: Long) = TimelinePosition(1_000, 1,
        requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()))
}
