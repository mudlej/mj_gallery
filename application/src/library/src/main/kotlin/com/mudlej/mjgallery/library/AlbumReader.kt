package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteException
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.db.AccessPhase
import com.mudlej.mjgallery.library.db.AlbumDao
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

@Singleton
class RoomAlbumReader @Inject internal constructor(
    private val database: LibraryDatabase,
    private val dao: AlbumDao,
    @LibraryIo private val ioDispatcher: CoroutineDispatcher,
) : AlbumReader {
    override suspend fun openCatalog(
        target: AlbumCatalogTarget?,
    ): Either<AlbumReaderFailure, AlbumCatalogGeneration> = read {
        val snapshot = readySnapshot()
        val albumIds = catalogAlbumIds(snapshot)
        val count = albumIds.size
        val exact = target?.let {
            dao.catalogExact(snapshot.presentationRevision, it.album.volumeName, it.album.relativePath)
        }
        val ordinal = if (count == 0) 0 else exact?.ordinal(snapshot)
            ?: target?.fallbackOrdinal?.coerceAtMost(count - 1) ?: 0
        val offset = albumCatalogPageStart(ordinal)
        val initialItems = dao.catalogPage(snapshot.presentationRevision, DEEP_TIMELINE_PAGE_SIZE, offset)
            .mapIndexed { index, row -> row.toCatalogItem(offset + index, snapshot.presentationRevision) }
        val resolved = initialItems.firstOrNull { it.globalOrdinal == ordinal }
        if ((resolved == null) != (count == 0) || initialItems.size != minOf(count - offset, DEEP_TIMELINE_PAGE_SIZE)) {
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
                offset,
            ) { AlbumCatalogPagingSource(dao, snapshot, count, initialItems) },
            albumIds = albumIds,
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
        val albumIds = catalogAlbumIds(snapshot)
        val count = dao.contentCount(
            snapshot.presentationRevision,
            album.volumeName,
            album.relativePath,
        )
        val resolved = resolveContentTarget(snapshot, album, count, target)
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
                resolved?.let {
                    AlbumPageKey(it.position, it.globalOrdinal, snapshot.presentationRevision)
                },
            ) { AlbumContentPagingSource(dao, album, timeZoneId, snapshot, count) },
            albumIds = albumIds,
        )
    }

    private suspend fun catalogAlbumIds(snapshot: TimelinePresentationSnapshot): List<AlbumId> =
        dao.catalogIdentities(snapshot.presentationRevision).map {
            AlbumId(it.volumeName, it.relativePath)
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
            newestTimelineInstant,
            volumeName,
            relativePath,
        )

    private suspend fun resolveContentTarget(
        snapshot: TimelinePresentationSnapshot,
        album: AlbumId,
        count: Int,
        target: AlbumContentTarget,
    ): AlbumResolvedMedia? {
        if (count == 0) return null
        val row = when (target) {
            AlbumContentTarget.Start -> contentStart(snapshot, album)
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
