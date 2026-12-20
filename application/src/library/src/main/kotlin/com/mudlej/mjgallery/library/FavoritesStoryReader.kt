package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteException
import androidx.sqlite.db.SimpleSQLiteQuery
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.db.AccessPhase
import com.mudlej.mjgallery.library.db.FavoritesSql
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.TimelineSql
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.mapLatest

interface FavoritesStoryReader {
    fun observeStory(
        anchor: TimelinePosition?,
        members: MemoryStoryMembers? = null,
    ): Flow<Either<TimelineReaderFailure, MemoryStoryWindow>>

    suspend fun first(): Either<TimelineReaderFailure, MediaTile?>
}

@Singleton
@OptIn(ExperimentalCoroutinesApi::class)
class RoomFavoritesStoryReader @Inject constructor(private val database: LibraryDatabase) : FavoritesStoryReader {
    override fun observeStory(anchor: TimelinePosition?, members: MemoryStoryMembers?) = flow {
        var fixed = members
        emitAll(database.invalidationTracker.createFlow(*FAVORITE_TABLES).mapLatest {
            fenced { revision -> story(anchor, fixed, revision) }.also { read -> read.getOrNull()?.let { fixed = it.members } }
        })
    }.distinctUntilChanged()

    override suspend fun first() = fenced { revision ->
        database.favoritesDao().rows(query("${FavoritesSql.SELECT_RANGE} ${TimelineSql.OLDEST_ORDER} LIMIT 1", revision))
            .firstOrNull()?.media()
    }

    private suspend fun story(anchor: TimelinePosition?, fixed: MemoryStoryMembers?, revision: Long): MemoryStoryWindow {
        val favorites = database.memoryDao().keys(query("SELECT m.volumeName, m.kind, m.mediaStoreId ${FavoritesSql.RANGE} ${TimelineSql.OLDEST_ORDER}", revision))
            .map { persistedMediaKey(it.volumeName, it.kind, it.mediaStoreId) }
        val members = fixed ?: MemoryStoryMembers(favorites)
        val keys = members.keys
        val present = keys.filterTo(HashSet(), favorites.toHashSet()::contains)
        val rows = FavoriteRows(database.favoritesDao(), revision)
        suspend fun tiles(list: List<MediaKey>) = list.mapNotNull { rows.exact(it)?.media }
        val at = if (anchor == null) keys.indexOfFirst(present::contains)
            else keys.indexOf(anchor.key).takeIf { it >= 0 } ?: keys.indexOfFirst(present::contains)
        if (at < 0) return MemoryStoryWindow(emptyList(), null, emptyList(), 0, present.size, revision, members)
        val earlier = keys.subList(0, at).filter(present::contains)
        val before = tiles(earlier.takeLast(FAVORITE_STORY_SIDE))
        val current = keys[at].takeIf(present::contains)?.let { tiles(listOf(it)).firstOrNull() }
        val after = tiles(keys.subList(at + 1, keys.size).asSequence().filter(present::contains).take(FAVORITE_STORY_SIDE).toList())
        return MemoryStoryWindow(before, current, after, earlier.size, present.size, revision, members)
    }

    private fun query(sql: String, revision: Long) = SimpleSQLiteQuery(sql, arrayOf<Any>(revision))

    private suspend fun <T> fenced(read: suspend (revision: Long) -> T): Either<TimelineReaderFailure, T> = try {
        val timeline = database.timelineDao()
        val snapshot = timeline.presentationSnapshot()
        if (snapshot == null || snapshot.phase != AccessPhase.READY) {
            TimelineReaderFailure.NOT_READY.left()
        } else {
            val result = read(snapshot.presentationRevision)
            if (timeline.presentationSnapshot() != snapshot) TimelineReaderFailure.STALE_GENERATION.left() else result.right()
        }
    } catch (failure: SQLiteException) {
        (failure.toTimelineReaderFailure() ?: throw failure).left()
    }
}

private const val FAVORITE_STORY_SIDE = 12
