package com.mudlej.mjgallery.feature.viewer

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.lifecycle.SavedStateHandle
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.diagnostics.OperationId
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.HiddenAlbumContent
import com.mudlej.mjgallery.library.HiddenContent
import com.mudlej.mjgallery.library.HiddenMedia
import com.mudlej.mjgallery.library.MutationAction
import com.mudlej.mjgallery.library.MutationItemResult
import com.mudlej.mjgallery.library.MutationItemStatus
import com.mudlej.mjgallery.library.MutationOperation
import com.mudlej.mjgallery.library.MutationPhase
import com.mudlej.mjgallery.library.MutationReason
import com.mudlej.mjgallery.library.TimelineReaderFailure
import com.mudlej.mjgallery.library.ViewerReader
import com.mudlej.mjgallery.library.ViewerWindow
import com.mudlej.mjgallery.media.PreviewLoader
import com.mudlej.mjgallery.media.ViewerFrame
import com.mudlej.mjgallery.media.ViewerMediaFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ViewerPageAvailabilityTest {
    private val first = tile(1)
    private val next = tile(2)

    @BeforeEach fun mainDispatcher() { Dispatchers.setMain(UnconfinedTestDispatcher()) }
    @AfterEach fun resetDispatcher() { Dispatchers.resetMain() }

    @Test
    fun `a removed item whose fresh read fails keeps waiting and advances on the next read`() {
        for (action in MutationAction.entries) {
            val reader = Reader()
            val model = model(reader)
            model.open(request(first))
            emit(reader, ViewerWindow(emptyList(), first, listOf(next), 0, 2, 1).right())
            assertEquals(ViewerPageAvailability.AVAILABLE, model.state.value.pages.first { it.media == first }.availability)

            model.mutationCompleted(operation(action, first))
            assertTrue(model.state.value.resolvingRemoval)
            assertEquals(ViewerPageAvailability.REMOVED, model.state.value.pages.first { it.media == first }.availability)

            for (failure in listOf(TimelineReaderFailure.NOT_READY, TimelineReaderFailure.STALE_GENERATION)) {
                emit(reader, failure.left())
                assertFalse(model.state.value.failed)
                assertTrue(model.state.value.resolvingRemoval)
                assertFalse(model.state.value.exitRequested)
                assertEquals(ViewerPageAvailability.REMOVED, model.state.value.pages.first { it.media == first }.availability)
            }

            emit(reader, ViewerWindow(emptyList(), null, listOf(next), 0, 1, 2).right())
            assertEquals(next, model.state.value.request?.item)
            assertFalse(model.state.value.resolvingRemoval)
            assertFalse(model.state.value.pages.any { it.media.key == first.key })
            assertEquals(ViewerPageAvailability.AVAILABLE, model.state.value.pages.single().availability)
            model.close()
        }
    }

    @Test
    fun `a current item missing from the window becomes unavailable without a read failure`() {
        val saved = SavedStateHandle()
        val reader = Reader()
        val model = model(reader, saved = saved)
        model.open(request(first))
        emit(reader, ViewerWindow(emptyList(), first, emptyList(), 0, 1, 1).right())
        assertTrue(model.state.value.confirmed)

        emit(reader, ViewerWindow(emptyList(), null, emptyList(), 0, 1, 2).right())

        var state = model.state.value
        assertEquals(ViewerPageAvailability.UNAVAILABLE, state.pages.single().availability)
        assertFalse(state.failed)
        assertTrue(state.confirmed)
        assertEquals(true, saved.get<Boolean>("viewer.unavailable"))
        assertTrue(model.canExpose())

        emit(reader, TimelineReaderFailure.NOT_READY.left())
        state = model.state.value
        assertEquals(ViewerPageAvailability.UNAVAILABLE, state.pages.single().availability)
        assertFalse(state.failed)
        assertTrue(model.canExpose())
        model.close()
    }

    @Test
    fun `a decode failure keeps an existing item available for retry`() {
        val reader = Reader()
        val model = model(reader, images = FailingPreviews)
        model.open(request(first))
        model.attach(1080, 2400)
        emit(reader, ViewerWindow(emptyList(), first, emptyList(), 0, 1, 1).right())

        val state = model.state.value
        assertFalse(state.failed)
        assertEquals(ViewerPageAvailability.AVAILABLE, state.pages.single().availability)
        assertTrue(model.stillState.value.failed)
        assertTrue(model.canExpose())
        model.close()
    }

    private fun emit(reader: Reader, value: Either<TimelineReaderFailure, ViewerWindow>) =
        runBlocking { reader.callbacks.last().emit(value) }

    private fun model(
        reader: ViewerReader,
        images: PreviewLoader = Previews,
        saved: SavedStateHandle = SavedStateHandle(),
    ) = ViewerViewModel(saved, reader, NoHidden, { error("No video") }, { error("No animation") }, images, { null }, null)

    private fun request(item: MediaTile) =
        MediaViewingRequest(MediaCollection(MediaCollectionMembership.Timeline, TimelineDirection.NEWEST_FIRST), item)

    private fun operation(action: MutationAction, item: MediaTile) = MutationOperation(
        OperationId.create("viewer-removal").getOrNull()!!, action, MutationPhase.COMPLETE,
        listOf(MutationItemResult(item.key, item.displayName, MutationItemStatus.CHANGED, MutationReason.NONE)),
    )

    private fun tile(id: Long) = MediaTile(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()!!,
        "$id.jpg", "image/jpeg", 20, 30, 0, 1_700_000_000_000 + id, 1_700_000_000_000 + id, 1, 100)

    private class Reader : ViewerReader {
        val callbacks = mutableListOf<FlowCollector<Either<TimelineReaderFailure, ViewerWindow>>>()
        override fun observe(collection: MediaCollection, anchor: TimelinePosition):
            Flow<Either<TimelineReaderFailure, ViewerWindow>> = object : Flow<Either<TimelineReaderFailure, ViewerWindow>> {
                override suspend fun collect(collector: FlowCollector<Either<TimelineReaderFailure, ViewerWindow>>) {
                    callbacks += collector
                    awaitCancellation()
                }
            }
    }

    private object NoHidden : HiddenMedia {
        override suspend fun hide(keys: Collection<MediaKey>) = 0
        override suspend fun unhide(keys: Collection<MediaKey>) = 0
        override suspend fun hideAlbum(album: AlbumId) = 0
        override suspend fun unhideAlbum(album: AlbumId) = 0
        override suspend fun prune() = 0
        override fun observe(): Flow<Either<TimelineReaderFailure, HiddenContent>> = emptyFlow()
        override fun observeAlbum(album: AlbumId): Flow<Either<TimelineReaderFailure, HiddenAlbumContent>> = flowOf()
    }

    private object Previews : PreviewLoader {
        override fun cached(source: MediaTile, width: Int, height: Int): ViewerFrame? = null
        override suspend fun prepare(source: MediaTile, width: Int, height: Int): Either<ViewerMediaFailure, ViewerFrame> =
            awaitCancellation()
        override fun offerOpening(frame: ViewerFrame): String = error("Not browser admission")
        override fun takeOpening(id: String?, source: MediaTile): ViewerFrame? = null
        override fun discardOpening(id: String?) = Unit
        @Composable override fun Fit(frame: ViewerFrame, modifier: Modifier) = Unit
    }

    private object FailingPreviews : PreviewLoader {
        override fun cached(source: MediaTile, width: Int, height: Int): ViewerFrame? = null
        override suspend fun prepare(source: MediaTile, width: Int, height: Int): Either<ViewerMediaFailure, ViewerFrame> =
            ViewerMediaFailure.UNAVAILABLE.left()
        override fun offerOpening(frame: ViewerFrame): String = error("Not browser admission")
        override fun takeOpening(id: String?, source: MediaTile): ViewerFrame? = null
        override fun discardOpening(id: String?) = Unit
        @Composable override fun Fit(frame: ViewerFrame, modifier: Modifier) = Unit
    }
}
