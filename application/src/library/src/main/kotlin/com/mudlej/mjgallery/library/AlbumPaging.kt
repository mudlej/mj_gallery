package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteException
import androidx.paging.InvalidatingPagingSourceFactory
import androidx.paging.Pager
import androidx.paging.PagingData
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.room.InvalidationTracker
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.db.AlbumDao
import com.mudlej.mjgallery.library.db.AlbumSummaryRow
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.TimelinePageRow
import com.mudlej.mjgallery.library.db.TimelinePresentationSnapshot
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

internal fun <Key : Any, Value : Any> albumPagingFlow(
    database: LibraryDatabase,
    ioDispatcher: CoroutineDispatcher,
    initialKey: Key?,
    sourceFactory: () -> PagingSource<Key, Value>,
): Flow<PagingData<Value>> = flow {
    coroutineScope {
        val sources = InvalidatingPagingSourceFactory(sourceFactory)
        val changes = Channel<Unit>(Channel.CONFLATED)
        val observer = object : InvalidationTracker.Observer("access_state") {
            override fun onInvalidated(tables: Set<String>) {
                changes.trySend(Unit)
            }
        }
        val invalidations = launch(ioDispatcher) {
            for (change in changes) sources.invalidate()
        }
        try {
            withContext(ioDispatcher) { database.invalidationTracker.addObserver(observer) }
            emitAll(Pager(DEEP_TIMELINE_PAGING_CONFIG, initialKey, sources).flow)
        } finally {
            withContext(NonCancellable + ioDispatcher) {
                database.invalidationTracker.removeObserver(observer)
                invalidations.cancelAndJoin()
                sources.invalidate()
                changes.close()
            }
        }
    }
}

internal class AlbumCatalogPagingSource(
    private val dao: AlbumDao,
    private val generation: TimelinePresentationSnapshot,
    private val albumCount: Int,
    private val initialItems: List<AlbumCatalogItem> = emptyList(),
) : PagingSource<AlbumCatalogItem, AlbumCatalogItem>() {
    override fun getRefreshKey(state: PagingState<AlbumCatalogItem, AlbumCatalogItem>): AlbumCatalogItem? =
        state.anchorPosition?.let(state::closestItemToPosition)

    override suspend fun load(
        params: LoadParams<AlbumCatalogItem>,
    ): LoadResult<AlbumCatalogItem, AlbumCatalogItem> = try {
        currentCoroutineContext().ensureActive()
        if (!dao.presentationSnapshot().matchesAlbum(generation)) return LoadResult.Invalid()
        val loadSize = params.loadSize.coerceAtMost(DEEP_TIMELINE_PAGE_SIZE)
        val values = when (params) {
            is LoadParams.Refresh -> loadRefresh(params.key, loadSize)
            is LoadParams.Append -> loadAfter(params.key, loadSize)
            is LoadParams.Prepend -> loadBefore(params.key, loadSize)
        }
        if (!dao.presentationSnapshot().matchesAlbum(generation)) {
            return LoadResult.Invalid()
        }
        val first = values.firstOrNull()
        val last = values.lastOrNull()
        LoadResult.Page(
            data = values,
            prevKey = first?.takeIf { it.globalOrdinal > 0 },
            nextKey = last?.takeIf { it.globalOrdinal < albumCount - 1 },
            itemsBefore = first?.globalOrdinal ?: 0,
            itemsAfter = last?.let { albumCount - it.globalOrdinal - 1 } ?: albumCount,
        )
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: SQLiteException) {
        if (failure.toTimelineReaderFailure() == null) throw failure
        LoadResult.Error(failure)
    }

    private suspend fun loadRefresh(key: AlbumCatalogItem?, size: Int): List<AlbumCatalogItem> {
        if (albumCount == 0) return emptyList()
        if (key == null) return dao.catalogStart(generation.presentationRevision, minOf(size, albumCount))
            .mapIndexed { index, row -> row.toCatalogItem(index, generation.presentationRevision) }
        if (!key.belongsTo(generation.presentationRevision, albumCount)) return emptyList()
        if (initialItems.any { it.summary.id == key.summary.id } && initialItems.size == minOf(size, albumCount)) {
            return initialItems
        }
        var beforeCount = minOf(key.globalOrdinal, size / 2)
        var afterCount = minOf(albumCount - key.globalOrdinal - 1, size - beforeCount - 1)
        beforeCount = minOf(key.globalOrdinal, size - afterCount - 1)
        return loadBefore(key, beforeCount) + key + loadAfter(key, afterCount)
    }

    private suspend fun loadAfter(key: AlbumCatalogItem, size: Int): List<AlbumCatalogItem> {
        if (!key.belongsTo(generation.presentationRevision, albumCount) || size == 0) return emptyList()
        val position = key.catalogPosition
        val expected = minOf(size, albumCount - key.globalOrdinal - 1)
        return dao.catalogAfter(
            generation.presentationRevision,
            position.pinRank,
            descendingTimelineComponent(position.newestTimelineInstant),
            position.album.volumeName,
            position.album.relativePath,
            expected,
        ).mapIndexed { index, row ->
            row.toCatalogItem(key.globalOrdinal + index + 1, generation.presentationRevision)
        }.takeIf { it.size == expected }.orEmpty()
    }

    private suspend fun loadBefore(key: AlbumCatalogItem, size: Int): List<AlbumCatalogItem> {
        if (!key.belongsTo(generation.presentationRevision, albumCount) || size == 0) return emptyList()
        val position = key.catalogPosition
        val expected = minOf(size, key.globalOrdinal)
        return dao.catalogBefore(
            generation.presentationRevision,
            position.pinRank,
            descendingTimelineComponent(position.newestTimelineInstant),
            position.album.volumeName,
            position.album.relativePath,
            expected,
        ).asReversed().mapIndexed { index, row ->
            row.toCatalogItem(key.globalOrdinal - expected + index, generation.presentationRevision)
        }.takeIf { it.size == expected }.orEmpty()
    }
}

internal data class AlbumPageKey(
    val position: TimelinePosition,
    val globalOrdinal: Int,
    val presentationRevision: Long,
)

internal class AlbumContentPagingSource(
    private val dao: AlbumDao,
    private val album: AlbumId,
    private val timeZoneId: String,
    private val generation: TimelinePresentationSnapshot,
    private val albumCount: Int,
    private val initialItems: List<TimelinePageItem> = emptyList(),
) : PagingSource<AlbumPageKey, TimelinePageItem>() {
    private val zoneId = ZoneId.of(timeZoneId)

    override fun getRefreshKey(state: PagingState<AlbumPageKey, TimelinePageItem>): AlbumPageKey? =
        state.anchorPosition?.let(state::closestItemToPosition)?.toAlbumPageKey()

    override suspend fun load(
        params: LoadParams<AlbumPageKey>,
    ): LoadResult<AlbumPageKey, TimelinePageItem> = try {
        currentCoroutineContext().ensureActive()
        if (!dao.presentationSnapshot().matchesAlbum(generation)) return LoadResult.Invalid()
        val loadSize = params.loadSize.coerceAtMost(DEEP_TIMELINE_PAGE_SIZE)
        val page = when (params) {
            is LoadParams.Refresh -> loadRefresh(params.key, loadSize)
            is LoadParams.Append -> loadAppend(params.key, loadSize)
            is LoadParams.Prepend -> loadPrepend(params.key, loadSize)
        } ?: return LoadResult.Invalid()
        if (!dao.presentationSnapshot().matchesAlbum(generation)) LoadResult.Invalid() else page
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: SQLiteException) {
        if (failure.toTimelineReaderFailure() == null) throw failure
        LoadResult.Error(failure)
    }

    private suspend fun loadRefresh(
        key: AlbumPageKey?,
        loadSize: Int,
    ): LoadResult.Page<AlbumPageKey, TimelinePageItem>? {
        if (albumCount == 0) return emptyPage()
        if (initialItems.size == minOf(loadSize, albumCount) && initialItems.any { it.position == key?.position }) {
            val first = initialItems.first()
            val last = initialItems.last()
            return LoadResult.Page(initialItems,
                first.takeIf { it.globalOrdinal > 0 }?.toAlbumPageKey(),
                last.takeIf { it.globalOrdinal < albumCount - 1 }?.toAlbumPageKey(),
                first.globalOrdinal, albumCount - last.globalOrdinal - 1)
        }
        if (key == null) {
            val expected = minOf(loadSize, albumCount)
            return dao.contentStart(
                generation.presentationRevision,
                album.volumeName,
                album.relativePath,
                expected,
            ).takeIf { it.size == expected }?.toPage(0, null)
        }
        if (!key.belongsTo(generation.presentationRevision, albumCount)) return null
        var beforeCount = minOf(key.globalOrdinal, loadSize / 2)
        var afterCount = minOf(albumCount - key.globalOrdinal, loadSize - beforeCount)
        beforeCount = minOf(key.globalOrdinal, loadSize - afterCount)
        afterCount = minOf(albumCount - key.globalOrdinal, loadSize - beforeCount)
        val needsContext = key.globalOrdinal > beforeCount
        val before = rowsBefore(key.position, beforeCount + if (needsContext) 1 else 0)
        val after = rowsAtOrAfter(key.position, afterCount)
        if (before.size != beforeCount + (if (needsContext) 1 else 0) ||
            after.size != afterCount || after.firstOrNull()?.position() != key.position
        ) return null
        return (before.take(beforeCount).asReversed() + after).toPage(
            key.globalOrdinal - beforeCount,
            before.getOrNull(beforeCount)?.position(),
        )
    }

    private suspend fun loadAppend(
        key: AlbumPageKey,
        loadSize: Int,
    ): LoadResult.Page<AlbumPageKey, TimelinePageItem>? {
        if (!key.belongsTo(generation.presentationRevision, albumCount)) return null
        val expected = minOf(loadSize, albumCount - key.globalOrdinal - 1)
        if (expected == 0) return emptyPage()
        return rowsAfter(key.position, expected).takeIf { it.size == expected }
            ?.toPage(key.globalOrdinal + 1, key.position)
    }

    private suspend fun loadPrepend(
        key: AlbumPageKey,
        loadSize: Int,
    ): LoadResult.Page<AlbumPageKey, TimelinePageItem>? {
        if (!key.belongsTo(generation.presentationRevision, albumCount)) return null
        val expected = minOf(loadSize, key.globalOrdinal)
        if (expected == 0) return emptyPage()
        val needsContext = key.globalOrdinal > expected
        val rows = rowsBefore(key.position, expected + if (needsContext) 1 else 0)
        if (rows.size != expected + if (needsContext) 1 else 0) return null
        return rows.take(expected).asReversed().toPage(
            key.globalOrdinal - expected,
            rows.getOrNull(expected)?.position(),
        )
    }

    private suspend fun rowsAfter(position: TimelinePosition, limit: Int) = dao.contentAfter(
        generation.presentationRevision, album.volumeName, album.relativePath,
        descendingTimelineComponent(position.timelineInstant),
        descendingTimelineComponent(position.dateAdded), position.key.kind,
        descendingTimelineComponent(position.key.mediaStoreId), limit,
    )

    private suspend fun rowsAtOrAfter(position: TimelinePosition, limit: Int) =
        dao.contentAtOrAfter(
            generation.presentationRevision, album.volumeName, album.relativePath,
            descendingTimelineComponent(position.timelineInstant),
            descendingTimelineComponent(position.dateAdded), position.key.kind,
            descendingTimelineComponent(position.key.mediaStoreId), limit,
        )

    private suspend fun rowsBefore(position: TimelinePosition, limit: Int) = dao.contentBefore(
        generation.presentationRevision, album.volumeName, album.relativePath,
        descendingTimelineComponent(position.timelineInstant),
        descendingTimelineComponent(position.dateAdded), position.key.kind,
        descendingTimelineComponent(position.key.mediaStoreId), limit,
    )

    private fun List<TimelinePageRow>.toPage(
        startOrdinal: Int,
        previousPosition: TimelinePosition?,
    ): LoadResult.Page<AlbumPageKey, TimelinePageItem> {
        var previousDay = previousPosition?.epochDay(zoneId)
        val values = mapIndexed { index, row ->
            val position = row.position()
            val day = position.epochDay(zoneId)
            TimelinePageItem(
                media = row.media(),
                position = position,
                globalOrdinal = startOrdinal + index,
                presentationRevision = generation.presentationRevision,
                epochDay = day,
                startsEpochDay = previousDay != day,
            ).also { previousDay = day }
        }
        val first = values.firstOrNull()
        val last = values.lastOrNull()
        return LoadResult.Page(
            data = values,
            prevKey = first?.takeIf { it.globalOrdinal > 0 }?.toAlbumPageKey(),
            nextKey = last?.takeIf { it.globalOrdinal < albumCount - 1 }?.toAlbumPageKey(),
            itemsBefore = first?.globalOrdinal ?: 0,
            itemsAfter = last?.let { albumCount - it.globalOrdinal - 1 } ?: albumCount,
        )
    }

    private fun emptyPage() = LoadResult.Page<AlbumPageKey, TimelinePageItem>(
        emptyList(), null, null, 0, 0,
    )
}

internal fun TimelinePresentationSnapshot?.matchesAlbum(expected: TimelinePresentationSnapshot) =
    this != null && albumMetadataReady && matches(expected)

internal fun AlbumSummaryRow.toCatalogItem(ordinal: Int, revision: Long) = AlbumCatalogItem(
    summary = AlbumSummary(
        id = AlbumId(volumeName, relativePath),
        itemCount = itemCount,
        newestTimelineInstant = newestTimelineInstant,
        pinned = pinRank < 2,
        cover = com.mudlej.mjgallery.domain.media.MediaTile(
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
        ),
    ),
    globalOrdinal = ordinal,
    presentationRevision = revision,
    catalogPosition = AlbumCatalogPosition(
        pinRank,
        newestTimelineInstant,
        AlbumId(volumeName, relativePath),
    ),
)

private fun AlbumCatalogItem.belongsTo(revision: Long, count: Int) =
    presentationRevision == revision && globalOrdinal in 0 until count

private fun AlbumPageKey.belongsTo(revision: Long, count: Int) =
    presentationRevision == revision && globalOrdinal in 0 until count

private fun TimelinePageItem.toAlbumPageKey() =
    AlbumPageKey(position, globalOrdinal, presentationRevision)

private fun TimelinePosition.epochDay(zoneId: ZoneId) =
    Instant.ofEpochMilli(timelineInstant).atZone(zoneId).toLocalDate().toEpochDay()
