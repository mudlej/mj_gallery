package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteException
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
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
    fun observeTrash(collection: MediaCollection, anchor: com.mudlej.mjgallery.domain.media.TrashPosition):
        Flow<Either<TimelineReaderFailure, ViewerWindow>> = kotlinx.coroutines.flow.flowOf(TimelineReaderFailure.NOT_READY.left())
}

@Singleton
class RoomViewerReader @Inject constructor(private val database: LibraryDatabase) : ViewerReader {
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun observeTrash(collection: MediaCollection, anchor: com.mudlej.mjgallery.domain.media.TrashPosition) =
        database.invalidationTracker.createFlow("trash_item", "trash_state", "access_state", "volume_checkpoint")
            .mapLatest { RoomTrashReader(database).window((collection.membership as MediaCollectionMembership.Trash).query,
                collection.direction, anchor) }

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
            collection.membership != MediaCollectionMembership.Timeline && !snapshot.albumMetadataReady) {
            TimelineReaderFailure.NOT_READY.left()
        } else {
            val revision = snapshot.presentationRevision
            val album = database.albumDao()
            val folder = database.folderDao()
            val row = when (val membership = collection.membership) {
                is MediaCollectionMembership.Trash -> null
                MediaCollectionMembership.Timeline -> timeline.activeRow(
                    revision, anchor.key.volumeName, anchor.key.kind, anchor.key.mediaStoreId,
                )
                is MediaCollectionMembership.Album -> membership.album.takeIf {
                    anchor.key.volumeName == it.volumeName
                }?.let {
                    album.contentExact(revision, it.volumeName, it.relativePath,
                        anchor.key.kind, anchor.key.mediaStoreId)
                }
                is MediaCollectionMembership.Folder -> membership.folder.takeIf {
                    anchor.key.volumeName == it.volumeName
                }?.let {
                    folder.directExact(revision, it.volumeName, it.relativePath,
                        anchor.key.kind, anchor.key.mediaStoreId)
                }
            }
            val position = row?.position() ?: anchor
            val instant = descendingTimelineComponent(position.timelineInstant)
            val added = descendingTimelineComponent(position.dateAdded)
            val id = descendingTimelineComponent(position.key.mediaStoreId)
            val rows = when (val membership = collection.membership) {
                is MediaCollectionMembership.Trash -> error("Trash uses its own ordering position")
                MediaCollectionMembership.Timeline -> ViewerMembershipRows(
                    newer = timeline.newestRowsBefore(revision, instant, added,
                        position.key.volumeName, position.key.kind, id, 12),
                    older = timeline.newestRowsAfter(revision, instant, added,
                        position.key.volumeName, position.key.kind, id, 12),
                    count = snapshot.itemCount,
                    preceding = timeline.newestRowsBeforeCount(revision, instant, added,
                        position.key.volumeName, position.key.kind, id),
                )
                is MediaCollectionMembership.Album -> ViewerMembershipRows(
                    newer = album.contentBefore(revision, membership.album.volumeName,
                        membership.album.relativePath, instant, added, position.key.kind, id, 12),
                    older = album.contentAfter(revision, membership.album.volumeName,
                        membership.album.relativePath, instant, added, position.key.kind, id, 12),
                    count = album.contentCount(revision, membership.album.volumeName,
                        membership.album.relativePath),
                    preceding = album.contentCountBefore(revision, membership.album.volumeName,
                        membership.album.relativePath, instant, added, position.key.kind, id),
                )
                is MediaCollectionMembership.Folder -> ViewerMembershipRows(
                    newer = folder.directBefore(revision, membership.folder.volumeName,
                        membership.folder.relativePath, instant, added, position.key.kind, id, 12),
                    older = folder.directAfter(revision, membership.folder.volumeName,
                        membership.folder.relativePath, instant, added, position.key.kind, id, 12),
                    count = folder.directCount(revision, membership.folder.volumeName,
                        membership.folder.relativePath),
                    preceding = folder.directCountBefore(revision, membership.folder.volumeName,
                        membership.folder.relativePath, instant, added, position.key.kind, id),
                )
            }
            val newest = collection.direction == TimelineDirection.NEWEST_FIRST
            if (timeline.presentationSnapshot() != snapshot) TimelineReaderFailure.STALE_GENERATION.left()
            else ViewerWindow(
                before = (if (newest) rows.newer.reversed() else rows.older.reversed()).map { it.media() },
                current = row?.media(),
                after = (if (newest) rows.older else rows.newer).map { it.media() },
                ordinal = if (newest) rows.preceding
                    else (rows.count - rows.preceding - if (row != null) 1 else 0).coerceAtLeast(0),
                count = rows.count,
                revision = revision,
            ).right()
        }
    } catch (failure: SQLiteException) {
        (failure.toTimelineReaderFailure() ?: throw failure).left()
    }
}

private data class ViewerMembershipRows(
    val newer: List<com.mudlej.mjgallery.library.db.TimelinePageRow>,
    val older: List<com.mudlej.mjgallery.library.db.TimelinePageRow>,
    val count: Int,
    val preceding: Int,
)
