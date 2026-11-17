package com.mudlej.mjgallery.library.db

import com.mudlej.mjgallery.domain.media.MediaAccessScope
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

internal sealed interface TimelineDayAdvance {
    data object Dirty : TimelineDayAdvance
    data object Unchanged : TimelineDayAdvance
    data class Delta(
        val previousTimelineInstants: List<Long>,
        val nextTimelineInstants: List<Long>,
    ) : TimelineDayAdvance
}

internal suspend fun LibraryProjectionDao.gateAccessTransaction(
    scope: MediaAccessScope,
    reselected: Boolean,
): Boolean {
    val current = accessState() ?: return false
    if (!reselected && current.imageGrant == scope.images && current.videoGrant == scope.videos) return false
    beginScopeReplacement(scope)
    return true
}

internal suspend fun LibraryProjectionDao.beginScopeReplacementTransaction(
    scope: MediaAccessScope,
): Long {
    val previous = accessState()
    val previousEpoch = previous?.accessEpoch ?: 0L
    check(previousEpoch < Long.MAX_VALUE) { "Access epoch exhausted" }
    val epoch = previousEpoch + 1L
    val presentationChanged = previous != null && (
        previous.imageGrant != scope.images ||
            previous.videoGrant != scope.videos ||
            previous.phase != AccessPhase.EVALUATING ||
            previous.timelineItemCount != 0
        )
    val presentationRevision = if (presentationChanged) {
        requireNotNull(previous).nextPresentationRevision()
    } else {
        previous?.presentationRevision ?: 0L
    }
    writeAccessState(
        AccessStateEntity(
            imageGrant = scope.images,
            videoGrant = scope.videos,
            accessEpoch = epoch,
            phase = AccessPhase.EVALUATING,
            diagnosticId = null,
            presentationRevision = presentationRevision,
            timelineItemCount = 0,
            albumMetadataReady = false,
        ),
    )
    writeTimelineSeekState(
        TimelineSeekStateEntity(
            presentationRevision = presentationRevision,
            accessEpoch = epoch,
            itemCount = 0,
            stride = TIMELINE_SEEK_STRIDE,
            status = TimelineSeekStatus.DIRTY,
        ),
    )
    writeTimelineDayState(
        TimelineDayStateEntity(
            presentationRevision = presentationRevision,
            accessEpoch = epoch,
            itemCount = 0,
            timeZoneId = "",
            baseRevision = presentationRevision,
            status = TimelineSeekStatus.DIRTY,
        ),
    )
    return epoch
}

internal suspend fun LibraryProjectionDao.advancePresentationRevisionTransaction(
    dayAdvance: TimelineDayAdvance,
) {
    val current = requireNotNull(accessState()) { "Presentation metadata requires access state" }
    val nextRevision = current.nextPresentationRevision()
    val itemCount = timelineCount()
    advanceTimelineDayState(current, nextRevision, itemCount, dayAdvance)
    check(
        writePresentationMetadata(
            expectedRevision = current.presentationRevision,
            nextRevision = nextRevision,
            itemCount = itemCount,
        ) == 1,
    ) { "Presentation revision changed inside transaction" }
    writeTimelineSeekState(
        TimelineSeekStateEntity(
            presentationRevision = nextRevision,
            accessEpoch = current.accessEpoch,
            itemCount = itemCount,
            stride = TIMELINE_SEEK_STRIDE,
            status = TimelineSeekStatus.DIRTY,
        ),
    )
}

private suspend fun LibraryProjectionDao.advanceTimelineDayState(
    current: AccessStateEntity,
    nextRevision: Long,
    itemCount: Int,
    advance: TimelineDayAdvance,
) {
    val state = timelineDayState()
    val ready = state?.takeIf {
        it.status == TimelineSeekStatus.READY &&
            it.presentationRevision == current.presentationRevision &&
            it.accessEpoch == current.accessEpoch &&
            it.itemCount == current.timelineItemCount &&
            it.timeZoneId.isNotEmpty()
    }
    val advanced = when (advance) {
        TimelineDayAdvance.Dirty -> false
        TimelineDayAdvance.Unchanged -> ready != null && itemCount == current.timelineItemCount
        is TimelineDayAdvance.Delta -> ready != null && applyTimelineDayDelta(
            requireNotNull(ready),
            current.timelineItemCount,
            nextRevision,
            itemCount,
            advance,
        )
    }
    writeTimelineDayState(
        if (advanced) {
            requireNotNull(ready).copy(
                presentationRevision = nextRevision,
                itemCount = itemCount,
            )
        } else {
            TimelineDayStateEntity(
                presentationRevision = nextRevision,
                accessEpoch = current.accessEpoch,
                itemCount = itemCount,
                timeZoneId = state?.timeZoneId.orEmpty(),
                baseRevision = state?.baseRevision ?: nextRevision,
                status = TimelineSeekStatus.DIRTY,
            )
        },
    )
}

private suspend fun LibraryProjectionDao.applyTimelineDayDelta(
    state: TimelineDayStateEntity,
    previousItemCount: Int,
    nextRevision: Long,
    nextItemCount: Int,
    delta: TimelineDayAdvance.Delta,
): Boolean {
    if (previousItemCount.toLong() - delta.previousTimelineInstants.size +
        delta.nextTimelineInstants.size != nextItemCount.toLong()
    ) return false
    val zone = try {
        ZoneId.of(state.timeZoneId)
    } catch (_: DateTimeException) {
        return false
    }
    val windows = backwardDateWindows(zone)
    if (windows.isNotEmpty() && (delta.previousTimelineInstants.asSequence() + delta.nextTimelineInstants).any { instant ->
            windows.any { instant in it }
        }
    ) return false
    val rules = zone.rules
    val changes = LinkedHashMap<Long, Int>()
    fun count(instant: Long, change: Int) {
        val day = Math.floorDiv(instant + rules.getOffset(Instant.ofEpochMilli(instant)).totalSeconds * 1_000L, DAY_MILLIS)
        changes[day] = (changes[day] ?: 0) + change
    }
    delta.previousTimelineInstants.forEach { count(it, -1) }
    delta.nextTimelineInstants.forEach { count(it, 1) }
    val changed = changes.filterValues { it != 0 }
    val existing = HashMap<Long, Int>(changed.size)
    changed.keys.chunked(DAY_CHUNK).forEach { days -> timelineDays(days).forEach { existing[it.epochDay] = it.itemCount } }
    val updated = ArrayList<TimelineDayAggregateEntity>(changed.size)
    for ((day, change) in changed) {
        val count = (existing[day] ?: 0).toLong() + change
        if (count !in 0..Int.MAX_VALUE.toLong()) return false
        updated += TimelineDayAggregateEntity(day, count.toInt(), nextRevision)
    }
    if (updated.isNotEmpty()) upsertTimelineDays(updated)
    return true
}

private fun backwardDateWindows(zone: ZoneId): List<LongRange> = zone.rules.transitions
    .filter { it.dateTimeBefore.toLocalDate() > it.dateTimeAfter.toLocalDate() && it.dateTimeBefore.toLocalTime() != LocalTime.MIDNIGHT }
    .map { transition ->
        val at = transition.toEpochSecond() * 1_000
        val before = transition.dateTimeBefore.toLocalTime().toNanoOfDay() / 1_000_000
        val after = DAY_MILLIS - transition.dateTimeAfter.toLocalTime().toNanoOfDay() / 1_000_000
        (at - before) until (at + after)
    }

private const val DAY_CHUNK = 900
private const val DAY_MILLIS = 86_400_000L
