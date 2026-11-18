package com.mudlej.mjgallery.domain.media

import java.time.Instant
import java.time.ZoneId

data class EmbeddedCaptureDate(val localMillis: Long, val weak: Boolean, val offsetSeconds: Int? = null)

data class TimelineDateSources(
    val dateTakenMillis: Long,
    val dateModifiedSeconds: Long,
    val dateAddedSeconds: Long,
    val displayName: String,
    val embedded: EmbeddedCaptureDate? = null,
)

const val TIMELINE_DATE_RULE_VERSION = 2

val LOCAL_CAPTURE_ZONE: ZoneId = ZoneId.of("UTC")

fun localCaptureEpochDay(localMillis: Long): Long = Math.floorDiv(localMillis, DAY_MILLIS)

fun localCaptureMillis(absoluteMillis: Long, zone: ZoneId): Long {
    val offset = zone.rules.getOffset(Instant.ofEpochMilli(absoluteMillis)).totalSeconds * 1_000L
    if (offset > 0L && absoluteMillis > Long.MAX_VALUE - offset) return Long.MAX_VALUE
    return (absoluteMillis + offset).coerceAtLeast(0L)
}

fun timelineInstant(sources: TimelineDateSources, nowMillis: Long, zone: ZoneId): Long {
    val latest = withSlack(nowMillis)
    val latestLocal = withSlack(localCaptureMillis(nowMillis, zone))

    fun plausible(value: Long?, earliest: Long = 1L): Long? = value?.takeIf { it in earliest..latest }
    fun plausibleLocal(value: Long?, earliest: Long = 1L): Long? = value?.takeIf { it in earliest..latestLocal }

    val embedded = sources.embedded
    if (embedded != null && !embedded.weak) plausibleLocal(embedded.localMillis)?.let { return it }
    plausible(sources.dateTakenMillis)?.let { taken ->
        val wall = dateTimeName(sources.displayName, zone)?.takeIf { it.wallClock }?.localMillis
            ?.takeIf { plausibleLocal(it, EARLIEST_FILE_DATE_MILLIS) != null && it - taken in WALL_CLOCK_GAP }
        return wall ?: localCaptureMillis(taken, zone)
    }
    val modified = plausible(secondsToMillis(sources.dateModifiedSeconds), EARLIEST_FILE_DATE_MILLIS)
    val added = plausible(secondsToMillis(sources.dateAddedSeconds), EARLIEST_FILE_DATE_MILLIS)
    val fileTime = if (modified != null && added != null) minOf(modified, added) else modified ?: added
    plausibleLocal(fileNameTime(sources.displayName, zone, fileTime)?.localMillis, EARLIEST_FILE_DATE_MILLIS)?.let { return it }
    if (embedded != null && embedded.weak) plausibleLocal(embedded.localMillis)?.let { return it }
    return localCaptureMillis(fileTime ?: secondsToMillis(sources.dateAddedSeconds) ?: return 0L, zone)
}

private fun withSlack(millis: Long): Long =
    if (millis > Long.MAX_VALUE - FUTURE_SLACK_MILLIS) Long.MAX_VALUE else millis + FUTURE_SLACK_MILLIS

private fun secondsToMillis(seconds: Long): Long? = when {
    seconds <= 0L -> null
    seconds > Long.MAX_VALUE / 1_000L -> Long.MAX_VALUE
    else -> seconds * 1_000L
}

internal const val FUTURE_SLACK_MILLIS = 86_400_000L
private const val DAY_MILLIS = 86_400_000L
private const val EARLIEST_FILE_DATE_MILLIS = 631_152_000_000L
private val WALL_CLOCK_GAP = -(12L * 3_600_000L + 60_000L)..(14L * 3_600_000L + 60_000L)
