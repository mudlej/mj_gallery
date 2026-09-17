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
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.feature.browse.TimelineNavigationPosition
import com.mudlej.mjgallery.feature.browse.TimelineNavigationRequest
import com.mudlej.mjgallery.feature.browse.TimelineNavigationStatus
import com.mudlej.mjgallery.feature.browse.TimelineScreenState
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.TimelineGeneration
import com.mudlej.mjgallery.library.TimelineReaderSnapshot
import com.mudlej.mjgallery.library.TimelineReaderCounters
import com.mudlej.mjgallery.library.TimelineReaderFailure
import com.mudlej.mjgallery.library.TimelineResolvedTarget
import com.mudlej.mjgallery.library.TimelineTarget
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineNavigationRequestTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun latestAcceptedCursorRejectsOlderRequestsBeforeTheyCanOpenOrPlace() = withModel { model, reader ->
        val accepted = request(model, 10, 50)
        assertEquals(accepted, onMainResult { model.navigate(accepted) })
        val current = awaitContent(model) { it.settledPlacement?.navigationRequestId == 10L }
        val opens = reader.targets.size

        val older = request(model, 9, 60).copy(
            generationIdentity = current.generationIdentity,
        )
        assertNull(onMainResult { model.navigate(older) })
        assertEquals(opens, reader.targets.size)
        assertEquals(10L, content(model).settledPlacement?.navigationRequestId)
    }

    @Test
    fun acceptedLocalCursorAndReflowPlaceWithoutOpeningAnotherReaderGeneration() = withModel { model, reader ->
        val initial = content(model)
        val initialPosition = requireNotNull(initial.settledPlacement).position.position
        val localAnchor = com.mudlej.mjgallery.feature.browse.TimelineViewportAnchor(
            initialPosition,
            initial.presentationRevision,
            -11,
            initial.generationIdentity,
        )
        val local = request(model, 1, 0).copy(localAnchor = localAnchor)
        val opens = reader.targets.size

        assertEquals(local, onMainResult { model.navigate(local) })
        assertEquals(opens, reader.targets.size)
        assertEquals(-local.position.scrollOffset, content(model).settledPlacement?.pixelOffset)
        val placement = requireNotNull(content(model).settledPlacement)
        val wrongKey = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, 999).getOrNull())
        val measured = localAnchor.copy(globalOrdinal = 0)
        assertFalse(onMainResult {
            model.acknowledgePlacementFromRoute(
                null,
                placement.placementId,
                measured.copy(position = TimelinePosition(999, 999, wrongKey)),
            )
        })
        assertEquals(placement, content(model).settledPlacement)
        assertTrue(onMainResult {
            model.acknowledgePlacementFromRoute(null, placement.placementId, measured)
        })
        assertEquals(TimelineNavigationStatus.PLACED, content(model).navigationRequest?.status)

        val reflow = com.mudlej.mjgallery.feature.browse.TimelineReflowTarget(
            localAnchor.copy(pixelOffset = -23),
            globalOrdinal = 0,
        )
        assertTrue(onMainResult { model.requestReflow(reflow) })
        assertEquals(opens, reader.targets.size)
        assertEquals(-23, content(model).settledPlacement?.pixelOffset)
        assertNull(content(model).navigationRequest)
    }

    @Test
    fun localHandleRequestStaysPendingUntilItsMatchingMeasuredRowIsAcknowledged() = withModel { model, reader ->
        val initial = content(model)
        val localAnchor = TimelineViewportAnchor(
            requireNotNull(initial.settledPlacement).position.position,
            initial.presentationRevision,
            -11,
            initial.generationIdentity,
            0,
        )
        val request = request(model, 1, 0).copy(
            localAnchor = localAnchor,
            contentFraction = 0.5f,
            handleFraction = 0.5f,
        )
        val opens = reader.targets.size

        assertEquals(request, onMainResult { model.navigate(request) })
        assertEquals(opens, reader.targets.size)
        assertNull(content(model).settledPlacement)
        assertEquals(TimelineNavigationStatus.PENDING, content(model).navigationRequest?.status)
        assertFalse(onMainResult {
            model.acknowledgeLocalNavigationFromRoute(null, request.requestId + 1, localAnchor)
        })
        assertTrue(onMainResult {
            model.acknowledgeLocalNavigationFromRoute(
                null,
                request.requestId,
                localAnchor.copy(pixelOffset = -23),
            )
        })
        assertEquals(TimelineNavigationStatus.PLACED, content(model).navigationRequest?.status)
    }

    @Test
    fun interruptedLocalHandleMeasurementBecomesAPlacementWhenTheRouteReattaches() = withModel { model, _ ->
        val attachment = onMainResult { model.routeAttached() }
        val initial = content(model)
        val localAnchor = TimelineViewportAnchor(
            requireNotNull(initial.settledPlacement).position.position,
            initial.presentationRevision,
            -11,
            initial.generationIdentity,
            0,
        )
        val request = request(model, 1, 0).copy(
            localAnchor = localAnchor,
            contentFraction = 0.5f,
            handleFraction = 0.5f,
        )
        onMain {
            assertEquals(request, model.navigateFromRoute(attachment.attachmentId, request))
            model.routeDetached(attachment.attachmentId)
            model.routeAttached()
        }

        val restored = content(model)
        assertEquals(request.requestId, restored.settledPlacement?.navigationRequestId)
        assertEquals(request.position.globalOrdinal, restored.settledPlacement?.position?.globalOrdinal)
        assertEquals(TimelineNavigationStatus.PENDING, restored.navigationRequest?.status)
    }

    @Test
    fun retryKeepsTheExactFailedNavigationContract() = withModel { model, reader ->
        val navigation = request(model, 70, 50).copy(position = request(model, 70, 50).position.copy(header = true, scrollOffset = 17))
        onMain { model.navigate(navigation) }
        val failed = awaitContent(model) { it.settledPlacement?.navigationRequestId == 70L }
        onMain { model.rejectPlacement(failed.settledPlacement!!.placementId); model.retry() }
        val retried = awaitContent(model) { it.generationIdentity.generationId == 3L }
        assertEquals(navigation.position, retried.navigationRequest?.position)
        assertEquals(-17, retried.settledPlacement!!.pixelOffset)
        assertTrue(requireNotNull(retried.settledPlacement).header)
        onMain {
            model.acknowledgePlacementFromRoute(
                null,
                requireNotNull(retried.settledPlacement).placementId,
                measured(retried),
            )
        }
        assertEquals(false, content(model).refreshFailed)
        assertEquals(50, (reader.targets.last() as TimelineTarget.Ordinal).value)
        assertEquals(snapshot(content(model)), (reader.targets.last() as TimelineTarget.Ordinal).snapshot)
    }

    @Test
    fun libraryFailureClearsOnSameRevisionAndLocalMovementCannotClearIt() = runBlocking {
        val reader = Reader()
        val store = ViewModelStore()
        val ready = LibraryState.Ready(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL), 100, 7)
        val library = MutableStateFlow<LibraryState>(ready)
        lateinit var model: TimelineViewModel
        onMain { model = TimelineViewModel(library, reader, SavedStateHandle()); store.put("test", model) }
        try {
            val first = awaitContent(model) { it.navigationIndex != null }
            onMain { library.value = ready.copy(refreshFailed = true) }
            awaitContent(model) { it.refreshFailed }
            val local = com.mudlej.mjgallery.feature.browse.TimelineViewportAnchor(first.settledPlacement!!.position.position, 7, 0, first.generationIdentity)
            onMain { model.navigate(request(model, 1, 0).copy(localAnchor = local)) }
            assertTrue(content(model).refreshFailed)
            onMain { library.value = ready }
            awaitContent(model) { !it.refreshFailed }
            assertEquals(listOf(TimelineTarget.Start), reader.targets.toList())
            assertEquals(first.generationIdentity, content(model).generationIdentity)
        } finally { onMain { store.clear() } }
    }

    @Test
    fun metadataPreparationDoesNotGateTheInitialPageOrReopenItWhenReady() = withModel(Reader(true), false) { model, reader ->
        withTimeout(5_000) { reader.metadataStarted.await() }
        assertNull(content(model).navigationIndex)
        assertEquals(listOf(TimelineTarget.Start), reader.targets.toList())
        val generation = content(model).generationIdentity
        reader.allowMetadata.complete(Unit)
        val prepared = awaitContent(model) { it.navigationIndex != null }
        assertEquals(generation, prepared.generationIdentity)
        assertEquals(1, reader.targets.size)
    }

    @Test
    fun restoredMediaOpensWhileNavigationMetadataIsPending() = runBlocking {
        val reader = Reader(holdMetadata = true)
        val store = ViewModelStore()
        val query = TimelineQuery(
            com.mudlej.mjgallery.domain.media.TimelineDirection.NEWEST_FIRST,
            "UTC",
        )
        val key = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, 42).getOrNull())
        val restored = com.mudlej.mjgallery.feature.browse.TimelineViewportAnchor(
            TimelinePosition(1_000, 1, key),
            presentationRevision = 7,
            pixelOffset = -23,
            generationIdentity = com.mudlej.mjgallery.feature.browse.TimelineGenerationIdentity(1, query),
        )
        val savedState = SavedStateHandle().also { it.writeTimelineAnchor(restored) }
        lateinit var model: TimelineViewModel
        onMain {
            model = TimelineViewModel(
                MutableStateFlow(
                    LibraryState.Ready(
                        MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL),
                        itemCount = 100,
                        presentationRevision = 7,
                    ),
                ),
                reader,
                savedState,
            )
            store.put("test", model)
        }
        try {
            withTimeout(5_000) { reader.metadataStarted.await() }
            withTimeout(5_000) {
                while (reader.targets.none { it is TimelineTarget.Media }) {
                    kotlinx.coroutines.yield()
                }
            }
            val content = awaitContent(model) { it.settledPlacement != null }
            assertEquals(restored.position.key, content.settledPlacement?.position?.position?.key)
            assertEquals(restored.pixelOffset, content.settledPlacement?.pixelOffset)
            assertNull(content.navigationIndex)
        } finally {
            reader.allowMetadata.complete(Unit)
            onMain { store.clear() }
        }
    }

    @Test
    fun newerGlobalIntentFromTheStillRenderedSourceFrameSupersedesAnUnplacedGeneration() = withModel { model, reader ->
        val rendered = content(model)
        val first = request(model, 1, 50)
        onMain { model.navigate(first) }
        val intermediate = awaitContent(model) { it.settledPlacement?.navigationRequestId == 1L }
        val newer = first.copy(requestId = 2, position = first.position.copy(globalOrdinal = 80),
            localAnchor = com.mudlej.mjgallery.feature.browse.TimelineViewportAnchor(
                rendered.settledPlacement!!.position.position, rendered.presentationRevision, 0, rendered.generationIdentity))
        onMain { model.navigate(newer) }
        val current = awaitContent(model) { it.settledPlacement?.navigationRequestId == 2L }
        assertEquals(listOf(null, 50, 80), reader.targets.map { (it as? TimelineTarget.Ordinal)?.value })
        assertTrue(reader.targets.filterIsInstance<TimelineTarget.Ordinal>().all { it.snapshot == snapshot(current) })
        assertEquals(80, current.settledPlacement!!.position.globalOrdinal)
        assertEquals(3L, current.generationIdentity.generationId)
        onMain { model.navigate(newer.copy(requestId = 3, generationIdentity = intermediate.generationIdentity,
            position = newer.position.copy(globalOrdinal = 90))) }
        val latest = awaitContent(model) { it.settledPlacement?.navigationRequestId == 3L }
        assertEquals(90, latest.settledPlacement!!.position.globalOrdinal)
        assertEquals(4L, latest.generationIdentity.generationId)
    }

    @Test
    fun latestDeepIntentCancelsObsoleteOpenWithoutFirstPlacementOrAcknowledgementGate() = withModel { model, reader ->
        val initialPlacement = content(model).settledPlacement!!.placementId
        onMain { model.navigate(request(model, 1, 10)) }
        withTimeout(5_000) { reader.blocked.await() }
        onMain { model.navigate(request(model, 2, 80)) }
        withTimeout(5_000) { reader.cancelled.await() }
        val latest = awaitContent(model) { it.settledPlacement?.navigationRequestId == 2L }
        assertEquals(listOf(null, 10, 80), reader.targets.map { (it as? TimelineTarget.Ordinal)?.value })
        assertTrue(reader.targets.filterIsInstance<TimelineTarget.Ordinal>().all { it.snapshot == snapshot(latest) })
        onMain { model.acknowledgePlacementFromRoute(null, initialPlacement, measured(latest)) }
        assertEquals(latest.settledPlacement, content(model).settledPlacement)
        assertEquals(2L, latest.generationIdentity.generationId)
        assertEquals(80, latest.settledPlacement!!.position.globalOrdinal)
        onMain {
            model.acknowledgePlacementFromRoute(
                null,
                requireNotNull(latest.settledPlacement).placementId,
                measured(latest),
            )
        }
        assertEquals(TimelineNavigationStatus.PLACED, content(model).navigationRequest?.status)
    }

    @Test
    fun readerFailureNullPlacementAndMismatchedDateReleasePendingAndAllowNextIntent() = withModel { model, reader ->
        for (ordinal in listOf(20, 30, 40)) {
            onMain { model.navigate(request(model, ordinal.toLong(), ordinal)) }
            awaitContent(model) { (reader.targets.last() as? TimelineTarget.Ordinal)?.value == ordinal && it.navigationRequest?.status == TimelineNavigationStatus.FAILED && it.navigationFailed }
            assertNull(content(model).settledPlacement)
        }
        onMain { model.navigate(request(model, 99, 90)) }
        assertNotNull(awaitContent(model) { it.settledPlacement?.navigationRequestId == 99L }.settledPlacement)
    }

    @Test
    fun staleRequestGenerationRevisionAndPlacementCannotOverwriteCurrentState() = withModel { model, reader ->
        val stale = request(model, 1, 50)
        onMain { model.navigate(stale.copy(presentationRevision = 6)) }
        assertEquals(1, reader.targets.size)
        onMain { model.navigate(request(model, 2, 60)) }
        val current = awaitContent(model) { it.settledPlacement?.navigationRequestId == 2L }
        onMain {
            model.navigate(stale)
            model.rejectPlacement(current.settledPlacement!!.placementId - 1)
        }
        assertEquals(current, content(model))
        assertEquals(2, reader.targets.size)
    }

    private fun request(model: TimelineViewModel, id: Long, ordinal: Int): TimelineNavigationRequest {
        val content = content(model)
        return TimelineNavigationRequest(id, content.generationIdentity, content.presentationRevision,
            TimelineNavigationPosition(content.navigationIndex!!.epochDay(0), ordinal, 0, false))
    }

    private fun withModel(reader: Reader = Reader(), awaitMetadata: Boolean = true, test: suspend (TimelineViewModel, Reader) -> Unit) = runBlocking {
        val store = ViewModelStore()
        lateinit var model: TimelineViewModel
        onMain {
            model = TimelineViewModel(MutableStateFlow(LibraryState.Ready(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL), 100, 7)), reader, SavedStateHandle())
            store.put("test", model)
        }
        try {
            awaitContent(model) { !awaitMetadata || it.navigationIndex != null }
            test(model, reader)
        } finally {
            onMain { store.clear() }
        }
    }

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)
    private fun <T> onMainResult(block: () -> T): T {
        var result: T? = null
        instrumentation.runOnMainSync { result = block() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }
    private fun content(model: TimelineViewModel) = model.presentation.value.state as TimelineScreenState.Content
    private fun snapshot(content: TimelineScreenState.Content) = TimelineReaderSnapshot(
        content.generationIdentity.query,
        content.presentationRevision,
        content.itemCount,
    )
    private fun measured(content: TimelineScreenState.Content): TimelineViewportAnchor {
        val placement = requireNotNull(content.settledPlacement)
        return TimelineViewportAnchor(
            placement.position.position,
            content.presentationRevision,
            placement.pixelOffset,
            content.generationIdentity,
            placement.position.globalOrdinal,
        )
    }
    private suspend fun awaitContent(model: TimelineViewModel, predicate: (TimelineScreenState.Content) -> Boolean): TimelineScreenState.Content =
        withTimeout(5_000) { model.presentation.first { (it.state as? TimelineScreenState.Content)?.let(predicate) == true }.state as TimelineScreenState.Content }

    private class Reader(private val holdMetadata: Boolean = false) : SingleDayTimelineReader() {
        val targets = CopyOnWriteArrayList<TimelineTarget>()
        val blocked = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val metadataStarted = CompletableDeferred<Unit>()
        val allowMetadata = CompletableDeferred<Unit>()
        override suspend fun prepareNavigation(query: TimelineQuery) = run {
            metadataStarted.complete(Unit)
            if (holdMetadata) allowMetadata.await()
            super.prepareNavigation(query)
        }
        override suspend fun open(query: TimelineQuery, target: TimelineTarget): Either<TimelineReaderFailure, TimelineGeneration> {
            targets += target
            val ordinal = (target as? TimelineTarget.Ordinal)?.value ?: 0
            if (ordinal == 10) {
                blocked.complete(Unit)
                try { CompletableDeferred<Unit>().await() } finally { cancelled.complete(Unit) }
            }
            if (ordinal == 20) return TimelineReaderFailure.DATABASE_IO.left()
            val media = target as? TimelineTarget.Media
            val key = media?.key ?: requireNotNull(
                MediaKey.create("external_primary", MediaKind.IMAGE, ordinal + 1L).getOrNull(),
            )
            val position = media?.fallbackPosition ?: TimelinePosition(
                if (ordinal == 40) 864_000_000 else 1_000,
                1,
                key,
            )
            if (ordinal == 30) return TimelineReaderFailure.STALE_GENERATION.left()
            val snapshot = TimelineReaderSnapshot(query, 7, 100)
            val resolved = TimelineResolvedTarget(position, ordinal, snapshot)
            val generation = TimelineGeneration(
                snapshot,
                resolved,
                flowOf(PagingData.empty()),
            )
            return generation.right()
        }
        override fun counters() = TimelineReaderCounters(0, 0, 0, 0, 0, 0, 0, 0, 0)
    }
}
