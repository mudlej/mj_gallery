package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.paging.PagingData
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.*
import com.mudlej.mjgallery.library.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BrowserViewerReturnTest {
    @Test fun folderReturnDuringRefreshActivityStillStartsItsRead() = returnTest {
        val f = Fixture()
        try {
            f.openFolder()
            onMain {
                f.liveRefreshActivity = true
                f.folder.returnFromViewer(request("refresh-return", MediaCollectionSurface.FOLDER))
            }
            f.folderReads.receive().complete(f.folderGeneration().right())
            assertNull(f.folder.viewerReturn.awaitResolved().receipt)
        } finally { f.close() }
    }

    @Test fun bootstrapDoesNotConsumeRestoredAlbumOrFolderReturnBeforeAuthorityArrives() = returnTest {
        val f = Fixture()
        try {
            onMain {
                f.library.value = LibraryState.Bootstrapping
                f.album.updateTimeZone("UTC")
                f.album.attach(ALBUM)
                f.folder.attach(QUERY)
                f.album.returnFromViewer(request("album-restored", MediaCollectionSurface.ALBUM))
                f.folder.returnFromViewer(request("folder-restored", MediaCollectionSurface.FOLDER))
            }
            assertNull(f.album.viewerReturn.state.value?.receipt)
            assertNull(f.folder.viewerReturn.state.value?.receipt)
            onMain { f.library.value = LibraryState.Ready(FULL, 1, 1) }
            f.albumReads.receive().complete(f.albumGeneration().right())
            f.folderReads.receive().complete(f.folderGeneration().right())
            assertNull(f.album.viewerReturn.awaitResolved().receipt)
            assertNull(f.folder.viewerReturn.awaitResolved().receipt)
        } finally { f.close() }
    }

    @Test fun albumReadAndPresentedGenerationWaitForPlacementAndSupersededReceiptsAreIgnored() = returnTest {
        val f = Fixture()
        try {
            f.openAlbum()
            val first = request("first", MediaCollectionSurface.ALBUM)
            onMain { f.album.returnFromViewer(first) }
            val read = f.albumReads.receive()
            assertNull(f.album.viewerReturn.state.value?.receipt)
            read.complete(f.albumGeneration().right())
            val firstState = f.album.viewerReturn.awaitResolved()
            assertNull(firstState.receipt)
            val second = first.copy(id = "second")
            onMain { f.album.returnFromViewer(second) }
            val secondRead = f.albumReads.receive()
            onMain { f.album.viewerReturn.placed(first.id, firstState.generation!!, KEY) }
            assertNull(f.album.viewerReturn.state.value?.receipt)
            secondRead.complete(f.albumGeneration().right())
            val resolved = f.album.viewerReturn.awaitResolved()
            onMain { f.album.viewerReturn.placed(second.id, resolved.generation!!, KEY) }
            assertEquals(ViewerReturnOutcome.PLACED, f.album.viewerReturn.state.value?.receipt?.outcome)
        } finally { f.close() }
    }

    @Test fun albumDeletedTargetPlacesNearestSurvivorAndFailureTerminates() = returnTest {
        val f = Fixture()
        try {
            f.openAlbum()
            onMain { f.album.returnFromViewer(request("deleted", MediaCollectionSurface.ALBUM)) }
            f.albumReads.receive().complete(f.albumGeneration(SURVIVOR).right())
            val state = f.album.viewerReturn.awaitResolved()
            assertNull(state.receipt)
            onMain { f.album.viewerReturn.placed("deleted", state.generation!!, SURVIVOR) }
            assertEquals(ViewerReturnOutcome.TERMINAL_FALLBACK, f.album.viewerReturn.state.value?.receipt?.outcome)
            onMain { f.album.returnFromViewer(request("failed", MediaCollectionSurface.ALBUM)) }
            f.albumReads.receive().complete(AlbumReaderFailure.DATABASE_BUSY.left())
            f.album.viewerReturn.awaitTerminal()
            assertTrue(f.album.presentation.value.state is AlbumDetailScreenState.Unavailable)
        } finally { f.close() }
    }

    @Test fun folderRecoverableDatabaseFailureReleasesPendingReturnAndAllowsSubsequentPlacement() = returnTest {
        val f = Fixture()
        try {
            f.openFolder()
            onMain { f.folder.returnFromViewer(request("failed", MediaCollectionSurface.FOLDER)) }
            val read = f.folderReads.receive()
            assertNull(f.folder.viewerReturn.state.value?.receipt)
            read.complete(FolderReaderFailure.DATABASE_BUSY.left())
            assertEquals(ViewerReturnOutcome.TERMINAL_FALLBACK, f.folder.viewerReturn.awaitTerminal().receipt?.outcome)
            assertEquals(FoldersState.Unavailable, f.folder.presentation.value.state)
            onMain { f.folder.returnFromViewer(request("retry", MediaCollectionSurface.FOLDER)) }
            f.folderReads.receive().complete(f.folderGeneration().right())
            val state = f.folder.viewerReturn.awaitResolved()
            assertNull(state.receipt)
            onMain { f.folder.viewerReturn.placed("retry", state.generation!!, KEY) }
            assertEquals(ViewerReturnOutcome.PLACED, f.folder.viewerReturn.state.value?.receipt?.outcome)
            val content = f.folder.presentation.value.state as FoldersState.Content
            onMain { f.folder.updateAnchor(content.identity, content.anchor.copy(pixelOffset = -33)) }
            assertEquals(-33, (f.folder.presentation.value.state as FoldersState.Content).anchor.pixelOffset)
        } finally { f.close() }
    }

    @Test fun folderRedirectAndScopeLossAreTerminalWithoutWaitingForPlacement() = returnTest {
        for (redirect in listOf(true, false)) {
            val f = Fixture()
            try {
                f.openFolder()
                onMain { f.folder.returnFromViewer(request("return", MediaCollectionSurface.FOLDER)) }
                val read = f.folderReads.receive()
                if (redirect) read.complete(f.folderGeneration(QUERY.copy(folder = null)).right())
                else onMain { f.library.value = LibraryState.Denied(MediaAccessScope(MediaGrant.DENIED, MediaGrant.DENIED)) }
                assertEquals(ViewerReturnOutcome.TERMINAL_FALLBACK, f.folder.viewerReturn.awaitTerminal().receipt?.outcome)
                assertTrue(if (redirect) f.folder.presentation.value.state is FoldersState.Redirect
                    else f.folder.presentation.value.state is FoldersState.PermissionRequired)
            } finally { f.close() }
        }
    }

    @Test fun folderRecreatedOwnerReexecutesRequestAndRejectsPreReadPlacement() = returnTest {
        val saved = SavedStateHandle()
        val request = request("restored", MediaCollectionSurface.FOLDER)
        val first = Fixture(saved)
        try {
            first.openFolder()
            onMain { first.folder.returnFromViewer(request) }
            first.folderReads.receive()
            assertNull(first.folder.viewerReturn.state.value?.receipt)
        } finally { first.close() }
        val next = Fixture(saved)
        try {
            onMain { next.folder.returnFromViewer(request); next.folder.attach(QUERY) }
            val read = next.folderReads.receive()
            onMain { next.folder.viewerReturn.placed(request.id, 1, KEY) }
            assertNull(next.folder.viewerReturn.state.value?.receipt)
            read.complete(next.folderGeneration().right())
            val state = next.folder.viewerReturn.awaitResolved()
            assertNull(state.receipt)
            onMain { next.folder.viewerReturn.placed(request.id, state.generation!!, KEY) }
            assertEquals(ViewerReturnOutcome.PLACED, next.folder.viewerReturn.awaitTerminal().receipt?.outcome)
        } finally { next.close() }
    }

    private class Fixture(saved: SavedStateHandle = SavedStateHandle()) {
        val library = MutableStateFlow<LibraryState>(LibraryState.Ready(FULL, 1, 1,
            visibility = LibraryVisibility(1, mapOf("external_primary" to "v1"))))
        var liveRefreshActivity: Boolean? = null
        private val librarySnapshots = object : kotlinx.coroutines.flow.StateFlow<LibraryState> by library {
            override val value: LibraryState get() {
                val value = library.value
                val activity = liveRefreshActivity
                return if (value is LibraryState.Ready && activity != null) value.copy(refreshing = activity) else value
            }
        }
        val albumReads = Channel<CompletableDeferred<Either<AlbumReaderFailure, AlbumContentGeneration>>>(Channel.UNLIMITED)
        val folderReads = Channel<CompletableDeferred<Either<FolderReaderFailure, FolderGeneration>>>(Channel.UNLIMITED)
        val store = ViewModelStore()
        lateinit var album: AlbumDetailViewModel
        lateinit var folder: FoldersViewModel
        init {
            onMain {
                album = AlbumDetailViewModel(library, object : AlbumReader {
                    override suspend fun openCatalog(target: AlbumCatalogTarget?): Either<AlbumReaderFailure, AlbumCatalogGeneration> = error("unused")
                    override suspend fun openAlbum(album: AlbumId, timeZoneId: String, target: AlbumContentTarget): Either<AlbumReaderFailure, AlbumContentGeneration> {
                        val result = CompletableDeferred<Either<AlbumReaderFailure, AlbumContentGeneration>>()
                        albumReads.send(result)
                        return result.await()
                    }
                }, SavedStateHandle())
                folder = FoldersViewModel(librarySnapshots, object : FolderReader {
                    override suspend fun open(query: FolderQuery, target: FolderTarget?): Either<FolderReaderFailure, FolderGeneration> {
                        val result = CompletableDeferred<Either<FolderReaderFailure, FolderGeneration>>()
                        folderReads.send(result)
                        return result.await()
                    }
                }, saved)
                store.put("album", album)
                store.put("folder", folder)
            }
        }
        suspend fun openAlbum() {
            onMain { album.updateTimeZone("UTC"); album.attach(ALBUM) }
            withTimeout(5000) {
                albumReads.receive().complete(albumGeneration().right())
                album.presentation.first { it.state is AlbumDetailScreenState.Content }
            }
        }
        suspend fun openFolder() {
            onMain { folder.attach(QUERY) }
            withTimeout(5000) {
                folderReads.receive().complete(folderGeneration().right())
                folder.presentation.first { it.state is FoldersState.Content }
            }
        }
        fun albumGeneration(key: MediaKey = KEY) = AlbumContentGeneration(ALBUM, "UTC", 1, 1,
            AlbumResolvedMedia(POSITION.copy(key = key), 0), flowOf(PagingData.empty()))
        fun folderGeneration(query: FolderQuery = QUERY): FolderGeneration {
            val tile = MediaTile(KEY, "one.jpg", "image/jpeg", 100, 100, 0, 1000, 1, 1, 100)
            val page = TimelinePageItem(tile, POSITION, 0, 1, 0, true)
            val item = FolderPageItem(FolderEntry.Media(page, 1), 0, 1)
            return FolderGeneration(query, 1, 1, item, listOf(item), flowOf(PagingData.from(listOf(item))))
        }
        fun close() = onMain { store.clear() }
    }

    private suspend fun ViewerReturnPlacement.awaitResolved() = withTimeout(5000) { state.first { it?.generation != null }!! }
    private suspend fun ViewerReturnPlacement.awaitTerminal() = withTimeout(5000) { state.first { it?.receipt != null }!! }
    private fun returnTest(block: suspend () -> Unit) = runBlocking { withTimeout(10_000) { block() } }

    private companion object {
        val FULL = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
        val ALBUM = AlbumId("external_primary", "Pictures/Test/")
        val QUERY = FolderQuery(FolderId(ALBUM.volumeName, ALBUM.relativePath), "en", "UTC")
        val KEY = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull())
        val SURVIVOR = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, 2).getOrNull())
        val POSITION = TimelinePosition(1000, 1, KEY)
        fun request(id: String, surface: MediaCollectionSurface): ViewerReturnRequest {
            val membership = when (surface) {
                MediaCollectionSurface.TIMELINE -> MediaCollectionMembership.Timeline
                MediaCollectionSurface.ALBUM -> MediaCollectionMembership.Album(ALBUM)
                MediaCollectionSurface.FOLDER -> MediaCollectionMembership.Folder(
                    FolderId(ALBUM.volumeName, ALBUM.relativePath),
                )
            }
            return ViewerReturnRequest(id, MediaCollection(membership), POSITION)
        }
        fun onMain(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)
    }
}
