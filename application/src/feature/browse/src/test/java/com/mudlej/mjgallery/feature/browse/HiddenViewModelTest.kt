package com.mudlej.mjgallery.feature.browse

import android.database.sqlite.SQLiteException
import androidx.lifecycle.viewModelScope
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.library.HiddenAlbum
import com.mudlej.mjgallery.library.HiddenAlbumContent
import com.mudlej.mjgallery.library.HiddenContent
import com.mudlej.mjgallery.library.HiddenMedia
import com.mudlej.mjgallery.library.HiddenMediaItem
import com.mudlej.mjgallery.library.TimelineReaderFailure
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HiddenViewModelTest {
    companion object {
        init {
            System.setProperty("kotlinx.coroutines.fast.service.loader", "false")
        }
    }

    private val tile = MediaTile(requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull()), "a.jpg",
        "image/jpeg", 1, 1, 0, 0, 0, 1, 1)

    private fun hiddenModel(media: HiddenMedia) = HiddenViewModel(media, Dispatchers.Main)

    @Test
    fun `an unhide still finishes when Hidden closes mid-write`() {
        val gate = CompletableDeferred<Unit>()
        val media = FakeHidden(listOf(emptyList<HiddenMediaItem>().right()), gate = gate)
        val model = hiddenModel(media)
        model.unhide(listOf(tile)) {}
        model.unhideAlbum(album)
        model.viewModelScope.cancel()
        gate.complete(Unit)
        assertEquals(listOf(listOf(tile.key)), media.unhidden)
        assertEquals(listOf(album), media.unhiddenAlbums)
    }

    @Test
    fun `an open album is read and mapped off the main thread`() {
        val background = object : CoroutineDispatcher() {
            override fun isDispatchNeeded(context: CoroutineContext) = false
            override fun dispatch(context: CoroutineContext, block: Runnable) = block.run()
        }
        val media = FakeHidden(listOf(emptyList<HiddenMediaItem>().right()), albums = listOf(HiddenAlbum(album, 1, tile)))
        val model = HiddenViewModel(media, background)
        model.openAlbum(album)
        assertEquals(HiddenAlbumState.Ready(listOf(tile), 1), model.albumState.value)
        assertEquals(listOf<ContinuationInterceptor?>(background), media.albumReadOn)
        assertTrue(media.listReadOn.isNotEmpty())
        assertTrue(media.listReadOn.all { it === background })
        model.viewModelScope.cancel()
    }

    @Test
    fun `retry after a failed read observes the hidden items again`() {
        val media = FakeHidden(listOf(TimelineReaderFailure.DATABASE_BUSY.left(), emptyList<HiddenMediaItem>().right()))
        val model = hiddenModel(media)
        assertEquals(HiddenState.Failed, model.state.value)

        model.retry()

        assertEquals(HiddenState.Ready(emptyList(), emptyList()), model.state.value)
        assertEquals(2, media.observed)
        model.viewModelScope.cancel()
    }

    @Test
    fun `a failed unhide reports a failure and keeps the selection`() {
        val model = hiddenModel(FakeHidden(listOf(emptyList<HiddenMediaItem>().right()), fail = true))
        var done = false
        val failures = mutableListOf<Unit>()
        val collector = CoroutineScope(Dispatchers.Main).launch { failures += model.unhideFailed.first() }

        model.unhide(listOf(tile)) { done = true }

        assertFalse(done)
        assertEquals(1, failures.size)
        collector.cancel()
        model.viewModelScope.cancel()
    }

    @Test
    fun `a failed hide reports a failure and a successful one completes`() {
        val failing = MediaHideViewModel(FakeHidden(emptyList(), fail = true))
        var done = false
        val failures = mutableListOf<Unit>()
        val collector = CoroutineScope(Dispatchers.Main).launch { failures += failing.hideFailed.first() }
        failing.hide(listOf(tile)) { done = true }
        assertFalse(done)
        assertEquals(1, failures.size)
        collector.cancel()

        val working = MediaHideViewModel(FakeHidden(emptyList()))
        working.hide(listOf(tile)) { done = true }
        assertTrue(done)
        failing.viewModelScope.cancel()
        working.viewModelScope.cancel()
    }

    private val album = AlbumId("external_primary", "Pictures/Trips/")
    private val other = AlbumId("external_primary", "Pictures/Empty/")

    @Test
    fun `an opened hidden album shows its content and Back returns to the list once`() {
        val media = FakeHidden(listOf(emptyList<HiddenMediaItem>().right()), albums = listOf(HiddenAlbum(album, 1, tile)))
        val model = hiddenModel(media)
        assertEquals(listOf(HiddenAlbum(album, 1, tile)), (model.state.value as HiddenState.Ready).albums)

        model.openAlbum(album)

        assertEquals(album, model.album.value)
        assertEquals(HiddenAlbumState.Ready(listOf(tile), 1), model.albumState.value)
        assertEquals(listOf(album), media.observedAlbums)
        assertTrue(model.closeAlbum())
        assertEquals(null, model.album.value)
        assertFalse(model.closeAlbum())
        model.viewModelScope.cancel()
    }

    @Test
    fun `unhiding the open album returns to the list, and a failure keeps it open and reports`() {
        val media = FakeHidden(listOf(emptyList<HiddenMediaItem>().right()), albums = listOf(HiddenAlbum(album, 1, tile)))
        val model = hiddenModel(media)
        model.openAlbum(album)
        model.unhideAlbum(album)
        assertEquals(listOf(album), media.unhiddenAlbums)
        assertEquals(null, model.album.value)

        val failing = hiddenModel(FakeHidden(listOf(emptyList<HiddenMediaItem>().right()),
            albums = listOf(HiddenAlbum(album, 1, tile)), fail = true))
        val failures = mutableListOf<Unit>()
        val collector = CoroutineScope(Dispatchers.Main).launch { failures += failing.unhideFailed.first() }
        failing.openAlbum(album)
        failing.unhideAlbum(album)
        assertEquals(album, failing.album.value)
        assertEquals(1, failures.size)
        collector.cancel()
        model.viewModelScope.cancel()
        failing.viewModelScope.cancel()
    }

    @Test
    fun `an open album that leaves the hidden list closes`() {
        val reads = MutableStateFlow<Either<TimelineReaderFailure, HiddenContent>>(
            HiddenContent(listOf(HiddenAlbum(album, 1, tile), HiddenAlbum(other, 0, null)), emptyList()).right())
        val model = hiddenModel(FakeHidden(emptyList(), live = reads))
        model.openAlbum(other)
        assertEquals(HiddenAlbumState.Ready(listOf(tile), 1), model.albumState.value)

        reads.value = HiddenContent(listOf(HiddenAlbum(album, 1, tile)), emptyList()).right()

        assertEquals(null, model.album.value)
        assertEquals(HiddenAlbumState.Loading, model.albumState.value)
        model.viewModelScope.cancel()
    }

    @Test
    fun `unhiding an album counts only the items that show again`() {
        val second = tile.copy(key = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, 2).getOrNull()))
        val some = hiddenModel(FakeHidden(listOf(emptyList<HiddenMediaItem>().right()),
            albums = listOf(HiddenAlbum(album, 2, tile)), albumContent = HiddenAlbumContent(listOf(tile, second), 1)))
        some.openAlbum(album)
        assertEquals(HiddenAlbumState.Ready(listOf(tile, second), 1), some.albumState.value)

        val none = hiddenModel(FakeHidden(listOf(emptyList<HiddenMediaItem>().right()),
            albums = listOf(HiddenAlbum(album, 1, tile)), albumContent = HiddenAlbumContent(listOf(tile), 1)))
        none.openAlbum(album)
        assertEquals(HiddenAlbumState.Ready(listOf(tile), 0), none.albumState.value)
        some.viewModelScope.cancel()
        none.viewModelScope.cancel()
    }

    @Test
    fun `hidden album names collide with the catalog as they would in Albums`() {
        val hiddenDay = AlbumId("external_primary", "T098/Day0/")
        val shownDay = AlbumId("external_primary", "T097/Day0/")
        val shownElsewhere = AlbumId("external_primary", "Pictures/Other/")
        val itemDay = AlbumId("external_primary", "T096/Day0/")
        val reads = MutableStateFlow<Either<TimelineReaderFailure, HiddenContent>>(HiddenContent(
            listOf(HiddenAlbum(hiddenDay, 0, null)), listOf(HiddenMediaItem(tile, itemDay)),
            catalogAlbums = listOf(shownDay, shownElsewhere, itemDay)).right())
        val model = hiddenModel(FakeHidden(emptyList(), live = reads))

        assertEquals(setOf(hiddenDay, shownDay, itemDay), (model.state.value as HiddenState.Ready).nameCollisions.toSet())

        reads.value = HiddenContent(listOf(HiddenAlbum(hiddenDay, 0, null)), emptyList(), listOf(shownElsewhere)).right()
        assertEquals(emptyList<AlbumId>(), (model.state.value as HiddenState.Ready).nameCollisions)
        model.viewModelScope.cancel()
    }

    @Test
    fun `hidden albums come first and the items heading only separates them`() {
        val item = HiddenMediaItem(tile, album)
        val hiddenAlbum = HiddenAlbum(other, 0, null)
        assertEquals(listOf(HiddenGridEntry.Header(album, "external_primary"), HiddenGridEntry.Media(tile, 0)),
            hiddenGridEntries(emptyList(), listOf(item)))
        assertEquals(listOf(HiddenGridEntry.Section(HiddenSection.ALBUMS), HiddenGridEntry.Album(hiddenAlbum)),
            hiddenGridEntries(listOf(hiddenAlbum), emptyList()))
        assertEquals(listOf(HiddenGridEntry.Section(HiddenSection.ALBUMS), HiddenGridEntry.Album(hiddenAlbum),
            HiddenGridEntry.Section(HiddenSection.ITEMS), HiddenGridEntry.Header(album, "external_primary"),
            HiddenGridEntry.Media(tile, 0)), hiddenGridEntries(listOf(hiddenAlbum), listOf(item)))
        assertTrue(HiddenState.Ready(emptyList(), emptyList()).empty)
        assertFalse(HiddenState.Ready(listOf(hiddenAlbum), emptyList()).empty)
    }

    private inner class FakeHidden(
        private val reads: List<Either<TimelineReaderFailure, List<HiddenMediaItem>>>,
        private val fail: Boolean = false,
        private val albums: List<HiddenAlbum> = emptyList(),
        private val live: Flow<Either<TimelineReaderFailure, HiddenContent>>? = null,
        private val albumContent: HiddenAlbumContent = HiddenAlbumContent(listOf(tile)),
        private val gate: CompletableDeferred<Unit>? = null,
    ) : HiddenMedia {
        var observed = 0
        val observedAlbums = mutableListOf<AlbumId>()
        val unhiddenAlbums = mutableListOf<AlbumId>()
        val unhidden = mutableListOf<List<MediaKey>>()
        val albumReadOn = mutableListOf<ContinuationInterceptor?>()
        val listReadOn = mutableListOf<ContinuationInterceptor?>()

        override suspend fun hide(keys: Collection<MediaKey>): Int = if (fail) throw SQLiteException("busy") else keys.size
        override suspend fun unhide(keys: Collection<MediaKey>): Int {
            if (fail) throw SQLiteException("busy")
            gate?.await()
            unhidden += keys.toList()
            return keys.size
        }
        override suspend fun hideAlbum(album: AlbumId): Int = 0
        override suspend fun unhideAlbum(album: AlbumId): Int {
            if (fail) throw SQLiteException("busy")
            gate?.await()
            unhiddenAlbums += album
            return 1
        }
        override suspend fun prune(): Int = 0
        override fun observe(): Flow<Either<TimelineReaderFailure, HiddenContent>> = (live
            ?: flowOf(reads[observed++.coerceAtMost(reads.lastIndex)].map { HiddenContent(albums, it) }))
            .onEach { listReadOn += currentCoroutineContext()[ContinuationInterceptor] }
        override fun observeAlbum(album: AlbumId): Flow<Either<TimelineReaderFailure, HiddenAlbumContent>> {
            observedAlbums += album
            return flow {
                albumReadOn += currentCoroutineContext()[ContinuationInterceptor]
                emit(albumContent.right())
            }
        }
    }
}
