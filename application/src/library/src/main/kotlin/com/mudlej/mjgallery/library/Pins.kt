package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteException
import androidx.room.withTransaction
import arrow.core.Either
import com.mudlej.mjgallery.diagnostics.DiagnosticSink
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.PinScope
import com.mudlej.mjgallery.library.db.AlbumPinEntity
import com.mudlej.mjgallery.library.db.FolderChildPageRow
import com.mudlej.mjgallery.library.db.FolderPinEntity
import com.mudlej.mjgallery.library.db.FolderShortcutEntity
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.MediaPinEntity
import com.mudlej.mjgallery.library.db.PinScopeKind
import com.mudlej.mjgallery.library.db.PIN_RANK_BASE
import com.mudlej.mjgallery.library.db.UNPINNED_RANK
import com.mudlej.mjgallery.library.db.defaultAlbumPinRank
import com.mudlej.mjgallery.library.db.manualAlbumPinRank
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf

data class PinMediaIdentity(val key: MediaKey, val dateAdded: Long, val relativePath: String)

interface Pins {
    suspend fun pinAlbum(album: AlbumId)
    suspend fun unpinAlbum(album: AlbumId)
    suspend fun albumPinned(album: AlbumId): Boolean
    suspend fun manualAlbumPinned(album: AlbumId): Boolean
    suspend fun directoryPinned(album: AlbumId): Boolean
    suspend fun pinFolder(folder: FolderId)
    suspend fun unpinFolder(folder: FolderId)
    suspend fun folderPinned(folder: FolderId): Boolean
    suspend fun addShortcut(folder: FolderId)
    suspend fun removeShortcut(folder: FolderId)
    suspend fun hasShortcut(folder: FolderId): Boolean
    suspend fun pin(scope: PinScope, keys: List<MediaKey>): Int
    suspend fun unpin(scope: PinScope, keys: Collection<MediaKey>): Int
    suspend fun pinnedIn(scope: PinScope, keys: Collection<MediaKey>): Set<MediaKey>
    suspend fun pinnedAmong(keys: Collection<MediaKey>): Set<MediaKey>
    suspend fun removeAllPins(keys: Collection<MediaKey>): Int
    suspend fun removeDirectoryPins(album: AlbumId)
    suspend fun prune(): Int
    fun observeStrip(scope: PinScope): Flow<Either<TimelineReaderFailure, List<MediaTile>>>
    fun observePinnedFolders(parent: FolderId?): Flow<Either<TimelineReaderFailure, List<FolderEntry.Directory>>>
    fun observeShortcuts(): Flow<Either<TimelineReaderFailure, List<FolderEntry.Directory>>>
    fun observeFolderPinIdentities(parent: FolderId?): Flow<Either<TimelineReaderFailure, List<FolderId>>>
    fun observeShortcutIdentities(): Flow<Either<TimelineReaderFailure, List<FolderId>>>
    fun albumPinChanges(): Flow<Unit>
    fun folderPinChanges(): Flow<Unit>
    fun folderTreePinChanges(): Flow<Unit>
    fun mediaPinChanges(): Flow<Unit>
}

@Singleton
class RoomPins @Inject constructor(
    private val database: LibraryDatabase,
    private val diagnostics: DiagnosticSink = IGNORED_DIAGNOSTICS,
) : Pins {
    private val dao get() = database.pinDao()

    override suspend fun pinAlbum(album: AlbumId): Unit = logged {
        database.withTransaction {
            if (readAlbumPinned(album)) return@withTransaction
            val sequence = dao.reserveSequences(1)
            dao.upsertAlbumPin(AlbumPinEntity(album.volumeName, album.relativePath, true, sequence))
            dao.setAlbumRank(album.volumeName, album.relativePath, manualAlbumPinRank(sequence))
        }
    }

    override suspend fun unpinAlbum(album: AlbumId): Unit = logged { database.withTransaction { clearAlbumPin(album) } }

    private suspend fun clearAlbumPin(album: AlbumId) {
        val sequence = dao.albumPin(album.volumeName, album.relativePath)?.sequence
            ?: dao.reserveSequences(1)
        dao.upsertAlbumPin(AlbumPinEntity(album.volumeName, album.relativePath, false, sequence))
        dao.setAlbumRank(album.volumeName, album.relativePath, UNPINNED_RANK)
    }

    override suspend fun albumPinned(album: AlbumId): Boolean = logged { readAlbumPinned(album) }

    override suspend fun manualAlbumPinned(album: AlbumId): Boolean = logged {
        dao.albumPin(album.volumeName, album.relativePath)?.pinned == true
    }

    private suspend fun readAlbumPinned(album: AlbumId): Boolean {
        val pin = dao.albumPin(album.volumeName, album.relativePath)
        return pin?.pinned ?: (defaultAlbumPinRank(album.relativePath) < PIN_RANK_BASE)
    }

    override suspend fun directoryPinned(album: AlbumId): Boolean =
        logged { dao.directoryPinned(album.volumeName, album.relativePath) }

    override suspend fun pinFolder(folder: FolderId): Unit = logged {
        database.withTransaction {
            if (dao.folderPinned(folder.volumeName, folder.relativePath)) return@withTransaction
            dao.upsertFolderPin(FolderPinEntity(folder.volumeName, folder.relativePath, dao.reserveSequences(1)))
        }
    }

    override suspend fun unpinFolder(folder: FolderId): Unit = logged {
        database.withTransaction {
            dao.deleteFolderPin(folder.volumeName, folder.relativePath)
            Unit
        }
    }

    override suspend fun folderPinned(folder: FolderId): Boolean =
        logged { dao.folderPinned(folder.volumeName, folder.relativePath) }

    override suspend fun addShortcut(folder: FolderId): Unit = logged {
        database.withTransaction {
            if (dao.hasShortcut(folder.volumeName, folder.relativePath)) return@withTransaction
            dao.upsertShortcut(FolderShortcutEntity(folder.volumeName, folder.relativePath, dao.reserveSequences(1)))
        }
    }

    override suspend fun removeShortcut(folder: FolderId): Unit = logged {
        database.withTransaction {
            dao.deleteShortcut(folder.volumeName, folder.relativePath)
            Unit
        }
    }

    override suspend fun hasShortcut(folder: FolderId): Boolean =
        logged { dao.hasShortcut(folder.volumeName, folder.relativePath) }

    override suspend fun pin(scope: PinScope, keys: List<MediaKey>): Int = logged { database.withTransaction {
        val (scopeKind, scopeVolume, scopePath) = scope.parts()
        val distinct = keys.distinct()
        if (distinct.isEmpty()) return@withTransaction 0
        val dateAdded = HashMap<MediaKey, Long>()
        distinct.forEachIdChunk { volume, kind, ids ->
            dao.mediaDatesAdded(volume, kind, ids).forEach {
                dateAdded[persistedMediaKey(volume, kind, it.mediaStoreId)] = it.dateAdded
            }
        }
        val known = distinct.filter(dateAdded::containsKey)
        if (known.isEmpty()) return@withTransaction 0
        val first = dao.reserveSequences(known.size)
        val rows = known.mapIndexed { index, key ->
            val added = dateAdded.getValue(key)
            dao.deleteStalePin(scopeKind, scopeVolume, scopePath, key.volumeName, key.kind, key.mediaStoreId, added)
            MediaPinEntity(scopeKind, scopeVolume, scopePath, key.volumeName, key.kind,
                key.mediaStoreId, added, first + index)
        }
        dao.insertMediaPins(rows).count { it != -1L }
    } }

    override suspend fun unpin(scope: PinScope, keys: Collection<MediaKey>): Int = logged { database.withTransaction {
        val (scopeKind, scopeVolume, scopePath) = scope.parts()
        var removed = 0
        keys.forEachIdChunk { volume, kind, ids ->
            removed += dao.deleteMediaPins(scopeKind, scopeVolume, scopePath, volume, kind, ids)
        }
        removed
    } }

    override suspend fun pinnedIn(scope: PinScope, keys: Collection<MediaKey>): Set<MediaKey> = logged {
        if (keys.isEmpty() || !dao.hasMediaPins()) return@logged emptySet()
        val (scopeKind, scopeVolume, scopePath) = scope.parts()
        val pinned = HashSet<MediaKey>()
        keys.forEachIdChunk { volume, kind, ids ->
            dao.pinnedIdsIn(scopeKind, scopeVolume, scopePath, volume, kind, ids)
                .forEach { pinned += persistedMediaKey(volume, kind, it) }
        }
        pinned
    }

    override suspend fun pinnedAmong(keys: Collection<MediaKey>): Set<MediaKey> = logged {
        if (keys.isEmpty() || !dao.hasMediaPins()) return@logged emptySet()
        val pinned = HashSet<MediaKey>()
        keys.forEachIdChunk { volume, kind, ids ->
            dao.pinnedIds(volume, kind, ids).forEach { pinned += persistedMediaKey(volume, kind, it) }
        }
        pinned
    }

    override suspend fun removeAllPins(keys: Collection<MediaKey>): Int = logged { database.withTransaction {
        var removed = 0
        keys.forEachIdChunk { volume, kind, ids ->
            removed += dao.deleteAllMediaPins(volume, kind, ids)
        }
        removed
    } }

    override suspend fun removeDirectoryPins(album: AlbumId): Unit = logged {
        database.withTransaction {
            clearAlbumPin(album)
            dao.deleteFolderPin(album.volumeName, album.relativePath)
            dao.deleteShortcut(album.volumeName, album.relativePath)
            Unit
        }
    }

    private inline fun <T> logged(block: () -> T): T = try {
        block()
    } catch (failure: SQLiteException) {
        diagnostics.recordStorageFailure()
        throw failure
    }

    suspend fun carryMovePins(source: PinMediaIdentity, destination: PinMediaIdentity) =
        carryPins(source, destination)

    suspend fun carryConvertPins(source: PinMediaIdentity, destination: PinMediaIdentity) =
        carryPins(source, destination)

    suspend fun updateCarriedPinDate(previous: PinMediaIdentity, published: PinMediaIdentity) =
        carryPins(previous, published)

    private suspend fun carryPins(source: PinMediaIdentity, destination: PinMediaIdentity): Unit = database.withTransaction {
        val key = source.key
        val target = destination.key
        val rows = dao.mediaPinsOf(key.volumeName, key.kind, key.mediaStoreId)
            .filter { it.dateAdded == source.dateAdded && (it.scopeKind == PinScopeKind.TIMELINE ||
                (it.scopeVolume == key.volumeName && it.scopePath == source.relativePath)) }
        val existing = if (rows.isEmpty()) emptySet() else dao.mediaPinsOf(target.volumeName, target.kind, target.mediaStoreId)
            .filter { it.dateAdded == destination.dateAdded && it !in rows }.map { Triple(it.scopeKind, it.scopeVolume, it.scopePath) }.toSet()
        rows.forEach { row ->
            dao.deleteExactPin(row.scopeKind, row.scopeVolume, row.scopePath, row.volumeName, row.kind, row.mediaStoreId, row.dateAdded)
            val carried = row.copy(
                scopeVolume = if (row.scopeKind == PinScopeKind.DIRECTORY) target.volumeName else row.scopeVolume,
                scopePath = if (row.scopeKind == PinScopeKind.DIRECTORY) destination.relativePath else row.scopePath,
                volumeName = target.volumeName, kind = target.kind, mediaStoreId = target.mediaStoreId,
                dateAdded = destination.dateAdded,
            )
            if (Triple(carried.scopeKind, carried.scopeVolume, carried.scopePath) !in existing) dao.upsertMediaPin(carried)
        }
    }

    override suspend fun prune(): Int = database.withTransaction { dao.deleteReconciledPins(true, emptyList()) }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun observeStrip(scope: PinScope): Flow<Either<TimelineReaderFailure, List<MediaTile>>> {
        val (scopeKind, scopeVolume, scopePath) = scope.parts()
        return database.invalidationTracker.createFlow("media_pin")
            .mapLatest { hiddenRead { dao.scopePins(scopeKind, scopeVolume, scopePath) } }
            .distinctUntilChanged()
            .flatMapLatest { result ->
                result.fold(
                    { failure -> flowOf(Either.Left(failure)) },
                    { pins ->
                        if (pins.isEmpty()) flowOf(Either.Right(emptyList()))
                        else database.invalidationTracker
                            .createFlow("media_item", "hidden_item", "hidden_album", "access_state", "volume_checkpoint")
                            .mapLatest { read(scopeKind, scopeVolume, scopePath) }
                    },
                )
            }.distinctUntilChanged()
    }

    private suspend fun read(
        scopeKind: PinScopeKind,
        scopeVolume: String,
        scopePath: String,
    ): Either<TimelineReaderFailure, List<MediaTile>> = hiddenRead {
        dao.pinnedRows(scopeKind, scopeVolume, scopePath).map { it.item().media }
    }

    override fun albumPinChanges(): Flow<Unit> =
        database.invalidationTracker.createFlow("album_pin").map { }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun observeFolderPinIdentities(parent: FolderId?): Flow<Either<TimelineReaderFailure, List<FolderId>>> =
        database.invalidationTracker.createFlow("folder_pin").mapLatest {
            hiddenRead {
                dao.folderPins().map { FolderId(it.volumeName, it.relativePath) }.filter { folder ->
                    val parentPath = folder.parent?.relativePath ?: ""
                    if (parent == null) parentPath.isEmpty() && !folder.isRoot
                    else folder.volumeName == parent.volumeName && parentPath == parent.relativePath && !folder.isRoot
                }
            }
        }.distinctUntilChanged()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun observeShortcutIdentities(): Flow<Either<TimelineReaderFailure, List<FolderId>>> =
        database.invalidationTracker.createFlow("folder_shortcut").mapLatest {
            hiddenRead { dao.shortcuts().map { FolderId(it.volumeName, it.relativePath) } }
        }.distinctUntilChanged()

    override fun observePinnedFolders(parent: FolderId?): Flow<Either<TimelineReaderFailure, List<FolderEntry.Directory>>> =
        folderPinFlow(observeFolderPinIdentities(parent)) {
            val revision = presentationRevision() ?: return@folderPinFlow Either.Left(TimelineReaderFailure.NOT_READY)
            Either.Right(database.folderDao().pinnedChildren(revision, parent?.volumeName, parent?.relativePath ?: "")
                .map { it.directoryEntry() })
        }

    override fun observeShortcuts(): Flow<Either<TimelineReaderFailure, List<FolderEntry.Directory>>> =
        folderPinFlow(observeShortcutIdentities()) {
            val revision = presentationRevision() ?: return@folderPinFlow Either.Left(TimelineReaderFailure.NOT_READY)
            Either.Right(database.folderDao().shortcuts(revision).map { it.directoryEntry() })
        }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun folderPinFlow(
        identities: Flow<Either<TimelineReaderFailure, List<FolderId>>>,
        read: suspend () -> Either<TimelineReaderFailure, List<FolderEntry.Directory>>,
    ): Flow<Either<TimelineReaderFailure, List<FolderEntry.Directory>>> = identities.flatMapLatest { result ->
        result.fold(
            { failure -> flowOf(Either.Left(failure)) },
            { folders ->
                if (folders.isEmpty()) flowOf(Either.Right(emptyList()))
                else database.invalidationTracker
                    .createFlow("media_item", "hidden_album", "access_state", "volume_checkpoint")
                    .mapLatest { hiddenRead { read() }.fold({ Either.Left(it) }, { it }) }
            },
        )
    }.distinctUntilChanged()

    private suspend fun presentationRevision(): Long? =
        database.timelineDao().presentationSnapshot()?.presentationRevision

    override fun folderPinChanges(): Flow<Unit> =
        database.invalidationTracker.createFlow("folder_pin", "folder_shortcut").map { }

    override fun folderTreePinChanges(): Flow<Unit> =
        database.invalidationTracker.createFlow("folder_pin").map { }

    override fun mediaPinChanges(): Flow<Unit> =
        database.invalidationTracker.createFlow("media_pin").map { }
}

private fun FolderChildPageRow.directoryEntry() = FolderEntry.Directory(
    FolderId(volumeName, relativePath),
    itemCount,
    coverMedia(),
)

private fun PinScope.parts(): Triple<PinScopeKind, String, String> = when (this) {
    is PinScope.Timeline -> Triple(PinScopeKind.TIMELINE, "", "")
    is PinScope.Directory -> Triple(PinScopeKind.DIRECTORY, volumeName, relativePath)
}
