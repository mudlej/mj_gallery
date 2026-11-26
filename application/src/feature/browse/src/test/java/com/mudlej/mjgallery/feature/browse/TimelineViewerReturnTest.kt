package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.domain.media.ViewerReturnOutcome
import com.mudlej.mjgallery.domain.media.ViewerReturnRequest
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.TimelineGeneration
import com.mudlej.mjgallery.library.TimelineReader
import com.mudlej.mjgallery.library.TimelineReaderCounters
import com.mudlej.mjgallery.library.TimelineReaderFailure
import com.mudlej.mjgallery.library.TimelineReaderSnapshot
import com.mudlej.mjgallery.library.TimelineResolvedTarget
import com.mudlej.mjgallery.library.TimelineTarget
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TimelineViewerReturnTest {
    companion object {
        init {
            System.setProperty("kotlinx.coroutines.fast.service.loader", "false")
        }
    }

    private val scope = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
    private val library = MutableStateFlow<LibraryState>(LibraryState.Ready(scope, 100, 7))
    private val reader = Reader()
    private val models = mutableListOf<TimelineViewModel>()

    @AfterEach
    fun close() = models.forEach { it.viewModelScope.cancel() }

    @Test
    fun `unchanged key still requires fresh measured placement and redelivery is idempotent`() {
        val model = model()
        val attachment = model.routeAttached().attachmentId
        val old = content(model)
        val request = request("one", 1)
        model.returnFromViewer(request)
        val resolved = content(model)
        assertNotEquals(old.generationIdentity, resolved.generationIdentity)
        assertNull(model.viewerReturn.value?.receipt)
        assertFalse(model.acknowledgePlacementFromRoute(attachment, old.settledPlacement!!.placementId, anchor(old)))
        model.returnFromViewer(request)
        assertEquals(resolved, content(model))
        assertNull(model.viewerReturn.value?.receipt)
        assertTrue(place(model, attachment))
        assertEquals(ViewerReturnOutcome.PLACED, model.viewerReturn.value?.receipt?.outcome)
        model.returnFromViewer(request)
        assertEquals("one", model.viewerReturn.value?.receipt?.requestId)
    }

    @Test
    fun `second return supersedes first and old attachment and placement cannot finish it`() {
        val model = model()
        val oldAttachment = model.routeAttached().attachmentId
        model.returnFromViewer(request("one", 40))
        val first = content(model)
        model.returnFromViewer(request("two", 80))
        model.routeDetached(oldAttachment)
        val attachment = model.routeAttached().attachmentId
        assertFalse(model.acknowledgePlacementFromRoute(oldAttachment, first.settledPlacement!!.placementId, anchor(first)))
        assertFalse(model.acknowledgePlacementFromRoute(attachment, first.settledPlacement.placementId, anchor(first)))
        assertNull(model.viewerReturn.value?.receipt)
        assertTrue(place(model, attachment))
        assertEquals("two", model.viewerReturn.value?.receipt?.requestId)
    }

    @Test
    fun `process recreation redelivery resolves request instead of saved old viewport`() {
        val saved = SavedStateHandle()
        val original = model(saved)
        original.updateViewportAnchor(anchor(content(original)))
        original.viewModelScope.cancel()
        val recreated = model(saved)
        recreated.returnFromViewer(request("restored", 80))
        assertEquals(80L, content(recreated).settledPlacement?.position?.position?.key?.mediaStoreId)
        assertNull(recreated.viewerReturn.value?.receipt)
        assertTrue(place(recreated, recreated.routeAttached().attachmentId))
    }

    @Test
    fun `removed key uses reader nearest survivor and reports fallback only after placement`() {
        val model = model()
        reader.replacement = position(39)
        model.returnFromViewer(request("removed", 40))
        assertEquals(TimelineTarget.Media(position(40).key, position(40)), reader.targets.last())
        assertNull(model.viewerReturn.value?.receipt)
        assertEquals(position(39).key, model.viewerReturn.value?.key)
        assertTrue(place(model, model.routeAttached().attachmentId))
        assertEquals(ViewerReturnOutcome.TERMINAL_FALLBACK, model.viewerReturn.value?.receipt?.outcome)
    }

    @Test
    fun `read failures and denied scope terminate without false success`() {
        TimelineReaderFailure.entries.forEach { failure ->
            val model = model()
            reader.failure = failure
            model.returnFromViewer(request(failure.name, 40))
            assertEquals(ViewerReturnOutcome.TERMINAL_FALLBACK, model.viewerReturn.value?.receipt?.outcome)
            reader.failure = null
        }
        val model = model()
        model.returnFromViewer(request("denied", 40))
        library.value = LibraryState.Denied(MediaAccessScope(MediaGrant.DENIED, MediaGrant.DENIED))
        assertEquals(ViewerReturnOutcome.TERMINAL_FALLBACK, model.viewerReturn.value?.receipt?.outcome)
    }

    @Test
    fun `pending read supersession and revision invalidation preserve latest return target`() = runBlocking {
        val model = model()
        val gate = CompletableDeferred<Unit>()
        reader.gate = gate
        model.returnFromViewer(request("one", 40))
        model.returnFromViewer(request("two", 80))
        assertNull(model.viewerReturn.value?.generation)
        reader.revision = 8
        library.value = LibraryState.Ready(scope, 100, 8)
        reader.gate = null
        gate.complete(Unit)
        assertEquals(position(80).key, model.viewerReturn.value?.key)
        assertNull(model.viewerReturn.value?.receipt)
        assertTrue(place(model, model.routeAttached().attachmentId))
        assertEquals("two", model.viewerReturn.value?.receipt?.requestId)
    }

    @Test
    fun `reattachment during resolution cannot reopen the old viewport`() {
        val model = model()
        val oldAttachment = model.routeAttached().attachmentId
        val old = content(model)
        model.updateViewportAnchor(anchor(old))
        val gate = CompletableDeferred<Unit>()
        reader.gate = gate
        model.returnFromViewer(request("pending", 80))
        model.routeDetached(oldAttachment)
        val attachment = model.routeAttached()
        model.returnFromViewer(request("pending", 80))
        assertEquals(TimelineTarget.Media(position(80).key, position(80)), reader.targets.last())
        assertFalse(model.acknowledgePlacementFromRoute(attachment.attachmentId, old.settledPlacement!!.placementId, anchor(old)))
        gate.complete(Unit)
        assertEquals(position(80).key, model.viewerReturn.value?.key)
        assertTrue(place(model, attachment.attachmentId))
    }

    @Test
    fun `bootstrap redelivery waits for authority and empty or unavailable scopes finish as fallback`() {
        library.value = LibraryState.Bootstrapping
        val model = model()
        val request = request("boot", 80)
        model.returnFromViewer(request)
        model.returnFromViewer(request)
        assertNull(model.viewerReturn.value?.receipt)
        library.value = LibraryState.Ready(scope, 100, 7)
        assertEquals(position(80).key, model.viewerReturn.value?.key)
        library.value = LibraryState.Ready(scope, 0, 8)
        assertEquals(ViewerReturnOutcome.TERMINAL_FALLBACK, model.viewerReturn.value?.receipt?.outcome)
        library.value = LibraryState.Unavailable(scope, null)
        model.returnFromViewer(request("unavailable", 40))
        assertEquals(ViewerReturnOutcome.TERMINAL_FALLBACK, model.viewerReturn.value?.receipt?.outcome)
    }

    @Test
    fun `a zone change keeps a Date taken return and a query change or rejected placement ends it`() {
        val model = model()
        model.returnFromViewer(request("query", 40))
        val resolving = model.viewerReturn.value
        model.updateTimeZone("Europe/Paris")
        assertEquals(resolving, model.viewerReturn.value)
        model.updateSort(MediaSortField.DATE_ADDED, TimelineDirection.NEWEST_FIRST)
        assertEquals(ViewerReturnOutcome.TERMINAL_FALLBACK, model.viewerReturn.value?.receipt?.outcome)
        model.returnFromViewer(request("rejected", 40))
        model.rejectPlacement(content(model).settledPlacement!!.placementId)
        assertEquals(ViewerReturnOutcome.TERMINAL_FALLBACK, model.viewerReturn.value?.receipt?.outcome)
    }

    @Test
    fun `an album jump back opens the item centred through the viewer return and only for the shown order`() {
        val album = com.mudlej.mjgallery.domain.media.AlbumId("external_primary", "Pictures/Trip/")
        val model = TimelineViewModel(library, reader, SavedStateHandle(), MediaCollectionMembership.Album(album)).also(models::add)
        val attachment = model.routeAttached().attachmentId
        val query = content(model).generationIdentity.query
        model.returnFromViewer(albumJumpBackRequest(album, query.copy(field = MediaSortField.NAME), position(60)))
        assertEquals(ViewerReturnOutcome.TERMINAL_FALLBACK, model.viewerReturn.value?.receipt?.outcome)
        model.returnFromViewer(albumJumpBackRequest(album, query, position(60)))
        assertEquals(TimelineTarget.Media(position(60).key, position(60)), reader.targets.last())
        assertTrue(content(model).settledPlacement!!.viewerReturn)
        assertTrue(place(model, attachment))
        assertEquals(ViewerReturnOutcome.PLACED, model.viewerReturn.value?.receipt?.outcome)
    }

    private fun model(saved: SavedStateHandle = SavedStateHandle()) =
        TimelineViewModel(library, reader, saved).also(models::add)

    @Test
    fun `a new revision reopens a viewport at the timeline start at the start`() {
        val model = model()
        model.updateViewportAnchor(anchor(content(model)).copy(pixelOffset = 48))
        reader.revision = 8
        library.value = LibraryState.Ready(scope, 100, 8)
        assertEquals(TimelineTarget.Start, reader.targets.last())
        val placement = content(model).settledPlacement!!
        assertTrue(placement.header)
        assertEquals(0, placement.pixelOffset)
    }

    @Test
    fun `a new revision keeps a scrolled viewport on its anchor`() {
        val model = model()
        val scrolled = anchor(content(model)).copy(globalOrdinal = 40, pixelOffset = 48)
        model.updateViewportAnchor(scrolled)
        reader.revision = 8
        library.value = LibraryState.Ready(scope, 100, 8)
        assertEquals(scrolled.toReaderTarget(), reader.targets.last())
    }

    @Test
    fun `a new revision keeps a viewport scrolled into the first row on its anchor`() {
        val model = model()
        val partial = anchor(content(model)).copy(pixelOffset = -12)
        model.updateViewportAnchor(partial)
        reader.revision = 8
        library.value = LibraryState.Ready(scope, 100, 8)
        assertEquals(partial.toReaderTarget(), reader.targets.last())
    }

    private fun content(model: TimelineViewModel) = model.presentation.value.state as TimelineScreenState.Content

    private fun anchor(content: TimelineScreenState.Content) = TimelineViewportAnchor(
        content.settledPlacement!!.position.position, content.presentationRevision, 0,
        content.generationIdentity, content.settledPlacement.position.globalOrdinal,
    )

    private fun place(model: TimelineViewModel, attachment: Long): Boolean {
        val content = content(model)
        return model.acknowledgePlacementFromRoute(attachment, content.settledPlacement!!.placementId, anchor(content))
    }

    private fun request(id: String, key: Long) = ViewerReturnRequest(
        id, MediaCollection(MediaCollectionMembership.Timeline), position(key),
    )

    private fun position(id: Long) = TimelinePosition(
        1_000, 1, requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()),
    )

    private inner class Reader : TimelineReader {
        var failure: TimelineReaderFailure? = null
        var replacement: TimelinePosition? = null
        var gate: CompletableDeferred<Unit>? = null
        var revision = 7L
        val targets = mutableListOf<TimelineTarget>()

        override suspend fun open(query: TimelineQuery, target: TimelineTarget): Either<TimelineReaderFailure, TimelineGeneration> {
            targets += target
            gate?.await()
            failure?.let { return it.left() }
            val snapshot = TimelineReaderSnapshot(query, revision, 100)
            val position = replacement ?: (target as? TimelineTarget.Media)?.fallbackPosition ?: position(1)
            return TimelineGeneration(
                snapshot, TimelineResolvedTarget(position, 0, snapshot), flowOf(PagingData.empty()),
            ).right()
        }

        override suspend fun prepareNavigation(query: TimelineQuery) =
            TimelineDayIndex.Builder(revision, query.dayZoneId).apply { append(0, 100) }.build().right()

        override fun counters() = TimelineReaderCounters(0, 0, 0, 0, 0, 0, 0, 0, 0)
    }
}
