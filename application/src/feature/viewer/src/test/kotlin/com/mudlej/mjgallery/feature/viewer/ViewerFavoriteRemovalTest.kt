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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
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
class ViewerFavoriteRemovalTest {
    private val newer = tile(1, 2_000)
    private val older = tile(2, 1_000)
    private val favorites = MediaCollectionMembership.Favorites
    private val rows = MutableStateFlow(listOf(newer, older))
    private val library = MutableStateFlow(listOf(newer, older))

    @BeforeEach fun mainDispatcher() { Dispatchers.setMain(UnconfinedTestDispatcher()) }
    @AfterEach fun resetDispatcher() { Dispatchers.resetMain() }

    @Test
    fun `an unfavorited photo stays until the user swipes away`() {
        val model = model()
        model.open(request(favorites, newer))

        rows.value = listOf(older)

        val kept = model.state.value
        assertEquals(newer.key, kept.request?.item?.key)
        assertEquals(listOf(newer.key, older.key), kept.pages.map { it.media.key })
        assertTrue(kept.pages.all { it.availability == ViewerPageAvailability.AVAILABLE })
        assertEquals(2, kept.count)

        model.select(older)

        assertEquals(listOf(older.key), model.state.value.pages.map { it.media.key })
        assertEquals(1, model.state.value.count)
        model.close()
    }

    @Test
    fun `the last favorite stays open and can be favorited again`() {
        rows.value = listOf(newer)
        val model = model()
        model.open(request(favorites, newer))

        rows.value = emptyList()

        assertFalse(model.state.value.exitRequested)
        assertEquals(listOf(ViewerPage(newer)), model.state.value.pages)

        rows.value = listOf(newer)
        assertEquals(listOf(ViewerPage(newer)), model.state.value.pages)
        assertEquals(1, model.state.value.count)
        model.close()
    }

    @Test
    fun `a photo that left the library is unavailable, before or after it was unfavorited`() {
        val model = model()
        model.open(request(favorites, newer))
        rows.value = listOf(older)
        assertEquals(ViewerPageAvailability.AVAILABLE, model.state.value.pages.first().availability)

        library.value = listOf(older)
        assertEquals(ViewerPageAvailability.UNAVAILABLE, model.state.value.pages.first().availability)
        model.close()

        rows.value = listOf(newer, older)
        val other = model()
        other.open(request(favorites, newer))
        assertEquals(ViewerPageAvailability.UNAVAILABLE, other.state.value.pages.first().availability)
        other.close()
    }

    private fun model() = ViewerViewModel(SavedStateHandle(), Reader(), NoHidden,
        { error("No video in this test") }, { error("No animation in this test") }, Previews, { null })

    private fun request(membership: MediaCollectionMembership, item: MediaTile) =
        MediaViewingRequest(MediaCollection(membership), item)

    private fun tile(id: Long, instant: Long) = MediaTile(
        MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()!!,
        "$id.jpg", "image/jpeg", 20, 30, 0, instant, instant, 1, 100,
    )

    private inner class Reader : ViewerReader {
        override fun observe(collection: MediaCollection, anchor: TimelinePosition):
            Flow<Either<TimelineReaderFailure, ViewerWindow>> {
            check(collection.membership == favorites)
            return combine(rows, library) { favorites, visible ->
                val media = favorites.filter { it in visible }
                val current = media.firstOrNull { it.key == anchor.key }
                val before = media.filter { it.timelineInstant > anchor.timelineInstant }
                ViewerWindow(before, current,
                    media.filter { it.timelineInstant < anchor.timelineInstant }, before.size, media.size, 1,
                    left = visible.firstOrNull { it.key == anchor.key && current == null }).right()
            }
        }
    }

    private object NoHidden : HiddenMedia {
        override suspend fun hide(keys: Collection<MediaKey>): Int = error("Not hidden")
        override suspend fun unhide(keys: Collection<MediaKey>): Int = error("Not hidden")
        override suspend fun hideAlbum(album: AlbumId): Int = 0
        override suspend fun unhideAlbum(album: AlbumId): Int = 0
        override suspend fun prune(): Int = 0
        override fun observe(): Flow<Either<TimelineReaderFailure, HiddenContent>> = flowOf()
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
