package com.mudlej.mjgallery.domain.media

enum class TrashSortField(val grouped: Boolean) {
    DATE_DELETED(true),
    EXPIRING(false),
    DATE_TAKEN(true),
    SIZE(false),
    NAME(false),
}

data class TrashPosition(
    val trashedAtMillis: Long?,
    val key: MediaKey,
    val expiresAtSeconds: Long? = null,
    val timelineInstant: Long = 0L,
    val size: Long = 0L,
    val nameSortKey: String = "",
) {
    init { require(trashedAtMillis == null || trashedAtMillis >= 0) }
}

fun MediaTile.toTrashPosition(trashedAtMillis: Long?, expiresAtSeconds: Long?): TrashPosition =
    TrashPosition(trashedAtMillis, key, expiresAtSeconds, timelineInstant, size, mediaNameSortKey(displayName))

fun trashPositionComparator(
    field: TrashSortField,
    direction: TimelineDirection,
): Comparator<TrashPosition> = Comparator { left, right ->
    val reversed = direction == TimelineDirection.OLDEST_FIRST
    val value = when (field) {
        TrashSortField.DATE_DELETED -> compareKnownFirst(left.trashedAtMillis, right.trashedAtMillis, !reversed)
        TrashSortField.EXPIRING -> compareKnownFirst(left.expiresAtSeconds, right.expiresAtSeconds, reversed)
        TrashSortField.DATE_TAKEN -> directed(left.timelineInstant.compareTo(right.timelineInstant), !reversed)
        TrashSortField.SIZE -> directed(left.size.compareTo(right.size), !reversed)
        TrashSortField.NAME -> directed(compareNameSortKeys(left.nameSortKey, right.nameSortKey), reversed)
    }
    if (value != 0) value else TrashKeyOrder.compare(left.key, right.key)
}

fun trashPositionComparator(direction: TimelineDirection): Comparator<TrashPosition> =
    trashPositionComparator(TrashSortField.DATE_DELETED, direction)

val TrashKeyOrder: Comparator<MediaKey> = compareBy<MediaKey> { it.volumeName }.thenBy { it.kind.name }.thenBy { it.mediaStoreId }

private fun <T : Comparable<T>> compareKnownFirst(a: T?, b: T?, descending: Boolean): Int = when {
    a == null && b == null -> 0
    a == null -> 1
    b == null -> -1
    else -> directed(a.compareTo(b), descending)
}

private fun directed(ascending: Int, descending: Boolean) = if (descending) -ascending else ascending

private const val NONE = "-"

fun TrashPosition.savedFields(): ArrayList<String> = arrayListOf(
    trashedAtMillis?.toString() ?: NONE, expiresAtSeconds?.toString() ?: NONE, timelineInstant.toString(), size.toString(),
    nameSortKey,
)

fun trashPositionFromSaved(fields: List<String>?, key: MediaKey): TrashPosition? {
    if (fields == null || fields.size != 5) return null
    val trashed = if (fields[0] == NONE) null else fields[0].toLongOrNull()?.takeIf { it >= 0 } ?: return null
    val expires = if (fields[1] == NONE) null else fields[1].toLongOrNull() ?: return null
    val instant = fields[2].toLongOrNull() ?: return null
    val size = fields[3].toLongOrNull() ?: return null
    return TrashPosition(trashed, key, expires, instant, size, fields[4])
}
