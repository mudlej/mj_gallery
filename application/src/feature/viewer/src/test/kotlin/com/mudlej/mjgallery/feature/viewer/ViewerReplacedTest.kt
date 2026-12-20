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
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.HiddenAlbumContent
import com.mudlej.mjgallery.library.HiddenContent
import com.mudlej.mjgallery.library.HiddenMedia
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
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ViewerReplacedTest {
    private val heic = tile(1, "IMG_1.heic", 2048)
    private val next = tile(2, "IMG_2.jpg", 100)
    private val converted = tile(3, "IMG_1.jpg", 900)
    private val windows = mutableMapOf<MediaKey, MutableStateFlow<ViewerWindow?>>()

    @BeforeEach fun mainDispatcher() { Dispatchers.setMain(UnconfinedTestDispatcher()) }
    @AfterEach fun resetDispatcher() { Dispatchers.resetMain() }

    @Test fun `a converted item takes the original's page and then its own indexed row`() {
        val model = model()
        window(heic).value = ViewerWindow(emptyList(), heic, listOf(next), 0, 2, 1)
        model.open(MediaViewingRequest(MediaCollection(MediaCollectionMembership.Timeline, TimelineDirection.NEWEST_FIRST), heic))
        assertEquals(listOf(heic, next), model.state.value.pages.map { it.media })

        model.replaced(next.key, converted.key)
        assertEquals(heic, model.state.value.request?.item)

        model.replaced(heic.key, converted.key)
        assertEquals(converted.key, model.state.value.request?.item?.key)
        assertEquals(listOf(converted.key, next.key), model.state.value.pages.map { it.media.key })
        assertEquals(listOf(ViewerPageAvailability.WAITING, ViewerPageAvailability.AVAILABLE),
            model.state.value.pages.map { it.availability })
        assertFalse(model.canExpose())

        window(converted).value = ViewerWindow(emptyList(), converted, listOf(next), 0, 2, 2)
        assertEquals(converted, model.state.value.request?.item)
        assertEquals(listOf(converted, next), model.state.value.pages.map { it.media })
        assertEquals(listOf(ViewerPageAvailability.AVAILABLE, ViewerPageAvailability.AVAILABLE),
            model.state.value.pages.map { it.availability })
        model.close()
    }

    private fun window(item: MediaTile) = windows.getOrPut(item.key) { MutableStateFlow(null) }

    private fun model() = ViewerViewModel(SavedStateHandle(), Reader(), NoHidden, { error("No video") }, { error("No animation") },
        Previews, { null }, null)

    private fun tile(id: Long, name: String, size: Long) = MediaTile(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()!!,
        name, "image/jpeg", 20, 30, 0, 1_700_000_000_000, 1_700_000_000_000, 1, size)

    private inner class Reader : ViewerReader {
        override fun observe(collection: MediaCollection, anchor: TimelinePosition): Flow<Either<TimelineReaderFailure, ViewerWindow>> =
            windows.getOrPut(anchor.key) { MutableStateFlow(null) }.filterNotNull().let { flow ->
                kotlinx.coroutines.flow.flow { flow.collect { emit(it.right()) } }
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
}
