package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteException
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.db.AccessPhase
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.descendingTimelineComponent
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapLatest

data class ViewerWindow(
    val before: List<MediaTile>,
    val current: MediaTile?,
    val after: List<MediaTile>,
    val ordinal: Int,
    val count: Int,
    val revision: Long,
)

interface ViewerReader {
    fun observe(collection: MediaCollection, anchor: TimelinePosition): Flow<Either<TimelineReaderFailure, ViewerWindow>>
}

@Singleton
class RoomViewerReader @Inject constructor(private val database: LibraryDatabase) : ViewerReader {
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun observe(collection: MediaCollection, anchor: TimelinePosition) =
        database.invalidationTracker.createFlow("media_item", "access_state", "volume_checkpoint")
            .mapLatest { read(collection, anchor) }

    private suspend fun read(
        collection: MediaCollection,
        anchor: TimelinePosition,
    ): Either<TimelineReaderFailure, ViewerWindow> = try {
        val timeline = database.timelineDao()
        val snapshot = timeline.presentationSnapshot()
        if (snapshot == null || snapshot.phase != AccessPhase.READY ||
            collection.directory != null && !snapshot.albumMetadataReady) {
            TimelineReaderFailure.NOT_READY.left()
        } else {
            val revision = snapshot.presentationRevision
            val directory = collection.directory
            val album = database.albumDao()
            val row = if (directory == null) timeline.activeRow(revision, anchor.key.volumeName,
                anchor.key.kind, anchor.key.mediaStoreId)
            else album.contentExact(revision, directory.volumeName, directory.relativePath,
                anchor.key.kind, anchor.key.mediaStoreId).takeIf { anchor.key.volumeName == directory.volumeName }
            val position = row?.position() ?: anchor
            val instant = descendingTimelineComponent(position.timelineInstant)
            val added = descendingTimelineComponent(position.dateAdded)
            val id = descendingTimelineComponent(position.key.mediaStoreId)
            val newer = if (directory == null) timeline.newestRowsBefore(revision, instant, added,
                position.key.volumeName, position.key.kind, id, 12)
            else album.contentBefore(revision, directory.volumeName, directory.relativePath,
                instant, added, position.key.kind, id, 12)
            val older = if (directory == null) timeline.newestRowsAfter(revision, instant, added,
                position.key.volumeName, position.key.kind, id, 12)
            else album.contentAfter(revision, directory.volumeName, directory.relativePath,
                instant, added, position.key.kind, id, 12)
            val count = if (directory == null) snapshot.itemCount
                else album.contentCount(revision, directory.volumeName, directory.relativePath)
            val preceding = if (directory == null) timeline.newestRowsBeforeCount(revision, instant,
                added, position.key.volumeName, position.key.kind, id)
            else album.contentCountBefore(revision, directory.volumeName, directory.relativePath,
                instant, added, position.key.kind, id)
            val newest = collection.direction == TimelineDirection.NEWEST_FIRST
            if (timeline.presentationSnapshot() != snapshot) TimelineReaderFailure.STALE_GENERATION.left()
            else ViewerWindow(
                before = (if (newest) newer.reversed() else older.reversed()).map { it.media() },
                current = row?.media(),
                after = (if (newest) older else newer).map { it.media() },
                ordinal = if (newest) preceding else (count - preceding - if (row != null) 1 else 0).coerceAtLeast(0),
                count = count,
                revision = revision,
            ).right()
        }
    } catch (failure: SQLiteException) {
        (failure.toTimelineReaderFailure() ?: throw failure).left()
    }
}
