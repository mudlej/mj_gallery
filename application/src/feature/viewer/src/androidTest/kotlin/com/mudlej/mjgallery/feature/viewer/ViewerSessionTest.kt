package com.mudlej.mjgallery.feature.viewer

import com.mudlej.mjgallery.domain.media.TrashSortField
import com.mudlej.mjgallery.domain.media.toTrashPosition
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import android.os.Parcel
import com.mudlej.mjgallery.media.PreviewLoader
import com.mudlej.mjgallery.media.ViewerFrame
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import arrow.core.right
import arrow.core.Either
import arrow.core.left
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.ViewerReader
import com.mudlej.mjgallery.library.ViewerWindow
import com.mudlej.mjgallery.library.TimelineReaderFailure
import com.mudlej.mjgallery.media.VideoSessionEngineFactory
import com.mudlej.mjgallery.media.AnimatedMediaEngineFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ViewerSessionTest {
    private val previews = object : PreviewLoader {
        override fun cached(source: MediaTile, width: Int, height: Int): ViewerFrame? = null
        override suspend fun prepare(source: MediaTile, width: Int, height: Int): Nothing = error("No attached viewport")
        override fun offerOpening(frame: ViewerFrame): String = error("Not opening")
        override fun takeOpening(id: String?, source: MediaTile): ViewerFrame? = null
        override fun discardOpening(id: String?) = Unit
        @Composable override fun Fit(frame: ViewerFrame, modifier: Modifier) = Unit
    }
    @Test fun trashDescriptorPreservesReadContextOrderAndUnknownDates() {
        for ((date, expires) in listOf<Pair<Long?, Long?>>(null to null, 5000L to 1_800_000_000L)) {
            val source = item(1).copy(readContext = com.mudlej.mjgallery.domain.media.MediaReadContext.TRASH,
                trashPosition = item(1).toTrashPosition(date, expires))
            val order = if (date == null) TrashSortField.DATE_DELETED else TrashSortField.EXPIRING
            val request = MediaViewingRequest(MediaCollection(MediaCollectionMembership.Trash("صور", order)), source)
            assertEquals(request, request.toViewerBundle().viewerRequest())
            assertNull(request.toViewerBundle().apply { putInt("version", 2) }.viewerRequest())
        }
    }

    @Test fun changedTrashDateRebindsRemovalAnchorWithoutChangingSourceVersion() {
        val anchors = mutableListOf<com.mudlej.mjgallery.domain.media.TrashPosition>()
        val callbacks = mutableListOf<FlowCollector<Either<TimelineReaderFailure, ViewerWindow>>>()
        val reader = object : ViewerReader {
            override fun observe(collection: MediaCollection, anchor: TimelinePosition):
                Flow<Either<TimelineReaderFailure, ViewerWindow>> = error("Trash must use deletion order")
            override fun observeTrash(collection: MediaCollection, anchor: com.mudlej.mjgallery.domain.media.TrashPosition) =
                object : Flow<Either<TimelineReaderFailure, ViewerWindow>> {
                    override suspend fun collect(collector: FlowCollector<Either<TimelineReaderFailure, ViewerWindow>>) {
                        anchors += anchor
                        callbacks += collector
                        awaitCancellation()
                    }
                }
        }
        fun trashed(id: Long, date: Long?) = item(id).copy(
            readContext = com.mudlej.mjgallery.domain.media.MediaReadContext.TRASH,
            trashPosition = item(id).toTrashPosition(date, null),
        )
        val unknown = trashed(2, null)
        val known = unknown.copy(trashPosition = unknown.toTrashPosition(5_000, null))
        val newer = trashed(3, 6_000)
        val older = trashed(1, 4_000)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val owner = ViewModelStore()
            val saved = SavedStateHandle()
            val model = ViewerViewModel(saved, reader, UnusedHiddenMedia,
                VideoSessionEngineFactory { error("Still-only viewer") },
                AnimatedMediaEngineFactory { error("Still-only viewer") }, previews, { it.toViewerBundle() })
            owner.put("viewer", model)
            try {
                model.open(MediaViewingRequest(MediaCollection(MediaCollectionMembership.Trash()), unknown))
                runBlocking {
                    callbacks.single().emit(ViewerWindow(listOf(newer), known, listOf(older), 1, 3, 1).right())
                }
                assertEquals(listOf(unknown.trashPosition, known.trashPosition), anchors)
                assertEquals(known, saved.get<android.os.Bundle>("viewer.request")!!.viewerRequest()!!.item)
                runBlocking {
                    callbacks.first().emit(ViewerWindow(listOf(older), null, emptyList(), 2, 2, 2).right())
                }
                assertEquals(ViewerPageAvailability.AVAILABLE,
                    model.state.value.pages.single { it.media.key == known.key }.availability)
                runBlocking {
                    callbacks.last().emit(ViewerWindow(listOf(newer), null, listOf(older), 1, 2, 2).right())
                }
                assertEquals(listOf(ViewerPage(newer), ViewerPage(known, ViewerPageAvailability.UNAVAILABLE),
                    ViewerPage(older)), model.state.value.pages)
                assertEquals(known.trashPosition, model.state.value.request!!.item.trashPosition)
            } finally { owner.clear() }
        }
    }

    @Test fun requestMembershipParcelsAndVersionOneMigratesByRetainedSurface() {
        val requests = listOf(
            MediaViewingRequest(MediaCollection(MediaCollectionMembership.Timeline), item(1)),
            MediaViewingRequest(MediaCollection(MediaCollectionMembership.Album(
                com.mudlej.mjgallery.domain.media.AlbumId("external_primary", "Pictures/صور/"))), item(1)),
            MediaViewingRequest(MediaCollection(MediaCollectionMembership.Folder(
                FolderId("external_primary", "Pictures/صور/"))), item(1)),
            MediaViewingRequest(MediaCollection(MediaCollectionMembership.Folder(
                FolderId("external_primary", ""))), item(1)),
        )
        requests.forEach { request ->
            val parcel = Parcel.obtain()
            val restored = try {
                parcel.writeBundle(request.toViewerBundle())
                parcel.setDataPosition(0)
                requireNotNull(parcel.readBundle(javaClass.classLoader))
            } finally {
                parcel.recycle()
            }
            assertEquals(request, restored.viewerRequest())
        }

        requests.forEach { request ->
            val legacy = request.toViewerBundle().apply {
                putInt("version", 1)
                remove("membership")
                putString("surface", request.collection.surface.name)
                when (val membership = request.collection.membership) {
                    is MediaCollectionMembership.Trash, is MediaCollectionMembership.Hidden, is MediaCollectionMembership.Search,
                    MediaCollectionMembership.Locked, is MediaCollectionMembership.Pinned, MediaCollectionMembership.Favorites ->
                        error("Not a legacy descriptor")
                    MediaCollectionMembership.Timeline -> {
                        putString("directory.volume", null)
                        putString("directory.path", null)
                    }
                    is MediaCollectionMembership.Album -> {
                        putString("directory.volume", membership.album.volumeName)
                        putString("directory.path", membership.album.relativePath)
                    }
                    is MediaCollectionMembership.Folder -> {
                        putString("directory.volume", membership.folder.volumeName)
                        putString("directory.path", membership.folder.relativePath)
                    }
                }
                remove("identity.volume")
                remove("identity.path")
            }
            assertEquals(request, legacy.viewerRequest())
        }
    }

    @Test fun requestDescriptorRejectsMalformedAndUnknownVersions() {
        val valid = MediaViewingRequest(MediaCollection(MediaCollectionMembership.Folder(
            FolderId("external_primary", "Pictures/Test/"))), item(1)).toViewerBundle()
        assertNull(android.os.Bundle(valid).apply { putInt("version", 99) }.viewerRequest())
        assertNull(android.os.Bundle(valid).apply { putString("membership", "UNKNOWN") }.viewerRequest())
        assertNull(android.os.Bundle(valid).apply { putString("identity.volume", " ") }.viewerRequest())
        assertNull(android.os.Bundle(valid).apply { remove("identity.path") }.viewerRequest())
        assertNull(android.os.Bundle(valid).apply { putInt("width", -1) }.viewerRequest())
        listOf("width", "height", "duration", "instant", "added", "generation", "size").forEach { field ->
            assertNull(android.os.Bundle(valid).apply { remove(field) }.viewerRequest())
            assertNull(android.os.Bundle(valid).apply { putString(field, "bad") }.viewerRequest())
        }
    }

    @Test fun insertionKeepsTheKeyRemovalStaysUnavailableAndRestorationUsesTheSettledItem() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val first = item(2)
        val next = item(1)
        val inserted = item(3)
        val request = MediaViewingRequest(MediaCollection(MediaCollectionMembership.Timeline), first)
        val windows = MutableStateFlow(mapOf(
            first.key to ViewerWindow(emptyList(), first, listOf(next), 0, 2, 1),
            next.key to ViewerWindow(listOf(first), next, emptyList(), 1, 2, 1),
        ))
        val reader = object : ViewerReader {
            override fun observe(collection: MediaCollection, anchor: TimelinePosition) =
                windows.map { checkNotNull(it[anchor.key]).right() }
        }
        val saved = SavedStateHandle()
        val owner = ViewModelStore()
        lateinit var model: ViewerViewModel
        instrumentation.runOnMainSync {
            model = ViewerViewModel(saved, reader, UnusedHiddenMedia,
                VideoSessionEngineFactory { error("Still session must not create video") },
                AnimatedMediaEngineFactory { error("Still session must not create animation") }, previews, { it.toViewerBundle() })
            owner.put("viewer", model)
            model.open(request)
        }
        try {
            instrumentation.waitForIdleSync()
            assertEquals(first.key, model.state.value.request!!.item.key)
            windows.value = windows.value + (first.key to ViewerWindow(listOf(inserted), first, listOf(next), 1, 3, 2))
            instrumentation.waitForIdleSync()
            assertEquals(first.key, model.state.value.request!!.item.key)
            windows.value = windows.value + (first.key to ViewerWindow(listOf(inserted), null, listOf(next), 1, 2, 3))
            instrumentation.waitForIdleSync()
            assertEquals(ViewerPageAvailability.UNAVAILABLE,
                model.state.value.pages.single { it.media.key == first.key }.availability)
            windows.value = windows.value + (first.key to ViewerWindow(listOf(inserted), first, listOf(next), 1, 3, 4))
            instrumentation.waitForIdleSync()
            assertEquals("An unavailable page stays pinned until paging away", ViewerPageAvailability.UNAVAILABLE,
                model.state.value.pages.single { it.media.key == first.key }.availability)
            instrumentation.runOnMainSync { model.select(next) }
            instrumentation.waitForIdleSync()
            assertEquals(next.key, model.state.value.request!!.item.key)
            assertEquals(next.key, saved.get<android.os.Bundle>("viewer.request")!!.viewerRequest()!!.item.key)
            instrumentation.runOnMainSync {
                owner.clear()
                model = ViewerViewModel(saved, reader, UnusedHiddenMedia,
                    VideoSessionEngineFactory { error("Restored still session must not create video") },
                    AnimatedMediaEngineFactory { error("Restored still session must not create animation") }, previews, { it.toViewerBundle() })
                owner.put("restored", model)
                model.open(request)
            }
            instrumentation.waitForIdleSync()
            assertEquals(next.key, model.state.value.request!!.item.key)
        } finally { instrumentation.runOnMainSync { owner.clear() } }
    }

    private fun item(id: Long) = MediaTile(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()!!,
        "$id.jpg", "image/jpeg", 20, 30, 0, id * 1000, id, 1, 100)

    @Test fun verifiedViewerRemovalUsesFreshNeighboursAndExitsOnlyAfterSuccessfulRead() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        for (action in com.mudlej.mjgallery.library.MutationAction.entries) {
            for (neighbours in listOf(listOf(item(3), item(1)), listOf(item(3)), emptyList())) {
                val callbacks = mutableListOf<FlowCollector<Either<TimelineReaderFailure, ViewerWindow>>>()
                val reader = object : ViewerReader {
                    override fun observe(collection: MediaCollection, anchor: TimelinePosition) =
                        object : Flow<Either<TimelineReaderFailure, ViewerWindow>> {
                            override suspend fun collect(collector: FlowCollector<Either<TimelineReaderFailure, ViewerWindow>>) {
                                callbacks += collector
                                awaitCancellation()
                            }
                        }
                    override fun observeTrash(collection: MediaCollection, anchor: com.mudlej.mjgallery.domain.media.TrashPosition) =
                        observe(collection, TimelinePosition(0, 0, anchor.key))
                }
                val collection = MediaCollection(if (action == com.mudlej.mjgallery.library.MutationAction.TRASH)
                    MediaCollectionMembership.Timeline else MediaCollectionMembership.Trash())
                val selected = item(2)
                val request = MediaViewingRequest(collection, selected)
                val saved = SavedStateHandle()
                val owner = ViewModelStore()
                instrumentation.runOnMainSync {
                    val model = ViewerViewModel(saved, reader, UnusedHiddenMedia, VideoSessionEngineFactory { error("Still") },
                        AnimatedMediaEngineFactory { error("Still") }, previews, { it.toViewerBundle() })
                    owner.put("viewer", model)
                    try {
                        model.open(request)
                        runBlocking { callbacks.last().emit(ViewerWindow(listOf(item(3)), null, listOf(item(1)), 1, 2, 1).right()) }
                        assertEquals(selected.key, model.state.value.request!!.item.key)
                        assertFalse(model.state.value.exitRequested)
                        val id = com.mudlej.mjgallery.domain.diagnostics.OperationId.create("viewer-removal").getOrNull()!!
                        fun outcome(status: com.mudlej.mjgallery.library.MutationItemStatus) =
                            com.mudlej.mjgallery.library.MutationOperation(id, action,
                                com.mudlej.mjgallery.library.MutationPhase.COMPLETE, listOf(
                                    com.mudlej.mjgallery.library.MutationItemResult(selected.key, selected.displayName,
                                        status, com.mudlej.mjgallery.library.MutationReason.NONE)))
                        model.mutationCompleted(outcome(com.mudlej.mjgallery.library.MutationItemStatus.UNCHANGED))
                        assertEquals(1, callbacks.size)
                        model.mutationCompleted(outcome(com.mudlej.mjgallery.library.MutationItemStatus.CHANGED))
                        assertEquals(2, callbacks.size)
                        assertTrue(model.state.value.resolvingRemoval)
                        for (failure in listOf(TimelineReaderFailure.NOT_READY, TimelineReaderFailure.STALE_GENERATION)) {
                            runBlocking { callbacks.last().emit(failure.left()) }
                            assertFalse("A failed read cannot prove an empty collection", model.state.value.exitRequested)
                            assertFalse(model.state.value.failed)
                            assertTrue(model.state.value.resolvingRemoval)
                            assertEquals(ViewerPageAvailability.REMOVED,
                                model.state.value.pages.first { it.media.key == selected.key }.availability)
                        }
                        val before = neighbours.filter { it.key.mediaStoreId > 2 }
                        val after = neighbours.filter { it.key.mediaStoreId < 2 }
                        runBlocking { callbacks.last().emit(ViewerWindow(before, null, after, before.size, neighbours.size, 2).right()) }
                        if (neighbours.isEmpty()) assertTrue(model.state.value.exitRequested)
                        else {
                            val next = after.firstOrNull() ?: before.last()
                            assertEquals(next.key, model.state.value.request!!.item.key)
                            assertFalse(model.state.value.pages.any { it.media.key == selected.key })
                            assertFalse(model.state.value.resolvingRemoval)
                            assertEquals(next.key, saved.get<android.os.Bundle>("viewer.request")!!.viewerRequest()!!.item.key)
                            model.mutationCompleted(outcome(com.mudlej.mjgallery.library.MutationItemStatus.CHANGED))
                            assertEquals(next.key, model.state.value.request!!.item.key)
                        }
                    } finally { owner.clear() }
                }
            }
        }
    }

    @Test fun replacedReaderDropsOldSuccessFailureAndCallbacksAfterBack() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val callbacks = mutableListOf<FlowCollector<Either<TimelineReaderFailure, ViewerWindow>>>()
        var cancelled = 0
        val reader = object : ViewerReader {
            override fun observe(collection: MediaCollection, anchor: TimelinePosition) =
                object : Flow<Either<TimelineReaderFailure, ViewerWindow>> {
                    override suspend fun collect(collector: FlowCollector<Either<TimelineReaderFailure, ViewerWindow>>) {
                        callbacks += collector
                        try { awaitCancellation() } finally { cancelled++ }
                    }
                }
        }
        val original = item(1)
        val replacement = original.copy(generationModified = 2, size = 200)
        val request = MediaViewingRequest(MediaCollection(MediaCollectionMembership.Timeline), original)
        instrumentation.runOnMainSync {
            val model = ViewerViewModel(SavedStateHandle(), reader, UnusedHiddenMedia,
                VideoSessionEngineFactory { error("Still must not create video") },
                AnimatedMediaEngineFactory { error("Still must not create animation") }, previews, { it.toViewerBundle() })
            fun window(source: MediaTile) = ViewerWindow(emptyList(), source, emptyList(), 0, 1, 1).right()
            model.open(request)
            runBlocking { callbacks[0].emit(window(replacement)) }
            assertEquals(replacement, model.state.value.request!!.item)
            assertEquals(2, callbacks.size)
            runBlocking {
                callbacks[0].emit(TimelineReaderFailure.NOT_READY.left())
                callbacks[0].emit(window(original))
            }
            assertFalse(model.state.value.failed)
            assertEquals(replacement, model.state.value.request!!.item)
            model.retry()
            runBlocking { callbacks[1].emit(TimelineReaderFailure.NOT_READY.left()) }
            assertFalse(model.state.value.failed)
            val beforeBack = model.state.value
            model.close()
            runBlocking {
                callbacks.last().emit(window(original))
                callbacks.last().emit(TimelineReaderFailure.NOT_READY.left())
            }
            assertEquals(beforeBack, model.state.value)
        }
        instrumentation.waitForIdleSync()
        assertEquals(3, cancelled)
    }

    @Test fun processRestorationWithoutPixelsPreservesKnownUnavailableStateBeforeReaderCompletes() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val request = MediaViewingRequest(MediaCollection(MediaCollectionMembership.Timeline), item(2))
        val saved = SavedStateHandle(mapOf("viewer.request" to request.toViewerBundle(), "viewer.unavailable" to true))
        val reader = object : ViewerReader {
            override fun observe(collection: MediaCollection, anchor: TimelinePosition) =
                kotlinx.coroutines.flow.flow<Either<TimelineReaderFailure, ViewerWindow>> { awaitCancellation() }
        }
        instrumentation.runOnMainSync {
            val model = ViewerViewModel(saved, reader, UnusedHiddenMedia,
                VideoSessionEngineFactory { error("Unavailable source must not create video") },
                AnimatedMediaEngineFactory { error("Unavailable source must not create animation") }, previews, { it.toViewerBundle() })
            model.open(request.copy(item = item(1)))
            assertEquals(request, model.state.value.request)
            assertFalse(model.state.value.confirmed)
            assertEquals(ViewerPageAvailability.UNAVAILABLE, model.state.value.pages.single().availability)
            model.close()
        }
    }

    @Test fun oldVersionHandoffCannotExposeBeforeReaderAndNewVersionFitAgree() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val old = item(1)
        val current = old.copy(generationModified = 2, size = 200)
        fun frame(source: MediaTile) = object : ViewerFrame {
            override val source = source
            override fun fits(width: Int, height: Int) = true
        }
        val replacement = frame(current)
        val decode = kotlinx.coroutines.CompletableDeferred<ViewerFrame>()
        val images = object : PreviewLoader by previews {
            override suspend fun prepare(source: MediaTile, width: Int, height: Int): Either<com.mudlej.mjgallery.media.ViewerMediaFailure, ViewerFrame> {
                assertEquals(current, source)
                return decode.await().right()
            }
        }
        val callbacks = mutableListOf<FlowCollector<Either<TimelineReaderFailure, ViewerWindow>>>()
        val reader = object : ViewerReader {
            override fun observe(collection: MediaCollection, anchor: TimelinePosition) =
                object : Flow<Either<TimelineReaderFailure, ViewerWindow>> {
                    override suspend fun collect(collector: FlowCollector<Either<TimelineReaderFailure, ViewerWindow>>) {
                        callbacks += collector
                        awaitCancellation()
                    }
                }
        }
        lateinit var model: ViewerViewModel
        instrumentation.runOnMainSync {
            model = ViewerViewModel(SavedStateHandle(), reader, UnusedHiddenMedia,
                VideoSessionEngineFactory { error("Still must not create video") },
                AnimatedMediaEngineFactory { error("Still must not create animation") }, images, { it.toViewerBundle() })
            model.open(MediaViewingRequest(MediaCollection(MediaCollectionMembership.Timeline), old))
            model.attach(1080, 2400, frame(old))
            assertFalse("An unconfirmed handoff must not authorize first exposure", model.canExpose())
            runBlocking { callbacks.last().emit(ViewerWindow(emptyList(), current, emptyList(), 0, 1, 1).right()) }
            assertTrue(model.state.value.confirmed)
            assertFalse("A new source needs its own matching fit", model.canExpose())
            assertNull(model.stillState.value.frame)
            decode.complete(replacement)
        }
        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync {
            assertTrue(model.canExpose())
            assertSame(replacement, model.stillState.value.frame)
            model.close()
        }
    }

    @Test fun transientReaderFailureRecoversOnSameSourceWithoutRetryOrNewDecode() =
        exerciseReaderRecovery(terminalDecodeFailure = false)

    @Test fun successfulReaderReconfirmationDoesNotEraseTerminalDecodeFailure() =
        exerciseReaderRecovery(terminalDecodeFailure = true)

    @Test fun settledIdentityMissingFromNeighborWindowAwaitsExactAuthorityAndKeepsOtherPagesReachable() {
        val first = item(2)
        val next = item(1)
        val callbacks = mutableListOf<FlowCollector<Either<TimelineReaderFailure, ViewerWindow>>>()
        val reader = object : ViewerReader {
            override fun observe(collection: MediaCollection, anchor: TimelinePosition) =
                object : Flow<Either<TimelineReaderFailure, ViewerWindow>> {
                    override suspend fun collect(collector: FlowCollector<Either<TimelineReaderFailure, ViewerWindow>>) {
                        callbacks += collector
                        awaitCancellation()
                    }
                }
        }
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val owner = ViewModelStore()
            val saved = SavedStateHandle()
            val model = ViewerViewModel(saved, reader, UnusedHiddenMedia,
                VideoSessionEngineFactory { error("Still-only viewer") },
                AnimatedMediaEngineFactory { error("Still-only viewer") }, previews, { it.toViewerBundle() })
            owner.put("viewer", model)
            try {
                model.open(MediaViewingRequest(MediaCollection(MediaCollectionMembership.Timeline), first))
                runBlocking {
                    callbacks.last().emit(ViewerWindow(emptyList(), first, listOf(next), 0, 2, 1).right())
                    callbacks.last().emit(ViewerWindow(emptyList(), first, emptyList(), 0, 2, 2).right())
                }
                model.select(next)
                assertEquals(next, model.state.value.request?.item)
                assertEquals(next, saved.get<android.os.Bundle>("viewer.request")!!.viewerRequest()!!.item)
                assertFalse(model.state.value.confirmed)
                assertEquals(listOf(ViewerPage(first), ViewerPage(next, ViewerPageAvailability.WAITING)), model.state.value.pages)
                assertEquals(false, saved.get<Boolean>("viewer.unavailable"))
                runBlocking {
                    callbacks.last().emit(ViewerWindow(listOf(first), next, emptyList(), 1, 2, 2).right())
                }
                assertTrue(model.state.value.confirmed)
                assertEquals(ViewerPage(next), model.state.value.pages.last())
                model.close()
                assertEquals(next, model.state.value.request?.item)
            } finally { owner.clear() }
        }
    }

    private fun exerciseReaderRecovery(terminalDecodeFailure: Boolean) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val source = item(1)
        val frame = object : ViewerFrame {
            override val source = source
            override fun fits(width: Int, height: Int) = true
        }
        var failDecode = terminalDecodeFailure
        var decodes = 0
        val images = object : PreviewLoader by previews {
            override suspend fun prepare(source: MediaTile, width: Int, height: Int):
                Either<com.mudlej.mjgallery.media.ViewerMediaFailure, ViewerFrame> {
                decodes++
                return if (failDecode) com.mudlej.mjgallery.media.ViewerMediaFailure.UNAVAILABLE.left() else frame.right()
            }
        }
        val callbacks = mutableListOf<FlowCollector<Either<TimelineReaderFailure, ViewerWindow>>>()
        val reader = object : ViewerReader {
            override fun observe(collection: MediaCollection, anchor: TimelinePosition) =
                object : Flow<Either<TimelineReaderFailure, ViewerWindow>> {
                    override suspend fun collect(collector: FlowCollector<Either<TimelineReaderFailure, ViewerWindow>>) {
                        callbacks += collector
                        awaitCancellation()
                    }
                }
        }
        instrumentation.runOnMainSync {
            val owner = ViewModelStore()
            val model = ViewerViewModel(SavedStateHandle(), reader, UnusedHiddenMedia,
                VideoSessionEngineFactory { error("Still-only viewer") },
                AnimatedMediaEngineFactory { error("Still-only viewer") }, images, { it.toViewerBundle() })
            owner.put("viewer", model)
            try {
                model.open(MediaViewingRequest(MediaCollection(MediaCollectionMembership.Timeline), source))
                model.attach(1080, 2400)
                val window = ViewerWindow(emptyList(), source, emptyList(), 0, 1, 1).right()
                runBlocking { callbacks.last().emit(window) }
                assertEquals(!terminalDecodeFailure, model.stillState.value.ready)
                assertEquals(1, decodes)
                runBlocking { callbacks.last().emit(TimelineReaderFailure.STALE_GENERATION.left()) }
                assertTrue(model.state.value.failed)
                assertFalse(model.stillState.value.ready)
                assertTrue(model.stillState.value.failed)
                failDecode = false
                runBlocking { callbacks.last().emit(window) }
                assertFalse(model.state.value.failed)
                assertTrue(model.state.value.confirmed)
                assertEquals(ViewerPageAvailability.AVAILABLE, model.state.value.pages.single().availability)
                assertEquals(terminalDecodeFailure, model.stillState.value.failed)
                assertEquals(!terminalDecodeFailure, model.stillState.value.ready)
                assertEquals("Reconfirmation does not retry terminal decodes or replace retained pixels", 1, decodes)
                if (terminalDecodeFailure) {
                    model.retry()
                    runBlocking { callbacks.last().emit(window) }
                    assertEquals(2, decodes)
                }
                assertTrue(model.stillState.value.ready)
                assertFalse(model.stillState.value.failed)
                assertSame(frame, model.stillState.value.frame)
            } finally { owner.clear() }
        }
    }
}
