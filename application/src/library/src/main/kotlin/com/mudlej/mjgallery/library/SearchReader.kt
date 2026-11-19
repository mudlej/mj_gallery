package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteException
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.room.InvalidationTracker
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.searchFold
import com.mudlej.mjgallery.library.db.AccessPhase
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.SearchDao
import com.mudlej.mjgallery.library.db.SearchFolderRow
import com.mudlej.mjgallery.library.db.SearchSql
import com.mudlej.mjgallery.library.db.TimelinePresentationSnapshot
import com.mudlej.mjgallery.library.db.currentFolderSortKeyVersion
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.withContext

data class SearchMediaSnapshot(val count: Int, val revision: Long, val limitedAccess: Boolean)
data class SearchFolder(val id: FolderId, val displayName: String, val itemCount: Int, val cover: MediaTile)
data class SearchCollections(val albums: List<AlbumSummary>, val folders: List<SearchFolder>, val revision: Long)

interface SearchReader {
    fun observe(query: String): Flow<Either<TimelineReaderFailure, SearchMediaSnapshot>>
    fun paging(query: String, anchor: TimelinePosition? = null): Flow<PagingData<MediaTile>>
    suspend fun window(query: String, anchor: TimelinePosition): Either<TimelineReaderFailure, ViewerWindow>
    suspend fun exact(query: String, key: MediaKey): Either<TimelineReaderFailure, MediaTile?>
    fun collections(): Flow<Either<TimelineReaderFailure, SearchCollections>>
}

@Singleton
class RoomSearchReader @Inject constructor(private val database: LibraryDatabase) : SearchReader {
    private val dao get() = database.searchDao()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun observe(query: String) = database.invalidationTracker.createFlow(*SEARCH_MEDIA_TABLES).mapLatest {
        read(query) { snapshot, rows ->
            SearchMediaSnapshot(rows?.count() ?: 0, snapshot.presentationRevision,
                snapshot.imageGrant == MediaGrant.SELECTED || snapshot.videoGrant == MediaGrant.SELECTED)
        }
    }

    override fun paging(query: String, anchor: TimelinePosition?) = flow {
        val current = AtomicReference<SearchPagingSource?>()
        val observer = object : InvalidationTracker.Observer(SEARCH_MEDIA_TABLES) {
            override fun onInvalidated(tables: Set<String>) { current.get()?.invalidate() }
        }
        withContext(Dispatchers.IO) { database.invalidationTracker.addObserver(observer) }
        try {
            emitAll(Pager(PagingConfig(pageSize = SEARCH_PAGE_SIZE, initialLoadSize = SEARCH_PAGE_SIZE, enablePlaceholders = false,
                maxSize = 300), initialKey = anchor) { SearchPagingSource(database, query).also(current::set) }.flow)
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                database.invalidationTracker.removeObserver(observer)
                current.get()?.invalidate()
            }
        }
    }

    override suspend fun window(query: String, anchor: TimelinePosition) = read(query) { snapshot, rows ->
        rows?.window(anchor) ?: ViewerWindow(emptyList(), null, emptyList(), 0, 0, snapshot.presentationRevision)
    }

    override suspend fun exact(query: String, key: MediaKey) = read(query) { _, rows -> rows?.exact(key)?.media }

    internal suspend fun selected(query: String, keys: Set<MediaKey>) = read(query) { _, rows -> rows?.keys(keys).orEmpty() }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun collections() = database.invalidationTracker.createFlow(*SEARCH_MEDIA_TABLES).mapLatest { readCollections() }

    private suspend fun readCollections(): Either<TimelineReaderFailure, SearchCollections> = try {
        val albums = database.albumDao()
        val snapshot = albums.presentationSnapshot()
        if (snapshot == null || snapshot.phase != AccessPhase.READY || !snapshot.albumMetadataReady ||
            database.folderDao().collectionSortKeyVersion() != currentFolderSortKeyVersion()) {
            TimelineReaderFailure.NOT_READY.left()
        } else {
            val revision = snapshot.presentationRevision
            val shown = dao.albums(revision).map { it.toCatalogItem(0, revision).summary }
            val folders = dao.folders(revision).map(SearchFolderRow::folder)
            if (!albums.presentationSnapshot().matchesAlbum(snapshot)) TimelineReaderFailure.STALE_GENERATION.left()
            else SearchCollections(shown, folders, revision).right()
        }
    } catch (failure: SQLiteException) {
        (failure.toTimelineReaderFailure() ?: throw failure).left()
    }

    private suspend fun <T> read(
        query: String,
        block: suspend (TimelinePresentationSnapshot, SearchRows?) -> T,
    ): Either<TimelineReaderFailure, T> = try {
        val timeline = database.timelineDao()
        val snapshot = timeline.presentationSnapshot()
        if (snapshot == null || snapshot.phase != AccessPhase.READY) {
            TimelineReaderFailure.NOT_READY.left()
        } else {
            val rows = searchFold(query.trim()).takeIf { it.isNotEmpty() }?.let { SearchRows(dao, snapshot.presentationRevision, it) }
            val value = block(snapshot, rows)
            if (timeline.presentationSnapshot() != snapshot) TimelineReaderFailure.STALE_GENERATION.left() else value.right()
        }
    } catch (failure: SQLiteException) {
        (failure.toTimelineReaderFailure() ?: throw failure).left()
    }
}

internal class SearchRows(private val dao: SearchDao, private val revision: Long, folded: String) {
    private val sql = SearchSql(revision, folded)

    suspend fun count(): Int = dao.count(sql.count())
    suspend fun ordinal(position: TimelinePosition): Int = dao.count(sql.countBefore(position))
    suspend fun start(limit: Int) = dao.rows(sql.start(limit)).map { it.sorted() }
    suspend fun after(position: TimelinePosition, limit: Int) = dao.rows(sql.after(position, limit)).map { it.sorted() }
    suspend fun atOrAfter(position: TimelinePosition, limit: Int) = dao.rows(sql.atOrAfter(position, limit)).map { it.sorted() }
    suspend fun before(position: TimelinePosition, limit: Int) = dao.rows(sql.before(position, limit)).map { it.sorted() }
    suspend fun exact(key: MediaKey): SortedRow? = dao.row(sql.exact(key))?.sorted()

    suspend fun keys(keys: Set<MediaKey>): List<MediaTile> = keys.groupBy { it.volumeName to it.kind }.flatMap { (group, members) ->
        members.chunked(SEARCH_SELECTION_CHUNK).flatMap { chunk ->
            dao.rows(sql.keys(group.first, group.second, chunk.map { it.mediaStoreId })).map { it.media() }
        }
    }

    suspend fun window(anchor: TimelinePosition): ViewerWindow {
        val row = exact(anchor.key)
        val position = row?.position ?: anchor
        return ViewerWindow(
            before = before(position, VIEWER_SIDE).asReversed().map(SortedRow::media),
            current = row?.media,
            after = after(position, VIEWER_SIDE).map(SortedRow::media),
            ordinal = ordinal(position),
            count = count(),
            revision = revision,
        )
    }
}

private fun SearchFolderRow.folder() = SearchFolder(FolderId(volumeName, relativePath), displayName, itemCount, MediaTile(
    key = persistedMediaKey(volumeName, coverKind, coverMediaStoreId),
    displayName = coverDisplayName,
    mimeType = coverMimeType,
    width = coverWidth,
    height = coverHeight,
    durationMillis = coverDurationMillis,
    timelineInstant = coverTimelineInstant,
    dateAdded = coverDateAdded,
    generationModified = coverGenerationModified,
    size = coverSize,
))

internal val SEARCH_MEDIA_TABLES = arrayOf("media_item", "hidden_item", "hidden_album", "access_state", "volume_checkpoint")
internal const val SEARCH_PAGE_SIZE = 60
private const val SEARCH_SELECTION_CHUNK = 900
private const val VIEWER_SIDE = 12
