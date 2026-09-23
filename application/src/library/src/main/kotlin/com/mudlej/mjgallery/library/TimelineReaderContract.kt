package com.mudlej.mjgallery.library

import androidx.paging.PagingData
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow

internal const val PREVIEW_NEIGHBOR_READ_LIMIT = 1_000

interface TimelineReader {
    suspend fun open(
        query: TimelineQuery,
        target: TimelineTarget = TimelineTarget.Start,
    ): Either<TimelineReaderFailure, TimelineGeneration>

    suspend fun prepareNavigation(query: TimelineQuery): Either<TimelineReaderFailure, com.mudlej.mjgallery.domain.media.TimelineDayIndex>

    fun counters(): TimelineReaderCounters
}

enum class PreviewNeighborSide { NEXT, PREVIOUS }

interface TimelineWarmupReader {
    suspend fun neighbors(query: TimelineQuery, revision: Long, anchor: TimelinePosition,
        side: PreviewNeighborSide, limit: Int): Either<TimelineReaderFailure, List<MediaTile>>
}

enum class TimelineReaderFailure {
    NOT_READY,
    STALE_GENERATION,
    DATABASE_BUSY,
    DATABASE_IO,
    DATABASE_FULL,
    DATABASE_UNAVAILABLE,
    UNSUPPORTED_DATE_ORDER,
}

data class TimelineReaderSnapshot(
    val query: TimelineQuery,
    val presentationRevision: Long,
    val itemCount: Int,
) {
    init {
        require(presentationRevision >= 0L)
        require(itemCount >= 0)
    }
}

sealed interface TimelineTarget {
    data object Start : TimelineTarget
    data object End : TimelineTarget

    data class Ordinal(val value: Int, val snapshot: TimelineReaderSnapshot) : TimelineTarget {
        init {
            require(value in 0 until snapshot.itemCount)
        }
    }

    data class Fraction(val value: Double) : TimelineTarget {
        init {
            require(value in 0.0..1.0)
        }
    }

    data class Date(val epochDay: Long) : TimelineTarget {
        init {
            LocalDate.ofEpochDay(epochDay)
        }
    }

    data class Media(val key: MediaKey, val fallbackPosition: TimelinePosition) : TimelineTarget {
        init {
            require(fallbackPosition.key == key)
        }
    }
}

data class TimelineResolvedTarget(
    val position: TimelinePosition,
    val globalOrdinal: Int,
    val snapshot: TimelineReaderSnapshot,
) {
    init {
        require(globalOrdinal in 0 until snapshot.itemCount)
    }
}

class TimelineGeneration(
    val snapshot: TimelineReaderSnapshot,
    val resolvedTarget: TimelineResolvedTarget?,
    val pages: Flow<PagingData<TimelinePageItem>>,
    val initialItems: List<TimelinePageItem> = emptyList(),
) {
    val query: TimelineQuery get() = snapshot.query
    val presentationRevision: Long get() = snapshot.presentationRevision
    val itemCount: Int get() = snapshot.itemCount

    init {
        require((resolvedTarget == null) == (itemCount == 0))
        require(resolvedTarget == null || resolvedTarget.snapshot == snapshot)
        require(initialItems.size <= DEEP_TIMELINE_PAGE_SIZE)
        require(initialItems.all { it.presentationRevision == presentationRevision && it.globalOrdinal in 0 until itemCount })
        require(initialItems.zipWithNext().all { (a, b) -> b.globalOrdinal == a.globalOrdinal + 1 })
        require(initialItems.isEmpty() || initialItems.any {
            it.position == resolvedTarget?.position && it.globalOrdinal == resolvedTarget?.globalOrdinal
        })
    }
}

data class TimelineReaderCounters(
    val generationsOpened: Long,
    val semanticTargetsResolved: Long,
    val pageLoads: Long,
    val pageRowsRead: Long,
    val invalidPageLoads: Long,
    val sqlitePageErrors: Long,
    val dirtySeekRebuilds: Long,
    val seekRebuildRowsScanned: Long,
    val localSeekRowsScanned: Long,
    val navigationBuilds: Long = 0,
    val navigationQueries: Long = 0,
    val navigationScalarRows: Long = 0,
    val navigationAggregateQueries: Long = 0,
    val navigationAggregateRows: Long = 0,
    val navigationDeltaQueries: Long = 0,
    val navigationDeltaRows: Long = 0,
    val activePagingObservers: Long = 0,
    val peakPagingObservers: Long = 0,
    val activePageLoads: Long = 0,
    val peakPageLoads: Long = 0,
    val activePageRows: Long = 0,
    val peakPageRows: Long = 0,
)
