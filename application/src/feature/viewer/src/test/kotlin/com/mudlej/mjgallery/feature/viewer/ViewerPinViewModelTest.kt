package com.mudlej.mjgallery.feature.viewer

import android.database.sqlite.SQLiteException
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.PinScope
import com.mudlej.mjgallery.library.FolderEntry
import com.mudlej.mjgallery.library.Pins
import com.mudlej.mjgallery.library.TimelineReaderFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ViewerPinViewModelTest {
    private val key = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull())

    @BeforeEach fun mainDispatcher() { Dispatchers.setMain(UnconfinedTestDispatcher()) }
    @AfterEach fun resetDispatcher() { Dispatchers.resetMain() }

    @Test fun `a failed pin write is reported and can be tried again`() = runBlocking {
        val pins = FailingPins()
        val model = ViewerPinViewModel(pins)
        model.setPinned(PinScope.Timeline, key, true)
        assertEquals(Unit, model.writeFailed.first())
        model.setPinned(PinScope.Timeline, key, false)
        assertEquals(Unit, model.writeFailed.first())
        assertEquals(2, pins.writes)
    }

    @Test fun `a failed pin lookup hides the toggle`() = runBlocking {
        assertNull(ViewerPinViewModel(FailingPins()).pinned(PinScope.Timeline, key).first())
    }

    private class FailingPins : Pins {
        var writes = 0

        override suspend fun pin(scope: PinScope, keys: List<MediaKey>): Int { writes++; throw SQLiteException("full") }
        override suspend fun unpin(scope: PinScope, keys: Collection<MediaKey>): Int { writes++; throw SQLiteException("busy") }
        override suspend fun pinnedIn(scope: PinScope, keys: Collection<MediaKey>): Set<MediaKey> = throw SQLiteException("busy")
        override fun mediaPinChanges(): Flow<Unit> = flowOf(Unit)
        override suspend fun pinAlbum(album: AlbumId) = Unit
        override suspend fun unpinAlbum(album: AlbumId) = Unit
        override suspend fun albumPinned(album: AlbumId) = false
        override suspend fun manualAlbumPinned(album: AlbumId) = false
        override suspend fun directoryPinned(album: AlbumId) = false
        override suspend fun pinFolder(folder: FolderId) = Unit
        override suspend fun unpinFolder(folder: FolderId) = Unit
        override suspend fun folderPinned(folder: FolderId) = false
        override suspend fun addShortcut(folder: FolderId) = Unit
        override suspend fun removeShortcut(folder: FolderId) = Unit
        override suspend fun hasShortcut(folder: FolderId) = false
        override suspend fun pinnedAmong(keys: Collection<MediaKey>): Set<MediaKey> = emptySet()
        override suspend fun removeAllPins(keys: Collection<MediaKey>) = 0
        override suspend fun removeDirectoryPins(album: AlbumId) = Unit
        override suspend fun prune() = 0
        override fun observeStrip(scope: PinScope): Flow<Either<TimelineReaderFailure, List<MediaTile>>> = emptyFlow()
        override fun observePinnedFolders(parent: FolderId?): Flow<Either<TimelineReaderFailure, List<FolderEntry.Directory>>> = emptyFlow()
        override fun observeShortcuts(): Flow<Either<TimelineReaderFailure, List<FolderEntry.Directory>>> = emptyFlow()
        override fun observeFolderPinIdentities(parent: FolderId?): Flow<Either<TimelineReaderFailure, List<FolderId>>> = emptyFlow()
        override fun observeShortcutIdentities(): Flow<Either<TimelineReaderFailure, List<FolderId>>> = emptyFlow()
        override fun albumPinChanges(): Flow<Unit> = emptyFlow()
        override fun folderPinChanges(): Flow<Unit> = emptyFlow()
        override fun folderTreePinChanges(): Flow<Unit> = emptyFlow()
    }
}
