package com.mudlej.mjgallery.feature.viewer

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.lifecycle.SavedStateHandle
import arrow.core.Either
import arrow.core.right
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.domain.media.PinScope
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.HiddenAlbumContent
import com.mudlej.mjgallery.library.HiddenContent
import com.mudlej.mjgallery.library.HiddenMedia
import com.mudlej.mjgallery.library.HiddenMediaItem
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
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
class ViewerPinnedTest {
    private val a = tile(1)
    private val b = tile(2)
    private val c = tile(3)
    private val d = tile(4)
    private val stranger = tile(9)
    private val pinned = MediaCollectionMembership.Pinned(PinScope.Timeline)

    @BeforeEach fun mainDispatcher() { Dispatchers.setMain(UnconfinedTestDispatcher()) }
    @AfterEach fun resetDispatcher() { Dispatchers.resetMain() }

    @Test
    fun `unpinning the shown item keeps it on screen with its neighbours`() {
        val pins = Pins(a, b, c, d)
        val model = model(pins)
        model.open(request(b))
        assertEquals(listOf(a, b, c, d), media(model))

        pins.unpin(b)

        val state = model.state.value
        assertEquals(b, state.request?.item)
        assertEquals(listOf(a, b, c, d), media(model))
        assertTrue(state.pages.all { it.availability == ViewerPageAvailability.AVAILABLE })
        assertFalse(state.failed)
        assertFalse(state.exitRequested)
        assertEquals(4, state.count)
        model.close()
    }

    @Test
    fun `an unpinned item stays in the pager after swiping away and back`() {
        val pins = Pins(a, b, c, d)
        val model = model(pins)
        model.open(request(b))
        pins.unpin(b)

        model.select(d)
        assertEquals(listOf(a, b, c, d), media(model))
        model.select(b)

        assertEquals(b, model.state.value.request?.item)
        assertEquals(listOf(a, b, c, d), media(model))
        assertEquals(ViewerPageAvailability.AVAILABLE, model.state.value.pages.first { it.media == b }.availability)
        model.close()
    }

    @Test
    fun `pinning the kept item again puts it at the end of the pin order`() {
        val pins = Pins(a, b, c, d)
        val model = model(pins)
        model.open(request(b))
        pins.unpin(b)

        pins.pin(b)

        assertEquals(b, model.state.value.request?.item)
        assertEquals(listOf(a, c, d, b), media(model))
        model.close()
    }

    @Test
    fun `a hidden kept item does not come back into the pager`() {
        val pins = Pins(a, b, c, d)
        val model = model(pins, hidden = Hidden { pins.unpin(it) })
        model.open(request(b))
        pins.unpin(b)

        model.hide()

        assertEquals(c, model.state.value.request?.item)
        assertEquals(listOf(a, c, d), media(model))
        model.close()
    }

    @Test
    fun `a retry after a failed read keeps the neighbours of an unpinned item`() {
        val pins = Pins(a, b, c)
        val model = model(pins)
        model.open(request(b))
        pins.unpin(b)
        pins.failing = true
        pins.pin(d)
        assertTrue(model.state.value.failed)

        pins.failing = false
        model.retry()

        assertEquals(b, model.state.value.request?.item)
        assertEquals(listOf(a, b, c, d), media(model))
        assertFalse(model.state.value.failed)
        model.close()
    }

    @Test
    fun `a read that recovers on its own keeps the neighbours of an unpinned item`() {
        val pins = Pins(a, b, c)
        val model = model(pins)
        model.open(request(b))
        pins.unpin(b)
        pins.failing = true
        pins.pin(d)
        assertTrue(model.state.value.failed)

        pins.failing = false
        pins.pin(stranger)

        assertEquals(b, model.state.value.request?.item)
        assertEquals(listOf(a, b, c), media(model))
        assertEquals(0, model.state.value.firstOrdinal)
        assertFalse(model.state.value.failed)
        model.close()
    }

    @Test
    fun `a pinned item read as missing for a moment is available again on the next read`() {
        val pins = Pins(a, b, c)
        val model = model(pins)
        model.open(request(b))
        pins.blank = true
        pins.pin(d)
        assertEquals(ViewerPageAvailability.UNAVAILABLE, model.state.value.pages.first { it.media.key == b.key }.availability)

        pins.blank = false
        pins.pin(stranger)

        assertEquals(b, model.state.value.request?.item)
        assertEquals(ViewerPageAvailability.AVAILABLE, model.state.value.pages.first { it.media.key == b.key }.availability)
        model.close()
    }

    @Test
    fun `a guarded hide is dropped when another item is shown`() {
        val hiddenKeys = mutableListOf<MediaKey>()
        val model = model(Pins(a, b, c, d), hidden = Hidden { hiddenKeys += it })
        model.open(request(b))
        model.select(c)
        var removed = false

        model.hide({ removed = true }, b.key)

        assertTrue(hiddenKeys.isEmpty())
        assertFalse(removed)
        assertEquals(c, model.state.value.request?.item)
        model.hide({ removed = true }, c.key)
        assertEquals(listOf(c.key), hiddenKeys)
        assertTrue(removed)
        model.close()
    }

    @Test
    fun `a restored pinned viewer whose item is no longer pinned closes`() {
        val model = model(Pins(a, b, c, d))

        model.open(request(stranger))

        assertTrue(model.state.value.exitRequested)
        model.close()
    }

    private fun media(model: ViewerViewModel) = model.state.value.pages.map { it.media }

    private fun model(pins: Pins, hidden: HiddenMedia = Hidden {}) = ViewerViewModel(
        SavedStateHandle(), pins, hidden,
        { error("No video in this test") }, { error("No animation in this test") }, Previews(), { null }, null,
    )

    private fun request(item: MediaTile) = MediaViewingRequest(MediaCollection(pinned), item)

    private fun tile(id: Long) = MediaTile(
        MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()!!,
        "$id.jpg", "image/jpeg", 20, 30, 0, id * 1_000, id, 1, 100,
    )

    private inner class Pins(vararg items: MediaTile) : ViewerReader {
        private val order = MutableStateFlow(items.toList())
        var failing = false
        var blank = false

        fun unpin(key: MediaKey) { order.value = order.value.filter { it.key != key } }
        fun unpin(item: MediaTile) = unpin(item.key)
        fun pin(item: MediaTile) { order.value = order.value + item }

        override fun observe(collection: MediaCollection, anchor: TimelinePosition):
            Flow<Either<TimelineReaderFailure, ViewerWindow>> = observePinned(collection, anchor, emptyList())

        override fun observePinned(collection: MediaCollection, anchor: TimelinePosition, fallbacks: List<TimelinePosition>):
            Flow<Either<TimelineReaderFailure, ViewerWindow>> {
            check(collection.membership == pinned)
            return order.map { list ->
                if (failing) return@map Either.Left(TimelineReaderFailure.DATABASE_IO)
                if (blank) return@map ViewerWindow(emptyList(), null, emptyList(), 0, list.size, 1).right()
                val member = list.any { it.key == anchor.key }
                val center = if (member) anchor.key else fallbacks.map { it.key }.firstOrNull { key -> list.any { it.key == key } }
                val index = list.indexOfFirst { it.key == center }
                if (index < 0) ViewerWindow(emptyList(), null, emptyList(), 0, list.size, 1, anchorMember = false).right()
                else ViewerWindow(list.subList(0, index), list[index], list.subList(index + 1, list.size), index, list.size, 1,
                    anchorMember = member).right()
            }
        }
    }

    private class Hidden(private val onHide: (MediaKey) -> Unit) : HiddenMedia {
        override suspend fun hide(keys: Collection<MediaKey>): Int = keys.onEach(onHide).size
        override suspend fun unhide(keys: Collection<MediaKey>): Int = keys.size
        override suspend fun hideAlbum(album: AlbumId): Int = 0
        override suspend fun unhideAlbum(album: AlbumId): Int = 0
        override suspend fun prune(): Int = 0
        override fun observe(): Flow<Either<TimelineReaderFailure, HiddenContent>> =
            flowOf(HiddenContent(emptyList(), emptyList<HiddenMediaItem>()).right())
        override fun observeAlbum(album: AlbumId): Flow<Either<TimelineReaderFailure, HiddenAlbumContent>> = flowOf()
    }

    private class Previews : PreviewLoader {
        override fun cached(source: MediaTile, width: Int, height: Int): ViewerFrame? = null
        override suspend fun prepare(source: MediaTile, width: Int, height: Int): Either<ViewerMediaFailure, ViewerFrame> =
            awaitCancellation()
        override fun offerOpening(frame: ViewerFrame): String = error("Not browser admission")
        override fun takeOpening(id: String?, source: MediaTile): ViewerFrame? = null
        override fun discardOpening(id: String?) = Unit
        @Composable override fun Fit(frame: ViewerFrame, modifier: Modifier) = Unit
    }
}
