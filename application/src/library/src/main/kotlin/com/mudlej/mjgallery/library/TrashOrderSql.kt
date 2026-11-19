package com.mudlej.mjgallery.library

import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TrashPosition
import com.mudlej.mjgallery.domain.media.TrashSortField

data class TrashDay(val field: TrashSortField, val start: Long?, val end: Long?) {
    init {
        require(field.grouped)
        require((start == null) == (end == null) && (start != null || field == TrashSortField.DATE_DELETED))
    }
}

fun TrashDay.contains(position: TrashPosition): Boolean {
    val value = when (field) {
        TrashSortField.DATE_DELETED -> position.trashedAtMillis
        TrashSortField.DATE_TAKEN -> position.timelineInstant
        else -> return false
    }
    val from = start ?: return value == null
    return value != null && value >= from && value < requireNotNull(end)
}

private class TrashColumn(val value: String, val unknownLast: String?, val descendingByDefault: Boolean)

private fun TrashSortField.column() = when (this) {
    TrashSortField.DATE_DELETED -> TrashColumn("m.trashedAtMillis", "m.dateUnknown", true)
    TrashSortField.EXPIRING -> TrashColumn("m.expiresAtSeconds", "(m.expiresAtSeconds IS NULL)", false)
    TrashSortField.DATE_TAKEN -> TrashColumn("m.timelineInstant", null, true)
    TrashSortField.SIZE -> TrashColumn("m.size", null, true)
    TrashSortField.NAME -> TrashColumn("m.nameSortKey", null, false)
}

private fun descending(field: TrashSortField, direction: TimelineDirection) =
    field.column().descendingByDefault == (direction == TimelineDirection.NEWEST_FIRST)

internal fun trashOrder(direction: TimelineDirection) = trashOrder(TrashSortField.DATE_DELETED, direction)

internal fun trashOrder(field: TrashSortField, direction: TimelineDirection): String {
    val column = field.column()
    return " ORDER BY " + (column.unknownLast?.let { "$it, " } ?: "") + column.value +
        (if (descending(field, direction)) " DESC" else " ASC") + ",m.volumeName,m.kind,m.mediaStoreId"
}

internal fun trashBefore(field: TrashSortField, direction: TimelineDirection, position: TrashPosition): Pair<String, Array<Any>> {
    val column = field.column().value
    val keyArgs: Array<Any> = arrayOf(position.key.volumeName, position.key.kind.name, position.key.mediaStoreId)
    val value: Any? = when (field) {
        TrashSortField.DATE_DELETED -> position.trashedAtMillis
        TrashSortField.EXPIRING -> position.expiresAtSeconds
        TrashSortField.DATE_TAKEN -> position.timelineInstant
        TrashSortField.SIZE -> position.size
        TrashSortField.NAME -> position.nameSortKey
    }
    val key = "(m.volumeName,m.kind,m.mediaStoreId)<(?,?,?)"
    if (value == null) return "($column IS NOT NULL OR ($column IS NULL AND $key))" to keyArgs
    val comparator = if (descending(field, direction)) ">" else "<"
    return "($column IS NOT NULL AND ($column $comparator ? OR ($column = ? AND $key)))" to arrayOf(value, value, *keyArgs)
}

internal fun trashDayClause(day: TrashDay): Pair<String, Array<Any>> {
    val column = day.field.column().value
    val start = day.start ?: return "$column IS NULL" to emptyArray()
    return "$column >= ? AND $column < ?" to arrayOf(start, requireNotNull(day.end))
}
