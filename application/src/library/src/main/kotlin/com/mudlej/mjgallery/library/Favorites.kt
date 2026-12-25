package com.mudlej.mjgallery.library

import android.content.Context
import android.content.IntentSender
import android.database.sqlite.SQLiteException
import android.provider.MediaStore
import androidx.paging.Pager
import androidx.paging.PagingData
import androidx.room.InvalidationTracker
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.diagnostics.DiagnosticSink
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.db.AccessPhase
import com.mudlej.mjgallery.library.db.FavoritesDao
import com.mudlej.mjgallery.library.db.FavoritesSql
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.TimelinePresentationSnapshot
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withContext

interface Favorites {
    fun observeCount(): Flow<Int>
    fun observeNewest(limit: Int): Flow<List<MediaTile>>
    fun observeFavorite(key: MediaKey): Flow<Boolean>
    suspend fun favoritesAmong(keys: Collection<MediaKey>): Set<MediaKey>
    fun observeChanges(): Flow<Unit>
    fun paging(anchor: TimelinePosition? = null): Flow<PagingData<MediaTile>>
    suspend fun window(anchor: TimelinePosition): Either<TimelineReaderFailure, ViewerWindow>
    suspend fun exact(key: MediaKey): Either<TimelineReaderFailure, MediaTile?>
    suspend fun request(keys: Collection<MediaKey>, favorite: Boolean): Either<MutationFailure, IntentSender>
    suspend fun applied(keys: Collection<MediaKey>, favorite: Boolean)
}

@Singleton
class RoomFavorites internal constructor(
    private val database: LibraryDatabase,
    private val context: Context,
    private val diagnostics: DiagnosticSink,
    private val store: FavoriteStore,
) : Favorites {
    @Inject constructor(database: LibraryDatabase, @ApplicationContext context: Context, diagnostics: DiagnosticSink = IGNORED_DIAGNOSTICS) :
        this(database, context, diagnostics, mediaStoreFavorites(context.contentResolver))

    private val dao get() = database.favoritesDao()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun observeCount(): Flow<Int> = database.invalidationTracker.createFlow(*FAVORITE_TABLES)
        .mapLatest { read { rows -> rows?.count() } }
        .mapNotNull { it.shown() }
        .distinctUntilChanged()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun observeNewest(limit: Int): Flow<List<MediaTile>> {
        require(limit > 0)
        return database.invalidationTracker.createFlow(*FAVORITE_TABLES)
            .mapLatest { read { rows -> rows?.start(limit)?.map(SortedRow::media).orEmpty() } }
            .mapNotNull { it.shown() }
            .distinctUntilChanged()
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun observeFavorite(key: MediaKey): Flow<Boolean> = database.invalidationTracker.createFlow("media_item")
        .mapLatest { hiddenRead { dao.favorite(key.volumeName, key.kind, key.mediaStoreId) == true } }
        .mapNotNull { it.getOrNull() }
        .distinctUntilChanged()

    override fun observeChanges(): Flow<Unit> = database.invalidationTracker.createFlow(*FAVORITE_TABLES).map { }

    override suspend fun favoritesAmong(keys: Collection<MediaKey>): Set<MediaKey> = logged {
        val favorites = HashSet<MediaKey>()
        keys.forEachIdChunk { volume, kind, ids ->
            dao.favoriteIds(volume, kind, ids).forEach { favorites += persistedMediaKey(volume, kind, it) }
        }
        favorites
    }

    override fun paging(anchor: TimelinePosition?): Flow<PagingData<MediaTile>> = flow {
        val current = AtomicReference<FavoritesPagingSource?>()
        val observer = object : InvalidationTracker.Observer(FAVORITE_TABLES) {
            override fun onInvalidated(tables: Set<String>) { current.get()?.invalidate() }
        }
        withContext(Dispatchers.IO) { database.invalidationTracker.addObserver(observer) }
        try {
            emitAll(Pager(DEEP_TIMELINE_PAGING_CONFIG, initialKey = anchor) {
                FavoritesPagingSource(database).also(current::set)
            }.flow)
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                database.invalidationTracker.removeObserver(observer)
                current.get()?.invalidate()
            }
        }
    }

    override suspend fun window(anchor: TimelinePosition) = read(whenNotReady = TimelineReaderFailure.NOT_READY) { rows ->
        checkNotNull(rows).window(anchor)
    }

    override suspend fun exact(key: MediaKey) =
        read(whenNotReady = TimelineReaderFailure.NOT_READY) { rows -> checkNotNull(rows).exact(key)?.media }

    override suspend fun request(keys: Collection<MediaKey>, favorite: Boolean): Either<MutationFailure, IntentSender> {
        val distinct = keys.distinct()
        if (distinct.isEmpty()) return MutationFailure.EMPTY.left()
        if (distinct.size > FAVORITE_REQUEST_LIMIT) return MutationFailure.UNAVAILABLE.left()
        return try {
            withContext(Dispatchers.IO) {
                MediaStore.createFavoriteRequest(context.contentResolver, distinct.map { it.shareUri() }, favorite).intentSender
            }.right()
        } catch (_: SecurityException) {
            MutationFailure.UNAVAILABLE.left()
        } catch (_: IllegalArgumentException) {
            MutationFailure.SOURCE_CHANGED.left()
        }
    }

    override suspend fun applied(keys: Collection<MediaKey>, favorite: Boolean): Unit = logged {
        if (keys.isEmpty()) return@logged
        database.applyFavorites(store, keys, favorite)
    }

    private suspend fun <T> read(
        whenNotReady: TimelineReaderFailure? = null,
        block: suspend (FavoriteRows?) -> T,
    ): Either<TimelineReaderFailure, T> = readFavorites(database, whenNotReady, block)

    private fun <T> Either<TimelineReaderFailure, T>.shown(): T? = fold({ failure ->
        if (failure != TimelineReaderFailure.STALE_GENERATION) diagnostics.recordStorageFailure()
        null
    }, { it })

    private inline fun <T> logged(block: () -> T): T = try {
        block()
    } catch (failure: SQLiteException) {
        diagnostics.recordStorageFailure()
        throw failure
    }
}

internal suspend fun <T> readFavorites(
    database: LibraryDatabase,
    whenNotReady: TimelineReaderFailure? = null,
    block: suspend (FavoriteRows?) -> T,
): Either<TimelineReaderFailure, T> = try {
    val timeline = database.timelineDao()
    val snapshot: TimelinePresentationSnapshot? = timeline.presentationSnapshot()
    if (snapshot == null || snapshot.phase != AccessPhase.READY) {
        whenNotReady?.left() ?: block(null).right()
    } else {
        val value = block(FavoriteRows(database.favoritesDao(), snapshot.presentationRevision))
        if (timeline.presentationSnapshot() != snapshot) TimelineReaderFailure.STALE_GENERATION.left() else value.right()
    }
} catch (failure: SQLiteException) {
    (failure.toTimelineReaderFailure() ?: throw failure).left()
}

internal class FavoriteRows(private val dao: FavoritesDao, private val revision: Long) {
    private val sql = FavoritesSql(revision)

    suspend fun count(): Int = dao.count(sql.count())
    suspend fun ordinal(position: TimelinePosition): Int = dao.count(sql.countBefore(position))
    suspend fun start(limit: Int) = dao.rows(sql.start(limit)).map { it.sorted() }
    suspend fun after(position: TimelinePosition, limit: Int) = dao.rows(sql.after(position, limit)).map { it.sorted() }
    suspend fun atOrAfter(position: TimelinePosition, limit: Int) = dao.rows(sql.atOrAfter(position, limit)).map { it.sorted() }
    suspend fun before(position: TimelinePosition, limit: Int) = dao.rows(sql.before(position, limit)).map { it.sorted() }
    suspend fun exact(key: MediaKey): SortedRow? = dao.row(sql.exact(key))?.sorted()
    suspend fun visible(key: MediaKey): SortedRow? = dao.row(sql.visible(key))?.sorted()
    suspend fun exactIds(volumeName: String, kind: MediaKind, ids: List<Long>): List<SortedRow> =
        dao.rows(sql.exactIds(volumeName, kind, ids)).map { it.sorted() }

    suspend fun window(anchor: TimelinePosition): ViewerWindow {
        val row = exact(anchor.key)
        val left = if (row == null) visible(anchor.key) else null
        val position = (row ?: left)?.position ?: anchor
        return ViewerWindow(
            before = before(position, FAVORITE_VIEWER_SIDE).asReversed().map(SortedRow::media),
            current = row?.media,
            after = after(position, FAVORITE_VIEWER_SIDE).map(SortedRow::media),
            ordinal = ordinal(position),
            count = count(),
            revision = revision,
            left = left?.media,
        )
    }
}

internal val FAVORITE_TABLES = arrayOf("media_item", "hidden_item", "hidden_album", "access_state", "volume_checkpoint")
const val FAVORITE_REQUEST_LIMIT = 2_000
private const val FAVORITE_VIEWER_SIDE = 12
