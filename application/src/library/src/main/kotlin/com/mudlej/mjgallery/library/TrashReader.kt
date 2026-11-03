package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteException
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.map
import androidx.room.withTransaction
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import androidx.sqlite.db.SimpleSQLiteQuery
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.*
import com.mudlej.mjgallery.library.db.*
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest

data class TrashItem(val media: MediaTile, val trashedAtMillis: Long?, val expiresAtSeconds: Long?, val globalOrdinal: Int = 0)
data class TrashSnapshot(val initialized: Boolean, val count: Int, val limitedAccess: Boolean)

interface TrashReader {
    fun observe(query: String = ""): Flow<Either<TimelineReaderFailure, TrashSnapshot>>
    fun paging(query: String = "", direction: TimelineDirection = TimelineDirection.NEWEST_FIRST, anchor: TrashPosition? = null): Flow<PagingData<TrashItem>>
    suspend fun window(query: String, direction: TimelineDirection, anchor: TrashPosition): Either<TimelineReaderFailure, ViewerWindow>
    suspend fun exact(key: MediaKey): Either<TimelineReaderFailure, TrashItem?>
    suspend fun ordinal(query: String, direction: TimelineDirection, anchor: TrashPosition): Either<TimelineReaderFailure, Int>
}

@Singleton
class RoomTrashReader @Inject constructor(private val database: LibraryDatabase) : TrashReader {
    private val dao get() = database.trashDao()
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun observe(query: String) = database.invalidationTracker
        .createFlow("trash_item", "trash_state", "access_state", "volume_checkpoint")
        .mapLatest {
            read {
                val access = database.libraryDao().accessState()
                if (access == null || access.phase != AccessPhase.READY) return@read TimelineReaderFailure.NOT_READY.left()
                TrashSnapshot(dao.initialized() == true, count(query),
                    access.imageGrant == MediaGrant.SELECTED || access.videoGrant == MediaGrant.SELECTED).right()
            }
        }
    override fun paging(query: String, direction: TimelineDirection, anchor: TrashPosition?) = flow {
        val initial = anchor?.let { preceding(query, direction, it) }
        val current = java.util.concurrent.atomic.AtomicReference<TrashPagingSource?>()
        val observer = object : androidx.room.InvalidationTracker.Observer("trash_item", "trash_state", "access_state", "volume_checkpoint") {
            override fun onInvalidated(tables: Set<String>) { current.get()?.invalidate() }
        }
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { database.invalidationTracker.addObserver(observer) }
        try {
            emitAll(Pager(PagingConfig(pageSize = 60, initialLoadSize = 60, enablePlaceholders = false, maxSize = 300),
                initialKey = initial) { TrashPagingSource(database, query, direction).also(current::set) }.flow)
        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable + kotlinx.coroutines.Dispatchers.IO) {
                database.invalidationTracker.removeObserver(observer)
                current.get()?.invalidate()
            }
        }
    }
    override suspend fun exact(key: MediaKey) = read {
        dao.exact(key.volumeName, key.kind, key.mediaStoreId)?.item().right()
    }
    override suspend fun ordinal(query: String, direction: TimelineDirection, anchor: TrashPosition) = read {
        preceding(query, direction, anchor).right()
    }
    override suspend fun window(query: String, direction: TimelineDirection, anchor: TrashPosition) = read {
        val snapshot = database.libraryDao().accessState()
        if (snapshot?.phase != AccessPhase.READY || dao.initialized() != true) return@read TimelineReaderFailure.NOT_READY.left()
        val current = dao.exact(anchor.key.volumeName, anchor.key.kind, anchor.key.mediaStoreId)
        val position = current?.let { TrashPosition(it.trashedAtMillis, anchor.key) } ?: anchor
        val before = preceding(query, direction, position)
        val total = count(query)
        val rows = dao.rows(SimpleSQLiteQuery("SELECT m.*" + filteredTrash(query) + trashOrder(direction) + " LIMIT 25 OFFSET ?",
            arrayOf(*trashArgs(query), (before - 12).coerceAtLeast(0))))
        if (database.libraryDao().accessState() != snapshot) return@read TimelineReaderFailure.STALE_GENERATION.left()
        val offset = (before - 12).coerceAtLeast(0)
        val visibleCurrent = rows.firstOrNull { it.volumeName == anchor.key.volumeName && it.kind == anchor.key.kind && it.mediaStoreId == anchor.key.mediaStoreId }
        ViewerWindow(rows.take((before-offset).coerceAtLeast(0)).map { it.item().media }, visibleCurrent?.item()?.media,
            rows.drop((before-offset).coerceAtLeast(0) + if (visibleCurrent != null) 1 else 0).take(12).map { it.item().media },
            before, total, snapshot.presentationRevision + (dao.revision() ?: 0L)).right()
    }
    private suspend fun count(query: String) = dao.count(SimpleSQLiteQuery("SELECT COUNT(*)" + filteredTrash(query), trashArgs(query)))
    private suspend fun preceding(query: String, direction: TimelineDirection, position: TrashPosition): Int {
        val date = position.trashedAtMillis
        val comparator = if (direction == TimelineDirection.NEWEST_FIRST) ">" else "<"
        val clause = if (date == null) "(m.trashedAtMillis IS NOT NULL OR (m.trashedAtMillis IS NULL AND (m.volumeName,m.kind,m.mediaStoreId)<(?,?,?)))"
            else "(m.trashedAtMillis IS NOT NULL AND (m.trashedAtMillis $comparator ? OR (m.trashedAtMillis = ? AND (m.volumeName,m.kind,m.mediaStoreId)<(?,?,?))))"
        val keyArgs: Array<Any> = arrayOf(position.key.volumeName, position.key.kind.name, position.key.mediaStoreId)
        val values = if (date == null) keyArgs else arrayOf<Any>(date, date, *keyArgs)
        return dao.count(SimpleSQLiteQuery("SELECT COUNT(*)" + filteredTrash(query) + " AND " + clause, arrayOf(*trashArgs(query), *values)))
    }
    private suspend fun <T> read(block: suspend () -> Either<TimelineReaderFailure,T>): Either<TimelineReaderFailure,T> =
        try { database.withTransaction { block() } } catch (failure: SQLiteException) { (failure.toTimelineReaderFailure() ?: throw failure).left() }
}
internal fun filteredTrash(query: String) = TRASH_FROM + if (query.isBlank()) "" else " AND m.${if (turkicSearch()) "displayNameTurkic" else "displayNameSearch"} LIKE ? ESCAPE '\\'"
internal fun trashArgs(query: String): Array<Any> = if (query.isBlank()) emptyArray() else arrayOf("%" + trashSearchName(query, turkicSearch()).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%")
internal fun trashOrder(direction: TimelineDirection) = " ORDER BY m.dateUnknown, m.trashedAtMillis " +
    (if (direction == TimelineDirection.NEWEST_FIRST) "DESC" else "ASC") + ",m.volumeName,m.kind,m.mediaStoreId"
internal fun TrashItemEntity.item(): TrashItem {
    val key = requireNotNull(MediaKey.create(volumeName, kind, mediaStoreId).getOrNull())
    return TrashItem(MediaTile(key,displayName,mimeType,width,height,durationMillis,timelineInstant,dateAdded,
        generationModified,size, readContext = MediaReadContext.TRASH, trashPosition = TrashPosition(trashedAtMillis,key)),
        trashedAtMillis,expiresAtSeconds)
}

private fun turkicSearch() = java.util.Locale.getDefault().language in setOf("tr", "az")
