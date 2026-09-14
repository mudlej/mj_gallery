package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.paging.PagingData
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.feature.browse.TimelineFractionMillionths
import com.mudlej.mjgallery.feature.browse.TimelineGenerationIdentity
import com.mudlej.mjgallery.feature.browse.TimelineScreenState
import com.mudlej.mjgallery.feature.browse.TimelineViewportAnchor
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.TimelineGeneration
import com.mudlej.mjgallery.library.TimelineReader
import com.mudlej.mjgallery.library.TimelineReaderCounters
import com.mudlej.mjgallery.library.TimelineReaderFailure
import com.mudlej.mjgallery.library.TimelineReaderSnapshot
import com.mudlej.mjgallery.library.TimelineResolvedTarget
import com.mudlej.mjgallery.library.TimelineTarget
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Round2TimelineViewModelTest {
    @Test
    fun refreshCompletionDuringOpenUsesLatestActivityWithoutReopeningTimeline() = runBlocking {
        val library = MutableStateFlow<LibraryState>(LibraryState.Ready(FULL, 100, 7, refreshing = true))
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var opens = 0
        val reader = object : SingleDayTimelineReader() {
            override suspend fun open(query: TimelineQuery, target: TimelineTarget): Either<TimelineReaderFailure, TimelineGeneration> {
                opens++
                started.complete(Unit)
                release.await()
                return generation(query, TimelinePosition(400, 390, key(40)), 10, flowOf(PagingData.empty())).right()
            }
            override fun counters() = EMPTY_COUNTERS
        }
        val store = ViewModelStore()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        lateinit var model: TimelineViewModel
        instrumentation.runOnMainSync {
            model = TimelineViewModel(library, reader, SavedStateHandle())
            store.put("refresh-timeline", model)
        }
        try {
            withTimeout(5_000) { started.await() }
            instrumentation.runOnMainSync { library.value = LibraryState.Ready(FULL, 100, 7) }
            release.complete(Unit)
            val initial = withTimeout(5_000) {
                model.presentation.first { it.state is TimelineScreenState.Content }
            }
            assertFalse((initial.state as TimelineScreenState.Content).refreshing)
            library.value = LibraryState.Ready(FULL, 100, 7, refreshing = true)
            withTimeout(5_000) {
                model.presentation.first { (it.state as? TimelineScreenState.Content)?.refreshing == true }
            }
            library.value = LibraryState.Ready(FULL, 100, 7)
            withTimeout(5_000) {
                model.presentation.first { (it.state as? TimelineScreenState.Content)?.refreshing == false }
            }
            assertSame(initial.pages, model.presentation.value.pages)
            assertEquals(1, opens)
        } finally {
            release.complete(Unit)
            instrumentation.runOnMainSync { store.clear() }
        }
    }

    @Test
    fun retryReopensReaderFailureAgainstUnchangedReadyProjection() = runBlocking {
        val restored = TimelineViewportAnchor(
            position = TimelinePosition(400, 390, key(40)),
            presentationRevision = 7,
            pixelOffset = -23,
            generationIdentity = TimelineGenerationIdentity(
                6L,
                TimelineQuery(
                    com.mudlej.mjgallery.domain.media.TimelineDirection.NEWEST_FIRST,
                    "UTC",
                ),
            ),
        )
        val savedState = SavedStateHandle().also { it.writeTimelineAnchor(restored) }
        val library = MutableStateFlow<LibraryState>(
            LibraryState.Ready(FULL, 100, presentationRevision = 7),
        )
        val reader = RecoveringReader(restored.position)
        lateinit var viewModel: TimelineViewModel
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            viewModel = TimelineViewModel(library, reader, savedState)
        }
        withTimeout(5_000) {
            viewModel.state.first { state -> state == TimelineScreenState.Unavailable }
        }

        InstrumentationRegistry.getInstrumentation().runOnMainSync { viewModel.retry() }
        val recovered = withTimeout(5_000) {
            viewModel.presentation.first { presentation -> presentation.generationId == 1L }
        }

        val expectedTarget = TimelineTarget.Media(
            restored.position.key,
            restored.position,
        )
        assertEquals(listOf(expectedTarget, expectedTarget), reader.targets)
        assertEquals(LibraryState.Ready(FULL, 100, presentationRevision = 7), library.value)
        assertEquals(7L, (recovered.state as TimelineScreenState.Content).presentationRevision)
    }

    @Test
    fun lateAnchorWithSamePresentationRevisionCannotOverwriteCurrentGeneration() = runBlocking {
        val savedState = SavedStateHandle()
        val settled = TimelinePosition(400, 390, key(40))
        lateinit var viewModel: TimelineViewModel
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            viewModel = TimelineViewModel(
                MutableStateFlow(LibraryState.Ready(FULL, 100, presentationRevision = 7)),
                ImmediateReader(settled),
                savedState,
            )
        }
        val presentation = withTimeout(5_000) {
            viewModel.presentation.first { current -> current.generationId == 1L }
        }
        val content = presentation.state as TimelineScreenState.Content
        assertEquals(
            Instant.ofEpochMilli(settled.timelineInstant)
                .atZone(content.generationIdentity.query.zoneId()).toLocalDate().toEpochDay(),
            requireNotNull(content.navigationIndex).epochDay(0),
        )
        val stale = TimelineViewportAnchor(
            position = settled,
            presentationRevision = 7,
            pixelOffset = 31,
            generationIdentity = content.generationIdentity.copy(generationId = 2L),
        )

        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            viewModel.updateViewportAnchor(stale)
        }
        assertNull(savedState.readTimelineAnchor())

        val current = stale.copy(generationIdentity = content.generationIdentity)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            viewModel.updateViewportAnchor(current)
        }
        assertEquals(current, savedState.readTimelineAnchor())
    }

    @Test
    fun processRestorationHandsAStaleMissingKeyToTheCurrentGeneration() = runBlocking {
        val restoredKey = key(40)
        val restored = TimelineViewportAnchor(
            position = TimelinePosition(400, 390, restoredKey),
            presentationRevision = 6,
            pixelOffset = -23,
            generationIdentity = TimelineGenerationIdentity(
                6L,
                TimelineQuery(com.mudlej.mjgallery.domain.media.TimelineDirection.NEWEST_FIRST, "UTC"),
            ),
        )
        val savedState = SavedStateHandle().also { state -> state.writeTimelineAnchor(restored) }
        val successor = TimelinePosition(390, 380, key(39))
        val reader = ImmediateReader(successor)
        lateinit var viewModel: TimelineViewModel

        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            viewModel = TimelineViewModel(
                MutableStateFlow(LibraryState.Ready(FULL, 100, presentationRevision = 7)),
                reader,
                savedState,
            )
        }
        val presentation = withTimeout(5_000) {
            viewModel.presentation.first { current -> current.generationId == 1L }
        }

        assertEquals(
            TimelineTarget.Media(restoredKey, restored.position),
            reader.lastTarget,
        )
        val content = presentation.state as TimelineScreenState.Content
        assertEquals(successor, content.settledPlacement?.position?.position)
        assertEquals(7L, content.settledPlacement?.position?.presentationRevision)
        assertEquals(-23, content.settledPlacement?.pixelOffset)
    }

    @Test
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun replacedGenerationsDoNotKeepPriorPagingFlowsAlive() = runBlocking {
        val reader = TrackingReader()
        lateinit var viewModel: TimelineViewModel
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            viewModel = TimelineViewModel(
                MutableStateFlow(LibraryState.Ready(FULL, 100, presentationRevision = 7)),
                reader,
                SavedStateHandle(),
            )
        }
        withTimeout(5_000) {
            viewModel.presentation.first { current -> current.generationId == 1L }
        }
        val collection = launch {
            viewModel.presentation
                .distinctUntilChanged { old, new -> old.pages === new.pages }
                .flatMapLatest { it.pages }
                .collect {}
        }
        withTimeout(5_000) { reader.activeCollections.first { count -> count == 1 } }

        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            viewModel.requestOrdinal(25)
        }
        withTimeout(5_000) {
            viewModel.presentation.first { current -> current.generationId == 2L }
        }

        try {
            withTimeout(5_000) { reader.collectionStarts.first { count -> count == 2L } }
            assertEquals(
                "Replacing the screen generation must cancel the prior Paging flow",
                1,
                reader.activeCollections.value,
            )
        } finally {
            reader.release.complete(Unit)
            withTimeout(5_000) { reader.activeCollections.first { count -> count == 0 } }
            collection.cancelAndJoin()
        }
    }

    private class ImmediateReader(
        private val settledPosition: TimelinePosition,
    ) : SingleDayTimelineReader() {
        var lastTarget: TimelineTarget? = null

        override suspend fun open(
            query: TimelineQuery,
            target: TimelineTarget,
        ): Either<TimelineReaderFailure, TimelineGeneration> {
            lastTarget = target
            return generation(
                query = query,
                resolvedPosition = settledPosition,
                globalOrdinal = 10,
                pages = flowOf(PagingData.empty()),
            ).right()
        }

        override fun counters() = EMPTY_COUNTERS
    }

    private class RecoveringReader(
        private val settledPosition: TimelinePosition,
    ) : SingleDayTimelineReader() {
        val targets = mutableListOf<TimelineTarget>()

        override suspend fun open(
            query: TimelineQuery,
            target: TimelineTarget,
        ): Either<TimelineReaderFailure, TimelineGeneration> {
            targets += target
            if (targets.size == 1) return TimelineReaderFailure.DATABASE_IO.left()
            return generation(
                query = query,
                resolvedPosition = settledPosition,
                globalOrdinal = 10,
                pages = flowOf(PagingData.empty()),
            ).right()
        }

        override fun counters() = EMPTY_COUNTERS
    }

    private class TrackingReader : SingleDayTimelineReader() {
        val activeCollections = MutableStateFlow(0)
        val openCount = MutableStateFlow(0L)
        val collectionStarts = MutableStateFlow(0L)
        val release = CompletableDeferred<Unit>()

        override suspend fun open(
            query: TimelineQuery,
            target: TimelineTarget,
        ): Either<TimelineReaderFailure, TimelineGeneration> {
            val sequence = openCount.value + 1L
            openCount.value = sequence
            val position = TimelinePosition(1_000L - sequence, 900L - sequence, key(sequence))
            return generation(
                query = query,
                resolvedPosition = position,
                globalOrdinal = (target as? TimelineTarget.Ordinal)?.value ?: sequence.toInt(),
                pages = flow {
                    collectionStarts.value += 1L
                    activeCollections.value += 1
                    try {
                        emit(PagingData.empty())
                        release.await()
                    } finally {
                        activeCollections.value -= 1
                    }
                },
            ).right()
        }

        override fun counters() = EMPTY_COUNTERS
    }

    private companion object {
        val FULL = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
        val EMPTY_COUNTERS = TimelineReaderCounters(0, 0, 0, 0, 0, 0, 0, 0, 0)

        fun key(id: Long): MediaKey = requireNotNull(
            MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull(),
        )

        fun generation(
            query: TimelineQuery,
            resolvedPosition: TimelinePosition,
            globalOrdinal: Int,
            pages: Flow<PagingData<TimelinePageItem>>,
        ): TimelineGeneration {
            val snapshot = TimelineReaderSnapshot(query, 7, 100)
            return TimelineGeneration(
                snapshot,
                TimelineResolvedTarget(resolvedPosition, globalOrdinal, snapshot),
                pages,
            )
        }
    }
}
