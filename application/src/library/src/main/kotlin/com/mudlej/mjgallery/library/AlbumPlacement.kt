package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteException
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.db.AccessPhase
import com.mudlej.mjgallery.library.db.LibraryDatabase
import javax.inject.Inject
import javax.inject.Singleton

data class AlbumPlace(val album: AlbumId, val position: TimelinePosition)

interface AlbumPlacement {
    suspend fun find(key: MediaKey): AlbumPlace?
}

@Singleton
class RoomAlbumPlacement @Inject constructor(private val database: LibraryDatabase) : AlbumPlacement {
    override suspend fun find(key: MediaKey): AlbumPlace? = quietly {
        val row = database.albumDao().placeRow(key.volumeName, key.kind, key.mediaStoreId) ?: return@quietly null
        val relativePath = row.relativePath ?: return@quietly null
        val snapshot = database.albumDao().presentationSnapshot()
            ?.takeIf { it.phase == AccessPhase.READY && it.albumMetadataReady } ?: return@quietly null
        val album = AlbumId(key.volumeName, relativePath)
        if (database.albumDao().contentExact(snapshot.presentationRevision, album.volumeName, album.relativePath,
                key.kind, key.mediaStoreId) != null) {
            return@quietly AlbumPlace(album, TimelinePosition(row.timelineInstant, row.dateAdded, key, row.size, row.nameSortKey))
        }
        null
    }

    private suspend fun <T> quietly(block: suspend () -> T): T? = try {
        block()
    } catch (_: SQLiteException) {
        null
    }
}
