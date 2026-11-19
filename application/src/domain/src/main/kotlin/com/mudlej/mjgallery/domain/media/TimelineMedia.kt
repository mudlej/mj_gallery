package com.mudlej.mjgallery.domain.media

import java.time.ZoneId

data class MediaTile(
    val key: MediaKey,
    val displayName: String,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val durationMillis: Long,
    val timelineInstant: Long,
    val dateAdded: Long,
    val generationModified: Long,
    val size: Long,
    val readContext: MediaReadContext = MediaReadContext.ACTIVE,
    val trashPosition: TrashPosition? = null,
)

data class TimelinePosition(
    val timelineInstant: Long,
    val dateAdded: Long,
    val key: MediaKey,
    val size: Long = 0L,
    val nameSortKey: String = "",
) {
    init {
        require(timelineInstant >= 0L)
        require(dateAdded >= 0L)
    }
}

enum class TimelineDirection { NEWEST_FIRST, OLDEST_FIRST }

data class TimelineQuery(
    val direction: TimelineDirection,
    val timeZoneId: String,
    val field: MediaSortField = MediaSortField.DATE_TAKEN,
) {
    private val resolvedZoneId: ZoneId

    val dayZoneId: String get() = this.field.dayZoneId(timeZoneId)

    init {
        require(timeZoneId.isNotBlank())
        resolvedZoneId = ZoneId.of(timeZoneId)
    }

    fun zoneId(): ZoneId = if (field == MediaSortField.DATE_TAKEN) LOCAL_CAPTURE_ZONE else resolvedZoneId

    fun sectionDay(position: TimelinePosition): Long = field.sectionDay(position, resolvedZoneId)
}

data class TimelinePageItem(
    val media: MediaTile,
    val position: TimelinePosition,
    val globalOrdinal: Int,
    val presentationRevision: Long,
    val epochDay: Long,
    val startsEpochDay: Boolean,
) {
    init {
        require(media.key == position.key)
        require(media.timelineInstant == position.timelineInstant)
        require(media.dateAdded == position.dateAdded)
        require(globalOrdinal >= 0)
        require(presentationRevision >= 0L)
    }
}

object TimelinePositionComparator : Comparator<TimelinePosition> {
    override fun compare(left: TimelinePosition, right: TimelinePosition): Int {
        var comparison = right.timelineInstant.compareTo(left.timelineInstant)
        if (comparison != 0) return comparison
        comparison = right.dateAdded.compareTo(left.dateAdded)
        if (comparison != 0) return comparison
        comparison = left.key.volumeName.compareTo(right.key.volumeName)
        if (comparison != 0) return comparison
        comparison = left.key.kind.compareTo(right.key.kind)
        if (comparison != 0) return comparison
        return right.key.mediaStoreId.compareTo(left.key.mediaStoreId)
    }
}

object OldestTimelinePositionComparator : Comparator<TimelinePosition> {
    override fun compare(left: TimelinePosition, right: TimelinePosition): Int {
        var comparison = left.timelineInstant.compareTo(right.timelineInstant)
        if (comparison != 0) return comparison
        comparison = left.dateAdded.compareTo(right.dateAdded)
        if (comparison != 0) return comparison
        comparison = right.key.volumeName.compareTo(left.key.volumeName)
        if (comparison != 0) return comparison
        comparison = right.key.kind.compareTo(left.key.kind)
        if (comparison != 0) return comparison
        return left.key.mediaStoreId.compareTo(right.key.mediaStoreId)
    }
}

fun timelinePositionComparator(direction: TimelineDirection): Comparator<TimelinePosition> =
    when (direction) {
        TimelineDirection.NEWEST_FIRST -> TimelinePositionComparator
        TimelineDirection.OLDEST_FIRST -> OldestTimelinePositionComparator
    }
