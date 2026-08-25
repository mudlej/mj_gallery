package com.mudlej.mjgallery.domain.media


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
)

data class TimelinePosition(
    val timelineInstant: Long,
    val dateAdded: Long,
    val key: MediaKey,
)


fun timelineInstant(dateTaken: Long, dateAdded: Long): Long {
    require(dateTaken >= 0L) { "DATE_TAKEN must not be negative" }
    require(dateAdded >= 0L) { "DATE_ADDED must not be negative" }
    if (dateTaken > 0L) return dateTaken
    if (dateAdded > Long.MAX_VALUE / 1_000L) return Long.MAX_VALUE
    return dateAdded * 1_000L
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
