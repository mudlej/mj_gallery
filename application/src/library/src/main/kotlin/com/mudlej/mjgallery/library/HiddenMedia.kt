package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteException
import androidx.room.withTransaction
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.diagnostics.DiagnosticSink
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.db.HiddenAlbumEntity
import com.mudlej.mjgallery.library.db.HiddenItemEntity
import com.mudlej.mjgallery.library.db.HiddenMediaRow
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.defaultAlbumPinRank
import com.mudlej.mjgallery.library.db.TimelineDayAdvance
import com.mudlej.mjgallery.library.db.publishMissingFolderSortKeys
import com.mudlej.mjgallery.library.db.UNPINNED_RANK
import com.mudlej.mjgallery.library.db.advancePresentationRevisionTransaction
import com.mudlej.mjgallery.library.db.descendingTimelineComponent
import com.mudlej.mjgallery.library.db.beginBulkCollectionProjection
import com.mudlej.mjgallery.library.db.finishBulkCollectionProjection
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapLatest

data class HiddenMediaItem(val media: MediaTile, val album: AlbumId?)

data class HiddenAlbum(val album: AlbumId, val itemCount: Int, val cover: MediaTile?)

data class HiddenContent(
    val albums: List<HiddenAlbum>,
    val items: List<HiddenMediaItem>,
    val catalogAlbums: List<AlbumId> = emptyList(),
)

data class HiddenAlbumContent(val items: List<MediaTile>, val hiddenOneByOne: Int = 0) {
    val unhideCount: Int get() = (items.size - hiddenOneByOne).coerceAtLeast(0)
}

interface HiddenMedia {
    suspend fun hide(keys: Collection<MediaKey>): Int
    suspend fun hideChanged(keys: Collection<MediaKey>): List<MediaKey> =
        keys.distinct().let { distinct -> if (hide(distinct) == distinct.size) distinct else emptyList() }
    suspend fun unhide(keys: Collection<MediaKey>): Int
    suspend fun hideAlbum(album: AlbumId): Int
    suspend fun hideAlbumChanged(album: AlbumId): Boolean = hideAlbum(album) > 0
    suspend fun unhideAlbum(album: AlbumId): Int
    suspend fun prune(): Int
    suspend fun isHidden(key: MediaKey, album: AlbumId?): Either<TimelineReaderFailure, Boolean> =
        observe().first().map { content ->
            content.items.any { it.media.key == key } || (album != null && content.albums.any { it.album == album })
        }
    fun observe(): Flow<Either<TimelineReaderFailure, HiddenContent>>
    fun observeAlbum(album: AlbumId): Flow<Either<TimelineReaderFailure, HiddenAlbumContent>>
}

@Singleton
class RoomHiddenMedia internal constructor(
    private val database: LibraryDatabase,
    private val bulkThreshold: Int? = null,
    private val diagnostics: DiagnosticSink = IGNORED_DIAGNOSTICS,
    private val changed: suspend () -> Unit,
) : HiddenMedia {
    @Inject constructor(database: LibraryDatabase, coordinator: dagger.Lazy<LibraryCoordinator>, diagnostics: DiagnosticSink = IGNORED_DIAGNOSTICS) :
        this(database, diagnostics = diagnostics, changed = { coordinator.get().republish() })

    private val dao get() = database.hiddenDao()

    private suspend fun refresh() {
        try { changed() } catch (_: SQLiteException) { diagnostics.recordStorageFailure() }
    }

    override suspend fun hide(keys: Collection<MediaKey>): Int = hideKeys(keys, null)

    override suspend fun hideChanged(keys: Collection<MediaKey>): List<MediaKey> =
        ArrayList<MediaKey>().also { hideKeys(keys, it) }

    private suspend fun hideKeys(keys: Collection<MediaKey>, hidden: MutableList<MediaKey>?): Int = keys.distinct().let { distinct ->
        database.withTransaction { if (bulk(distinct.size)) hideInBulk(distinct, hidden) else hideEach(distinct, hidden) }
    }.also { if (it > 0) refresh() }

    override suspend fun unhide(keys: Collection<MediaKey>): Int = keys.distinct().let { distinct ->
        database.withTransaction { unhideKeys(outsideHiddenAlbums(distinct)) }
    }.also { if (it > 0) refresh() }

    override suspend fun hideAlbum(album: AlbumId): Int = hideAlbumWrite(album).coerceAtLeast(0)

    override suspend fun hideAlbumChanged(album: AlbumId): Boolean = hideAlbumWrite(album) >= 0

    private suspend fun hideAlbumWrite(album: AlbumId): Int {
        if (album.relativePath.isEmpty()) return -1
        return database.withTransaction {
            if (dao.albumHidden(album.volumeName, album.relativePath)) return@withTransaction -1
            val instants = albumInstants(album)
            dao.upsertAlbum(HiddenAlbumEntity(album.volumeName, album.relativePath, System.currentTimeMillis()))
            publishAlbum(TimelineDayAdvance.Delta(instants, emptyList()), instants.isNotEmpty())
            instants.size
        }.also { if (it >= 0) refresh() }
    }

    override suspend fun unhideAlbum(album: AlbumId): Int = database.withTransaction {
        if (dao.deleteAlbum(album.volumeName, album.relativePath) == 0) return@withTransaction -1
        val instants = albumInstants(album)
        publishAlbum(TimelineDayAdvance.Delta(emptyList(), instants), instants.isNotEmpty())
        instants.size
    }.also { if (it >= 0) refresh() }.coerceAtLeast(0)

    private suspend fun albumInstants(album: AlbumId) =
        dao.albumTimelineSortInstants(album.volumeName, album.relativePath).map(::descendingTimelineComponent)

    private suspend fun publishAlbum(advance: TimelineDayAdvance, visible: Boolean) {
        val library = database.libraryDao()
        if (library.accessState() == null) return
        library.publishMissingFolderSortKeys()
        if (visible) library.advancePresentationRevisionTransaction(advance)
        library.advanceTrashRevision()
    }

    private suspend fun unhideKeys(keys: List<MediaKey>) = if (bulk(keys.size)) unhideInBulk(keys) else unhideEach(keys)

    private suspend fun outsideHiddenAlbums(keys: List<MediaKey>): List<MediaKey> {
        if (keys.isEmpty() || !dao.hasHiddenAlbums()) return keys
        val inside = HashSet<MediaKey>()
        keys.forEachIdChunk { volume, kind, ids ->
            dao.inHiddenAlbum(volume, kind, ids).forEach { inside += persistedMediaKey(volume, kind, it) }
        }
        return if (inside.isEmpty()) keys else keys.filterNot { it in inside }
    }

    private suspend fun bulk(keys: Int): Boolean = bulkThreshold?.let { keys > it }
        ?: (keys > MIN_BULK_KEYS && keys > hideBulkThreshold(database.libraryDao().accessState()?.timelineItemCount ?: 0))

    private suspend fun hideEach(keys: List<MediaKey>, hidden: MutableList<MediaKey>?): Int {
        val removed = ArrayList<Long>()
        var changed = 0
        val now = System.currentTimeMillis()
        keys.forEach { key ->
            val dateAdded = dao.mediaDateAdded(key.volumeName, key.kind, key.mediaStoreId) ?: return@forEach
            if (dao.hiddenMatchingDateIds(key.volumeName, key.kind, listOf(key.mediaStoreId)).isNotEmpty()) return@forEach
            dao.visibleInstant(key.volumeName, key.kind, key.mediaStoreId)?.let(removed::add)
            dao.upsert(HiddenItemEntity(key.volumeName, key.kind, key.mediaStoreId, dateAdded, now))
            dao.touch(key.volumeName, key.kind, key.mediaStoreId)
            hidden?.add(key)
            changed++
        }
        if (changed > 0) publish(TimelineDayAdvance.Delta(removed, emptyList()))
        return changed
    }

    private suspend fun unhideEach(keys: List<MediaKey>): Int {
        val added = ArrayList<Long>()
        var changed = 0
        keys.forEach { key ->
            if (dao.delete(key.volumeName, key.kind, key.mediaStoreId) == 0) return@forEach
            dao.touch(key.volumeName, key.kind, key.mediaStoreId)
            dao.visibleInstant(key.volumeName, key.kind, key.mediaStoreId)?.let(added::add)
            changed++
        }
        if (changed > 0) publish(TimelineDayAdvance.Delta(emptyList(), added))
        return changed
    }

    private suspend fun hideInBulk(keys: List<MediaKey>, hidden: MutableList<MediaKey>?): Int {
        val removed = ArrayList<Long>()
        val volumes = HashSet<String>()
        var changed = 0
        val now = System.currentTimeMillis()
        keys.forEachIdChunk { volume, kind, ids ->
            val rows = dao.mediaDatesAdded(volume, kind, ids)
            if (rows.isEmpty()) return@forEachIdChunk
            val alreadyHidden = dao.hiddenMatchingDateIds(volume, kind, rows.map { it.mediaStoreId }).toHashSet()
            val fresh = rows.filterNot { it.mediaStoreId in alreadyHidden }
            if (fresh.isEmpty()) return@forEachIdChunk
            val freshIds = fresh.map { it.mediaStoreId }
            removed += dao.visibleInstants(volume, kind, freshIds)
            dao.upsert(fresh.map { HiddenItemEntity(volume, kind, it.mediaStoreId, it.dateAdded, now) })
            hidden?.let { fresh.mapTo(it) { row -> persistedMediaKey(volume, kind, row.mediaStoreId) } }
            volumes += volume
            changed += fresh.size
        }
        if (changed > 0) {
            rebuildCollections(volumes)
            publish(TimelineDayAdvance.Delta(removed, emptyList()))
        }
        return changed
    }

    private suspend fun unhideInBulk(keys: List<MediaKey>): Int {
        val added = ArrayList<Long>()
        val volumes = HashSet<String>()
        var changed = 0
        keys.forEachIdChunk { volume, kind, ids ->
            val hidden = dao.hiddenIds(volume, kind, ids)
            if (hidden.isEmpty()) return@forEachIdChunk
            dao.delete(volume, kind, hidden)
            added += dao.visibleInstants(volume, kind, hidden)
            volumes += volume
            changed += hidden.size
        }
        if (changed > 0) {
            rebuildCollections(volumes)
            publish(TimelineDayAdvance.Delta(emptyList(), added))
        }
        return changed
    }

    private suspend fun rebuildCollections(volumes: Set<String>) {
        val library = database.libraryDao()
        volumes.forEach { volume ->
            library.beginBulkCollectionProjection(volume)
            library.finishBulkCollectionProjection(volume)
        }
    }

    override suspend fun prune(): Int = database.withTransaction { dao.pruneMissing() }

    override suspend fun isHidden(key: MediaKey, album: AlbumId?): Either<TimelineReaderFailure, Boolean> = hiddenRead {
        dao.hiddenExact(key.volumeName, key.kind, key.mediaStoreId) != null ||
            (album != null && dao.albumHidden(album.volumeName, album.relativePath))
    }

    private suspend fun publish(advance: TimelineDayAdvance) {
        val library = database.libraryDao()
        if (library.accessState() == null) return
        library.publishMissingFolderSortKeys()
        library.advancePresentationRevisionTransaction(advance)
        library.advanceTrashRevision()
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun observe() = database.invalidationTracker
        .createFlow("hidden_item", "hidden_album", "media_item", "access_state", "volume_checkpoint").mapLatest { read() }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun observeAlbum(album: AlbumId) =
        database.invalidationTracker.createFlow("hidden_item", "hidden_album", "media_item", "access_state", "volume_checkpoint")
            .mapLatest { readHiddenAlbumContent(album) }

    internal suspend fun readHiddenAlbumContent(album: AlbumId): Either<TimelineReaderFailure, HiddenAlbumContent> = hiddenRead {
        HiddenAlbumContent(dao.hiddenAlbumRows(album.volumeName, album.relativePath, -1).map { it.item().media },
            dao.hiddenOneByOneInAlbum(album.volumeName, album.relativePath))
    }

    internal suspend fun read(): Either<TimelineReaderFailure, HiddenContent> = try {
        val catalog = dao.catalogAlbums().map { AlbumId(it.volumeName, it.relativePath) }
        val albums = dao.hiddenAlbums().map { row ->
            val cover = if (row.itemCount == 0) null else dao.hiddenAlbumRows(row.volumeName, row.relativePath, 1).firstOrNull()
            HiddenAlbum(AlbumId(row.volumeName, row.relativePath), row.itemCount, cover?.item()?.media)
        }.sortedWith(compareBy({ defaultAlbumPinRank(it.album.relativePath) }, { it.album.relativePath.lowercase() },
            { it.album.relativePath }, { it.album.volumeName }))
        readHiddenItems(database).map { HiddenContent(albums, it, catalog) }
    } catch (failure: SQLiteException) {
        (failure.toTimelineReaderFailure() ?: throw failure).left()
    }
}

internal fun hideBulkThreshold(visibleItems: Int) = maxOf(MIN_BULK_KEYS, visibleItems / VISIBLE_ITEMS_PER_KEY)
private const val MIN_BULK_KEYS = 250
private const val VISIBLE_ITEMS_PER_KEY = 32
internal const val ID_CHUNK = 900

internal inline fun Collection<MediaKey>.forEachIdChunk(block: (String, MediaKind, List<Long>) -> Unit) =
    groupBy { it.volumeName to it.kind }.forEach { (group, keys) ->
        keys.map(MediaKey::mediaStoreId).chunked(ID_CHUNK).forEach { block(group.first, group.second, it) }
    }

internal suspend fun readHiddenSelection(database: LibraryDatabase, keys: Collection<MediaKey>): Either<TimelineReaderFailure, List<MediaTile>> =
    hiddenRead {
        keyOrdered(keys) { volume, kind, ids -> database.hiddenDao().hiddenExactIds(volume, kind, ids).map { it.item().media } }
    }

internal inline fun keyOrdered(keys: Collection<MediaKey>, lookup: (String, MediaKind, List<Long>) -> List<MediaTile>): List<MediaTile> {
    val found = HashMap<MediaKey, MediaTile>(keys.size)
    keys.forEachIdChunk { volume, kind, ids -> lookup(volume, kind, ids).forEach { found.getOrPut(it.key) { it } } }
    return keys.mapNotNull(found::get)
}

internal suspend fun readHiddenItems(database: LibraryDatabase): Either<TimelineReaderFailure, List<HiddenMediaItem>> =
    hiddenRead { database.hiddenDao().individualHiddenRows().map { it.item() }.sortedWith(hiddenOrder) }

internal suspend fun readHiddenAlbum(database: LibraryDatabase, album: AlbumId): Either<TimelineReaderFailure, List<MediaTile>> =
    hiddenRead { database.hiddenDao().hiddenAlbumRows(album.volumeName, album.relativePath, -1).map { it.item().media } }

internal inline fun <T> hiddenRead(read: () -> T): Either<TimelineReaderFailure, T> = try {
    read().right()
} catch (failure: SQLiteException) {
    (failure.toTimelineReaderFailure() ?: throw failure).left()
}

private val hiddenOrder = compareBy<HiddenMediaItem>(
    { it.album?.relativePath?.let(::defaultAlbumPinRank) ?: (UNPINNED_RANK + 1) },
    { it.album?.relativePath?.lowercase() ?: "" },
    { it.album?.relativePath ?: "" },
    { it.album?.volumeName ?: it.media.key.volumeName },
)

internal fun HiddenMediaRow.item() = HiddenMediaItem(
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
        storeGeneration = storeGeneration,
    ),
    album = relativePath?.takeIf { it.isNotEmpty() }?.let { AlbumId(volumeName, it) },
)
