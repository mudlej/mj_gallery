package com.mudlej.mjgallery.library

import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.sectionDay
import kotlinx.coroutines.ensureActive
import com.mudlej.mjgallery.library.db.MediaScope
import com.mudlej.mjgallery.library.db.OrderedMediaDao
import com.mudlej.mjgallery.library.db.OrderedMediaRow
import com.mudlej.mjgallery.library.db.OrderedMediaSql
import com.mudlej.mjgallery.library.db.TimelinePageRow

internal data class SortedRow(val media: MediaTile, val position: TimelinePosition)

internal fun TimelinePageRow.sorted() = SortedRow(media(), position())

internal fun OrderedMediaRow.sorted(field: MediaSortField): SortedRow {
    val media = MediaTile(persistedMediaKey(volumeName, kind, mediaStoreId), displayName, mimeType, width, height,
        durationMillis, timelineInstant, dateAdded, generationModified, size)
    return SortedRow(media, TimelinePosition(timelineInstant, dateAdded, media.key,
        size = if (field == MediaSortField.SIZE) size else 0L,
        nameSortKey = if (field == MediaSortField.NAME) nameSortKey else ""))
}

internal interface DisplayRows {
    suspend fun start(limit: Int): List<SortedRow>
    suspend fun after(position: TimelinePosition, limit: Int): List<SortedRow>
    suspend fun before(position: TimelinePosition, limit: Int): List<SortedRow>
    suspend fun atOrAfter(position: TimelinePosition, limit: Int): List<SortedRow>
}

internal class OrderedMediaRows(
    private val dao: OrderedMediaDao,
    scope: MediaScope,
    private val field: MediaSortField,
    direction: TimelineDirection,
    revision: Long,
) : DisplayRows {
    private val sql = OrderedMediaSql(scope, field, direction, revision)

    suspend fun count(): Int = dao.count(sql.count())
    override suspend fun start(limit: Int) = read(sql.start(limit))
    suspend fun end(limit: Int) = read(sql.end(limit))
    override suspend fun after(position: TimelinePosition, limit: Int) = read(sql.after(position, limit))
    override suspend fun before(position: TimelinePosition, limit: Int) = read(sql.before(position, limit))
    override suspend fun atOrAfter(position: TimelinePosition, limit: Int) = read(sql.atOrAfter(position, limit))
    suspend fun atOrdinal(ordinal: Int): SortedRow? = dao.row(sql.atOffset(ordinal))?.sorted(field)
    suspend fun exact(key: MediaKey): SortedRow? = dao.row(sql.exact(key.volumeName, key.kind, key.mediaStoreId))?.sorted(field)
    suspend fun ordinal(position: TimelinePosition): Int = dao.count(sql.countBefore(position))

    suspend fun sectionStart(limit: Int) = dao.sectionRows(sql.sectionStart(limit)).map(::sectionPosition)
    suspend fun sectionAfter(position: TimelinePosition, limit: Int) =
        dao.sectionRows(sql.sectionAfter(position, limit)).map(::sectionPosition)

    private fun sectionPosition(row: com.mudlej.mjgallery.library.db.OrderedSectionRow): TimelinePosition {
        require(field == MediaSortField.DATE_TAKEN || field == MediaSortField.DATE_ADDED)
        return TimelinePosition(row.timelineInstant, row.dateAdded, persistedMediaKey(row.volumeName, row.kind, row.mediaStoreId))
    }

    suspend fun orderReady(accessEpoch: Long): Boolean =
        field != MediaSortField.NAME || dao.count(sql.nameKeysCurrent(accessEpoch)) == 1

    private suspend fun read(query: androidx.sqlite.db.SupportSQLiteQuery) = dao.rows(query).map { it.sorted(field) }
}

internal suspend fun appendSectionDays(content: OrderedMediaRows, field: MediaSortField, zone: java.time.ZoneId,
    builder: com.mudlej.mjgallery.domain.media.TimelineDayIndex.Builder) {
    val context = kotlinx.coroutines.currentCoroutineContext()
    var after: TimelinePosition? = null
    var day = Long.MIN_VALUE
    var count = 0
    do {
        context.ensureActive()
        val batch = after?.let { content.sectionAfter(it, ALBUM_DAY_BATCH_SIZE) } ?: content.sectionStart(ALBUM_DAY_BATCH_SIZE)
        for (position in batch) {
            val epochDay = field.sectionDay(position, zone)
            if (epochDay != day && count > 0) { builder.append(day, count); count = 0 }
            day = epochDay
            count++
        }
        after = batch.lastOrNull()
    } while (batch.size == ALBUM_DAY_BATCH_SIZE)
    if (count > 0) builder.append(day, count)
}
