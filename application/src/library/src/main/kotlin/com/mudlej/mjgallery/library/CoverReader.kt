package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteException
import androidx.sqlite.db.SimpleSQLiteQuery
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.db.AccessPhase
import com.mudlej.mjgallery.library.db.NOT_HIDDEN
import com.mudlej.mjgallery.library.db.NOT_IN_HIDDEN_ALBUM
import com.mudlej.mjgallery.library.db.TimelineDao
import com.mudlej.mjgallery.library.db.descendingTimelineComponent
import javax.inject.Inject
import javax.inject.Singleton

sealed interface CoverCollection {
    data class Album(val id: AlbumId) : CoverCollection
    data class Folder(val id: FolderId) : CoverCollection
}

sealed interface CoverPosition {
    data class Newest(val rank: Int) : CoverPosition { init { require(rank in 1..320) } }
    data object Oldest : CoverPosition
    data class After(val position: TimelinePosition) : CoverPosition
    data class Exact(val key: com.mudlej.mjgallery.domain.media.MediaKey) : CoverPosition
}

enum class CoverReadFailure { NOT_READY, STALE, TEMPORARY }

interface CoverReader {
    suspend fun candidate(collection: CoverCollection, revision: Long, position: CoverPosition): Either<CoverReadFailure, MediaTile?>
}

@Singleton
class RoomCoverReader @Inject constructor(private val dao: TimelineDao) : CoverReader {
    override suspend fun candidate(collection: CoverCollection, revision: Long, position: CoverPosition): Either<CoverReadFailure, MediaTile?> = try {
        val snapshot = dao.presentationSnapshot()
        if (snapshot == null || snapshot.phase != AccessPhase.READY) CoverReadFailure.NOT_READY.left()
        else if (snapshot.presentationRevision != revision) CoverReadFailure.STALE.left()
        else {
            val folder = collection is CoverCollection.Folder
            val (volume, path) = when (collection) {
                is CoverCollection.Album -> collection.id.volumeName to collection.id.relativePath
                is CoverCollection.Folder -> collection.id.volumeName to collection.id.relativePath
            }
            val alias = if (folder) "f" else "m"
            val args = mutableListOf<Any>(revision, volume, path)
            val after = if (position is CoverPosition.After) {
                require(position.position.key.volumeName == volume)
                args.addAll(listOf(descendingTimelineComponent(position.position.timelineInstant),
                    descendingTimelineComponent(position.position.dateAdded), position.position.key.kind.name,
                    descendingTimelineComponent(position.position.key.mediaStoreId)))
                " AND ($alias.timelineSortInstant, $alias.dateAddedSortValue, $alias.kind, $alias.mediaStoreIdSortValue) > (?, ?, ?, ?)"
            } else if (position is CoverPosition.Exact) {
                require(position.key.volumeName == volume)
                args.addAll(listOf(position.key.kind.name, position.key.mediaStoreId))
                " AND m.kind = ? AND m.mediaStoreId = ?"
            } else ""
            val direction = if (position == CoverPosition.Oldest) "DESC" else "ASC"
            val offset = (position as? CoverPosition.Newest)?.let { it.rank - 1 } ?: 0
            val rows = if (folder) """
                folder_membership AS f INDEXED BY index_folder_membership_cover_order
                JOIN media_item AS m ON m.volumeName = f.folderVolumeName AND m.kind = f.kind AND m.mediaStoreId = f.mediaStoreId
            """ else "media_item AS m"
            val membership = if (folder) "f.folderVolumeName = ? AND f.folderRelativePath = ?"
                else "m.volumeName = ? AND m.relativePath = ?"
            val query = """
                SELECT m.* FROM $rows
                JOIN access_state AS a ON a.singletonId = 1 AND a.phase = 'READY' AND a.accessEpoch = m.accessEpoch
                JOIN volume_checkpoint AS v ON v.volumeName = m.volumeName AND v.mounted = 1
                    AND v.reconcileState = 'READY' AND v.committedAccessEpoch = a.accessEpoch
                WHERE a.presentationRevision = ? AND $membership
                    AND ((m.kind = 'IMAGE' AND a.imageGrant != 'DENIED') OR (m.kind = 'VIDEO' AND a.videoGrant != 'DENIED'))
                    $NOT_HIDDEN $NOT_IN_HIDDEN_ALBUM
                $after ORDER BY $alias.timelineSortInstant $direction, $alias.dateAddedSortValue $direction,
                    $alias.kind $direction, $alias.mediaStoreIdSortValue $direction LIMIT 1 OFFSET $offset
            """
            val row = dao.coverCandidate(SimpleSQLiteQuery(query, args.toTypedArray()))
            if (!dao.presentationSnapshot().matchesAlbum(snapshot)) CoverReadFailure.STALE.left()
            else row?.media().right()
        }
    } catch (failure: SQLiteException) {
        if (failure.toTimelineReaderFailure() == null) throw failure
        CoverReadFailure.TEMPORARY.left()
    }
}
