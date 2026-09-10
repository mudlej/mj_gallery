package com.mudlej.mjgallery.feature.browse

import arrow.core.right
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.library.TimelineReader
import java.time.Instant
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.feature.browse.TimelineScreenState
import com.mudlej.mjgallery.feature.browse.TimelineNavigationRequest
import com.mudlej.mjgallery.feature.browse.TimelineNavigationPosition

internal abstract class SingleDayTimelineReader(private val instant: Long = 1_000L) : TimelineReader {
    protected open val presentationRevision = 7L
    protected open val itemCount = 100

    override suspend fun prepareNavigation(query: TimelineQuery) =
        TimelineDayIndex.Builder(presentationRevision, query.timeZoneId).apply {
            append(
                Instant.ofEpochMilli(instant).atZone(query.zoneId()).toLocalDate().toEpochDay(),
                itemCount,
            )
        }.build().right()
}

internal fun TimelineViewModel.requestOrdinal(ordinal: Int) {
    val content = presentation.value.state as TimelineScreenState.Content
    val index = requireNotNull(content.navigationIndex)
    val indices = if (content.generationIdentity.query.direction == TimelineDirection.NEWEST_FIRST) index.size - 1 downTo 0 else 0 until index.size
    var remaining = ordinal
    val day = indices.first { i ->
        if (remaining < index.count(i)) true else { remaining -= index.count(i); false }
    }
    navigate(TimelineNavigationRequest(System.nanoTime(), content.generationIdentity, content.presentationRevision,
        TimelineNavigationPosition(index.epochDay(day), ordinal, 0, false)))
}
