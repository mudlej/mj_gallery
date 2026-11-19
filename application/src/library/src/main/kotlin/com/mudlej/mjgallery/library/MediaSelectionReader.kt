package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteException
import androidx.room.withTransaction
import androidx.sqlite.db.SimpleSQLiteQuery
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.db.AccessPhase
import com.mudlej.mjgallery.library.db.LibraryDatabase
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapLatest

sealed interface MediaSelectionScope {
    data class Trash(val query: String = "") : MediaSelectionScope
    data object Timeline : MediaSelectionScope
    data class Album(val id: AlbumId) : MediaSelectionScope
    data class Folder(val id: FolderId?) : MediaSelectionScope
    data object Hidden : MediaSelectionScope
    data class Search(val query: String) : MediaSelectionScope
}

interface MediaSelectionReader {
    fun observe(scope: MediaSelectionScope, keys: Set<MediaKey>): Flow<Either<TimelineReaderFailure, List<MediaTile>>>
}

class RoomMediaSelectionReader @Inject constructor(private val database: LibraryDatabase) : MediaSelectionReader {
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun observe(scope: MediaSelectionScope, keys: Set<MediaKey>) =
        database.invalidationTracker.createFlow("media_item", "hidden_item", "hidden_album", "trash_item", "trash_state", "access_state", "volume_checkpoint")
            .mapLatest { read(scope, keys) }

    private suspend fun read(scope: MediaSelectionScope, keys: Set<MediaKey>): Either<TimelineReaderFailure, List<MediaTile>> {
        return try {
            if (scope is MediaSelectionScope.Trash) return readTrash(scope, keys)
            if (scope == MediaSelectionScope.Hidden) return readHiddenSelection(database, keys)
            if (scope is MediaSelectionScope.Search) return RoomSearchReader(database).selected(scope.query, keys)
            val timeline = database.timelineDao()
            val snapshot = timeline.presentationSnapshot()
            if (snapshot == null || snapshot.phase != AccessPhase.READY ||
                scope != MediaSelectionScope.Timeline && !snapshot.albumMetadataReady) {
                TimelineReaderFailure.NOT_READY.left()
            } else {
                val revision = snapshot.presentationRevision
                val rows = keys.mapNotNull { key ->
                    when (scope) {
                        is MediaSelectionScope.Trash, MediaSelectionScope.Hidden, is MediaSelectionScope.Search ->
                            error("Trash, Hidden and Search use their own readers")
                        MediaSelectionScope.Timeline -> timeline.activeRow(revision, key.volumeName, key.kind, key.mediaStoreId)
                        is MediaSelectionScope.Album -> scope.id.takeIf { it.volumeName == key.volumeName }?.let {
                            database.albumDao().contentExact(revision, it.volumeName, it.relativePath, key.kind, key.mediaStoreId)
                        }
                        is MediaSelectionScope.Folder -> if (scope.id != null && scope.id.volumeName != key.volumeName) null
                            else database.folderDao().directExact(revision, key.volumeName, scope.id?.relativePath.orEmpty(),
                                key.kind, key.mediaStoreId)
                    }?.media()
                }
                if (timeline.presentationSnapshot() != snapshot) TimelineReaderFailure.STALE_GENERATION.left()
                else rows.right()
            }
        } catch (failure: SQLiteException) {
            (failure.toTimelineReaderFailure() ?: throw failure).left()
        }
    }

    private suspend fun readTrash(scope: MediaSelectionScope.Trash, keys: Set<MediaKey>): Either<TimelineReaderFailure, List<MediaTile>> =
        database.withTransaction {
            val snapshot = database.libraryDao().accessState()
            if (snapshot?.phase != AccessPhase.READY || database.trashDao().initialized() != true) {
                TimelineReaderFailure.NOT_READY.left()
            } else {
                keys.groupBy { it.volumeName to it.kind }.flatMap { (group, members) ->
                    members.chunked(TRASH_SELECTION_CHUNK).flatMap { chunk ->
                        val ids = chunk.joinToString(",") { "?" }
                        database.trashDao().rows(SimpleSQLiteQuery("SELECT m.*" + filteredTrash(scope.query) +
                            " AND m.volumeName = ? AND m.kind = ? AND m.mediaStoreId IN ($ids)",
                            arrayOf(*trashArgs(scope.query), group.first, group.second.name, *chunk.map { it.mediaStoreId }.toTypedArray())))
                            .map { it.item().media }
                    }
                }.right()
            }
        }

}

private const val TRASH_SELECTION_CHUNK = 900
