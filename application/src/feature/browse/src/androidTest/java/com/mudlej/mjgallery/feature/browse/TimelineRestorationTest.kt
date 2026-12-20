package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.paging.PagingData
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.feature.browse.TimelineGenerationIdentity
import com.mudlej.mjgallery.feature.browse.TimelineScreenState
import com.mudlej.mjgallery.feature.browse.TimelineViewportAnchor
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.TimelineGeneration
import com.mudlej.mjgallery.library.TimelineReaderSnapshot
import com.mudlej.mjgallery.library.TimelineReaderCounters
import com.mudlej.mjgallery.library.TimelineResolvedTarget
import com.mudlej.mjgallery.library.TimelineTarget
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineRestorationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val full = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)

    @Test
    fun legacyActivityNamespaceHandsExactSerializedAnchorToTheRootOwner() {
        val legacyHandle = SavedStateHandle()
        val anchor = TimelineViewportAnchor(
            position(42),
            presentationRevision = 7,
            pixelOffset = -29,
            generationIdentity = TimelineGenerationIdentity(
                9,
                TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC"),
            ),
        )
        legacyHandle.writeTimelineAnchor(anchor)
        val legacy = LegacyTimelineSavedState(legacyHandle)
        val defaults = requireNotNull(legacy.defaultArguments)

        assertEquals(anchor.position.key.volumeName, defaults.getString(SAVED_VOLUME_NAME))
        assertEquals(anchor.position.key.kind.name, defaults.getString(SAVED_KIND))
        assertEquals(anchor.position.key.mediaStoreId, defaults.getLong(SAVED_MEDIA_STORE_ID))
        assertEquals(anchor.position.timelineInstant, defaults.getLong(SAVED_TIMELINE_INSTANT))
        assertEquals(anchor.position.dateAdded, defaults.getLong(SAVED_DATE_ADDED))
        assertEquals(anchor.presentationRevision, defaults.getLong(SAVED_PRESENTATION_REVISION))
        assertEquals(anchor.pixelOffset, defaults.getInt(SAVED_PIXEL_OFFSET))
        assertEquals(anchor.generationIdentity.generationId, defaults.getLong(SAVED_GENERATION_ID))
        assertEquals(anchor.generationIdentity.query.direction.name, defaults.getString(SAVED_QUERY_DIRECTION))
        assertEquals(anchor.generationIdentity.query.timeZoneId, defaults.getString(SAVED_QUERY_TIME_ZONE))

        legacy.clearAfterHandoff()
        assertNull(legacyHandle.readTimelineAnchor())
    }

    @Test
    fun retainedRouteReattachmentReusesTheExactConfirmedAnchorAndOffset() = runBlocking {
        val store = ViewModelStore()
        val reader = Reader()
        val saved = SavedStateHandle()
        try {
            val model = model(store, "timeline", reader, saved)
            lateinit var firstAttachment: TimelineRouteAttachment
            onMain { firstAttachment = model.routeAttached() }
            val first = awaitContent(model, 1)
            val confirmed = TimelineViewportAnchor(
                first.settledPlacement!!.position.position,
                first.presentationRevision,
                -29,
                first.generationIdentity,
                first.settledPlacement.position.globalOrdinal,
            )
            onMain {
                model.acknowledgePlacementFromRoute(
                    firstAttachment.attachmentId,
                    first.settledPlacement!!.placementId,
                    confirmed,
                )
                model.routeDetached(firstAttachment.attachmentId)
            }
            lateinit var secondAttachment: TimelineRouteAttachment
            onMain { secondAttachment = model.routeAttached() }

            val reopened = awaitContent(model, 1)
            assertNull(secondAttachment.waitForGenerationAfter)
            assertEquals(1, reader.targets.size)
            assertEquals(confirmed.position.key, reopened.settledPlacement!!.position.position.key)
            assertEquals(-29, reopened.settledPlacement!!.pixelOffset)
            assertEquals(confirmed.copy(globalOrdinal = confirmed.globalOrdinal.takeIf { it == 0 }), saved.readTimelineAnchor())
        } finally {
            onMain { store.clear() }
        }
    }

    @Test
    fun reattachmentPreservesPendingTargetAndRejectsDisposedUiReceipts() = runBlocking {
        val store = ViewModelStore()
        val reader = Reader().also { it.blockOrdinal = true }
        val saved = SavedStateHandle()
        try {
            val model = model(store, "timeline", reader, saved)
            lateinit var firstAttachment: TimelineRouteAttachment
            onMain { firstAttachment = model.routeAttached() }
            val first = awaitContent(model, 1)
            val initialAnchor = TimelineViewportAnchor(
                first.settledPlacement!!.position.position,
                first.presentationRevision,
                -13,
                first.generationIdentity,
                first.settledPlacement.position.globalOrdinal,
            )
            onMain {
                model.updateViewportAnchorFromRoute(
                    firstAttachment.attachmentId,
                    initialAnchor.copy(pixelOffset = -99),
                )
                assertNull(saved.readTimelineAnchor())
                model.acknowledgePlacementFromRoute(
                    firstAttachment.attachmentId,
                    first.settledPlacement!!.placementId,
                    initialAnchor,
                )
            }
            val request = TimelineNavigationRequest(
                requestId = 1,
                generationIdentity = first.generationIdentity,
                presentationRevision = first.presentationRevision,
                position = TimelineNavigationPosition(
                    epochDay = requireNotNull(first.navigationIndex).epochDay(0),
                    globalOrdinal = 42,
                    scrollOffset = 17,
                    header = false,
                ),
            )
            onMain { assertEquals(request, model.navigateFromRoute(firstAttachment.attachmentId, request)) }
            withTimeout(5_000) { reader.ordinalStarted.await() }
            onMain { model.routeDetached(firstAttachment.attachmentId) }
            lateinit var secondAttachment: TimelineRouteAttachment
            onMain { secondAttachment = model.routeAttached() }

            assertEquals(1L, secondAttachment.waitForGenerationAfter)
            assertEquals(request, (model.presentation.value.state as TimelineScreenState.Content).navigationRequest)
            assertEquals(2, reader.targets.size)

            reader.releaseOrdinal.complete(Unit)
            val placed = awaitContent(model, 2)
            val placement = requireNotNull(placed.settledPlacement)
            val measured = TimelineViewportAnchor(
                placement.position.position,
                placed.presentationRevision,
                -31,
                placed.generationIdentity,
                placement.position.globalOrdinal,
            )
            onMain {
                model.acknowledgePlacementFromRoute(
                    firstAttachment.attachmentId,
                    placement.placementId,
                    measured,
                )
            }
            assertEquals(placement, (model.presentation.value.state as TimelineScreenState.Content).settledPlacement)
            assertEquals(initialAnchor.copy(globalOrdinal = initialAnchor.globalOrdinal.takeIf { it == 0 }), saved.readTimelineAnchor())

            onMain {
                model.acknowledgePlacementFromRoute(
                    secondAttachment.attachmentId,
                    placement.placementId,
                    measured,
                )
            }
            val confirmed = model.presentation.value.state as TimelineScreenState.Content
            assertEquals(TimelineNavigationStatus.PLACED, confirmed.navigationRequest?.status)
            assertEquals(1L, confirmed.acceptedRequestCursor)
            assertEquals(measured.copy(globalOrdinal = measured.globalOrdinal.takeIf { it == 0 }), saved.readTimelineAnchor())

            val next = request.copy(
                requestId = 2,
                generationIdentity = confirmed.generationIdentity,
                position = request.position.copy(globalOrdinal = 43),
            )
            onMain {
                assertEquals(
                    next,
                    model.navigateFromRoute(secondAttachment.attachmentId, next),
                )
            }
        } finally {
            reader.releaseOrdinal.complete(Unit)
            onMain { store.clear() }
        }
    }

    @Test
    fun reattachmentReusesTheCachedWindowForAPendingLocalPlacement() = runBlocking {
        val store = ViewModelStore()
        val reader = Reader()
        try {
            val model = model(store, "timeline", reader, SavedStateHandle())
            lateinit var firstAttachment: TimelineRouteAttachment
            onMain { firstAttachment = model.routeAttached() }
            val first = awaitContent(model, 1)
            val localAnchor = TimelineViewportAnchor(
                first.settledPlacement!!.position.position,
                first.presentationRevision,
                -11,
                first.generationIdentity,
                first.settledPlacement.position.globalOrdinal,
            )
            onMain {
                model.acknowledgePlacementFromRoute(
                    firstAttachment.attachmentId,
                    first.settledPlacement!!.placementId,
                    localAnchor,
                )
            }
            val request = TimelineNavigationRequest(
                requestId = 1,
                generationIdentity = first.generationIdentity,
                presentationRevision = first.presentationRevision,
                position = TimelineNavigationPosition(
                    epochDay = requireNotNull(first.navigationIndex).epochDay(0),
                    globalOrdinal = 0,
                    scrollOffset = 19,
                    header = true,
                ),
                localAnchor = localAnchor,
            )
            onMain {
                assertEquals(request, model.navigateFromRoute(firstAttachment.attachmentId, request))
                model.routeDetached(firstAttachment.attachmentId)
            }
            lateinit var secondAttachment: TimelineRouteAttachment
            onMain { secondAttachment = model.routeAttached() }

            assertNull(secondAttachment.waitForGenerationAfter)
            val reopened = awaitContent(model, 1)
            assertEquals(1, reader.targets.size)
            assertEquals(localAnchor.position.key, reopened.settledPlacement!!.position.position.key)
            assertEquals(request.position, reopened.navigationRequest?.position)
            assertEquals(-19, reopened.settledPlacement?.pixelOffset)
            assertEquals(true, reopened.settledPlacement?.header)
        } finally {
            onMain { store.clear() }
        }
    }

    @Test
    fun reattachmentPreservesAnUnmeasuredHeaderPlacementWithoutARequest() = runBlocking {
        val store = ViewModelStore()
        val reader = Reader()
        try {
            val model = model(store, "timeline", reader, SavedStateHandle())
            lateinit var firstAttachment: TimelineRouteAttachment
            onMain { firstAttachment = model.routeAttached() }
            val first = awaitContent(model, 1)
            assertEquals(true, first.settledPlacement?.header)
            assertNull(first.navigationRequest)
            onMain {
                model.routeDetached(firstAttachment.attachmentId)
                model.routeAttached()
            }

            val reopened = awaitContent(model, 1)
            assertEquals(1, reader.targets.size)
            assertEquals(true, reopened.settledPlacement?.header)
            assertEquals(first.settledPlacement?.pixelOffset, reopened.settledPlacement?.pixelOffset)
            assertNull(reopened.navigationRequest)
        } finally {
            onMain { store.clear() }
        }
    }

    @Test
    fun acceptedMediaRestoreClearsOldDateBeforeIoAndRevisionReopensMediaB() = runBlocking {
        val store = ViewModelStore()
        val reader = Reader()
        val library = MutableStateFlow<LibraryState>(LibraryState.Ready(full, 100, 7))
        try {
            val model = model(store, "timeline", reader, SavedStateHandle(), library)
            awaitContent(model, 1)
            onMain { model.requestOrdinal(75) }
            val pendingA = awaitContent(model, 2)
            val mediaB = TimelineViewportAnchor(position(42), 7, 37, pendingA.generationIdentity)
            reader.blockMedia = true
            onMain {
                model.restoreMedia(mediaB)
                val accepted = model.presentation.value.state as TimelineScreenState.Content
                assertNull(accepted.navigationRequest)
                assertNull(accepted.settledPlacement)
            }
            withTimeout(5_000) { reader.mediaStarted.await() }
            onMain { reader.presentationRevision = 8; library.value = LibraryState.Ready(full, 100, 8) }
            withTimeout(5_000) { while (reader.targets.size < 4) delay(10) }
            assertEquals(mediaB.position.key, (reader.targets.last() as TimelineTarget.Media).key)
            reader.releaseMedia.complete(Unit)
            val restored = awaitContent(model, 3)
            assertEquals(mediaB.position.key, restored.settledPlacement!!.position.position.key)
            assertEquals(37, restored.settledPlacement!!.pixelOffset)
            assertNull(restored.navigationRequest)
        } finally { reader.releaseMedia.complete(Unit); onMain { store.clear() } }
    }

    @Test
    fun restoredExtremeOffsetStaysInTheUiCoordinateSystem() = runBlocking {
        val store = ViewModelStore()
        try {
            val restored = TimelineViewportAnchor(position(42), 7, Int.MIN_VALUE,
                TimelineGenerationIdentity(9, TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")))
            val saved = SavedStateHandle().also { it.writeTimelineAnchor(restored) }
            val reader = Reader()
            val restoredModel = model(store, "restored", reader, saved)
            val content = awaitContent(restoredModel, 1)
            assertEquals(restored.position, (reader.targets.last() as TimelineTarget.Media).fallbackPosition)
            assertEquals(Int.MIN_VALUE, content.settledPlacement?.pixelOffset)
        } finally { onMain { store.clear() } }
    }

    @Test
    fun oldGenerationCallbacksCannotMutateRestorationAndRevisionRefreshUsesTheMediaKey() = runBlocking {
        val store = ViewModelStore()
        try {
            val saved = SavedStateHandle()
            val reader = Reader()
            val library = MutableStateFlow<LibraryState>(LibraryState.Ready(full, 100, 7))
            val model = model(store, "timeline", reader, saved, library)
            val first = awaitContent(model, 1)
            val oldAnchor = TimelineViewportAnchor(first.settledPlacement!!.position.position, 7, -17,
                first.generationIdentity, first.settledPlacement.position.globalOrdinal)
            onMain { model.updateViewportAnchor(oldAnchor); model.requestOrdinal(75) }
            val second = awaitContent(model, 2)
            onMain {
                model.updateViewportAnchor(oldAnchor.copy(pixelOffset = -99))
                model.restoreMedia(oldAnchor)
                model.acknowledgePlacementFromRoute(null, first.settledPlacement!!.placementId, oldAnchor)
            }
            assertEquals(oldAnchor.copy(globalOrdinal = oldAnchor.globalOrdinal.takeIf { it == 0 }), saved.readTimelineAnchor())
            assertEquals(2, reader.targets.size)
            assertNotNull((model.presentation.value.state as TimelineScreenState.Content).settledPlacement)
            val currentAnchor = TimelineViewportAnchor(second.settledPlacement!!.position.position, 7, -23,
                second.generationIdentity, second.settledPlacement.position.globalOrdinal)
            onMain {
                model.acknowledgePlacementFromRoute(null, second.settledPlacement!!.placementId, currentAnchor)
                model.updateViewportAnchor(currentAnchor)
                reader.presentationRevision = 8
                library.value = LibraryState.Ready(full, 100, 8)
            }
            awaitContent(model, 3)
            assertEquals(currentAnchor.position.key, (reader.targets.last() as TimelineTarget.Media).key)
        } finally { onMain { store.clear() } }
    }

    private fun model(store: ViewModelStore, name: String, reader: Reader, saved: SavedStateHandle,
        library: MutableStateFlow<LibraryState> = MutableStateFlow(LibraryState.Ready(full, 100, 7))): TimelineViewModel {
        lateinit var model: TimelineViewModel
        onMain { model = TimelineViewModel(library, reader, saved); store.put(name, model) }
        return model
    }
    private suspend fun awaitContent(model: TimelineViewModel, generation: Long) = withTimeout(5_000) {
        model.presentation.first { it.generationId == generation && (it.state as? TimelineScreenState.Content)?.navigationIndex != null }.state as TimelineScreenState.Content
    }
    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)

    private class Reader : SingleDayTimelineReader() {
        public override var presentationRevision = 7L
        val targets = CopyOnWriteArrayList<TimelineTarget>()
        var blockMedia = false
        var blockOrdinal = false
        val mediaStarted = CompletableDeferred<Unit>()
        val releaseMedia = CompletableDeferred<Unit>()
        val ordinalStarted = CompletableDeferred<Unit>()
        val releaseOrdinal = CompletableDeferred<Unit>()
        override suspend fun open(query: TimelineQuery, target: TimelineTarget) = run {
            targets += target
            if (blockMedia && target is TimelineTarget.Media) { mediaStarted.complete(Unit); releaseMedia.await() }
            if (blockOrdinal && target is TimelineTarget.Ordinal) {
                ordinalStarted.complete(Unit)
                releaseOrdinal.await()
            }
            val snapshot = TimelineReaderSnapshot(query, presentationRevision, 100)
            val resolved = TimelineResolvedTarget(
                (target as? TimelineTarget.Media)?.fallbackPosition ?: position(targets.size.toLong()),
                (target as? TimelineTarget.Ordinal)?.value ?: 0,
                snapshot,
            )
            TimelineGeneration(snapshot, resolved, flowOf(PagingData.empty())).right()
        }
        override fun counters() = TimelineReaderCounters(0, 0, 0, 0, 0, 0, 0, 0, 0)
    }

    private companion object {
        fun position(id: Long) = TimelinePosition(1_000, 900,
            requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()))
    }
}
