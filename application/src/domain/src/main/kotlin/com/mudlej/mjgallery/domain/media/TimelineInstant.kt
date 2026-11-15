package com.mudlej.mjgallery.domain.media

import java.time.ZoneId

data class EmbeddedCaptureDate(val instantMillis: Long, val weak: Boolean)

data class TimelineDateSources(
    val dateTakenMillis: Long,
    val dateModifiedSeconds: Long,
    val dateAddedSeconds: Long,
    val displayName: String,
    val embedded: EmbeddedCaptureDate? = null,
)

const val TIMELINE_DATE_RULE_VERSION = 1

fun timelineInstant(sources: TimelineDateSources, nowMillis: Long, zone: ZoneId): Long {
    val latest = if (nowMillis > Long.MAX_VALUE - FUTURE_SLACK_MILLIS) Long.MAX_VALUE
    else nowMillis + FUTURE_SLACK_MILLIS

    fun plausible(value: Long?, earliest: Long = 1L): Long? = value?.takeIf { it in earliest..latest }

    plausible(sources.dateTakenMillis)?.let { return it }
    val embedded = sources.embedded
    if (embedded != null && !embedded.weak) plausible(embedded.instantMillis)?.let { return it }
    val modified = plausible(secondsToMillis(sources.dateModifiedSeconds), EARLIEST_FILE_DATE_MILLIS)
    val added = plausible(secondsToMillis(sources.dateAddedSeconds), EARLIEST_FILE_DATE_MILLIS)
    val fileTime = if (modified != null && added != null) minOf(modified, added) else modified ?: added
    plausible(fileNameInstant(sources.displayName, zone, fileTime), EARLIEST_FILE_DATE_MILLIS)?.let { return it }
    if (embedded != null && embedded.weak) plausible(embedded.instantMillis)?.let { return it }
    return fileTime ?: secondsToMillis(sources.dateAddedSeconds) ?: 0L
}

private fun secondsToMillis(seconds: Long): Long? = when {
    seconds <= 0L -> null
    seconds > Long.MAX_VALUE / 1_000L -> Long.MAX_VALUE
    else -> seconds * 1_000L
}

internal const val FUTURE_SLACK_MILLIS = 86_400_000L
private const val EARLIEST_FILE_DATE_MILLIS = 631_152_000_000L
