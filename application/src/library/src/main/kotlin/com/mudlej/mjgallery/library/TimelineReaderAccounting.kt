package com.mudlej.mjgallery.library

import androidx.paging.PagingConfig
import java.util.concurrent.atomic.AtomicLong

internal val DEEP_TIMELINE_PAGING_CONFIG = PagingConfig(
    pageSize = DEEP_TIMELINE_PAGE_SIZE,
    initialLoadSize = DEEP_TIMELINE_PAGE_SIZE,
    prefetchDistance = DEEP_TIMELINE_PAGE_SIZE,
    maxSize = DEEP_TIMELINE_MAX_SIZE,
    enablePlaceholders = false,
)

internal class MutableTimelineReaderCounters {
    val generationsOpened = AtomicLong()
    val semanticTargetsResolved = AtomicLong()
    val pageLoads = AtomicLong()
    val pageRowsRead = AtomicLong()
    val invalidPageLoads = AtomicLong()
    val sqlitePageErrors = AtomicLong()
    val dirtySeekRebuilds = AtomicLong()
    val seekRebuildRowsScanned = AtomicLong()
    val localSeekRowsScanned = AtomicLong()
    val navigationBuilds = AtomicLong()
    val navigationQueries = AtomicLong()
    val navigationScalarRows = AtomicLong()
    val navigationAggregateQueries = AtomicLong()
    val navigationAggregateRows = AtomicLong()
    val navigationDeltaQueries = AtomicLong()
    val navigationDeltaRows = AtomicLong()
    val activePagingObservers = AtomicLong()
    val peakPagingObservers = AtomicLong()
    val activePageLoads = AtomicLong()
    val peakPageLoads = AtomicLong()
    val activePageRows = AtomicLong()
    val peakPageRows = AtomicLong()

    fun observerOpened() = activePagingObservers.incrementAndGet().also {
        peakPagingObservers.accumulateAndGet(it, ::maxOf)
    }

    fun observerClosed() {
        check(activePagingObservers.decrementAndGet() >= 0)
    }

    fun loadStarted() = activePageLoads.incrementAndGet().also {
        peakPageLoads.accumulateAndGet(it, ::maxOf)
    }

    fun loadFinished() {
        check(activePageLoads.decrementAndGet() >= 0)
    }

    fun rowsStarted(count: Int) {
        val active = activePageRows.addAndGet(count.toLong())
        peakPageRows.accumulateAndGet(active, ::maxOf)
    }

    fun rowsFinished(count: Int) {
        check(activePageRows.addAndGet(-count.toLong()) >= 0)
    }

    fun snapshot() = TimelineReaderCounters(
        generationsOpened = generationsOpened.get(),
        semanticTargetsResolved = semanticTargetsResolved.get(),
        pageLoads = pageLoads.get(),
        pageRowsRead = pageRowsRead.get(),
        invalidPageLoads = invalidPageLoads.get(),
        sqlitePageErrors = sqlitePageErrors.get(),
        dirtySeekRebuilds = dirtySeekRebuilds.get(),
        seekRebuildRowsScanned = seekRebuildRowsScanned.get(),
        localSeekRowsScanned = localSeekRowsScanned.get(),
        navigationBuilds = navigationBuilds.get(),
        navigationQueries = navigationQueries.get(),
        navigationScalarRows = navigationScalarRows.get(),
        navigationAggregateQueries = navigationAggregateQueries.get(),
        navigationAggregateRows = navigationAggregateRows.get(),
        navigationDeltaQueries = navigationDeltaQueries.get(),
        navigationDeltaRows = navigationDeltaRows.get(),
        activePagingObservers = activePagingObservers.get(),
        peakPagingObservers = peakPagingObservers.get(),
        activePageLoads = activePageLoads.get(),
        peakPageLoads = peakPageLoads.get(),
        activePageRows = activePageRows.get(),
        peakPageRows = peakPageRows.get(),
    )
}

internal const val DEEP_TIMELINE_PAGE_SIZE = 60
internal const val DEEP_TIMELINE_MAX_SIZE = 300
