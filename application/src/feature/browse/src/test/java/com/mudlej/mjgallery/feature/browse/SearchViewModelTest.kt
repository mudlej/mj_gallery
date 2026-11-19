package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelinePositionComparator
import com.mudlej.mjgallery.domain.media.ViewerReturnOutcome
import com.mudlej.mjgallery.domain.media.ViewerReturnReceipt
import com.mudlej.mjgallery.domain.media.ViewerReturnRequest
import com.mudlej.mjgallery.domain.media.searchFold
import com.mudlej.mjgallery.library.AlbumSummary
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.MediaSelectionReader
import com.mudlej.mjgallery.library.MediaSelectionScope
import com.mudlej.mjgallery.library.SearchCollections
import com.mudlej.mjgallery.library.SearchFolder
import com.mudlej.mjgallery.library.SearchMediaSnapshot
import com.mudlej.mjgallery.library.SearchReader
import com.mudlej.mjgallery.library.TimelineReaderFailure
import com.mudlej.mjgallery.library.ViewerWindow
import java.util.Locale
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SearchViewModelTest {
    companion object { init { System.setProperty("kotlinx.coroutines.fast.service.loader", "false") } }

    private val tiles = listOf(tile(1, "beach.jpg", 500), tile(2, "Beach party.mp4", 400), tile(3, "cat.png", 300),
        tile(4, "beach 2.jpg", 200), tile(5, "dog.jpg", 100))

    @Test fun `fast typing issues one read for the last text and echoes every keystroke at once`() = runBlocking {
        val pauses = Channel<Unit>()
        val reader = Reader(tiles)
        val model = model(reader, pauses = pauses)
        model.search("b")
        model.search("be")
        assertEquals("be", model.presentation.value.query)
        model.search("bea")
        assertTrue(reader.observed.isEmpty())
        assertFalse(model.presentation.value.started)
        pauses.send(Unit)
        assertEquals(listOf("bea"), reader.observed)
        assertEquals(listOf("bea"), reader.paged.map { it.first })
        assertEquals("bea", model.presentation.value.activeQuery)
        assertEquals(3, model.presentation.value.snapshot?.count)
        model.viewModelScope.cancel()
    }

    @Test fun `a restored query reads at once and a cleared one returns to the start without reading`() = runBlocking {
        val pauses = Channel<Unit>()
        val reader = Reader(tiles)
        val saved = SavedStateHandle(mapOf("search.query" to " cat "))
        val model = model(reader, saved, pauses)
        assertEquals(listOf("cat"), reader.observed)
        assertEquals(" cat ", model.presentation.value.query)
        assertEquals("cat", model.presentation.value.activeQuery)
        assertTrue(model.presentation.value.settled)
        model.search("")
        assertFalse(model.presentation.value.started)
        assertEquals("", saved.get<String>("search.query"))
        assertEquals(listOf("cat"), reader.observed)
        assertEquals(SearchCollectionMatches(), model.presentation.value.collections)
        model.viewModelScope.cancel()
    }

    @Test fun `text is capped and spaces alone never change the active query`() = runBlocking {
        val pauses = Channel<Unit>()
        val reader = Reader(tiles)
        val saved = SavedStateHandle()
        val model = model(reader, saved, pauses)
        model.search("x".repeat(150))
        assertEquals(SEARCH_QUERY_LIMIT, model.presentation.value.query.length)
        assertEquals(SEARCH_QUERY_LIMIT, saved.get<String>("search.query")?.length)
        model.search("cat")
        pauses.send(Unit)
        model.search("cat  ")
        assertEquals(listOf("cat"), reader.observed)
        model.submit()
        assertEquals(listOf("cat"), reader.observed)
        model.viewModelScope.cancel()
    }

    @Test fun `a newer query cancels the older read so its result never shows`() = runBlocking {
        val pauses = Channel<Unit>()
        val reader = Reader(tiles)
        val held = CompletableDeferred<Unit>()
        reader.holds["cat"] = held
        val model = model(reader, pauses = pauses)
        model.search("cat")
        pauses.send(Unit)
        assertNull(model.presentation.value.snapshot)
        assertFalse(model.presentation.value.noMatch)
        model.search("beach")
        pauses.send(Unit)
        assertEquals(3, model.presentation.value.snapshot?.count)
        held.complete(Unit)
        assertEquals("beach", model.presentation.value.activeQuery)
        assertEquals(3, model.presentation.value.snapshot?.count)
        model.viewModelScope.cancel()
    }

    @Test fun `albums and folders are read once and ranked for each query on the shown names`() = runBlocking {
        val pauses = Channel<Unit>()
        val reader = Reader(tiles, albums = listOf(album("DCIM/Beach/"), album("Pictures/Beach/"), album("Pictures/Cats/")),
            folders = listOf(folder("Pictures/Beach Trip/", "Beach Trip"), folder("Download/", "Download")))
        val model = model(reader, pauses = pauses)
        model.search("beach")
        pauses.send(Unit)
        val first = requireNotNull(model.presentation.value.collections)
        assertEquals(listOf(listOf("DCIM", "Beach"), listOf("Pictures", "Beach")), first.albums.map { it.name.segments })
        assertTrue(first.albums.all { it.collides })
        assertEquals(listOf("Beach Trip"), first.folders.map { it.displayName })
        model.search("pictures")
        pauses.send(Unit)
        assertEquals(listOf("Pictures/Beach/"), model.presentation.value.collections?.albums?.map { it.album.id.relativePath })
        assertEquals(1, reader.collectionSubscriptions)
        model.setShown(false)
        model.setShown(true)
        assertEquals(2, reader.collectionSubscriptions)
        model.viewModelScope.cancel()
    }

    @Test fun `no matches only once every read for the current query has finished`() = runBlocking {
        val pauses = Channel<Unit>()
        val reader = Reader(tiles)
        reader.collectionResult.value = TimelineReaderFailure.NOT_READY.left()
        val model = model(reader, pauses = pauses)
        model.search("zebra")
        pauses.send(Unit)
        assertEquals(0, model.presentation.value.snapshot?.count)
        assertFalse(model.presentation.value.noMatch)
        assertFalse(model.presentation.value.failed)
        reader.collectionResult.value = SearchCollections(emptyList(), emptyList(), 1).right()
        assertTrue(model.presentation.value.noMatch)
        model.viewModelScope.cancel()
    }

    @Test fun `a library that is not ready is loading, never no matches or a failure`() = runBlocking {
        val pauses = Channel<Unit>()
        val reader = Reader(tiles)
        reader.failure = TimelineReaderFailure.NOT_READY
        reader.collectionResult.value = TimelineReaderFailure.NOT_READY.left()
        val model = model(reader, pauses = pauses)
        model.search("zebra")
        pauses.send(Unit)
        with(model.presentation.value) {
            assertTrue(started)
            assertFalse(settled)
            assertFalse(noMatch)
            assertFalse(failed)
        }
        model.viewModelScope.cancel()
    }

    @Test fun `a read failure is shown and retry reads again`() = runBlocking {
        val pauses = Channel<Unit>()
        val reader = Reader(tiles)
        reader.failure = TimelineReaderFailure.DATABASE_IO
        var retries = 0
        val model = model(reader, pauses = pauses, retry = { retries++ })
        model.search("cat")
        pauses.send(Unit)
        assertTrue(model.presentation.value.failed)
        reader.failure = null
        model.retry()
        assertEquals(1, retries)
        assertFalse(model.presentation.value.failed)
        assertEquals(1, model.presentation.value.snapshot?.count)
        model.viewModelScope.cancel()
    }

    @Test fun `the anchor is saved and a recreated model reopens the same results around it`() = runBlocking {
        val reader = Reader(tiles)
        val saved = SavedStateHandle(mapOf("search.query" to "beach"))
        val model = model(reader, saved)
        model.updateAnchor(tiles[1].searchPosition(), 9)
        assertNull(saved.get<ByteArray>("search.anchor"))
        model.placed(model.presentation.value.generation)
        model.updateAnchor(tiles[1].searchPosition(), -24)
        model.viewModelScope.cancel()

        val restored = model(reader, SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }))
        assertEquals(tiles[1].searchPosition(), restored.presentation.value.anchor)
        assertEquals(-24, restored.presentation.value.pixelOffset)
        assertEquals("beach" to tiles[1].searchPosition(), reader.paged.last())
        restored.viewModelScope.cancel()
    }

    @Test fun `a new active query clears the anchor and receipts a pending viewer return`() = runBlocking {
        val pauses = Channel<Unit>()
        val reader = Reader(tiles)
        val saved = SavedStateHandle(mapOf("search.query" to "beach"))
        val model = model(reader, saved, pauses)
        model.placed(model.presentation.value.generation)
        model.updateAnchor(tiles[3].searchPosition(), 0)
        model.returnFromViewer(request("r1", "beach", tiles[0]))
        model.search("cat")
        pauses.send(Unit)
        assertEquals(ViewerReturnReceipt("r1", ViewerReturnOutcome.TERMINAL_FALLBACK), model.receipt.value)
        assertNull(model.presentation.value.anchor)
        assertNull(saved.get<ByteArray>("search.anchor"))
        assertEquals("cat" to null, reader.paged.last())
        model.viewModelScope.cancel()
    }

    @Test fun `returning to the opened item keeps the saved place`() = runBlocking {
        val reader = Reader(tiles)
        val model = model(reader, SavedStateHandle(mapOf("search.query" to "beach")))
        model.placed(model.presentation.value.generation)
        model.updateAnchor(tiles[0].searchPosition(), -40)
        model.opened(tiles[3])
        model.returnFromViewer(request("same", "beach", tiles[3]))
        assertEquals(tiles[0].searchPosition(), model.presentation.value.anchor)
        assertEquals(-40, model.presentation.value.pixelOffset)
        assertNull(model.receipt.value)
        model.placed(model.presentation.value.generation)
        assertEquals(ViewerReturnReceipt("same", ViewerReturnOutcome.PLACED), model.receipt.value)
        model.viewModelScope.cancel()
    }

    @Test fun `returning on another item places that item`() = runBlocking {
        val reader = Reader(tiles)
        val model = model(reader, SavedStateHandle(mapOf("search.query" to "beach")))
        model.placed(model.presentation.value.generation)
        model.updateAnchor(tiles[0].searchPosition(), -40)
        model.opened(tiles[0])
        model.returnFromViewer(request("other", "beach", tiles[3]))
        assertEquals(tiles[3].searchPosition(), model.presentation.value.anchor)
        assertEquals(0, model.presentation.value.pixelOffset)
        model.updateAnchor(tiles[1].searchPosition(), 0)
        model.placed(model.presentation.value.generation)
        assertEquals(ViewerReturnReceipt("other", ViewerReturnOutcome.PLACED), model.receipt.value)
        model.returnFromViewer(request("other", "beach", tiles[3]))
        assertEquals(ViewerReturnReceipt("other", ViewerReturnOutcome.PLACED), model.receipt.value)
        model.viewModelScope.cancel()
    }

    @Test fun `a gone item lands on its nearest surviving match as a terminal fallback`() = runBlocking {
        val reader = Reader(tiles)
        val model = model(reader, SavedStateHandle(mapOf("search.query" to "beach")))
        val gone = tile(9, "beach old.jpg", 300)
        model.opened(gone)
        model.returnFromViewer(request("gone", "beach", gone))
        assertEquals(tiles[3].searchPosition(), model.presentation.value.anchor)
        model.placed(model.presentation.value.generation)
        assertEquals(ViewerReturnReceipt("gone", ViewerReturnOutcome.TERMINAL_FALLBACK), model.receipt.value)
        model.viewModelScope.cancel()
    }

    @Test fun `the selection scope follows the active query`() = runBlocking {
        val pauses = Channel<Unit>()
        val model = model(Reader(tiles), SavedStateHandle(mapOf("search.query" to "beach")), pauses)
        val selection = MediaSelectionViewModel(SelectionReader(tiles))
        selection.ensureScope(MediaSelectionScope.Search(model.presentation.value.activeQuery))
        selection.toggle(tiles[0], MediaSelectionScope.Search("beach"))
        assertTrue(selection.state.value.active)
        model.search("beach ")
        selection.ensureScope(MediaSelectionScope.Search(model.presentation.value.activeQuery))
        assertTrue(selection.state.value.active)
        model.search("beach p")
        pauses.send(Unit)
        selection.ensureScope(MediaSelectionScope.Search(model.presentation.value.activeQuery))
        assertFalse(selection.state.value.active)
        selection.viewModelScope.cancel()
        model.viewModelScope.cancel()
    }

    @Test fun `media results show without waiting for albums and folders`() = runBlocking {
        val pauses = Channel<Unit>()
        val reader = Reader(tiles)
        reader.collectionResult.value = TimelineReaderFailure.NOT_READY.left()
        val model = model(reader, pauses = pauses)
        model.search("beach")
        pauses.send(Unit)
        with(model.presentation.value) {
            assertEquals(3, snapshot?.count)
            assertNull(collections)
            assertFalse(waiting)
            assertFalse(settled)
            assertFalse(noMatch)
        }
        model.search("zebra")
        pauses.send(Unit)
        with(model.presentation.value) {
            assertEquals(0, snapshot?.count)
            assertTrue(waiting)
            assertFalse(noMatch)
        }
        reader.collectionResult.value = SearchCollections(listOf(album("Pictures/Zebra/")), emptyList(), 1).right()
        with(model.presentation.value) {
            assertFalse(waiting)
            assertTrue(settled)
            assertFalse(noMatch)
        }
        model.viewModelScope.cancel()
    }

    @Test fun `nothing known yet is waiting and albums alone are results`() {
        val base = SearchPresentation(generation = 1, query = "zebra", activeQuery = "zebra")
        assertTrue(base.waiting)
        val albums = SearchCollectionMatches(listOf(SearchAlbumMatch(album("Pictures/Zebra/"),
            AlbumDisplayName(listOf("Zebra")), false)))
        assertFalse(base.copy(collections = albums).waiting)
        assertTrue(base.copy(collections = SearchCollectionMatches()).waiting)
        assertFalse(base.copy(collections = SearchCollectionMatches(), snapshot = SearchMediaSnapshot(0, 1, false)).waiting)
        assertTrue(base.copy(collections = SearchCollectionMatches(), snapshot = SearchMediaSnapshot(0, 1, false)).noMatch)
        assertFalse(SearchPresentation().waiting)
    }

    @Test fun `show all survives retry, viewer return and recreation and resets for a new query`() = runBlocking {
        val pauses = Channel<Unit>()
        val reader = Reader(tiles)
        val saved = SavedStateHandle(mapOf("search.query" to "beach"))
        val model = model(reader, saved, pauses)
        model.toggle(SearchSection.ALBUMS)
        assertTrue(model.presentation.value.albumsExpanded)
        assertFalse(model.presentation.value.foldersExpanded)
        model.retry()
        assertTrue(model.presentation.value.albumsExpanded)
        model.placed(model.presentation.value.generation)
        model.opened(tiles[0])
        model.returnFromViewer(request("back", "beach", tiles[0]))
        assertTrue(model.presentation.value.albumsExpanded)
        model.toggle(SearchSection.FOLDERS)
        model.viewModelScope.cancel()

        val restored = model(reader, SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }), pauses)
        assertTrue(restored.presentation.value.albumsExpanded)
        assertTrue(restored.presentation.value.foldersExpanded)
        restored.toggle(SearchSection.FOLDERS)
        assertFalse(restored.presentation.value.foldersExpanded)
        restored.search("beach p")
        pauses.send(Unit)
        assertFalse(restored.presentation.value.albumsExpanded)
        assertFalse(restored.presentation.value.foldersExpanded)
        restored.viewModelScope.cancel()
    }

    @Test fun `scrolling back above the media clears the saved anchor`() = runBlocking {
        val reader = Reader(tiles)
        val saved = SavedStateHandle(mapOf("search.query" to "beach"))
        val model = model(reader, saved)
        model.placed(model.presentation.value.generation)
        model.updateAnchor(tiles[3].searchPosition(), -12)
        assertTrue(saved.contains("search.anchor"))
        model.updateAnchor(null, 0)
        assertNull(saved.get<ByteArray>("search.anchor"))
        model.retry()
        assertNull(model.presentation.value.anchor)
        model.viewModelScope.cancel()

        val restored = model(reader, SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }))
        assertNull(restored.presentation.value.anchor)
        assertEquals("beach" to null, reader.paged.last())
        restored.viewModelScope.cancel()
    }

    @Test fun `a viewer return for an older query is receipted at once and keeps the current results`() = runBlocking {
        val pauses = Channel<Unit>()
        val reader = Reader(tiles)
        val model = model(reader, SavedStateHandle(mapOf("search.query" to "beach")), pauses)
        model.placed(model.presentation.value.generation)
        model.opened(tiles[0])
        model.search("cat")
        pauses.send(Unit)
        model.placed(model.presentation.value.generation)
        val before = model.presentation.value
        val paged = reader.paged.size
        model.returnFromViewer(request("old", "beach", tiles[3]))
        assertEquals(ViewerReturnReceipt("old", ViewerReturnOutcome.TERMINAL_FALLBACK), model.receipt.value)
        assertEquals(before.generation, model.presentation.value.generation)
        assertEquals("cat", model.presentation.value.activeQuery)
        assertNull(model.presentation.value.anchor)
        assertEquals(paged, reader.paged.size)
        model.viewModelScope.cancel()
    }

    @Test fun `the viewer collection is the active query in Timeline order`() {
        val request = request("id", "beach", tiles[0])
        assertEquals(MediaCollectionMembership.Search("beach"), request.collection.membership)
    }

    private fun model(
        reader: SearchReader,
        saved: SavedStateHandle = SavedStateHandle(),
        pauses: Channel<Unit> = Channel(),
        retry: () -> Unit = {},
    ) = SearchViewModel(reader, saved, MutableStateFlow<LibraryState>(LibraryState.Bootstrapping), retry, {},
        debounce = { pauses.receive() }, rankContext = EmptyCoroutineContext).also {
        it.setNaming(SearchNaming("Internal", "External", Locale.ENGLISH))
    }

    private fun request(id: String, query: String, tile: MediaTile) = ViewerReturnRequest(id,
        MediaCollection(MediaCollectionMembership.Search(query)), tile.searchPosition())

    private fun key(id: Long) = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull())

    private fun tile(id: Long, name: String, taken: Long) =
        MediaTile(key(id), name, "image/jpeg", 20, 20, 0, taken, taken, 1, 100)

    private fun album(path: String) = AlbumSummary(AlbumId("external_primary", path), 2, 1, false, tile(100, "cover.jpg", 1))

    private fun folder(path: String, name: String) = SearchFolder(FolderId("external_primary", path), name, 3, tile(101, "f.jpg", 1))

    private class Reader(
        private val tiles: List<MediaTile>,
        albums: List<AlbumSummary> = emptyList(),
        folders: List<SearchFolder> = emptyList(),
    ) : SearchReader {
        val observed = mutableListOf<String>()
        val paged = mutableListOf<Pair<String, TimelinePosition?>>()
        val holds = mutableMapOf<String, CompletableDeferred<Unit>>()
        var failure: TimelineReaderFailure? = null
        var collectionSubscriptions = 0
        val collectionResult = MutableStateFlow<Either<TimelineReaderFailure, SearchCollections>>(
            SearchCollections(albums, folders, 1).right())

        private fun matching(query: String): List<MediaTile> {
            val folded = searchFold(query.trim())
            return tiles.filter { folded.isNotEmpty() && searchFold(it.displayName).contains(folded) }
                .sortedWith(compareBy(TimelinePositionComparator) { it.searchPosition() })
        }

        override fun observe(query: String): Flow<Either<TimelineReaderFailure, SearchMediaSnapshot>> = flow {
            observed += query
            holds[query]?.await()
            emit(failure?.left() ?: SearchMediaSnapshot(matching(query).size, 1, false).right())
        }

        override fun paging(query: String, anchor: TimelinePosition?): Flow<PagingData<MediaTile>> {
            paged += query to anchor
            return flowOf(PagingData.from(matching(query)))
        }

        override suspend fun window(query: String, anchor: TimelinePosition): Either<TimelineReaderFailure, ViewerWindow> {
            failure?.let { return it.left() }
            val rows = matching(query)
            val current = rows.firstOrNull { it.key == anchor.key }
            val before = rows.filter { TimelinePositionComparator.compare(it.searchPosition(), anchor) < 0 }
            val after = rows.filter { TimelinePositionComparator.compare(it.searchPosition(), anchor) > 0 }
            return ViewerWindow(before, current, after, before.size, rows.size, 1).right()
        }

        override suspend fun exact(query: String, key: MediaKey) = matching(query).firstOrNull { it.key == key }.right()

        override fun collections(): Flow<Either<TimelineReaderFailure, SearchCollections>> {
            collectionSubscriptions++
            return collectionResult.map { it }
        }
    }

    private class SelectionReader(private val tiles: List<MediaTile>) : MediaSelectionReader {
        override fun observe(scope: MediaSelectionScope, keys: Set<MediaKey>) =
            flowOf(tiles.filter { it.key in keys }.right<List<MediaTile>>())
    }
}
