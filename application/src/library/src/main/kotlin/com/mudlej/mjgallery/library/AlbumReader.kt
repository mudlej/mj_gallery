package com.mudlej.mjgallery.library

import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import android.database.sqlite.SQLiteException
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.db.AccessPhase
import com.mudlej.mjgallery.library.db.AlbumDao
import com.mudlej.mjgallery.library.db.AlbumDayRow
import com.mudlej.mjgallery.library.db.AlbumSummaryRow
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.TimelinePageRow
import com.mudlej.mjgallery.library.db.TimelinePresentationSnapshot
import com.mudlej.mjgallery.library.db.descendingTimelineComponent
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

@Singleton
class RoomAlbumReader @Inject internal constructor(
    private val database: LibraryDatabase,
    private val dao: AlbumDao,
    @LibraryIo private val ioDispatcher: CoroutineDispatcher,
) : AlbumReader, AlbumWarmupReader, AlbumDetailsReader {
    override suspend fun firstPage(album: AlbumId, revision: Long): Either<AlbumReaderFailure, List<com.mudlej.mjgallery.domain.media.MediaTile>> = read {
        val snapshot = readySnapshot()
        if (snapshot.presentationRevision != revision) throw AlbumReadException(AlbumReaderFailure.STALE_GENERATION)
        val media = dao.contentStart(revision, album.volumeName, album.relativePath, DEEP_TIMELINE_PAGE_SIZE)
            .map(TimelinePageRow::media)
        ensureCurrent(snapshot)
        media
    }

    override suspend fun neighbors(album: AlbumId, revision: Long, anchor: TimelinePosition,
        side: PreviewNeighborSide, limit: Int): Either<AlbumReaderFailure, List<com.mudlej.mjgallery.domain.media.MediaTile>> = read {
        require(limit in 1..PREVIEW_NEIGHBOR_READ_LIMIT)
        require(anchor.key.volumeName == album.volumeName)
        val snapshot = readySnapshot()
        if (snapshot.presentationRevision != revision) throw AlbumReadException(AlbumReaderFailure.STALE_GENERATION)
        val rows = when (side) {
            PreviewNeighborSide.NEXT -> dao.contentAfter(revision, album.volumeName, album.relativePath,
                descendingTimelineComponent(anchor.timelineInstant), descendingTimelineComponent(anchor.dateAdded),
                anchor.key.kind, descendingTimelineComponent(anchor.key.mediaStoreId), limit)
            PreviewNeighborSide.PREVIOUS -> dao.contentBefore(revision, album.volumeName, album.relativePath,
                descendingTimelineComponent(anchor.timelineInstant), descendingTimelineComponent(anchor.dateAdded),
                anchor.key.kind, descendingTimelineComponent(anchor.key.mediaStoreId), limit)
        }
        ensureCurrent(snapshot)
        rows.map(TimelinePageRow::media)
    }

    override suspend fun openCatalog(
        target: AlbumCatalogTarget?,
    ): Either<AlbumReaderFailure, AlbumCatalogGeneration> = read {
        val snapshot = readySnapshot()
        val count = dao.catalogCount(snapshot.presentationRevision)
        val exact = target?.let {
            dao.catalogExact(snapshot.presentationRevision, it.album.volumeName, it.album.relativePath)
        }
        val resolvedRow = when {
            count == 0 -> null
            exact != null -> exact
            target?.previousPosition != null -> catalogAfter(snapshot, target.previousPosition)
                ?: catalogBefore(snapshot, target.previousPosition)
                ?: catalogStart(snapshot)
            else -> catalogStart(snapshot)
        }
        val ordinal = resolvedRow?.ordinal(snapshot)
        val resolved = resolvedRow?.toCatalogItem(
            requireNotNull(ordinal),
            snapshot.presentationRevision,
        )
        val initialItems = resolved?.let { catalogWindow(snapshot, count, it) }.orEmpty()
        if ((resolved == null) != (count == 0) || initialItems.size != minOf(count, DEEP_TIMELINE_PAGE_SIZE)) {
            throw AlbumReadException(AlbumReaderFailure.STALE_GENERATION)
        }
        ensureCurrent(snapshot)
        AlbumCatalogGeneration(
            presentationRevision = snapshot.presentationRevision,
            itemCount = count,
            resolvedTarget = resolved,
            pages = albumPagingFlow(
                database,
                ioDispatcher,
                resolved,
            ) { AlbumCatalogPagingSource(dao, snapshot, count, initialItems) },
            initialItems = initialItems,
        )
    }

    override suspend fun openAlbum(
        album: AlbumId,
        timeZoneId: String,
        target: AlbumContentTarget,
    ): Either<AlbumReaderFailure, AlbumContentGeneration> = read {
        ZoneId.of(timeZoneId)
        val snapshot = readySnapshot()
        val count = dao.contentCount(
            snapshot.presentationRevision,
            album.volumeName,
            album.relativePath,
        )
        val resolved = resolveContentTarget(snapshot, album, count, target)
        val initialKey = resolved?.let { AlbumPageKey(it.position, it.globalOrdinal, snapshot.presentationRevision) }
        val initialPage = AlbumContentPagingSource(dao, album, timeZoneId, snapshot, count).load(
            androidx.paging.PagingSource.LoadParams.Refresh(initialKey, DEEP_TIMELINE_PAGE_SIZE, false),
        )
        val initialItems = when (initialPage) {
            is androidx.paging.PagingSource.LoadResult.Page -> initialPage.data
            is androidx.paging.PagingSource.LoadResult.Error -> throw initialPage.throwable
            is androidx.paging.PagingSource.LoadResult.Invalid -> throw AlbumReadException(AlbumReaderFailure.STALE_GENERATION)
        }
        ensureCurrent(snapshot)
        AlbumContentGeneration(
            album = album,
            timeZoneId = timeZoneId,
            presentationRevision = snapshot.presentationRevision,
            itemCount = count,
            resolvedTarget = resolved,
            pages = albumPagingFlow(
                database,
                ioDispatcher,
                initialKey,
            ) { AlbumContentPagingSource(dao, album, timeZoneId, snapshot, count, initialItems) },
            initialItems = initialItems,
        )
    }

    override suspend fun details(album: AlbumId): Either<AlbumReaderFailure, AlbumDetails> = read {
        val snapshot = readySnapshot()
        val row = dao.contentDetails(snapshot.presentationRevision, album.volumeName, album.relativePath)
        ensureCurrent(snapshot)
        AlbumDetails(album, row.photos, row.videos, row.bytes, row.oldestInstant, row.newestInstant)
    }

    override suspend fun catalogAlbumIds(revision: Long): Either<AlbumReaderFailure, List<AlbumId>> = read {
        val snapshot = readySnapshot()
        if (snapshot.presentationRevision != revision) throw AlbumReadException(AlbumReaderFailure.STALE_GENERATION)
        dao.catalogIdentities(revision).map { AlbumId(it.volumeName, it.relativePath) }.also { ensureCurrent(snapshot) }
    }

    override suspend fun albumDays(album: AlbumId, timeZoneId: String): Either<AlbumReaderFailure, TimelineDayIndex> = withContext(ioDispatcher) { read {
        val zone = ZoneId.of(timeZoneId)
        val snapshot = readySnapshot()
        val key = AlbumDaysKey(album, timeZoneId, snapshot.presentationRevision, snapshot.accessEpoch)
        synchronized(days) { days[key] }?.let { ensureCurrent(snapshot); return@read it }
        val builder = TimelineDayIndex.Builder(snapshot.presentationRevision, timeZoneId)
        val context = currentCoroutineContext()
        var after: AlbumDayRow? = null
        var day = Long.MIN_VALUE
        var count = 0
        do {
            context.ensureActive()
            val cursor = after
            val batch = if (cursor == null) dao.dayStart(snapshot.presentationRevision, album.volumeName, album.relativePath, ALBUM_DAY_BATCH_SIZE)
                else dao.dayAfter(snapshot.presentationRevision, album.volumeName, album.relativePath, cursor.timelineSortInstant,
                    cursor.dateAddedSortValue, cursor.kind, cursor.mediaStoreIdSortValue, ALBUM_DAY_BATCH_SIZE)
            ensureCurrent(snapshot)
            for (row in batch) {
                context.ensureActive()
                val epochDay = java.time.Instant.ofEpochMilli(row.timelineInstant).atZone(zone).toLocalDate().toEpochDay()
                if (epochDay != day && count > 0) { builder.append(day, count); count = 0 }
                day = epochDay
                count++
            }
            after = batch.lastOrNull()
        } while (batch.size == ALBUM_DAY_BATCH_SIZE)
        if (count > 0) builder.append(day, count)
        ensureCurrent(snapshot)
        builder.build().also { index -> synchronized(days) { days[key] = index } }
    } }

    private data class AlbumDaysKey(val album: AlbumId, val zone: String, val revision: Long, val accessEpoch: Long)

    private val days = object : LinkedHashMap<AlbumDaysKey, TimelineDayIndex>(8, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<AlbumDaysKey, TimelineDayIndex>?) = size > 8
    }

    private suspend fun readySnapshot(): TimelinePresentationSnapshot {
        val snapshot = dao.presentationSnapshot()
            ?.takeIf { it.phase == AccessPhase.READY }
            ?: throw AlbumReadException(AlbumReaderFailure.NOT_READY)
        if (!snapshot.albumMetadataReady) {
            throw AlbumReadException(AlbumReaderFailure.METADATA_BACKFILL_REQUIRED)
        }
        return snapshot
    }

    private suspend fun AlbumSummaryRow.ordinal(snapshot: TimelinePresentationSnapshot) =
        dao.catalogOrdinal(
            snapshot.presentationRevision,
            pinRank,
            descendingTimelineComponent(newestTimelineInstant),
            volumeName,
            relativePath,
        )

    private suspend fun catalogStart(snapshot: TimelinePresentationSnapshot) =
        dao.catalogStart(snapshot.presentationRevision, 1).singleOrNull()
            ?: throw AlbumReadException(AlbumReaderFailure.STALE_GENERATION)

    private suspend fun catalogAfter(
        snapshot: TimelinePresentationSnapshot,
        position: AlbumCatalogPosition,
    ) = dao.catalogAfter(
        snapshot.presentationRevision,
        position.pinRank,
        descendingTimelineComponent(position.newestTimelineInstant),
        position.album.volumeName,
        position.album.relativePath,
        1,
    ).singleOrNull()

    private suspend fun catalogBefore(
        snapshot: TimelinePresentationSnapshot,
        position: AlbumCatalogPosition,
    ) = dao.catalogBefore(
        snapshot.presentationRevision,
        position.pinRank,
        descendingTimelineComponent(position.newestTimelineInstant),
        position.album.volumeName,
        position.album.relativePath,
        1,
    ).singleOrNull()

    private suspend fun catalogWindow(
        snapshot: TimelinePresentationSnapshot,
        count: Int,
        anchor: AlbumCatalogItem,
    ): List<AlbumCatalogItem> {
        var beforeCount = minOf(anchor.globalOrdinal, DEEP_TIMELINE_PAGE_SIZE / 2)
        var afterCount = minOf(count - anchor.globalOrdinal - 1, DEEP_TIMELINE_PAGE_SIZE - beforeCount - 1)
        beforeCount = minOf(anchor.globalOrdinal, DEEP_TIMELINE_PAGE_SIZE - afterCount - 1)
        val position = anchor.catalogPosition
        val before = dao.catalogBefore(
            snapshot.presentationRevision,
            position.pinRank,
            descendingTimelineComponent(position.newestTimelineInstant),
            position.album.volumeName,
            position.album.relativePath,
            beforeCount,
        ).asReversed().mapIndexed { index, row ->
            row.toCatalogItem(anchor.globalOrdinal - beforeCount + index, snapshot.presentationRevision)
        }
        val after = dao.catalogAfter(
            snapshot.presentationRevision,
            position.pinRank,
            descendingTimelineComponent(position.newestTimelineInstant),
            position.album.volumeName,
            position.album.relativePath,
            afterCount,
        ).mapIndexed { index, row ->
            row.toCatalogItem(anchor.globalOrdinal + index + 1, snapshot.presentationRevision)
        }
        return before + anchor + after
    }

    private suspend fun resolveContentTarget(
        snapshot: TimelinePresentationSnapshot,
        album: AlbumId,
        count: Int,
        target: AlbumContentTarget,
    ): AlbumResolvedMedia? {
        if (count == 0) return null
        val row = when (target) {
            AlbumContentTarget.Start -> contentStart(snapshot, album)
            is AlbumContentTarget.Ordinal -> contentAt(snapshot, album, target.value.coerceIn(0, count - 1))
            is AlbumContentTarget.Fraction -> contentAt(snapshot, album, (target.value * (count - 1)).toInt())
            is AlbumContentTarget.Media -> dao.contentExact(
                snapshot.presentationRevision,
                album.volumeName,
                album.relativePath,
                target.position.key.kind,
                target.position.key.mediaStoreId,
            ) ?: contentAfter(snapshot, album, target.position)
                ?: contentBefore(snapshot, album, target.position)
                ?: contentStart(snapshot, album)
        }
        val ordinal = contentOrdinal(snapshot, album, row.position())
        if (ordinal !in 0 until count) throw AlbumReadException(AlbumReaderFailure.STALE_GENERATION)
        return AlbumResolvedMedia(row.position(), ordinal)
    }

    private suspend fun contentAt(snapshot: TimelinePresentationSnapshot, album: AlbumId, ordinal: Int) =
        dao.contentAtOffset(snapshot.presentationRevision, album.volumeName, album.relativePath, ordinal)
            ?: throw AlbumReadException(AlbumReaderFailure.STALE_GENERATION)

    private suspend fun contentStart(snapshot: TimelinePresentationSnapshot, album: AlbumId) =
        dao.contentStart(snapshot.presentationRevision, album.volumeName, album.relativePath, 1)
            .singleOrNull() ?: throw AlbumReadException(AlbumReaderFailure.STALE_GENERATION)

    private suspend fun contentAfter(
        snapshot: TimelinePresentationSnapshot,
        album: AlbumId,
        position: TimelinePosition,
    ) = dao.contentAfter(
        snapshot.presentationRevision, album.volumeName, album.relativePath,
        descendingTimelineComponent(position.timelineInstant),
        descendingTimelineComponent(position.dateAdded), position.key.kind,
        descendingTimelineComponent(position.key.mediaStoreId), 1,
    ).firstOrNull()

    private suspend fun contentBefore(
        snapshot: TimelinePresentationSnapshot,
        album: AlbumId,
        position: TimelinePosition,
    ) = dao.contentBefore(
        snapshot.presentationRevision, album.volumeName, album.relativePath,
        descendingTimelineComponent(position.timelineInstant),
        descendingTimelineComponent(position.dateAdded), position.key.kind,
        descendingTimelineComponent(position.key.mediaStoreId), 1,
    ).firstOrNull()

    private suspend fun contentOrdinal(
        snapshot: TimelinePresentationSnapshot,
        album: AlbumId,
        position: TimelinePosition,
    ) = dao.contentCountBefore(
        snapshot.presentationRevision, album.volumeName, album.relativePath,
        descendingTimelineComponent(position.timelineInstant),
        descendingTimelineComponent(position.dateAdded), position.key.kind,
        descendingTimelineComponent(position.key.mediaStoreId),
    )

    private suspend fun ensureCurrent(snapshot: TimelinePresentationSnapshot) {
        if (!dao.presentationSnapshot().matchesAlbum(snapshot)) {
            throw AlbumReadException(AlbumReaderFailure.STALE_GENERATION)
        }
    }

    private suspend fun <T> read(block: suspend () -> T): Either<AlbumReaderFailure, T> = try {
        block().right()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: AlbumReadException) {
        failure.failure.left()
    } catch (failure: SQLiteException) {
        (failure.toTimelineReaderFailure()?.toAlbumFailure() ?: throw failure).left()
    }
}

internal const val ALBUM_DAY_BATCH_SIZE = 512

internal fun albumCatalogPageStart(globalOrdinal: Int): Int {
    require(globalOrdinal >= 0)
    return globalOrdinal - globalOrdinal % DEEP_TIMELINE_PAGE_SIZE
}

private class AlbumReadException(val failure: AlbumReaderFailure) : RuntimeException(
    null,
    null,
    false,
    false,
)

private fun TimelineReaderFailure.toAlbumFailure() = when (this) {
    TimelineReaderFailure.NOT_READY -> AlbumReaderFailure.NOT_READY
    TimelineReaderFailure.STALE_GENERATION -> AlbumReaderFailure.STALE_GENERATION
    TimelineReaderFailure.DATABASE_BUSY -> AlbumReaderFailure.DATABASE_BUSY
    TimelineReaderFailure.DATABASE_IO -> AlbumReaderFailure.DATABASE_IO
    TimelineReaderFailure.DATABASE_FULL -> AlbumReaderFailure.DATABASE_FULL
    TimelineReaderFailure.DATABASE_UNAVAILABLE -> AlbumReaderFailure.DATABASE_UNAVAILABLE
    TimelineReaderFailure.UNSUPPORTED_DATE_ORDER -> error("Album queries do not use date ordering")
}
