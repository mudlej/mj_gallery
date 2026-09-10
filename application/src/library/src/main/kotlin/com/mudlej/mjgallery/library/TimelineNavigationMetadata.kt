package com.mudlej.mjgallery.library

import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.library.db.TIMELINE_SEEK_STRIDE
import com.mudlej.mjgallery.library.db.TimelineDao
import com.mudlej.mjgallery.library.db.TimelinePresentationSnapshot
import com.mudlej.mjgallery.library.db.TimelineSeekRow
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
                    it.itemCount == snapshot.itemCount
            }?.let { return@withContext it }

            cached = null
            counters.navigationBuilds.incrementAndGet()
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
                        expectedRevision = snapshot.presentationRevision,
                        timelineSortInstant = descendingTimelineComponent(previous.timelineInstant),
                        dateAddedSortValue = descendingTimelineComponent(previous.dateAdded),
                        volumeName = previous.volumeName,
                        kind = previous.kind,
                        mediaStoreIdSortValue = descendingTimelineComponent(previous.mediaStoreId),
                        limit = expectedRows,
                    )
                } ?: dao.navigationStart(snapshot.presentationRevision, expectedRows)
                if (batch.size != expectedRows) throw TimelineGenerationChangedException
                counters.navigationQueries.incrementAndGet()
                counters.navigationScalarRows.addAndGet(batch.size.toLong())
                for (row in batch) {
                    val epochDay = Instant.ofEpochMilli(row.timelineInstant)
                        .atZone(zone)
                        .toLocalDate()
                        .toEpochDay()
                    if (epochDay < previousEpochDay) throw UnsupportedTimelineDateOrderException
                    builder.append(epochDay, 1)
                    previousEpochDay = epochDay
                    count++
                }
                readObserver().reached(TimelineGenerationReadBoundary.AFTER_NAVIGATION_BATCH)
                if (!dao.presentationSnapshot().matches(snapshot)) {
                    throw TimelineGenerationChangedException
                }
                after = batch.last()
            }
            if (count != snapshot.itemCount || !dao.presentationSnapshot().matches(snapshot)) {
                throw TimelineGenerationChangedException
            }
            builder.build().also { cached = it }
        }
    }
}
