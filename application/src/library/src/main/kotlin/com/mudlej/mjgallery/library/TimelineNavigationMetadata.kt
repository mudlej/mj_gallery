package com.mudlej.mjgallery.library

import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.library.db.TIMELINE_SEEK_STRIDE
import com.mudlej.mjgallery.library.db.TimelineDao
import com.mudlej.mjgallery.library.db.TimelineDayAggregateEntity
import com.mudlej.mjgallery.library.db.TimelineDayStateEntity
import com.mudlej.mjgallery.library.db.TimelinePresentationSnapshot
import com.mudlej.mjgallery.library.db.TimelineSeekRow
import com.mudlej.mjgallery.library.db.TimelineSeekStatus
import com.mudlej.mjgallery.library.db.descendingTimelineComponent
import java.time.Instant
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class TimelineNavigationMetadata(
    private val dao: TimelineDao,
    private val dispatcher: CoroutineDispatcher,
    private val counters: MutableTimelineReaderCounters,
    private val readObserver: () -> TimelineGenerationReadObserver,
) {
    private val mutex = Mutex()
    private var cached: TimelineDayIndex? = null
    private var cachedAccessEpoch: Long? = null

    suspend fun read(
        query: TimelineQuery,
        snapshot: TimelinePresentationSnapshot,
    ): TimelineDayIndex = withContext(dispatcher) {
        mutex.withLock {
            if (!dao.presentationSnapshot().matches(snapshot)) {
                throw TimelineGenerationChangedException
            }
            cached?.takeIf {
                it.presentationRevision == snapshot.presentationRevision &&
                    it.timeZoneId == query.timeZoneId &&
                    it.itemCount == snapshot.itemCount &&
                    cachedAccessEpoch == snapshot.accessEpoch
            }?.let { return@withContext it }

            counters.navigationBuilds.incrementAndGet()
            val state = dao.dayState()
            if (state.readyFor(query, snapshot)) {
                val readyState = requireNotNull(state)
                val prepared = cached?.takeIf {
                    cachedAccessEpoch == snapshot.accessEpoch &&
                        it.timeZoneId == query.timeZoneId &&
                        it.presentationRevision in readyState.baseRevision..snapshot.presentationRevision
                }?.let { applyChanges(it, readyState, snapshot) }
                    ?: readAggregate(readyState, snapshot)
                if (prepared != null) {
                    cached = prepared
                    cachedAccessEpoch = snapshot.accessEpoch
                    return@withContext prepared
                }
            }
            rebuild(query, snapshot).also {
                cached = it
                cachedAccessEpoch = snapshot.accessEpoch
            }
        }
    }

    private suspend fun applyChanges(
        previous: TimelineDayIndex,
        state: TimelineDayStateEntity,
        snapshot: TimelinePresentationSnapshot,
    ): TimelineDayIndex? {
        val changes = dao.changedDayRows(previous.presentationRevision)
        counters.navigationDeltaQueries.incrementAndGet()
        counters.navigationDeltaRows.addAndGet(changes.size.toLong())
        readObserver().reached(TimelineGenerationReadBoundary.AFTER_NAVIGATION_AGGREGATE)
        if (dao.dayState() != state || !dao.presentationSnapshot().matches(snapshot)) return null
        if (changes.isEmpty()) return previous.withPresentationRevision(snapshot.presentationRevision)
        return previous.apply(changes, snapshot.presentationRevision)
            .takeIf { it.itemCount == snapshot.itemCount }
    }

    private suspend fun readAggregate(
        state: TimelineDayStateEntity,
        snapshot: TimelinePresentationSnapshot,
    ): TimelineDayIndex? {
        val rows = dao.dayRows()
        counters.navigationAggregateQueries.incrementAndGet()
        counters.navigationAggregateRows.addAndGet(rows.size.toLong())
        readObserver().reached(TimelineGenerationReadBoundary.AFTER_NAVIGATION_AGGREGATE)
        if (dao.dayState() != state || !dao.presentationSnapshot().matches(snapshot)) return null
        return rows.toIndex(snapshot.presentationRevision, state.timeZoneId)
            .takeIf { it.itemCount == snapshot.itemCount }
    }

    private suspend fun rebuild(
        query: TimelineQuery,
        snapshot: TimelinePresentationSnapshot,
    ): TimelineDayIndex {
        cached = null
        cachedAccessEpoch = null
        val builder = TimelineDayIndex.Builder(snapshot.presentationRevision, query.timeZoneId)
        val zone = query.zoneId()
        var after: TimelineSeekRow? = null
        var count = 0
        var previousEpochDay = Long.MIN_VALUE
        while (count < snapshot.itemCount) {
            currentCoroutineContext().ensureActive()
            val expectedRows = minOf(TIMELINE_SEEK_STRIDE, snapshot.itemCount - count)
            val batch = after?.let { previous ->
                dao.navigationAfter(
                    snapshot.presentationRevision,
                    descendingTimelineComponent(previous.timelineInstant),
                    descendingTimelineComponent(previous.dateAdded),
                    previous.volumeName,
                    previous.kind,
                    descendingTimelineComponent(previous.mediaStoreId),
                    expectedRows,
                )
            } ?: dao.navigationStart(snapshot.presentationRevision, expectedRows)
            if (batch.size != expectedRows) throw TimelineGenerationChangedException
            counters.navigationQueries.incrementAndGet()
            counters.navigationScalarRows.addAndGet(batch.size.toLong())
            for (row in batch) {
                val epochDay = Instant.ofEpochMilli(row.timelineInstant).atZone(zone).toLocalDate().toEpochDay()
                if (epochDay < previousEpochDay) throw UnsupportedTimelineDateOrderException
                builder.append(epochDay, 1)
                previousEpochDay = epochDay
                count++
            }
            readObserver().reached(TimelineGenerationReadBoundary.AFTER_NAVIGATION_BATCH)
            if (!dao.presentationSnapshot().matches(snapshot)) throw TimelineGenerationChangedException
            after = batch.last()
        }
        if (count != snapshot.itemCount || !dao.presentationSnapshot().matches(snapshot)) {
            throw TimelineGenerationChangedException
        }
        val index = builder.build()
        val rows = (0 until index.size).map { day ->
            TimelineDayAggregateEntity(
                index.epochDay(day),
                index.count(day),
                snapshot.presentationRevision,
            )
        }
        if (!dao.publishDayRows(
                snapshot.presentationRevision,
                snapshot.accessEpoch,
                snapshot.itemCount,
                query.timeZoneId,
                rows,
            )
        ) throw TimelineGenerationChangedException
        return index
    }
}

private fun TimelineDayStateEntity?.readyFor(
    query: TimelineQuery,
    snapshot: TimelinePresentationSnapshot,
): Boolean = this != null && status == TimelineSeekStatus.READY &&
    presentationRevision == snapshot.presentationRevision && accessEpoch == snapshot.accessEpoch &&
    itemCount == snapshot.itemCount && timeZoneId == query.timeZoneId && baseRevision <= presentationRevision

private fun List<TimelineDayAggregateEntity>.toIndex(revision: Long, timeZoneId: String): TimelineDayIndex =
    TimelineDayIndex.Builder(revision, timeZoneId).also { builder ->
        forEach { row -> if (row.itemCount > 0) builder.append(row.epochDay, row.itemCount) }
    }.build()

private fun TimelineDayIndex.apply(
    changes: List<TimelineDayAggregateEntity>,
    revision: Long,
): TimelineDayIndex {
    val builder = TimelineDayIndex.Builder(revision, timeZoneId)
    var oldIndex = 0
    var changeIndex = 0
    while (oldIndex < size || changeIndex < changes.size) {
        val oldDay = if (oldIndex < size) epochDay(oldIndex) else Long.MAX_VALUE
        val changedDay = changes.getOrNull(changeIndex)?.epochDay ?: Long.MAX_VALUE
        when {
            oldDay < changedDay -> builder.append(oldDay, count(oldIndex++))
            changedDay < oldDay -> {
                val change = changes[changeIndex++]
                if (change.itemCount > 0) builder.append(change.epochDay, change.itemCount)
            }
            else -> {
                val change = changes[changeIndex++]
                oldIndex++
                if (change.itemCount > 0) builder.append(change.epochDay, change.itemCount)
            }
        }
    }
    return builder.build()
}
