package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteException
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.ShareLock
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.db.AccessPhase
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.MediaScope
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
    val anchorMember: Boolean = true,
    val left: MediaTile? = null,
)

interface ViewerReader {
    fun observe(collection: MediaCollection, anchor: TimelinePosition): Flow<Either<TimelineReaderFailure, ViewerWindow>>
    fun observePinned(collection: MediaCollection, anchor: TimelinePosition, fallbacks: List<TimelinePosition>):
        Flow<Either<TimelineReaderFailure, ViewerWindow>> = observe(collection, anchor)
    fun observeTrash(collection: MediaCollection, anchor: com.mudlej.mjgallery.domain.media.TrashPosition):
        Flow<Either<TimelineReaderFailure, ViewerWindow>> = kotlinx.coroutines.flow.flowOf(TimelineReaderFailure.NOT_READY.left())
}

@Singleton
class RoomViewerReader internal constructor(
    private val database: LibraryDatabase,
    private val lock: suspend () -> ShareLock? = { null },
) : ViewerReader {
    @Inject constructor(database: LibraryDatabase, store: ShareLockStore) : this(database, store::current)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun observeTrash(collection: MediaCollection, anchor: com.mudlej.mjgallery.domain.media.TrashPosition) =
        database.invalidationTracker.createFlow("trash_item", "trash_state", "access_state", "volume_checkpoint")
            .mapLatest { mapped {
                val membership = collection.membership as MediaCollectionMembership.Trash
                RoomTrashReader(database).window(membership.query, membership.order, collection.direction, anchor)
            } }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun observe(collection: MediaCollection, anchor: TimelinePosition) =
        if (collection.membership is MediaCollectionMembership.Pinned) observePinned(collection, anchor, emptyList())
        else database.invalidationTracker.createFlow("media_item", "hidden_item", "hidden_album", "access_state", "volume_checkpoint")
            .mapLatest { mapped {
                when (val membership = collection.membership) {
                    is MediaCollectionMembership.Hidden -> hidden(anchor, membership)
                    MediaCollectionMembership.Locked -> readLocked(database, lock()).map { listWindow(it, anchor, revision()) }
                    is MediaCollectionMembership.Search -> RoomSearchReader(database).window(membership.query, anchor)
                    MediaCollectionMembership.Favorites -> readFavorites(database, TimelineReaderFailure.NOT_READY) { rows ->
                        checkNotNull(rows).window(anchor)
                    }
                    else -> read(collection, anchor)
                }
            } }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun observePinned(collection: MediaCollection, anchor: TimelinePosition, fallbacks: List<TimelinePosition>) =
        database.invalidationTracker.createFlow("media_item", "hidden_item", "hidden_album", "media_pin", "access_state", "volume_checkpoint")
            .mapLatest { mapped {
                val membership = collection.membership as MediaCollectionMembership.Pinned
                val timeline = database.timelineDao()
                val read = hiddenRead {
                    timeline.presentationSnapshot()?.takeIf { it.phase == AccessPhase.READY }?.let { snapshot ->
                        val window = PinnedViewerRows(database.orderedMediaDao(), membership.scope)
                            .window(anchor, fallbacks, snapshot.presentationRevision)
                        if (timeline.presentationSnapshot() != snapshot) TimelineReaderFailure.STALE_GENERATION.left() else window.right()
                    }
                }
                when (read) {
                    is Either.Left -> read.value.left()
                    is Either.Right -> read.value ?: TimelineReaderFailure.NOT_READY.left()
                }
            } }

    private inline fun mapped(read: () -> Either<TimelineReaderFailure, ViewerWindow>): Either<TimelineReaderFailure, ViewerWindow> =
        try { read() } catch (failure: SQLiteException) { (failure.toTimelineReaderFailure() ?: throw failure).left() }

    private suspend fun revision() = database.timelineDao().presentationSnapshot()?.presentationRevision ?: 0L

    private suspend fun hidden(anchor: TimelinePosition, membership: MediaCollectionMembership.Hidden): Either<TimelineReaderFailure, ViewerWindow> {
        val revision = revision()
        val read = membership.album?.let { readHiddenAlbum(database, it) } ?: readHiddenItems(database).map { items -> items.map { it.media } }
        return read.map { listWindow(it, anchor, revision) }
    }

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
            val window = when (val membership = collection.membership) {
                is MediaCollectionMembership.Trash, is MediaCollectionMembership.Hidden, is MediaCollectionMembership.Search,
                is MediaCollectionMembership.Pinned, MediaCollectionMembership.Locked, MediaCollectionMembership.Favorites ->
                    error("Trash, Hidden, Search, Pinned, Locked and Favorites use their own readers")
                MediaCollectionMembership.Timeline -> if (collection.field == MediaSortField.DATE_TAKEN) {
                    timelineWindow(collection.direction, revision, snapshot.itemCount, anchor)
                } else OrderedMediaRows(database.orderedMediaDao(), MediaScope.TIMELINE, collection.field, collection.direction,
                    revision).let { rows ->
                    orderedWindow(anchor, anchor, revision, rows::exact, rows::before, rows::after, rows::ordinal) { snapshot.itemCount }
                }
                is MediaCollectionMembership.Album -> AlbumContentRows(database.albumDao(), database.orderedMediaDao(),
                    membership.album, revision, collection.direction, collection.field).let { rows ->
                    if (!rows.orderReady(snapshot.accessEpoch)) null
                    else orderedWindow(anchor.takeIf { it.key.volumeName == membership.album.volumeName }, anchor, revision,
                        rows::exact, rows::before, rows::after, rows::ordinal, rows::count)
                }
                is MediaCollectionMembership.Folder -> FolderMediaRows(database.orderedMediaDao(), revision, collection.direction,
                    collection.field).of(membership.folder.volumeName, membership.folder.relativePath).let { rows ->
                    if (!rows.orderReady(snapshot.accessEpoch)) null
                    else orderedWindow(anchor.takeIf { it.key.volumeName == membership.folder.volumeName }, anchor, revision,
                        rows::exact, rows::before, rows::after, rows::ordinal, rows::count)
                }
            }
            when {
                window == null -> TimelineReaderFailure.NOT_READY.left()
                timeline.presentationSnapshot() != snapshot -> TimelineReaderFailure.STALE_GENERATION.left()
                else -> window.right()
            }
        }
    } catch (failure: SQLiteException) {
        (failure.toTimelineReaderFailure() ?: throw failure).left()
    }

    private suspend fun timelineWindow(direction: TimelineDirection, revision: Long, count: Int, anchor: TimelinePosition): ViewerWindow {
        val timeline = database.timelineDao()
        val row = timeline.activeRow(revision, anchor.key.volumeName, anchor.key.kind, anchor.key.mediaStoreId)
        val position = row?.position() ?: anchor
        val instant = descendingTimelineComponent(position.timelineInstant)
        val added = descendingTimelineComponent(position.dateAdded)
        val id = descendingTimelineComponent(position.key.mediaStoreId)
        val newer = timeline.newestRowsBefore(revision, instant, added, position.key.volumeName, position.key.kind, id, 12)
        val older = timeline.newestRowsAfter(revision, instant, added, position.key.volumeName, position.key.kind, id, 12)
        val preceding = timeline.newestRowsBeforeCount(revision, instant, added, position.key.volumeName, position.key.kind, id)
        val newest = direction == TimelineDirection.NEWEST_FIRST
        return ViewerWindow(
            before = (if (newest) newer.reversed() else older.reversed()).map { it.media() },
            current = row?.media(),
            after = (if (newest) older else newer).map { it.media() },
            ordinal = if (newest) preceding else (count - preceding - if (row != null) 1 else 0).coerceAtLeast(0),
            count = count,
            revision = revision,
        )
    }
}

private fun listWindow(media: List<MediaTile>, anchor: TimelinePosition, revision: Long): ViewerWindow {
    val index = media.indexOfFirst { it.key == anchor.key }
    return if (index < 0) media.take(12).let { ViewerWindow(it, null, emptyList(), it.size, media.size, revision) }
    else ViewerWindow(
        before = media.subList((index - 12).coerceAtLeast(0), index),
        current = media[index],
        after = media.subList(index + 1, (index + 13).coerceAtMost(media.size)),
        ordinal = index,
        count = media.size,
        revision = revision,
    )
}

private suspend fun orderedWindow(
    member: TimelinePosition?,
    anchor: TimelinePosition,
    revision: Long,
    exact: suspend (com.mudlej.mjgallery.domain.media.MediaKey) -> SortedRow?,
    before: suspend (TimelinePosition, Int) -> List<SortedRow>,
    after: suspend (TimelinePosition, Int) -> List<SortedRow>,
    ordinal: suspend (TimelinePosition) -> Int,
    count: suspend () -> Int,
): ViewerWindow {
    val row = member?.let { exact(it.key) }
    val position = row?.position ?: anchor
    return ViewerWindow(
        before = before(position, 12).asReversed().map(SortedRow::media),
        current = row?.media,
        after = after(position, 12).map(SortedRow::media),
        ordinal = ordinal(position),
        count = count(),
        revision = revision,
    )
}
