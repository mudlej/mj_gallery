package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteException
import androidx.room.withTransaction
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.db.AccessPhase
import com.mudlej.mjgallery.library.db.CAMERA_PIN_RANK
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.defaultAlbumPinRank
import com.mudlej.mjgallery.library.db.MemorySourceAlbumEntity
import com.mudlej.mjgallery.library.db.MemorySourceStateEntity
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapLatest

data class MemoryAlbumChoice(
    val album: AlbumId,
    val itemCount: Int,
    val cover: MediaTile?,
    val included: Boolean,
    val suggested: Boolean,
)

interface MemorySources {
    fun observeChoices(): Flow<Either<TimelineReaderFailure, List<MemoryAlbumChoice>>>
    suspend fun setIncluded(album: AlbumId, included: Boolean): Either<TimelineReaderFailure, Unit>
    suspend fun resetToDefault(): Either<TimelineReaderFailure, Unit>
}

@Singleton
@OptIn(ExperimentalCoroutinesApi::class)
class RoomMemorySources @Inject constructor(private val database: LibraryDatabase) : MemorySources {
    private val dao get() = database.memorySourceDao()

    override fun observeChoices() = database.invalidationTracker.createFlow(
        "media_item", "hidden_album", "access_state", "volume_checkpoint", *MEMORY_SOURCE_TABLES,
    ).mapLatest { choices() }.distinctUntilChanged()

    private suspend fun choices(): Either<TimelineReaderFailure, List<MemoryAlbumChoice>> = try {
        val albums = database.albumDao()
        val snapshot = albums.presentationSnapshot()
        if (snapshot == null || snapshot.phase != AccessPhase.READY || !snapshot.albumMetadataReady) {
            TimelineReaderFailure.NOT_READY.left()
        } else {
            val rows = dao.choices(snapshot.presentationRevision)
            if (albums.presentationSnapshot() != snapshot) {
                TimelineReaderFailure.STALE_GENERATION.left()
            } else {
                rows.map { row ->
                    MemoryAlbumChoice(
                        album = AlbumId(row.album.volumeName, row.album.relativePath),
                        itemCount = row.album.itemCount,
                        cover = row.album.toCatalogItem(0, snapshot.presentationRevision).summary.cover,
                        included = row.included,
                        suggested = defaultAlbumPinRank(row.album.relativePath) == CAMERA_PIN_RANK,
                    )
                }.right()
            }
        }
    } catch (failure: SQLiteException) {
        (failure.toTimelineReaderFailure() ?: throw failure).left()
    }

    override suspend fun setIncluded(album: AlbumId, included: Boolean) = write {
        if (dao.customized() == 0) {
            dao.markCustomized(MemorySourceStateEntity())
            dao.copyDefaults()
        }
        val row = MemorySourceAlbumEntity(album.volumeName, album.relativePath)
        if (included) dao.include(row) else dao.exclude(row)
    }

    override suspend fun resetToDefault() = write {
        dao.clearAlbums()
        dao.clearCustomized()
    }

    private suspend fun write(block: suspend () -> Unit): Either<TimelineReaderFailure, Unit> = try {
        database.withTransaction { block() }
        Unit.right()
    } catch (failure: SQLiteException) {
        (failure.toTimelineReaderFailure() ?: throw failure).left()
    }
}

internal val MEMORY_SOURCE_TABLES = arrayOf("memory_source_state", "memory_source_album")
