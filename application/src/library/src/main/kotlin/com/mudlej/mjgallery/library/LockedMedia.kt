package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteException
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.ShareLock
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelinePositionComparator
import com.mudlej.mjgallery.library.db.AccessPhase
import com.mudlej.mjgallery.library.db.LibraryDatabase
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.mapLatest

data class LockedContent(val lock: ShareLock?, val items: List<MediaTile>)

interface LockedMedia {
    fun observe(): Flow<Either<TimelineReaderFailure, LockedContent>>
}

@Singleton
class RoomLockedMedia @Inject constructor(
    private val database: LibraryDatabase,
    private val store: ShareLockStore,
) : LockedMedia {
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun observe() = store.observe().flatMapLatest { lock ->
        database.invalidationTracker.createFlow("media_item", "hidden_item", "hidden_album", "access_state", "volume_checkpoint")
            .mapLatest { readLocked(database, lock).map { LockedContent(lock, it) } }
    }
}

internal suspend fun readLocked(database: LibraryDatabase, lock: ShareLock?): Either<TimelineReaderFailure, List<MediaTile>> = try {
    val dao = database.lockedDao()
    if (database.timelineDao().presentationSnapshot()?.phase != AccessPhase.READY) TimelineReaderFailure.NOT_READY.left()
    else when (lock) {
        null -> emptyList<com.mudlej.mjgallery.library.db.HiddenMediaRow>()
        is ShareLock.Items -> lock.keys.distinct().groupBy { it.volumeName to it.kind }.flatMap { (group, keys) ->
            keys.map(MediaKey::mediaStoreId).chunked(LOCKED_ID_CHUNK).flatMap { dao.items(group.first, group.second, it) }
        }
        is ShareLock.Album -> dao.album(lock.album.volumeName, lock.album.relativePath)
        is ShareLock.Folder -> dao.folder(lock.folder.volumeName, lock.folder.relativePath)
    }.map { it.item().media }
        .sortedWith(compareBy(TimelinePositionComparator) { TimelinePosition(it.timelineInstant, it.dateAdded, it.key) })
        .right()
} catch (failure: SQLiteException) {
    (failure.toTimelineReaderFailure() ?: throw failure).left()
}

private const val LOCKED_ID_CHUNK = 900
