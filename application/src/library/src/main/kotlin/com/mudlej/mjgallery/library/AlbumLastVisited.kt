package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteException
import androidx.room.withTransaction
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.db.AccessPhase
import com.mudlej.mjgallery.library.db.AlbumLastVisitedEntity
import com.mudlej.mjgallery.library.db.LibraryDatabase
import javax.inject.Inject
import javax.inject.Singleton

interface AlbumLastVisited {
    suspend fun record(album: AlbumId, position: TimelinePosition)

    suspend fun find(album: AlbumId): TimelinePosition?
}

@Singleton
class RoomAlbumLastVisited internal constructor(
    private val database: LibraryDatabase,
    private val clock: () -> Long,
) : AlbumLastVisited {
    @Inject constructor(database: LibraryDatabase) : this(database, System::currentTimeMillis)

    private val dao get() = database.albumLastVisitedDao()

    override suspend fun record(album: AlbumId, position: TimelinePosition) {
        if (position.key.volumeName != album.volumeName) return
        quietly {
            database.withTransaction {
                dao.upsert(AlbumLastVisitedEntity(album.volumeName, album.relativePath, position.key.kind, position.key.mediaStoreId,
                    position.timelineInstant, position.dateAdded, position.size, position.nameSortKey, clock()))
                dao.prune(ALBUM_LAST_VISITED_LIMIT)
            }
        }
    }

    override suspend fun find(album: AlbumId): TimelinePosition? = quietly {
        val row = dao.find(album.volumeName, album.relativePath) ?: return@quietly null
        val snapshot = database.albumDao().presentationSnapshot()
            ?.takeIf { it.phase == AccessPhase.READY && it.albumMetadataReady } ?: return@quietly null
        val key = MediaKey.create(album.volumeName, row.kind, row.mediaStoreId).getOrNull()
        if (key != null && database.albumDao().contentExact(snapshot.presentationRevision, album.volumeName, album.relativePath,
                row.kind, row.mediaStoreId) != null) {
            return@quietly TimelinePosition(row.timelineInstant, row.dateAdded, key, row.size, row.nameSortKey)
        }
        if (database.albumDao().presentationSnapshot() == snapshot) {
            dao.forget(album.volumeName, album.relativePath, row.kind, row.mediaStoreId)
        }
        null
    }

    private suspend fun <T> quietly(block: suspend () -> T): T? = try {
        block()
    } catch (_: SQLiteException) {
        null
    }
}

internal const val ALBUM_LAST_VISITED_LIMIT = 300
