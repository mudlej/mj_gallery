package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteException
import androidx.paging.PagingSource
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.library.db.AccessPhase
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.MediaScope
import com.mudlej.mjgallery.library.db.TimelinePresentationSnapshot
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

@Singleton
class OrderedTimelineReader @Inject internal constructor(
    private val database: LibraryDatabase,
    @LibraryIo private val ioDispatcher: CoroutineDispatcher,
) : TimelineReader, TimelineWarmupReader {
    override suspend fun open(query: TimelineQuery, target: TimelineTarget): Either<TimelineReaderFailure, TimelineGeneration> =
        withContext(ioDispatcher) { read {
            val snapshot = readySnapshot()
            val content = rows(query, snapshot.presentationRevision)
            val count = snapshot.itemCount
            val readerSnapshot = TimelineReaderSnapshot(query, snapshot.presentationRevision, count)
            if (target is TimelineTarget.Ordinal && target.snapshot != readerSnapshot) throw ReadFailure(TimelineReaderFailure.STALE_GENERATION)
            val resolved = if (count == 0) null else resolve(query, snapshot, content, count, target)
            val key = resolved?.let { AlbumPageKey(it.first.position, it.second, snapshot.presentationRevision) }
            val source = { initial: List<com.mudlej.mjgallery.domain.media.TimelinePageItem> ->
                AlbumContentPagingSource(database.albumDao(), content, query.field, query.timeZoneId, snapshot, count, initial,
                    albumMetadata = false)
            }
            val initialItems = when (val page = source(emptyList()).load(PagingSource.LoadParams.Refresh(key, DEEP_TIMELINE_PAGE_SIZE, false))) {
                is PagingSource.LoadResult.Page -> page.data
                is PagingSource.LoadResult.Error -> throw page.throwable
                is PagingSource.LoadResult.Invalid -> throw ReadFailure(TimelineReaderFailure.STALE_GENERATION)
            }
            ensureCurrent(snapshot)
            TimelineGeneration(
                snapshot = readerSnapshot,
                resolvedTarget = resolved?.let { TimelineResolvedTarget(it.first.position, it.second, readerSnapshot) },
                pages = albumPagingFlow(database, ioDispatcher, key) { source(initialItems) },
                initialItems = initialItems,
            )
        } }

    override suspend fun prepareNavigation(query: TimelineQuery): Either<TimelineReaderFailure, TimelineDayIndex> =
        withContext(ioDispatcher) { read { days(query, readySnapshot()) } }

    override fun counters() = TimelineReaderCounters(0, 0, 0, 0, 0, 0, 0, 0, 0)

    override suspend fun neighbors(query: TimelineQuery, revision: Long, anchor: TimelinePosition, side: PreviewNeighborSide,
        limit: Int): Either<TimelineReaderFailure, List<MediaTile>> = withContext(ioDispatcher) { read {
        require(limit in 1..PREVIEW_NEIGHBOR_READ_LIMIT)
        val snapshot = readySnapshot()
        if (snapshot.presentationRevision != revision) throw ReadFailure(TimelineReaderFailure.STALE_GENERATION)
        val content = rows(query, revision)
        val rows = if (side == PreviewNeighborSide.NEXT) content.after(anchor, limit) else content.before(anchor, limit)
        ensureCurrent(snapshot)
        rows.map(SortedRow::media)
    } }

    private suspend fun resolve(query: TimelineQuery, snapshot: TimelinePresentationSnapshot, content: OrderedMediaRows,
        count: Int, target: TimelineTarget): Pair<SortedRow, Int> {
        val last = count - 1
        val ordinal = when (target) {
            TimelineTarget.Start -> 0
            TimelineTarget.End -> last
            is TimelineTarget.Ordinal -> target.value.coerceIn(0, last)
            is TimelineTarget.Fraction -> (target.value * last).toInt().coerceIn(0, last)
            is TimelineTarget.Date -> days(query, snapshot).displayOrdinal(target.epochDay, query.direction)
            is TimelineTarget.Media -> null
        }
        if (ordinal != null) {
            val row = (if (ordinal == 0) content.start(1).firstOrNull() else content.atOrdinal(ordinal))
                ?: throw ReadFailure(TimelineReaderFailure.STALE_GENERATION)
            return row to ordinal
        }
        val position = (target as TimelineTarget.Media).fallbackPosition
        val row = content.exact(target.key) ?: content.after(position, 1).firstOrNull()
            ?: content.before(position, 1).firstOrNull() ?: content.start(1).firstOrNull()
            ?: throw ReadFailure(TimelineReaderFailure.STALE_GENERATION)
        val found = content.ordinal(row.position)
        if (found !in 0 until count) throw ReadFailure(TimelineReaderFailure.STALE_GENERATION)
        return row to found
    }

    private suspend fun days(query: TimelineQuery, snapshot: TimelinePresentationSnapshot): TimelineDayIndex {
        checkField(query)
        val key = DaysKey(query.timeZoneId, snapshot.presentationRevision, snapshot.accessEpoch)
        synchronized(this) { cached?.takeIf { it.first == key }?.second }?.let { return it }
        val builder = TimelineDayIndex.Builder(snapshot.presentationRevision, query.timeZoneId)
        appendSectionDays(rows(query.copy(direction = TimelineDirection.OLDEST_FIRST), snapshot.presentationRevision),
            query.field, ZoneId.of(query.timeZoneId), builder)
        ensureCurrent(snapshot)
        val index = builder.build()
        if (index.itemCount != snapshot.itemCount) throw ReadFailure(TimelineReaderFailure.STALE_GENERATION)
        return index.also { synchronized(this) { cached = key to it } }
    }

    private fun rows(query: TimelineQuery, revision: Long): OrderedMediaRows {
        checkField(query)
        return OrderedMediaRows(database.orderedMediaDao(), MediaScope.TIMELINE, query.field, query.direction, revision)
    }

    private fun checkField(query: TimelineQuery) {
        if (query.field != MediaSortField.DATE_ADDED) throw ReadFailure(TimelineReaderFailure.UNSUPPORTED_DATE_ORDER)
    }

    private suspend fun readySnapshot(): TimelinePresentationSnapshot =
        database.timelineDao().presentationSnapshot()?.takeIf { it.phase == AccessPhase.READY }
            ?: throw ReadFailure(TimelineReaderFailure.NOT_READY)

    private suspend fun ensureCurrent(snapshot: TimelinePresentationSnapshot) {
        if (!database.timelineDao().presentationSnapshot().matches(snapshot)) throw ReadFailure(TimelineReaderFailure.STALE_GENERATION)
    }

    private suspend fun <T> read(block: suspend () -> T): Either<TimelineReaderFailure, T> = try {
        block().right()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: ReadFailure) {
        failure.failure.left()
    } catch (failure: SQLiteException) {
        (failure.toTimelineReaderFailure() ?: throw failure).left()
    }

    private data class DaysKey(val zone: String, val revision: Long, val accessEpoch: Long)

    private var cached: Pair<DaysKey, TimelineDayIndex>? = null

    private class ReadFailure(val failure: TimelineReaderFailure) : RuntimeException(null, null, false, false)
}

@Singleton
class SortRoutingTimelineReader @Inject internal constructor(
    private val byDateTaken: RoomTimelineReader,
    private val byDateAdded: OrderedTimelineReader,
) : TimelineReader, TimelineWarmupReader {
    override suspend fun open(query: TimelineQuery, target: TimelineTarget) =
        if (query.field == MediaSortField.DATE_TAKEN) byDateTaken.open(query, target) else byDateAdded.open(query, target)

    override suspend fun prepareNavigation(query: TimelineQuery) =
        if (query.field == MediaSortField.DATE_TAKEN) byDateTaken.prepareNavigation(query) else byDateAdded.prepareNavigation(query)

    override fun counters() = byDateTaken.counters()

    override suspend fun neighbors(query: TimelineQuery, revision: Long, anchor: TimelinePosition, side: PreviewNeighborSide,
        limit: Int) = if (query.field == MediaSortField.DATE_TAKEN) byDateTaken.neighbors(query, revision, anchor, side, limit)
        else byDateAdded.neighbors(query, revision, anchor, side, limit)
}
