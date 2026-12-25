package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.domain.media.ViewerReturnOutcome
import com.mudlej.mjgallery.domain.media.ViewerReturnRequest
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.LibraryVisibility
import com.mudlej.mjgallery.library.TimelineGeneration
import com.mudlej.mjgallery.library.TimelineReader
import com.mudlej.mjgallery.library.TimelineReaderCounters
import com.mudlej.mjgallery.library.TimelineReaderFailure
import com.mudlej.mjgallery.library.TimelineReaderSnapshot
import com.mudlej.mjgallery.library.TimelineResolvedTarget
import com.mudlej.mjgallery.library.TimelineTarget
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class TimelineCollectionStateTest {
    companion object { init { System.setProperty("kotlinx.coroutines.fast.service.loader", "false") } }

    private val scope = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
    private val visibility = LibraryVisibility(1, mapOf("external_primary" to "volume"))
    private val library = MutableStateFlow<LibraryState>(LibraryState.Ready(scope, 100, 7, visibility = visibility))
    private val album = MediaCollectionMembership.Album(AlbumId("external_primary", "Pictures/Trips/"))
    private val position = TimelinePosition(1000, 1, checkNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull()))
    private val reader = Reader()
    private val models = mutableListOf<TimelineViewModel>()

    @AfterEach fun close() = models.forEach { it.viewModelScope.cancel() }

    @Test fun `album generation owns its count while real library authority stays global`() {
        val authority = library.value
        val model = model()
        val content = content(model)
        assertEquals(3, content.itemCount)
        assertEquals(100, content.libraryItemCount)
        assertEquals(3, content.navigationIndex?.itemCount)
        assertTrue(content.matches(library.value))
        assertSame(authority, library.value)
        val attachment = model.routeAttached().attachmentId
        val placement = checkNotNull(content.settledPlacement)
        assertTrue(model.acknowledgePlacementFromRoute(attachment, placement.placementId,
            TimelineViewportAnchor(position, 7, 0, content.generationIdentity, 0)))
        assertFalse(content.matches((authority as LibraryState.Ready).copy(itemCount = 101)))
    }

    @Test fun `empty album is empty inside a nonempty library and resolves viewer return`() {
        reader.count = 0
        val model = model()
        assertEquals(TimelineScreenState.Empty(TimelineEmptyReason.NO_ACCESSIBLE_MEDIA, scope), model.presentation.value.state)
        model.returnFromViewer(ViewerReturnRequest("empty", MediaCollection(album), position))
        assertEquals(ViewerReturnOutcome.TERMINAL_FALLBACK, model.viewerReturn.value?.receipt?.outcome)
        reader.count = 3
        reader.revision = 8
        library.value = (library.value as LibraryState.Ready).copy(presentationRevision = 8)
        assertEquals(3, content(model).itemCount)
    }

    @Test fun `album read failures stay recoverable and retry does not require a library emission`() {
        for (failure in TimelineReaderFailure.entries) {
            reader.failure = failure
            val model = model()
            val expected = if (failure == TimelineReaderFailure.NOT_READY) TimelineScreenState.Opening else TimelineScreenState.Unavailable
            assertEquals(expected, model.presentation.value.state, failure.name)
            model.returnFromViewer(ViewerReturnRequest(failure.name, MediaCollection(album), position))
            assertEquals(ViewerReturnOutcome.TERMINAL_FALLBACK, model.viewerReturn.value?.receipt?.outcome)
            reader.failure = null
            model.retry()
            assertEquals(3, content(model).itemCount, failure.name)
            assertTrue(content(model).matches(library.value))
        }
    }

    @Test fun `album order still being prepared shows loading and opens by itself on the republished revision`() {
        val model = model()
        assertEquals(3, content(model).itemCount)
        reader.failure = TimelineReaderFailure.NOT_READY
        model.updateSort(MediaSortField.NAME, TimelineDirection.OLDEST_FIRST)
        assertEquals(TimelineScreenState.Opening, model.presentation.value.state)
        reader.failure = null
        reader.revision = 8
        library.value = (library.value as LibraryState.Ready).copy(presentationRevision = 8)
        assertEquals(3, content(model).itemCount)
        assertEquals(MediaSortField.NAME, content(model).generationIdentity.query.field)
    }

    @Test fun `changing the order keeps the shown items until the new order is read`() {
        val model = model()
        val shown = content(model)
        val gate = CompletableDeferred<Unit>()
        reader.gate = gate
        model.updateSort(MediaSortField.NAME, TimelineDirection.OLDEST_FIRST)
        val waiting = content(model)
        assertEquals(shown.generationIdentity, waiting.generationIdentity)
        assertEquals(shown.initialItems, waiting.initialItems)
        assertTrue(waiting.contentOutdated)
        assertFalse(waiting.refreshing)
        gate.complete(Unit)
        val sorted = content(model)
        assertEquals(MediaSortField.NAME, sorted.generationIdentity.query.field)
        assertFalse(sorted.contentOutdated)
    }

    @Test fun `an order that cannot be read ends in the unavailable state and not in the old order`() {
        val model = model()
        content(model)
        reader.failure = TimelineReaderFailure.STALE_GENERATION
        model.updateSort(MediaSortField.NAME, TimelineDirection.OLDEST_FIRST)
        assertEquals(TimelineScreenState.Unavailable, model.presentation.value.state)
        reader.failure = null
        model.retry()
        assertEquals(MediaSortField.NAME, content(model).generationIdentity.query.field)
    }

    @Test fun `an order that never becomes ready ends in the unavailable state with retry`() {
        reader.failure = TimelineReaderFailure.NOT_READY
        val model = TimelineViewModel(library, reader, SavedStateHandle(), album, grace = 50).also(models::add)
        assertEquals(TimelineScreenState.Opening, model.presentation.value.state)
        val deadline = System.nanoTime() + 5_000_000_000
        while (model.presentation.value.state != TimelineScreenState.Unavailable && System.nanoTime() < deadline) Thread.sleep(10)
        assertEquals(TimelineScreenState.Unavailable, model.presentation.value.state)
        reader.failure = null
        model.retry()
        assertEquals(3, content(model).itemCount)
    }

    @Test fun `empty partial album preserves selected scope and failed empty refresh is not claimed empty`() {
        reader.count = 0
        val partial = MediaAccessScope(MediaGrant.SELECTED, MediaGrant.SELECTED)
        library.value = LibraryState.Ready(partial, 100, 7)
        val model = model()
        assertEquals(TimelineScreenState.Empty(TimelineEmptyReason.SELECTED_SET_EMPTY, partial), model.presentation.value.state)
        library.value = (library.value as LibraryState.Ready).copy(refreshFailed = true)
        model.retry()
        assertEquals(TimelineScreenState.Unavailable, model.presentation.value.state)
    }

    @Test fun `index count mismatch never enables navigation and Retry prepares matching metadata`() {
        reader.indexCount = 2
        val model = model()
        assertNull(content(model).navigationIndex)
        assertTrue(content(model).navigationUnavailable)
        reader.indexCount = 3
        model.retry()
        assertEquals(3, content(model).navigationIndex?.itemCount)
        assertFalse(content(model).navigationUnavailable)
    }

    @Test fun `global Timeline still rejects a count mismatch and album rejects foreign revision`() {
        val timeline = model(MediaCollectionMembership.Timeline)
        assertEquals(TimelineScreenState.Unavailable, timeline.presentation.value.state)
        reader.revision = 8
        val albumModel = model()
        assertEquals(TimelineScreenState.Unavailable, albumModel.presentation.value.state)
        reader.revision = 7
        albumModel.retry()
        assertTrue(content(albumModel).matches(library.value))
    }

    @Test fun `late old generation cannot publish after real authority moves`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        reader.gate = gate
        val model = model()
        assertEquals(TimelineScreenState.Opening, model.presentation.value.state)
        reader.gate = null
        reader.revision = 8
        reader.count = 4
        library.value = (library.value as LibraryState.Ready).copy(itemCount = 101, presentationRevision = 8)
        assertEquals(4, content(model).itemCount)
        gate.complete(Unit)
        assertEquals(8, content(model).presentationRevision)
        assertEquals(101, content(model).libraryItemCount)
        library.value = LibraryState.Denied(MediaAccessScope(MediaGrant.DENIED, MediaGrant.DENIED))
        assertTrue(model.presentation.value.state is TimelineScreenState.PermissionRequired)
    }

    private fun model(membership: MediaCollectionMembership = album) =
        TimelineViewModel(library, reader, SavedStateHandle(), membership).also(models::add)

    private fun content(model: TimelineViewModel) = model.presentation.value.state as TimelineScreenState.Content

    private inner class Reader : TimelineReader {
        var count = 3
        var indexCount: Int? = null
        var revision = 7L
        var failure: TimelineReaderFailure? = null
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun open(query: TimelineQuery, target: TimelineTarget): Either<TimelineReaderFailure, TimelineGeneration> {
            val snapshot = TimelineReaderSnapshot(query, revision, count)
            val capturedFailure = failure
            gate?.let { withContext(NonCancellable) { it.await() } }
            capturedFailure?.let { return it.left() }
            return TimelineGeneration(snapshot, if (snapshot.itemCount == 0) null else TimelineResolvedTarget(position, 0, snapshot),
                flowOf(PagingData.empty())).right()
        }

        override suspend fun prepareNavigation(query: TimelineQuery) = TimelineDayIndex.Builder(revision, query.dayZoneId).apply {
            val items = indexCount ?: count
            if (items > 0) append(0, items)
        }.build().right()

        override fun counters() = TimelineReaderCounters(0, 0, 0, 0, 0, 0, 0, 0, 0)
    }
}
