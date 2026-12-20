package com.mudlej.mjgallery.feature.browse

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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SelectionPinViewModelTest {
    private val a = key(1)
    private val b = key(2)
    private val scope = PinScope.Timeline

    @Test
    fun `every selected item pinned offers unpin`() = runBlocking {
        val model = SelectionPinViewModel(FakePins(pinned = setOf(a, b)))
        assertEquals(
            listOf(SelectionPinLookup.Pending, SelectionPinLookup.AllPinned),
            model.lookup(scope, setOf(a, b)).take(2).toList(),
        )
    }

    @Test
    fun `a mixed selection offers pin`() = runBlocking {
        val model = SelectionPinViewModel(FakePins(pinned = setOf(a)))
        assertEquals(
            listOf(SelectionPinLookup.Pending, SelectionPinLookup.Mixed),
            model.lookup(scope, setOf(a, b)).take(2).toList(),
        )
    }

    @Test
    fun `a pending lookup offers neither`() = runBlocking {
        val model = SelectionPinViewModel(FakePins(silent = true))
        assertEquals(SelectionPinLookup.Pending, model.lookup(scope, setOf(a)).first())
    }

    @Test
    fun `a failed lookup offers neither`() = runBlocking {
        val model = SelectionPinViewModel(FakePins(failing = true))
        assertEquals(
            listOf(SelectionPinLookup.Pending, SelectionPinLookup.Failed),
            model.lookup(scope, setOf(a, b)).take(2).toList(),
        )
    }

    private fun key(id: Long) = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull())

    private class FakePins(
        private val pinned: Set<MediaKey> = emptySet(),
        private val failing: Boolean = false,
        private val silent: Boolean = false,
    ) : Pins {
        private val changes = MutableStateFlow(Unit)

        override fun mediaPinChanges(): Flow<Unit> = if (silent) emptyFlow() else changes

        override suspend fun pinnedIn(scope: PinScope, keys: Collection<MediaKey>): Set<MediaKey> {
            if (failing) throw SQLiteException("busy")
            return keys.filterTo(HashSet()) { it in pinned }
        }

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
        override suspend fun pin(scope: PinScope, keys: List<MediaKey>) = 0
        override suspend fun unpin(scope: PinScope, keys: Collection<MediaKey>) = 0
        override suspend fun pinnedAmong(keys: Collection<MediaKey>): Set<MediaKey> = keys.filterTo(HashSet()) { it in pinned }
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
