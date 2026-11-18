package com.mudlej.mjgallery.domain.media

import java.time.Instant
import java.time.ZoneId

enum class MediaSortField(val grouped: Boolean) {
    DATE_TAKEN(true),
    DATE_ADDED(true),
    NAME(false),
    SIZE(false),
}

const val UNGROUPED_SECTION_DAY = 0L

const val NAME_SORT_KEY_VERSION = "1"

private const val MAX_DATE_ADDED_SECONDS = 253_402_300_799L

fun mediaNameSortKey(displayName: String): String {
    val lower = displayName.lowercase(java.util.Locale.ROOT)
    val key = StringBuilder(lower.length + 8).append(NAME_SORT_KEY_VERSION)
    val digits = StringBuilder()
    var index = 0
    fun flush() {
        if (digits.isEmpty()) return
        var start = 0
        while (start < digits.length && digits[start] == '0') start++
        val value = digits.substring(start)
        val length = value.length.coerceAtMost(99)
        if (length < 10) key.append('0')
        key.append(length).append(value)
        digits.setLength(0)
    }
    while (index < lower.length) {
        val char = lower[index]
        val paired = Character.isHighSurrogate(char) && index + 1 < lower.length && Character.isLowSurrogate(lower[index + 1])
        val codePoint = when {
            paired -> Character.toCodePoint(char, lower[index + 1])
            Character.isSurrogate(char) -> 0xFFFD
            else -> char.code
        }
        index += if (paired) 2 else 1
        val digit = Character.digit(codePoint, 10)
        if (digit >= 0) {
            digits.append('0' + digit)
        } else {
            flush()
            key.appendCodePoint(codePoint)
        }
    }
    flush()
    return key.toString()
}

fun compareNameSortKeys(left: String, right: String): Int {
    var i = 0
    var j = 0
    while (i < left.length && j < right.length) {
        val a = left.codePointAt(i)
        val b = right.codePointAt(j)
        if (a != b) return a.compareTo(b)
        i += Character.charCount(a)
        j += Character.charCount(b)
    }
    return (left.length - i).compareTo(right.length - j)
}

fun MediaSortField.dayZoneId(deviceZoneId: String): String =
    if (this == MediaSortField.DATE_TAKEN) LOCAL_CAPTURE_ZONE.id else deviceZoneId

fun MediaSortField.sectionDay(position: TimelinePosition, zone: ZoneId): Long = when (this) {
    MediaSortField.DATE_TAKEN -> localCaptureEpochDay(position.timelineInstant)
    MediaSortField.DATE_ADDED -> Instant.ofEpochSecond(position.dateAdded.coerceAtMost(MAX_DATE_ADDED_SECONDS))
        .atZone(zone).toLocalDate().toEpochDay()
    MediaSortField.NAME, MediaSortField.SIZE -> UNGROUPED_SECTION_DAY
}

fun MediaTile.position(field: MediaSortField): TimelinePosition = TimelinePosition(
    timelineInstant, dateAdded, key,
    size = if (field == MediaSortField.SIZE) size else 0L,
    nameSortKey = if (field == MediaSortField.NAME) mediaNameSortKey(displayName) else "",
)

fun mediaPositionComparator(field: MediaSortField, direction: TimelineDirection): Comparator<TimelinePosition> {
    val default = when (field) {
        MediaSortField.DATE_TAKEN -> TimelinePositionComparator
        MediaSortField.DATE_ADDED -> compareByDescending<TimelinePosition> { it.dateAdded }
            .thenByDescending { it.timelineInstant }.then(KeyOrder)
        MediaSortField.NAME -> Comparator<TimelinePosition> { a, b -> compareNameSortKeys(a.nameSortKey, b.nameSortKey) }
            .then(KeyOrder)
        MediaSortField.SIZE -> compareByDescending<TimelinePosition> { it.size }.then(KeyOrder.reversed())
    }
    return if (direction == TimelineDirection.NEWEST_FIRST) default else default.reversed()
}

private val KeyOrder: Comparator<TimelinePosition> = compareBy<TimelinePosition> { it.key.volumeName }
    .thenBy { it.key.kind }.thenByDescending { it.key.mediaStoreId }
