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
) : PagingSource<Int, AlbumCatalogItem>() {
    override fun getRefreshKey(state: PagingState<Int, AlbumCatalogItem>): Int? =
        state.anchorPosition?.let(state::closestItemToPosition)
            ?.globalOrdinal
            ?.let(::albumCatalogPageStart)

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, AlbumCatalogItem> = try {
        currentCoroutineContext().ensureActive()
        if (!dao.presentationSnapshot().matchesAlbum(generation)) return LoadResult.Invalid()
        val offset = (params.key ?: 0).coerceIn(0, albumCount)
        val size = minOf(params.loadSize, albumCount - offset)
        val values = if (initialItems.firstOrNull()?.globalOrdinal == offset && initialItems.size == size) {
            initialItems
        } else {
            dao.catalogPage(generation.presentationRevision, size, offset).mapIndexed { index, row ->
                row.toCatalogItem(offset + index, generation.presentationRevision)
            }
        }
        if (values.size != size || !dao.presentationSnapshot().matchesAlbum(generation)) {
            return LoadResult.Invalid()
        }
        LoadResult.Page(
            data = values,
            prevKey = (offset - params.loadSize).coerceAtLeast(0).takeIf { offset > 0 },
            nextKey = (offset + size).takeIf { it < albumCount },
            itemsBefore = offset,
            itemsAfter = albumCount - offset - size,
        )
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: SQLiteException) {
        if (failure.toTimelineReaderFailure() == null) throw failure
        LoadResult.Error(failure)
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
)

private fun AlbumPageKey.belongsTo(revision: Long, count: Int) =
    presentationRevision == revision && globalOrdinal in 0 until count

private fun TimelinePageItem.toAlbumPageKey() =
    AlbumPageKey(position, globalOrdinal, presentationRevision)

private fun TimelinePosition.epochDay(zoneId: ZoneId) =
    Instant.ofEpochMilli(timelineInstant).atZone(zoneId).toLocalDate().toEpochDay()
