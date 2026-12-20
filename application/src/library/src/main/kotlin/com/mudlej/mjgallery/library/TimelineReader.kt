package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteCantOpenDatabaseException
import android.database.sqlite.SQLiteDatabaseLockedException
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import android.database.sqlite.SQLiteReadOnlyDatabaseException
import android.database.sqlite.SQLiteTableLockedException
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.PagingSource
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.library.db.AccessPhase
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.TIMELINE_SEEK_STRIDE
import com.mudlej.mjgallery.library.db.TimelineDao
import com.mudlej.mjgallery.library.db.TimelinePageRow
import com.mudlej.mjgallery.library.db.TimelinePresentationSnapshot
import com.mudlej.mjgallery.library.db.TimelineSeekAnchorEntity
import com.mudlej.mjgallery.library.db.TimelineSeekStatus
import com.mudlej.mjgallery.library.db.descendingTimelineComponent
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Singleton
class RoomTimelineReader @Inject internal constructor(
    private val database: LibraryDatabase,
    private val dao: TimelineDao,
    @LibraryDefault private val preparationDispatcher: CoroutineDispatcher = Dispatchers.Default,
    @LibraryIo private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : TimelineReader, TimelineWarmupReader {
    override suspend fun neighbors(query: TimelineQuery, revision: Long, anchor: TimelinePosition,
        side: PreviewNeighborSide, limit: Int): Either<TimelineReaderFailure, List<com.mudlej.mjgallery.domain.media.MediaTile>> {
        require(limit in 1..PREVIEW_NEIGHBOR_READ_LIMIT)
        return try {
            val snapshot = dao.presentationSnapshot()?.takeIf { it.phase == AccessPhase.READY }
                ?: return TimelineReaderFailure.NOT_READY.left()
            if (snapshot.presentationRevision != revision) return TimelineReaderFailure.STALE_GENERATION.left()
            val rows = when (side) {
                PreviewNeighborSide.NEXT -> query.rowsAfter(dao, revision, anchor, limit)
                PreviewNeighborSide.PREVIOUS -> query.rowsBefore(dao, revision, anchor, limit)
            }
            if (!dao.presentationSnapshot().matches(snapshot)) TimelineReaderFailure.STALE_GENERATION.left()
            else rows.map { it.media() }.right()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: SQLiteException) {
            failure.toTimelineReaderFailure()?.left() ?: throw failure
        }
    }

    private val mutableCounters = MutableTimelineReaderCounters()
    private val rebuildMutex = Mutex()
    private var rebuildObserver = TimelineSeekRebuildObserver {}
    private var generationReadObserver = TimelineGenerationReadObserver {}
    private val navigationMetadata = TimelineNavigationMetadata(
        dao,
        preparationDispatcher,
        mutableCounters,
    ) { generationReadObserver }

    internal constructor(
        database: LibraryDatabase,
        dao: TimelineDao,
        rebuildObserver: TimelineSeekRebuildObserver,
    ) : this(database, dao) {
        this.rebuildObserver = rebuildObserver
    }

    internal constructor(
        database: LibraryDatabase,
        dao: TimelineDao,
        rebuildObserver: TimelineSeekRebuildObserver,
        generationReadObserver: TimelineGenerationReadObserver,
    ) : this(database, dao) {
        this.rebuildObserver = rebuildObserver
        this.generationReadObserver = generationReadObserver
    }

    override suspend fun open(
        query: TimelineQuery,
        target: TimelineTarget,
    ): Either<TimelineReaderFailure, TimelineGeneration> = try {
        val snapshot = dao.presentationSnapshot()
            ?.takeIf { it.phase == AccessPhase.READY }
            ?: return TimelineReaderFailure.NOT_READY.left()
        if (target is TimelineTarget.Date) {
            navigationMetadata.read(query, snapshot)
        }
        val resolved = resolveTarget(query, target, snapshot)
        generationReadObserver.reached(TimelineGenerationReadBoundary.AFTER_RESOLUTION)
        val afterResolution = dao.presentationSnapshot()
        if (!afterResolution.matches(snapshot)) {
            return TimelineReaderFailure.STALE_GENERATION.left()
        }
        val initialPage = when (val result = TimelinePagingSource(dao, query, snapshot, mutableCounters)
            .load(PagingSource.LoadParams.Refresh(resolved, DEEP_TIMELINE_PAGE_SIZE, false))) {
            is PagingSource.LoadResult.Page -> result
            is PagingSource.LoadResult.Error -> throw result.throwable
            is PagingSource.LoadResult.Invalid -> return TimelineReaderFailure.STALE_GENERATION.left()
        }
        mutableCounters.semanticTargetsResolved.incrementAndGet()
        mutableCounters.generationsOpened.incrementAndGet()
        val readerSnapshot = snapshot.toReaderSnapshot(query)
        TimelineGeneration(
            snapshot = readerSnapshot,
            resolvedTarget = resolved?.toResolvedTarget(readerSnapshot),
            pages = timelinePagingFlow(
                database = database,
                ioDispatcher = ioDispatcher,
                initialKey = resolved,
                counters = mutableCounters,
                pagingSourceFactory = {
                    TimelinePagingSource(
                        dao = dao,
                        query = query,
                        generation = snapshot,
                        counters = mutableCounters,
                        initialKey = resolved,
                        initialPage = initialPage,
                    )
                },
            ),
            initialItems = initialPage.data,
        ).right()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: TimelineGenerationChangedException) {
        TimelineReaderFailure.STALE_GENERATION.left()
    } catch (_: UnsupportedTimelineDateOrderException) {
        TimelineReaderFailure.UNSUPPORTED_DATE_ORDER.left()
    } catch (failure: SQLiteException) {
        failure.toTimelineReaderFailure()?.left() ?: throw failure
    }

    override fun counters(): TimelineReaderCounters = mutableCounters.snapshot()

    override suspend fun prepareNavigation(
        query: TimelineQuery,
    ): Either<TimelineReaderFailure, TimelineDayIndex> = try {
        val snapshot = dao.presentationSnapshot()
            ?.takeIf { it.phase == AccessPhase.READY }
            ?: return TimelineReaderFailure.NOT_READY.left()
        navigationMetadata.read(query, snapshot).right()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: TimelineGenerationChangedException) {
        TimelineReaderFailure.STALE_GENERATION.left()
    } catch (_: UnsupportedTimelineDateOrderException) {
        TimelineReaderFailure.UNSUPPORTED_DATE_ORDER.left()
    } catch (failure: SQLiteException) {
        failure.toTimelineReaderFailure()?.left() ?: throw failure
    }

    private suspend fun resolveTarget(
        query: TimelineQuery,
        target: TimelineTarget,
        snapshot: TimelinePresentationSnapshot,
    ): TimelinePageKey? {
        if (
            target is TimelineTarget.Ordinal &&
            target.snapshot != snapshot.toReaderSnapshot(query)
        ) {
            throw TimelineGenerationChangedException
        }
        if (snapshot.itemCount == 0) return null
        return when (target) {
            is TimelineTarget.Ordinal -> {
                ensureSeekAnchors(snapshot)
                rowAtDisplayOrdinal(query, snapshot, target.value)
                    .toPageKey(target.value, snapshot.presentationRevision)
            }
            TimelineTarget.Start -> query.startRows(dao, snapshot.presentationRevision, 1)
                .singleRequired()
                .toPageKey(ordinal = 0, revision = snapshot.presentationRevision)
            TimelineTarget.End -> query.endRows(dao, snapshot.presentationRevision, 1)
                .singleRequired()
                .toPageKey(
                    ordinal = snapshot.itemCount - 1,
                    revision = snapshot.presentationRevision,
                )
            is TimelineTarget.Fraction -> {
                ensureSeekAnchors(snapshot)
                val displayOrdinal = (
                    target.value * (snapshot.itemCount - 1).toDouble()
                    ).toInt()
                rowAtDisplayOrdinal(query, snapshot, displayOrdinal)
                    .toPageKey(displayOrdinal, snapshot.presentationRevision)
            }
            is TimelineTarget.Date -> {
                ensureSeekAnchors(snapshot)
                val date = LocalDate.ofEpochDay(target.epochDay)
                val range = date.dayRange(query.zoneId())
                val (row, ordinal) = rowForDate(
                    query = query,
                    snapshot = snapshot,
                    startInclusive = range.startInclusive,
                    endInclusive = range.endInclusive,
                )
                row.toPageKey(ordinal, snapshot.presentationRevision)
            }
            is TimelineTarget.Media -> {
                val exact = dao.activeRow(
                    expectedRevision = snapshot.presentationRevision,
                    volumeName = target.key.volumeName,
                    kind = target.key.kind,
                    mediaStoreId = target.key.mediaStoreId,
                )
                val row = exact
                    ?: query.rowsAfter(
                        dao,
                        snapshot.presentationRevision,
                        target.fallbackPosition,
                        1,
                    ).firstOrNull()
                    ?: query.rowsBefore(
                        dao,
                        snapshot.presentationRevision,
                        target.fallbackPosition,
                        1,
                    ).firstOrNull()
                    ?: throw TimelineGenerationChangedException
                val ordinal = displayOrdinalForPositionWithoutSeek(query, snapshot, row.position())
                row.toPageKey(ordinal, snapshot.presentationRevision)
            }
        }
    }

    private suspend fun ensureSeekAnchors(snapshot: TimelinePresentationSnapshot) {
        rebuildMutex.withLock {
            val state = dao.seekState()
            if (state.isReadyFor(snapshot)) return
            if (!state.isDirtyFor(snapshot)) throw TimelineGenerationChangedException
            mutableCounters.dirtySeekRebuilds.incrementAndGet()

            val anchors = ArrayList<TimelineSeekAnchorEntity>()
            var scanned = 0
            var lastPosition: com.mudlej.mjgallery.library.db.TimelineSeekRow? = null
            while (scanned < snapshot.itemCount) {
                currentCoroutineContext().ensureActive()
                val expectedRows = minOf(TIMELINE_SEEK_STRIDE, snapshot.itemCount - scanned)
                val rows = if (lastPosition == null) {
                    dao.seekBatchStart(snapshot.presentationRevision, expectedRows)
                } else {
                    dao.seekBatchAfter(
                        expectedRevision = snapshot.presentationRevision,
                        timelineSortInstant = descendingTimelineComponent(lastPosition.timelineInstant),
                        dateAddedSortValue = descendingTimelineComponent(lastPosition.dateAdded),
                        volumeName = lastPosition.volumeName,
                        kind = lastPosition.kind,
                        mediaStoreIdSortValue = descendingTimelineComponent(
                            lastPosition.mediaStoreId,
                        ),
                        limit = expectedRows,
                    )
                }
                mutableCounters.seekRebuildRowsScanned.addAndGet(rows.size.toLong())
                if (rows.size != expectedRows) throw TimelineGenerationChangedException
                val first = rows.first()
                anchors += TimelineSeekAnchorEntity(
                    ordinal = scanned,
                    presentationRevision = snapshot.presentationRevision,
                    accessEpoch = snapshot.accessEpoch,
                    timelineInstant = first.timelineInstant,
                    dateAdded = first.dateAdded,
                    volumeName = first.volumeName,
                    kind = first.kind,
                    mediaStoreId = first.mediaStoreId,
                )
                lastPosition = rows.last()
                scanned += rows.size
                rebuildObserver.rowsScanned(scanned)
                if (!dao.presentationSnapshot().matches(snapshot)) {
                    throw TimelineGenerationChangedException
                }
            }
            currentCoroutineContext().ensureActive()
            if (
                !dao.publishSeekAnchors(
                    expectedRevision = snapshot.presentationRevision,
                    expectedEpoch = snapshot.accessEpoch,
                    expectedItemCount = snapshot.itemCount,
                    expectedStride = TIMELINE_SEEK_STRIDE,
                    anchors = anchors,
                )
            ) {
                throw TimelineGenerationChangedException
            }
        }
    }

    private suspend fun rowAtDisplayOrdinal(
        query: TimelineQuery,
        snapshot: TimelinePresentationSnapshot,
        displayOrdinal: Int,
    ): TimelinePageRow {
        val canonicalOrdinal = when (query.direction) {
            TimelineDirection.NEWEST_FIRST -> displayOrdinal
            TimelineDirection.OLDEST_FIRST -> snapshot.itemCount - 1 - displayOrdinal
        }
        generationReadObserver.reached(TimelineGenerationReadBoundary.BEFORE_ORDINAL_ANCHOR)
        val anchor = dao.seekAnchorAtOrBeforeOrdinal(
            expectedRevision = snapshot.presentationRevision,
            expectedEpoch = snapshot.accessEpoch,
            targetOrdinal = canonicalOrdinal,
        ) ?: run {
            if (!dao.presentationSnapshot().matches(snapshot)) throw TimelineGenerationChangedException
            error("Ready Timeline seek projection has no ordinal anchor")
        }
        val localIndex = canonicalOrdinal - anchor.ordinal
        check(localIndex in 0 until TIMELINE_SEEK_STRIDE)
        val rows = dao.newestRowsAtOrAfter(
            expectedRevision = snapshot.presentationRevision,
            timelineSortInstant = anchor.timelineSortInstant,
            dateAddedSortValue = anchor.dateAddedSortValue,
            volumeName = anchor.volumeName,
            kind = anchor.kind,
            mediaStoreIdSortValue = anchor.mediaStoreIdSortValue,
            limit = localIndex + 1,
        )
        mutableCounters.localSeekRowsScanned.addAndGet(rows.size.toLong())
        return rows.getOrNull(localIndex) ?: throw TimelineGenerationChangedException
    }

    private suspend fun displayOrdinalForPositionWithoutSeek(
        query: TimelineQuery,
        snapshot: TimelinePresentationSnapshot,
        position: TimelinePosition,
    ): Int {
        val canonicalOrdinal = dao.newestRowsBeforeCount(
            expectedRevision = snapshot.presentationRevision,
            timelineSortInstant = descendingTimelineComponent(position.timelineInstant),
            dateAddedSortValue = descendingTimelineComponent(position.dateAdded),
            volumeName = position.key.volumeName,
            kind = position.key.kind,
            mediaStoreIdSortValue = descendingTimelineComponent(position.key.mediaStoreId),
        )
        if (canonicalOrdinal !in 0 until snapshot.itemCount) {
            throw TimelineGenerationChangedException
        }
        return when (query.direction) {
            TimelineDirection.NEWEST_FIRST -> canonicalOrdinal
            TimelineDirection.OLDEST_FIRST -> snapshot.itemCount - 1 - canonicalOrdinal
        }
    }

    private suspend fun rowForDate(
        query: TimelineQuery,
        snapshot: TimelinePresentationSnapshot,
        startInclusive: Long,
        endInclusive: Long,
    ): Pair<TimelinePageRow, Int> {
        if (
            query.direction == TimelineDirection.NEWEST_FIRST &&
            endInclusive <= 0L
        ) {
            return endRowWithOrdinal(query, snapshot)
        }
        val threshold = when (query.direction) {
            TimelineDirection.NEWEST_FIRST -> endInclusive
            TimelineDirection.OLDEST_FIRST -> startInclusive
        }.coerceAtLeast(0L)
        val anchor = dao.seekAnchorAtDateBoundary(
            expectedRevision = snapshot.presentationRevision,
            expectedEpoch = snapshot.accessEpoch,
            timelineSortBoundary = descendingTimelineComponent(threshold),
        ) ?: if (query.direction == TimelineDirection.NEWEST_FIRST) {
            dao.seekAnchorAtOrBeforeOrdinal(
                expectedRevision = snapshot.presentationRevision,
                expectedEpoch = snapshot.accessEpoch,
                targetOrdinal = 0,
            )
        } else {
            null
        }
        if (anchor == null) return endRowWithOrdinal(query, snapshot)
        val rows = dao.newestRowsAtOrAfter(
            expectedRevision = snapshot.presentationRevision,
            timelineSortInstant = anchor.timelineSortInstant,
            dateAddedSortValue = anchor.dateAddedSortValue,
            volumeName = anchor.volumeName,
            kind = anchor.kind,
            mediaStoreIdSortValue = anchor.mediaStoreIdSortValue,
            limit = minOf(
                TIMELINE_SEEK_STRIDE + if (
                    query.direction == TimelineDirection.NEWEST_FIRST
                ) 1 else 0,
                snapshot.itemCount - anchor.ordinal,
            ),
        )
        mutableCounters.localSeekRowsScanned.addAndGet(rows.size.toLong())
        val localIndex = when (query.direction) {
            TimelineDirection.NEWEST_FIRST -> rows.indexOfFirst {
                it.timelineInstant <= endInclusive
            }
            TimelineDirection.OLDEST_FIRST -> rows.indexOfLast {
                it.timelineInstant >= startInclusive
            }
        }
        if (localIndex < 0) return endRowWithOrdinal(query, snapshot)
        val canonicalOrdinal = anchor.ordinal + localIndex
        val displayOrdinal = when (query.direction) {
            TimelineDirection.NEWEST_FIRST -> canonicalOrdinal
            TimelineDirection.OLDEST_FIRST -> snapshot.itemCount - 1 - canonicalOrdinal
        }
        return rows[localIndex] to displayOrdinal
    }

    private suspend fun endRowWithOrdinal(
        query: TimelineQuery,
        snapshot: TimelinePresentationSnapshot,
    ): Pair<TimelinePageRow, Int> =
        query.endRows(dao, snapshot.presentationRevision, 1).singleRequired() to
            (snapshot.itemCount - 1)
}

internal fun TimelinePresentationSnapshot?.matches(
    expected: TimelinePresentationSnapshot,
): Boolean = this != null &&
    phase == AccessPhase.READY &&
    accessEpoch == expected.accessEpoch &&
    imageGrant == expected.imageGrant &&
    videoGrant == expected.videoGrant &&
    presentationRevision == expected.presentationRevision &&
    itemCount == expected.itemCount

private fun com.mudlej.mjgallery.library.db.TimelineSeekStateEntity?.isReadyFor(
    snapshot: TimelinePresentationSnapshot,
): Boolean = this != null &&
    presentationRevision == snapshot.presentationRevision &&
    accessEpoch == snapshot.accessEpoch &&
    itemCount == snapshot.itemCount &&
    stride == TIMELINE_SEEK_STRIDE &&
    status == TimelineSeekStatus.READY

private fun com.mudlej.mjgallery.library.db.TimelineSeekStateEntity?.isDirtyFor(
    snapshot: TimelinePresentationSnapshot,
): Boolean = this != null &&
    presentationRevision == snapshot.presentationRevision &&
    accessEpoch == snapshot.accessEpoch &&
    itemCount == snapshot.itemCount &&
    stride == TIMELINE_SEEK_STRIDE &&
    status == TimelineSeekStatus.DIRTY

private fun TimelinePresentationSnapshot.toReaderSnapshot(query: TimelineQuery) =
    TimelineReaderSnapshot(query, presentationRevision, itemCount)

private fun TimelinePageKey.toResolvedTarget(snapshot: TimelineReaderSnapshot) = TimelineResolvedTarget(
    position = position,
    globalOrdinal = globalOrdinal,
    snapshot = snapshot,
)

private fun List<TimelinePageRow>.singleRequired(): TimelinePageRow =
    singleOrNull() ?: throw TimelineGenerationChangedException

private fun Instant.toEpochMilliClamped(): Long = try {
    toEpochMilli()
} catch (_: ArithmeticException) {
    if (isBefore(Instant.EPOCH)) Long.MIN_VALUE else Long.MAX_VALUE
}

private data class TimelineMillisRange(
    val startInclusive: Long,
    val endInclusive: Long,
) {
    init {
        require(startInclusive >= 0L)
        require(endInclusive >= startInclusive)
    }
}

private fun LocalDate.dayRange(
    zoneId: ZoneId,
): TimelineMillisRange {
    val startDate = this
    val endDate = try {
        startDate.plusDays(1)
    } catch (_: DateTimeException) {
        null
    }
    val start = startDate.atStartOfDay(zoneId).toInstant().toEpochMilliClamped().coerceAtLeast(0L)
    val endInclusive = endDate
        ?.atStartOfDay(zoneId)
        ?.toInstant()
        ?.toTimelineEndInclusive()
        ?: Long.MAX_VALUE
    return TimelineMillisRange(start, endInclusive.coerceAtLeast(start))
}

private fun Instant.toTimelineEndInclusive(): Long = try {
    val endExclusive = toEpochMilli()
    if (endExclusive <= 0L) 0L else endExclusive - 1L
} catch (_: ArithmeticException) {
    if (isBefore(Instant.EPOCH)) 0L else Long.MAX_VALUE
}

private fun TimelinePosition.epochDay(zoneId: ZoneId): Long =
    Instant.ofEpochMilli(timelineInstant).atZone(zoneId).toLocalDate().toEpochDay()

internal object TimelineGenerationChangedException : RuntimeException(
    null,
    null,
    false,
    false,
)

internal object UnsupportedTimelineDateOrderException : RuntimeException(
    null,
    null,
    false,
    false,
)

internal fun SQLiteException.toTimelineReaderFailure(): TimelineReaderFailure? = when (this) {
    is SQLiteDatabaseLockedException -> TimelineReaderFailure.DATABASE_BUSY
    is SQLiteDiskIOException -> TimelineReaderFailure.DATABASE_IO
    is SQLiteFullException -> TimelineReaderFailure.DATABASE_FULL
    is SQLiteCantOpenDatabaseException,
    is SQLiteReadOnlyDatabaseException,
    -> TimelineReaderFailure.DATABASE_UNAVAILABLE
    is SQLiteTableLockedException -> TimelineReaderFailure.DATABASE_BUSY
    else -> null
}

internal fun Throwable.isKnownStorageFailure(): Boolean = this is SQLiteException && toTimelineReaderFailure() != null

internal fun interface TimelineSeekRebuildObserver {
    suspend fun rowsScanned(count: Int)
}

internal enum class TimelineGenerationReadBoundary {
    AFTER_RESOLUTION,
    AFTER_NAVIGATION_BATCH,
    AFTER_NAVIGATION_AGGREGATE,
    BEFORE_ORDINAL_ANCHOR,
}

internal fun interface TimelineGenerationReadObserver {
    suspend fun reached(boundary: TimelineGenerationReadBoundary)
}
