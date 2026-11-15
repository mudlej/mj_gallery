package com.mudlej.mjgallery.library

import arrow.core.Either
import arrow.core.left
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery

class AlbumTimelineReader(
    val album: AlbumId,
    private val albums: AlbumReader,
    private val warmup: AlbumWarmupReader?,
) : TimelineReader, TimelineWarmupReader {
    override suspend fun open(query: TimelineQuery, target: TimelineTarget): Either<TimelineReaderFailure, TimelineGeneration> {
        var navigationIndex: TimelineDayIndex? = null
        val albumTarget = when (target) {
            TimelineTarget.Start -> AlbumContentTarget.Start
            TimelineTarget.End -> AlbumContentTarget.Ordinal(Int.MAX_VALUE)
            is TimelineTarget.Ordinal -> AlbumContentTarget.Ordinal(target.value)
            is TimelineTarget.Fraction -> AlbumContentTarget.Fraction(target.value)
            is TimelineTarget.Media -> AlbumContentTarget.Media(target.fallbackPosition, 0)
            is TimelineTarget.Date -> if (!query.field.grouped) AlbumContentTarget.Start else when (val days = prepareNavigation(query)) {
                is Either.Left -> return days
                is Either.Right -> {
                    navigationIndex = days.value
                    AlbumContentTarget.Ordinal(days.value.displayOrdinal(target.epochDay, query.direction))
                }
            }
        }
        val opened = when (val result = albums.openAlbum(album, query.timeZoneId, albumTarget, query.direction, query.field)) {
            is Either.Left -> return result.value.toTimelineFailure().left()
            is Either.Right -> result.value
        }
        if (opened.album != album || opened.timeZoneId != query.timeZoneId || navigationIndex?.let {
                it.presentationRevision != opened.presentationRevision || it.itemCount != opened.itemCount || it.timeZoneId != query.timeZoneId
            } == true) return TimelineReaderFailure.STALE_GENERATION.left()
        val snapshot = TimelineReaderSnapshot(query, opened.presentationRevision, opened.itemCount)
        if (target is TimelineTarget.Ordinal && target.snapshot != snapshot) return TimelineReaderFailure.STALE_GENERATION.left()
        return Either.Right(TimelineGeneration(
            snapshot = snapshot,
            resolvedTarget = opened.resolvedTarget?.let { TimelineResolvedTarget(it.position, it.globalOrdinal, snapshot) },
            pages = opened.pages,
            initialItems = opened.initialItems,
        ))
    }

    override suspend fun prepareNavigation(query: TimelineQuery): Either<TimelineReaderFailure, TimelineDayIndex> =
        albums.albumDays(album, query.timeZoneId, query.field).mapLeft { it.toTimelineFailure() }

    override fun counters() = TimelineReaderCounters(0, 0, 0, 0, 0, 0, 0, 0, 0)

    override suspend fun neighbors(query: TimelineQuery, revision: Long, anchor: TimelinePosition,
        side: PreviewNeighborSide, limit: Int): Either<TimelineReaderFailure, List<MediaTile>> =
        warmup?.neighbors(album, revision, anchor, side, limit, query.direction, query.field)?.mapLeft { it.toTimelineFailure() }
            ?: TimelineReaderFailure.NOT_READY.left()
}

internal fun TimelineDayIndex.displayOrdinal(epochDay: Long, direction: TimelineDirection): Int {
    var preceding = 0
    if (direction == TimelineDirection.NEWEST_FIRST) {
        for (index in size - 1 downTo 0) {
            if (epochDay(index) <= epochDay) break
            preceding += count(index)
        }
    } else {
        for (index in 0 until size) {
            if (epochDay(index) >= epochDay) break
            preceding += count(index)
        }
    }
    return preceding.coerceAtMost(itemCount - 1).coerceAtLeast(0)
}

internal fun AlbumReaderFailure.toTimelineFailure() = when (this) {
    AlbumReaderFailure.NOT_READY, AlbumReaderFailure.METADATA_BACKFILL_REQUIRED -> TimelineReaderFailure.NOT_READY
    AlbumReaderFailure.STALE_GENERATION -> TimelineReaderFailure.STALE_GENERATION
    AlbumReaderFailure.DATABASE_BUSY -> TimelineReaderFailure.DATABASE_BUSY
    AlbumReaderFailure.DATABASE_IO -> TimelineReaderFailure.DATABASE_IO
    AlbumReaderFailure.DATABASE_FULL -> TimelineReaderFailure.DATABASE_FULL
    AlbumReaderFailure.DATABASE_UNAVAILABLE -> TimelineReaderFailure.DATABASE_UNAVAILABLE
}
