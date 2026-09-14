package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteException
import androidx.paging.InvalidatingPagingSourceFactory
import androidx.paging.Pager
import androidx.paging.PagingData
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.room.InvalidationTracker
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.TimelineDao
import com.mudlej.mjgallery.library.db.TimelinePageRow
import com.mudlej.mjgallery.library.db.TimelinePresentationSnapshot
import com.mudlej.mjgallery.library.db.TimelineSeekAnchorEntity
import com.mudlej.mjgallery.library.db.descendingTimelineComponent
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun timelinePagingFlow(
    database: LibraryDatabase,
    ioDispatcher: CoroutineDispatcher,
    initialKey: TimelinePageKey?,
    counters: MutableTimelineReaderCounters = MutableTimelineReaderCounters(),
    pagingSourceFactory: () -> TimelinePagingSource,
): Flow<PagingData<TimelinePageItem>> = flow {
    coroutineScope {
        val sources = InvalidatingPagingSourceFactory(pagingSourceFactory)
        val changes = Channel<Unit>(Channel.CONFLATED)
        val tracker = database.invalidationTracker
        val observer = object : InvalidationTracker.Observer("access_state") {
            override fun onInvalidated(tables: Set<String>) {
                changes.trySend(Unit)
            }
        }
        val invalidations = launch(ioDispatcher) {
            for (change in changes) sources.invalidate()
        }
        var observerRegistered = false
        try {
            withContext(ioDispatcher) {
                tracker.addObserver(observer)
                observerRegistered = true
                counters.observerOpened()
            }
            emitAll(Pager(DEEP_TIMELINE_PAGING_CONFIG, initialKey, sources).flow)
        } finally {
            withContext(NonCancellable + ioDispatcher) {
                try {
                    tracker.removeObserver(observer)
                } finally {
                    if (observerRegistered) counters.observerClosed()
                    invalidations.cancelAndJoin()
                    sources.invalidate()
                    changes.close()
                }
            }
        }
    }
}

internal data class TimelinePageKey(
    val position: TimelinePosition,
    val globalOrdinal: Int,
    val presentationRevision: Long,
) {
    init {
        require(globalOrdinal >= 0)
        require(presentationRevision >= 0L)
    }
}

internal enum class TimelineLoadBoundary { AFTER_INITIAL_FENCE, AFTER_ROWS }

internal fun interface TimelineLoadObserver {
    suspend fun reached(boundary: TimelineLoadBoundary)
}

internal class TimelinePagingSource(
    private val dao: TimelineDao,
    private val query: TimelineQuery,
    private val generation: TimelinePresentationSnapshot,
    private val counters: MutableTimelineReaderCounters,
    private val loadObserver: TimelineLoadObserver = TimelineLoadObserver {},
    private val initialKey: TimelinePageKey? = null,
    private val initialPage: LoadResult.Page<TimelinePageKey, TimelinePageItem>? = null,
) : PagingSource<TimelinePageKey, TimelinePageItem>() {
    private val zoneId = query.zoneId()

    override fun getRefreshKey(
        state: PagingState<TimelinePageKey, TimelinePageItem>,
    ): TimelinePageKey? = state.anchorPosition
        ?.let(state::closestItemToPosition)
        ?.toPageKey()

    override suspend fun load(
        params: LoadParams<TimelinePageKey>,
    ): LoadResult<TimelinePageKey, TimelinePageItem> {
        counters.pageLoads.incrementAndGet()
        counters.loadStarted()
        var activeRows = 0
        return try {
            currentCoroutineContext().ensureActive()
            if (!dao.presentationSnapshot().matches(generation)) return invalid()
            loadObserver.reached(TimelineLoadBoundary.AFTER_INITIAL_FENCE)
            currentCoroutineContext().ensureActive()

            val loadSize = params.loadSize.coerceAtMost(DEEP_TIMELINE_PAGE_SIZE)
            val seed = initialPage.takeIf {
                params is LoadParams.Refresh && params.key == initialKey && loadSize == DEEP_TIMELINE_PAGE_SIZE
            }
            activeRows = if (seed != null) 0 else loadSize + if (params.key == null) 0 else 1
            counters.rowsStarted(activeRows)
            val page = seed ?: when (params) {
                is LoadParams.Refresh -> loadRefresh(params.key, loadSize)
                is LoadParams.Append -> loadAppend(params.key, loadSize)
                is LoadParams.Prepend -> loadPrepend(params.key, loadSize)
            } ?: return invalid()
            loadObserver.reached(TimelineLoadBoundary.AFTER_ROWS)
            currentCoroutineContext().ensureActive()
            if (!dao.presentationSnapshot().matches(generation)) return invalid()
            if (seed == null) counters.pageRowsRead.addAndGet(page.data.size.toLong())
            page
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: SQLiteException) {
            if (failure.toTimelineReaderFailure() == null) throw failure
            counters.sqlitePageErrors.incrementAndGet()
            LoadResult.Error(failure)
        } finally {
            if (activeRows > 0) counters.rowsFinished(activeRows)
            counters.loadFinished()
        }
    }

    private suspend fun loadRefresh(
        key: TimelinePageKey?,
        loadSize: Int,
    ): LoadResult.Page<TimelinePageKey, TimelinePageItem>? {
        if (generation.itemCount == 0) return emptyPage()
        if (key == null) {
            val expected = minOf(loadSize, generation.itemCount)
            val rows = query.startRows(dao, generation.presentationRevision, expected)
            if (rows.size != expected) return null
            return rows.toPage(startOrdinal = 0, previousPosition = null)
        }
        if (!key.belongsTo(generation)) return null

        var beforeCount = minOf(key.globalOrdinal, loadSize / 2)
        var afterCount = minOf(generation.itemCount - key.globalOrdinal, loadSize - beforeCount)
        beforeCount = minOf(key.globalOrdinal, loadSize - afterCount)
        afterCount = minOf(generation.itemCount - key.globalOrdinal, loadSize - beforeCount)

        val needsContext = key.globalOrdinal > beforeCount
        val beforeRows = query.rowsBefore(
            dao = dao,
            revision = generation.presentationRevision,
            position = key.position,
            limit = beforeCount + if (needsContext) 1 else 0,
        )
        val afterRows = query.rowsAtOrAfter(
            dao = dao,
            revision = generation.presentationRevision,
            position = key.position,
            limit = afterCount,
        )
        val expectedBeforeRows = beforeCount + if (needsContext) 1 else 0
        if (
            beforeRows.size != expectedBeforeRows ||
            afterRows.size != afterCount ||
            afterRows.firstOrNull()?.position() != key.position
        ) {
            return null
        }
        val previousPosition = beforeRows.getOrNull(beforeCount)?.position()
        val rows = beforeRows.take(beforeCount).asReversed() + afterRows
        return rows.toPage(
            startOrdinal = key.globalOrdinal - beforeCount,
            previousPosition = previousPosition,
        )
    }

    private suspend fun loadAppend(
        key: TimelinePageKey,
        loadSize: Int,
    ): LoadResult.Page<TimelinePageKey, TimelinePageItem>? {
        if (!key.belongsTo(generation)) return null
        val expected = minOf(loadSize, generation.itemCount - key.globalOrdinal - 1)
        if (expected == 0) return emptyPage()
        val rows = query.rowsAfter(
            dao,
            generation.presentationRevision,
            key.position,
            expected,
        )
        if (rows.size != expected) return null
        return rows.toPage(key.globalOrdinal + 1, key.position)
    }

    private suspend fun loadPrepend(
        key: TimelinePageKey,
        loadSize: Int,
    ): LoadResult.Page<TimelinePageKey, TimelinePageItem>? {
        if (!key.belongsTo(generation)) return null
        val expected = minOf(loadSize, key.globalOrdinal)
        if (expected == 0) return emptyPage()
        val needsContext = key.globalOrdinal > expected
        val rowsNearestFirst = query.rowsBefore(
            dao,
            generation.presentationRevision,
            key.position,
            expected + if (needsContext) 1 else 0,
        )
        val expectedRows = expected + if (needsContext) 1 else 0
        if (rowsNearestFirst.size != expectedRows) return null
        val previousPosition = rowsNearestFirst.getOrNull(expected)?.position()
        return rowsNearestFirst.take(expected).asReversed().toPage(
            startOrdinal = key.globalOrdinal - expected,
            previousPosition = previousPosition,
        )
    }

    private fun List<TimelinePageRow>.toPage(
        startOrdinal: Int,
        previousPosition: TimelinePosition?,
    ): LoadResult.Page<TimelinePageKey, TimelinePageItem> {
        var previousEpochDay = previousPosition?.epochDay(zoneId)
        val values = mapIndexed { index, row ->
            val position = row.position()
            val epochDay = position.epochDay(zoneId)
            TimelinePageItem(
                media = row.media(),
                position = position,
                globalOrdinal = startOrdinal + index,
                presentationRevision = generation.presentationRevision,
                epochDay = epochDay,
                startsEpochDay = previousEpochDay != epochDay,
            ).also { previousEpochDay = epochDay }
        }
        val first = values.firstOrNull()
        val last = values.lastOrNull()
        return LoadResult.Page(
            data = values,
            prevKey = first?.takeIf { it.globalOrdinal > 0 }?.toPageKey(),
            nextKey = last
                ?.takeIf { it.globalOrdinal < generation.itemCount - 1 }
                ?.toPageKey(),
            itemsBefore = first?.globalOrdinal ?: 0,
            itemsAfter = last
                ?.let { generation.itemCount - it.globalOrdinal - 1 }
                ?: generation.itemCount,
        )
    }

    private fun emptyPage() = LoadResult.Page<TimelinePageKey, TimelinePageItem>(
        data = emptyList(),
        prevKey = null,
        nextKey = null,
        itemsBefore = 0,
        itemsAfter = 0,
    )

    private fun invalid(): LoadResult.Invalid<TimelinePageKey, TimelinePageItem> {
        counters.invalidPageLoads.incrementAndGet()
        return LoadResult.Invalid()
    }
}

private fun TimelinePageKey.belongsTo(generation: TimelinePresentationSnapshot): Boolean =
    presentationRevision == generation.presentationRevision &&
        globalOrdinal in 0 until generation.itemCount

private fun TimelinePageItem.toPageKey() = TimelinePageKey(
    position = position,
    globalOrdinal = globalOrdinal,
    presentationRevision = presentationRevision,
)

internal fun TimelinePageRow.toPageKey(ordinal: Int, revision: Long) = TimelinePageKey(
    position = position(),
    globalOrdinal = ordinal,
    presentationRevision = revision,
)

internal fun TimelinePageRow.position(): TimelinePosition = TimelinePosition(
    timelineInstant = timelineInstant,
    dateAdded = dateAdded,
    key = persistedMediaKey(volumeName, kind, mediaStoreId),
)

internal fun TimelinePageRow.media(): MediaTile = MediaTile(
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
)

internal fun persistedMediaKey(
    volumeName: String,
    kind: com.mudlej.mjgallery.domain.media.MediaKind,
    mediaStoreId: Long,
): MediaKey = MediaKey.create(volumeName, kind, mediaStoreId).getOrNull()
    ?: error("Invalid MediaKey persisted in the library projection")

private fun TimelinePosition.epochDay(zoneId: ZoneId): Long =
    Instant.ofEpochMilli(timelineInstant).atZone(zoneId).toLocalDate().toEpochDay()

internal suspend fun TimelineQuery.startRows(
    dao: TimelineDao,
    revision: Long,
    limit: Int,
): List<TimelinePageRow> = when (direction) {
    TimelineDirection.NEWEST_FIRST -> dao.newestRows(revision, limit)
    TimelineDirection.OLDEST_FIRST -> dao.oldestRows(revision, limit)
}

internal suspend fun TimelineQuery.endRows(
    dao: TimelineDao,
    revision: Long,
    limit: Int,
): List<TimelinePageRow> = when (direction) {
    TimelineDirection.NEWEST_FIRST -> dao.oldestRows(revision, limit)
    TimelineDirection.OLDEST_FIRST -> dao.newestRows(revision, limit)
}

internal suspend fun TimelineQuery.rowsAfter(
    dao: TimelineDao,
    revision: Long,
    position: TimelinePosition,
    limit: Int,
): List<TimelinePageRow> = when (direction) {
    TimelineDirection.NEWEST_FIRST -> dao.newestRowsAfter(
        revision,
        descendingTimelineComponent(position.timelineInstant),
        descendingTimelineComponent(position.dateAdded),
        position.key.volumeName,
        position.key.kind,
        descendingTimelineComponent(position.key.mediaStoreId),
        limit,
    )
    TimelineDirection.OLDEST_FIRST -> dao.newestRowsBefore(
        revision,
        descendingTimelineComponent(position.timelineInstant),
        descendingTimelineComponent(position.dateAdded),
        position.key.volumeName,
        position.key.kind,
        descendingTimelineComponent(position.key.mediaStoreId),
        limit,
    )
}

internal suspend fun TimelineQuery.rowsBefore(
    dao: TimelineDao,
    revision: Long,
    position: TimelinePosition,
    limit: Int,
): List<TimelinePageRow> = when (direction) {
    TimelineDirection.NEWEST_FIRST -> dao.newestRowsBefore(
        revision,
        descendingTimelineComponent(position.timelineInstant),
        descendingTimelineComponent(position.dateAdded),
        position.key.volumeName,
        position.key.kind,
        descendingTimelineComponent(position.key.mediaStoreId),
        limit,
    )
    TimelineDirection.OLDEST_FIRST -> dao.newestRowsAfter(
        revision,
        descendingTimelineComponent(position.timelineInstant),
        descendingTimelineComponent(position.dateAdded),
        position.key.volumeName,
        position.key.kind,
        descendingTimelineComponent(position.key.mediaStoreId),
        limit,
    )
}

internal suspend fun TimelineQuery.rowsAtOrAfter(
    dao: TimelineDao,
    revision: Long,
    position: TimelinePosition,
    limit: Int,
): List<TimelinePageRow> = when (direction) {
    TimelineDirection.NEWEST_FIRST -> dao.newestRowsAtOrAfter(
        revision,
        descendingTimelineComponent(position.timelineInstant),
        descendingTimelineComponent(position.dateAdded),
        position.key.volumeName,
        position.key.kind,
        descendingTimelineComponent(position.key.mediaStoreId),
        limit,
    )
    TimelineDirection.OLDEST_FIRST -> dao.oldestRowsAtOrAfter(
        revision,
        descendingTimelineComponent(position.timelineInstant),
        descendingTimelineComponent(position.dateAdded),
        position.key.volumeName,
        position.key.kind,
        descendingTimelineComponent(position.key.mediaStoreId),
        limit,
    )
}

internal fun TimelinePageRow.toSeekAnchor(
    ordinal: Int,
    revision: Long,
    accessEpoch: Long,
) = TimelineSeekAnchorEntity(
    ordinal = ordinal,
    presentationRevision = revision,
    accessEpoch = accessEpoch,
    timelineInstant = timelineInstant,
    dateAdded = dateAdded,
    volumeName = volumeName,
    kind = kind,
    mediaStoreId = mediaStoreId,
)
