package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteException
import androidx.room.withTransaction
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.db.HiddenItemEntity
import com.mudlej.mjgallery.library.db.HiddenMediaRow
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.TimelineDayAdvance
import com.mudlej.mjgallery.library.db.advancePresentationRevisionTransaction
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapLatest

data class HiddenMediaItem(val media: MediaTile, val album: AlbumId?)

interface HiddenMedia {
    suspend fun hide(keys: Collection<MediaKey>): Int
    suspend fun unhide(keys: Collection<MediaKey>): Int
    suspend fun prune(): Int
    fun observe(): Flow<Either<TimelineReaderFailure, List<HiddenMediaItem>>>
}

@Singleton
class RoomHiddenMedia internal constructor(
    private val database: LibraryDatabase,
    private val changed: () -> Unit,
) : HiddenMedia {
    @Inject constructor(database: LibraryDatabase, coordinator: dagger.Lazy<LibraryCoordinator>) :
        this(database, { coordinator.get().requestRefresh(RefreshTrigger.RESUME) })

    private val dao get() = database.hiddenDao()

    override suspend fun hide(keys: Collection<MediaKey>): Int = database.withTransaction {
        val removed = ArrayList<Long>()
        var changed = 0
        val now = System.currentTimeMillis()
        keys.distinct().forEach { key ->
            val dateAdded = dao.mediaDateAdded(key.volumeName, key.kind, key.mediaStoreId) ?: return@forEach
            dao.visibleInstant(key.volumeName, key.kind, key.mediaStoreId)?.let(removed::add)
            dao.upsert(HiddenItemEntity(key.volumeName, key.kind, key.mediaStoreId, dateAdded, now))
            dao.touch(key.volumeName, key.kind, key.mediaStoreId)
            changed++
        }
        if (changed > 0) publish(TimelineDayAdvance.Delta(removed, emptyList()))
        changed
    }.also { if (it > 0) changed() }

    override suspend fun unhide(keys: Collection<MediaKey>): Int = database.withTransaction {
        val added = ArrayList<Long>()
        var changed = 0
        keys.distinct().forEach { key ->
            if (dao.delete(key.volumeName, key.kind, key.mediaStoreId) == 0) return@forEach
            dao.touch(key.volumeName, key.kind, key.mediaStoreId)
            dao.visibleInstant(key.volumeName, key.kind, key.mediaStoreId)?.let(added::add)
            changed++
        }
        if (changed > 0) publish(TimelineDayAdvance.Delta(emptyList(), added))
        changed
    }.also { if (it > 0) changed() }

    override suspend fun prune(): Int = database.withTransaction { dao.pruneMissing() }

    private suspend fun publish(advance: TimelineDayAdvance) {
        val library = database.libraryDao()
        if (library.accessState() == null) return
        library.advancePresentationRevisionTransaction(advance)
        library.advanceTrashRevision()
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun observe() =
        database.invalidationTracker.createFlow("hidden_item", "media_item", "access_state", "volume_checkpoint")
            .mapLatest { read() }

    internal suspend fun read() = readHiddenMedia(database)
}

internal suspend fun readHiddenMedia(database: LibraryDatabase): Either<TimelineReaderFailure, List<HiddenMediaItem>> = try {
    database.hiddenDao().hiddenRows().map { it.item() }.sortedWith(hiddenOrder).right()
} catch (failure: SQLiteException) {
    (failure.toTimelineReaderFailure() ?: throw failure).left()
}

private val hiddenOrder = compareBy<HiddenMediaItem>(
    { it.album?.relativePath?.let(::albumPinRank) ?: 3 },
    { it.album?.relativePath?.lowercase() ?: "" },
    { it.album?.relativePath ?: "" },
    { it.album?.volumeName ?: it.media.key.volumeName },
)

private fun albumPinRank(path: String): Int {
    val folder = path.trimEnd('/').lowercase()
    return when {
        folder == "camera" || folder.endsWith("/camera") -> 0
        folder == "screenshots" || folder.endsWith("/screenshots") -> 1
        else -> 2
    }
}

private fun HiddenMediaRow.item() = HiddenMediaItem(
    media = MediaTile(
        key = persistedMediaKey(volumeName, kind, mediaStoreId),
        displayName = displayName,
        mimeType = mimeType,
        width = width,
        height = height,
        durationMillis = durationMillis,
        timelineInstant = timelineInstant,
        dateAdded = dateAdded,
        generationModified = generationModified,
        size = size,
    ),
    album = relativePath?.takeIf { it.isNotEmpty() }?.let { AlbumId(volumeName, it) },
)
