package com.mudlej.mjgallery.feature.viewer

import android.database.sqlite.SQLiteException
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.lifecycle.SavedStateHandle
import arrow.core.Either
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.AlbumId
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
import com.mudlej.mjgallery.preferences.PreferenceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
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
class ViewerHiddenChangeTest {
    private val camera2024 = tile(1, "camera.jpg", 1_704_067_200_000)
    private val screenshots2025 = tile(2, "screenshot.png", 1_735_689_600_000)
    private val stray = tile(3, "stray.jpg", 1_672_531_200_000)

    @BeforeEach fun mainDispatcher() { Dispatchers.setMain(UnconfinedTestDispatcher()) }
    @AfterEach fun resetDispatcher() { Dispatchers.resetMain() }

    @Test
    fun `a settled page missing from the Hidden window keeps the Hidden order`() {
        val model = model(MediaCollectionMembership.Hidden(), Hidden())
        model.open(request(MediaCollectionMembership.Hidden(), camera2024))
        assertEquals(listOf(camera2024, screenshots2025), model.state.value.pages.map { it.media })

        model.select(stray)

        assertEquals(listOf(camera2024, screenshots2025, stray), model.state.value.pages.map { it.media })
        assertEquals(stray, model.state.value.request?.item)
        assertEquals(ViewerPageAvailability.WAITING, model.state.value.pages.last().availability)
        assertFalse(model.canExpose())
        model.close()
    }

    @Test
    fun `a failed hide reports it and stays on the item`() {
        val model = model(MediaCollectionMembership.Timeline, Hidden(fail = true))
        model.open(request(MediaCollectionMembership.Timeline, camera2024))
        val messages = mutableListOf<ViewerMessage>()
        val collector = CoroutineScope(Dispatchers.Main).launchCollect(model, messages)

        model.hide()

        assertEquals(listOf(ViewerMessage.HIDE_FAILED), messages)
        assertEquals(camera2024, model.state.value.request?.item)
        assertFalse(model.state.value.exitRequested)
        collector.cancel()
        model.close()
    }

    @Test
    fun `a failed unhide reports it and stays on the item`() {
        val model = model(MediaCollectionMembership.Hidden(), Hidden(fail = true))
        model.open(request(MediaCollectionMembership.Hidden(), camera2024))
        val messages = mutableListOf<ViewerMessage>()
        val collector = CoroutineScope(Dispatchers.Main).launchCollect(model, messages)

        model.unhide()

        assertEquals(listOf(ViewerMessage.UNHIDE_FAILED), messages)
        assertEquals(camera2024, model.state.value.request?.item)
        assertFalse(model.state.value.exitRequested)
        collector.cancel()
        model.close()
    }

    @Test
    fun `unhide asks first and only a confirmed answer unhides`() {
        val hidden = Hidden()
        val model = model(MediaCollectionMembership.Hidden(), hidden)
        model.open(request(MediaCollectionMembership.Hidden(), camera2024))

        model.requestUnhide()
        assertTrue(model.confirmingUnhide.value)
        assertEquals(0, hidden.unhidden)
        model.cancelUnhide()
        assertFalse(model.confirmingUnhide.value)
        assertEquals(0, hidden.unhidden)

        model.requestUnhide()
        model.unhide()

        assertFalse(model.confirmingUnhide.value)
        assertEquals(1, hidden.unhidden)
        model.close()
    }

    @Test
    fun `an open unhide question survives recreation`() {
        val saved = SavedStateHandle()
        val first = model(MediaCollectionMembership.Hidden(), Hidden(), saved)
        first.open(request(MediaCollectionMembership.Hidden(), camera2024))
        first.requestUnhide()
        first.close()

        val recreated = model(MediaCollectionMembership.Hidden(), Hidden(), saved)

        assertTrue(recreated.confirmingUnhide.value)
        recreated.close()
    }

    @Test
    fun `a page settling late on an unhidden item does not select it again`() {
        val model = model(MediaCollectionMembership.Hidden(), Hidden())
        model.open(request(MediaCollectionMembership.Hidden(), camera2024))
        model.requestUnhide()
        model.unhide()
        assertEquals(screenshots2025.key, model.state.value.request?.item?.key)

        model.select(camera2024)

        assertEquals(screenshots2025.key, model.state.value.request?.item?.key)
        model.close()
    }

    @Test
    fun `items of a hidden album are never unhidden one by one`() {
        val hidden = Hidden()
        val album = MediaCollectionMembership.Hidden(AlbumId("external_primary", "DCIM/Camera/"))
        val model = model(album, hidden)
        model.open(request(album, camera2024))

        model.requestUnhide()
        model.unhide()

        assertFalse(model.confirmingUnhide.value)
        assertEquals(0, hidden.unhidden)
        model.close()
    }

    @Test
    fun `unhide is never asked outside Hidden`() {
        val model = model(MediaCollectionMembership.Timeline, Hidden())
        model.open(request(MediaCollectionMembership.Timeline, camera2024))

        model.requestUnhide()

        assertFalse(model.confirmingUnhide.value)
        model.close()
    }

    @Test
    fun `a hide that moves to the next item offers the tip and no failure`() {
        val tips = Tips()
        val model = model(MediaCollectionMembership.Timeline, Hidden(), tips = tips)
        model.open(request(MediaCollectionMembership.Timeline, camera2024))
        val messages = mutableListOf<ViewerMessage>()
        val collector = CoroutineScope(Dispatchers.Main).launchCollect(model, messages)

        model.hide()
        model.hideTipShown()
        model.select(camera2024)
        model.hide()
        model.hideTipShown()
        model.select(camera2024)
        model.hide()
        model.disableHideTip()
        model.select(camera2024)
        model.hide()

        assertEquals(listOf(ViewerMessage.HIDE_TIP, ViewerMessage.HIDE_TIP, ViewerMessage.HIDE_TIP_WITH_OPT_OUT), messages)
        assertFalse(model.closedByHide)
        collector.cancel()
        model.close()
    }

    @Test
    fun `a hide that empties the viewer leaves the tip to the gallery`() {
        val model = model(MediaCollectionMembership.Timeline, Hidden(), tips = Tips())
        model.open(request(MediaCollectionMembership.Timeline, stray))
        val messages = mutableListOf<ViewerMessage>()
        val collector = CoroutineScope(Dispatchers.Main).launchCollect(model, messages)

        model.hide()

        assertTrue(model.state.value.exitRequested)
        assertTrue(model.closedByHide)
        assertTrue(messages.isEmpty())
        collector.cancel()
        model.close()
    }

    @Test
    fun `a failed hide offers no tip`() {
        val model = model(MediaCollectionMembership.Timeline, Hidden(fail = true), tips = Tips())
        model.open(request(MediaCollectionMembership.Timeline, camera2024))
        val messages = mutableListOf<ViewerMessage>()
        val collector = CoroutineScope(Dispatchers.Main).launchCollect(model, messages)

        model.hide()

        assertEquals(listOf(ViewerMessage.HIDE_FAILED), messages)
        assertFalse(model.closedByHide)
        collector.cancel()
        model.close()
    }

    private fun CoroutineScope.launchCollect(model: ViewerViewModel, into: MutableList<ViewerMessage>) =
        launch { model.messages.collect { into += it } }

    private fun model(
        membership: MediaCollectionMembership,
        hidden: HiddenMedia,
        saved: SavedStateHandle = SavedStateHandle(),
        tips: PreferenceStore? = null,
    ) = ViewerViewModel(
        saved, Reader(membership), hidden,
        { error("No video in this test") }, { error("No animation in this test") }, Previews(), { null }, tips,
    )

    private fun request(membership: MediaCollectionMembership, item: MediaTile) =
        MediaViewingRequest(MediaCollection(membership, TimelineDirection.NEWEST_FIRST), item)

    private fun tile(id: Long, name: String, instant: Long) = MediaTile(
        MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()!!,
        name, "image/jpeg", 20, 30, 0, instant, instant, 1, 100,
    )

    private inner class Reader(private val membership: MediaCollectionMembership) : ViewerReader {
        override fun observe(collection: MediaCollection, anchor: TimelinePosition):
            Flow<Either<TimelineReaderFailure, ViewerWindow>> {
            check(collection.membership == membership)
            return if (anchor.key == camera2024.key) flowOf(ViewerWindow(emptyList(), camera2024, listOf(screenshots2025), 0, 2, 1).right())
                else flow { awaitCancellation() }
        }
    }

    private class Hidden(private val fail: Boolean = false) : HiddenMedia {
        var unhidden = 0
        override suspend fun hide(keys: Collection<MediaKey>): Int = if (fail) throw SQLiteException("busy") else keys.size
        override suspend fun unhide(keys: Collection<MediaKey>): Int =
            if (fail) throw SQLiteException("busy") else keys.size.also { unhidden += it }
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
