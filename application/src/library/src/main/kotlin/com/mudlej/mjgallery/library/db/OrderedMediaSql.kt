package com.mudlej.mjgallery.library.db

import androidx.room.Dao
import androidx.room.RawQuery
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteQuery
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.NAME_SORT_KEY_VERSION
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition

internal data class MediaScope(
    val volumeName: String,
    val relativePath: String,
    val folderRoot: Boolean = false,
    val timeline: Boolean = false,
) {
    companion object {
        val TIMELINE = MediaScope("", "", timeline = true)
    }
}

@Dao
interface OrderedMediaDao {
    @RawQuery suspend fun rows(query: SupportSQLiteQuery): List<OrderedMediaRow>
    @RawQuery suspend fun row(query: SupportSQLiteQuery): OrderedMediaRow?
    @RawQuery suspend fun sectionRows(query: SupportSQLiteQuery): List<OrderedSectionRow>
    @RawQuery suspend fun count(query: SupportSQLiteQuery): Int
}

data class OrderedSectionRow(
    val volumeName: String,
    val kind: MediaKind,
    val mediaStoreId: Long,
    val timelineInstant: Long,
    val dateAdded: Long,
)

data class OrderedMediaRow(
    val volumeName: String,
    val kind: MediaKind,
    val mediaStoreId: Long,
    val displayName: String,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val durationMillis: Long,
    val timelineInstant: Long,
    val dateAdded: Long,
    val generationModified: Long,
    val size: Long,
    val storeGeneration: Long,
    val nameSortKey: String,
)

internal class OrderedMediaSql(
    private val scope: MediaScope,
    private val field: MediaSortField,
    direction: TimelineDirection,
    private val revision: Long,
) {
    init {
        require(!scope.timeline || field == MediaSortField.DATE_ADDED) { "The Timeline orders by date added here" }
    }

    private val ascending = (direction == TimelineDirection.NEWEST_FIRST) != (field == MediaSortField.SIZE)
    private val columns = if (scope.timeline) TIMELINE_ADDED_COLUMNS else when (field) {
        MediaSortField.DATE_TAKEN -> listOf("m.timelineSortInstant", "m.dateAddedSortValue", "m.kind", "m.mediaStoreIdSortValue")
        MediaSortField.DATE_ADDED -> listOf("m.dateAddedSortValue", "m.timelineSortInstant", "m.kind", "m.mediaStoreIdSortValue")
        MediaSortField.NAME -> listOf("m.nameSortKey", "m.kind", "m.mediaStoreIdSortValue")
        MediaSortField.SIZE -> listOf("m.size", "m.kind", "m.mediaStoreIdSortValue")
    }
    private val index = if (scope.timeline) "index_media_item_timeline_added" else when (field) {
        MediaSortField.DATE_TAKEN -> "index_media_item_active_album"
        MediaSortField.DATE_ADDED -> "index_media_item_album_added"
        MediaSortField.NAME -> "index_media_item_album_name"
        MediaSortField.SIZE -> "index_media_item_album_size"
    }

    fun start(limit: Int) = rows(null, null, forward = true, limit)
    fun end(limit: Int) = rows(null, null, forward = false, limit)
    fun after(position: TimelinePosition, limit: Int) = rows(position, ">", forward = true, limit)
    fun atOrAfter(position: TimelinePosition, limit: Int) = rows(position, ">=", forward = true, limit)

    fun sectionStart(limit: Int) = rows(null, null, forward = true, limit, SECTION_SELECT)
    fun sectionAfter(position: TimelinePosition, limit: Int) = rows(position, ">", forward = true, limit, SECTION_SELECT)
    fun before(position: TimelinePosition, limit: Int) = rows(position, "<", forward = false, limit)

    fun atOffset(offset: Int): SupportSQLiteQuery = ordered(SELECT, null, null, forward = true, " LIMIT 1 OFFSET ?", offset)

    fun count(): SupportSQLiteQuery = counted(null)

    fun countBefore(position: TimelinePosition): SupportSQLiteQuery = counted(position)

    fun countBeforeWithin(position: TimelinePosition, leading: LongRange): SupportSQLiteQuery {
        require(!scope.timeline)
        return counted(position, leading)
    }

    fun exact(volumeName: String, kind: MediaKind, mediaStoreId: Long): SupportSQLiteQuery {
        val builder = Builder().from(SELECT, indexed = false, ROOT_PATH)
        if (scope.timeline) {
            builder.append(" AND m.volumeName = ?")
            builder.args += volumeName
        }
        builder.append(" AND m.kind = ? AND m.mediaStoreId = ? LIMIT 1")
        builder.args += kind.name
        builder.args += mediaStoreId
        return builder.build()
    }

    private fun rows(position: TimelinePosition?, displayComparison: String?, forward: Boolean, limit: Int,
        select: String = SELECT) = ordered(select, position, displayComparison, forward, " LIMIT ?", limit)

    private fun ordered(select: String, position: TimelinePosition?, displayComparison: String?, forward: Boolean,
        limit: String, value: Int): SupportSQLiteQuery {
        val builder = Builder()
        if (scope.folderRoot) {
            val keyed = select + columns.indices.joinToString("") { ", ${columns[it]} AS k$it" }
            ROOT_PATHS.forEachIndexed { arm, path ->
                if (arm > 0) builder.append(" UNION ALL ")
                builder.from(keyed, indexed = true, path)
                if (position != null) builder.cursor(position, requireNotNull(displayComparison))
            }
            builder.append(order(forward, columns.indices.map { "k$it" }))
        } else {
            builder.from(select, indexed = true, null)
            if (position != null) builder.cursor(position, requireNotNull(displayComparison))
            builder.append(order(forward, columns))
        }
        builder.append(limit).args += value
        return builder.build()
    }

    private fun counted(position: TimelinePosition?, leading: LongRange? = null): SupportSQLiteQuery {
        val builder = Builder().append("SELECT ")
        (if (scope.folderRoot) ROOT_PATHS else listOf(null)).forEachIndexed { arm, path ->
            if (arm > 0) builder.append(" + ")
            builder.append("(").from("SELECT COUNT(*)", indexed = position != null, path, rowCheck = false)
            if (position != null) builder.cursor(position, "<")
            if (leading != null) {
                builder.append(" AND ${columns.first()} BETWEEN ? AND ?")
                builder.args += leading.first
                builder.args += leading.last
            }
            builder.append(")")
        }
        if (scope.timeline) builder.hiddenAlbumPart(position)
        return builder.build()
    }

    private fun Builder.hiddenAlbumPart(position: TimelinePosition?) {
        val rows = HIDDEN_ALBUM_RANGE.replace("index_media_item_active_album", "index_media_item_album_added")
        val revision = " AND a.presentationRevision = ?"
        val comparison = if (ascending) "<" else ">"
        val values = position?.let(::cursorValues)
        val ranges = if (values == null) listOf("" to emptyList()) else listOf(
            " AND (m.dateAddedSortValue, m.timelineSortInstant) $comparison (?, ?)" to values.take(2),
            " AND m.dateAddedSortValue = ? AND m.timelineSortInstant = ? AND (+ha.volumeName, +m.kind, +m.mediaStoreIdSortValue) $comparison (?, ?, ?)"
                to values,
        )
        for ((range, rangeArgs) in ranges) for (kinds in listOf(EVERY_KIND, SOME_KINDS)) {
            append(" - (SELECT COUNT(*) ").append(rows).append(kinds).append(revision).append(range).append(")")
            args += this@OrderedMediaSql.revision
            args.addAll(rangeArgs)
        }
        append(" + (SELECT COUNT(*) ").append(HIDDEN_ONE_BY_ONE_IN_ALBUMS).append(revision)
        args += this@OrderedMediaSql.revision
        if (values != null) {
            append(" AND (").append(columns.joinToString()).append(") $comparison (").append(columns.joinToString { "?" }).append(")")
            args.addAll(values)
        }
        append(")")
    }

    private fun Builder.cursor(position: TimelinePosition, displayComparison: String) {
        val comparison = if (ascending) displayComparison else displayComparison.replace('<', '#')
            .replace('>', '<').replace('#', '>')
        append(" AND (").append(columns.joinToString()).append(") ").append(comparison)
            .append(" (").append(columns.joinToString { "?" }).append(")")
        args.addAll(cursorValues(position))
    }

    private fun cursorValues(position: TimelinePosition): List<Any> {
        val kind = position.key.kind.name
        val id = descendingTimelineComponent(position.key.mediaStoreId)
        if (scope.timeline) return listOf(descendingTimelineComponent(position.dateAdded),
            descendingTimelineComponent(position.timelineInstant), position.key.volumeName, kind, id)
        return when (field) {
            MediaSortField.DATE_TAKEN -> listOf(descendingTimelineComponent(position.timelineInstant),
                descendingTimelineComponent(position.dateAdded), kind, id)
            MediaSortField.DATE_ADDED -> listOf(descendingTimelineComponent(position.dateAdded),
                descendingTimelineComponent(position.timelineInstant), kind, id)
            MediaSortField.NAME -> listOf(position.nameSortKey, kind, id)
            MediaSortField.SIZE -> listOf(position.size, kind, id)
        }
    }

    private fun order(forward: Boolean, terms: List<String>): String {
        val word = if (forward == ascending) "ASC" else "DESC"
        return " ORDER BY " + terms.joinToString { "$it $word" }
    }

    private class Builder {
        val sql = StringBuilder()
        val args = ArrayList<Any>()
        fun append(text: String) = apply { sql.append(text) }
        fun build(): SupportSQLiteQuery = SimpleSQLiteQuery(sql.toString(), args.toTypedArray())
    }

    private fun Builder.from(select: String, indexed: Boolean, rootPath: String?, rowCheck: Boolean = true) = apply {
        append(select).append(" FROM media_item AS m")
        if (indexed) append(" INDEXED BY ").append(index)
        append(if (scope.timeline) ACTIVE.replace(" AND a.albumMetadataReady = 1", "") else ACTIVE)
        args += revision
        append(NOT_HIDDEN_MEDIA)
        when {
            scope.timeline -> Unit
            scope.folderRoot -> append(" AND m.volumeName = ? AND ").append(rootPath ?: ROOT_PATH)
            else -> append(" AND m.volumeName = ? AND m.relativePath = ?")
        }
        if (!scope.timeline) args += scope.volumeName
        if (!scope.timeline && !scope.folderRoot) args += scope.relativePath
        if (scope.timeline && rowCheck) append(NOT_IN_HIDDEN_ALBUM)
        if (!scope.timeline && !scope.folderRoot) {
            append(" AND NOT EXISTS (SELECT 1 FROM hidden_album AS ha WHERE ha.volumeName = ? AND ha.relativePath = ?)")
            args += scope.volumeName
            args += scope.relativePath
        }
    }

    fun nameKeysCurrent(accessEpoch: Long): SupportSQLiteQuery {
        val paths = if (scope.folderRoot) listOf("relativePath IS NULL", "relativePath = ''") else listOf("relativePath = ?")
        val args = paths.flatMap { listOfNotNull<Any>(accessEpoch, scope.volumeName, scope.relativePath.takeUnless { scope.folderRoot },
            NAME_SORT_KEY_VERSION) }
        return SimpleSQLiteQuery("SELECT " + paths.joinToString(" AND ") { "NOT EXISTS(SELECT 1 FROM media_item INDEXED BY " +
            "index_media_item_album_name WHERE accessEpoch = ? AND volumeName = ? AND $it AND nameSortKey < ?)" }, args.toTypedArray())
    }

    private companion object {
        val TIMELINE_ADDED_COLUMNS = listOf("m.dateAddedSortValue", "m.timelineSortInstant", "m.volumeName", "m.kind",
            "m.mediaStoreIdSortValue")
        const val ROOT_PATH = "(m.relativePath IS NULL OR m.relativePath = '')"
        val ROOT_PATHS = listOf("m.relativePath IS NULL", "m.relativePath = ''")
        const val SECTION_SELECT = "SELECT m.volumeName, m.kind, m.mediaStoreId, m.timelineInstant, m.dateAdded"
        const val SELECT = """
            SELECT m.volumeName, m.kind, m.mediaStoreId, m.displayName, m.mimeType, m.width, m.height,
                   m.durationMillis, m.timelineInstant, m.dateAdded, ${TimelineSql.TILE_GENERATIONS}, m.nameSortKey
        """
        const val ACTIVE = """
            JOIN access_state AS a
              ON a.singletonId = 1 AND a.phase = 'READY' AND a.albumMetadataReady = 1
             AND a.presentationRevision = ? AND a.accessEpoch = m.accessEpoch
            JOIN volume_checkpoint AS v
              ON v.volumeName = m.volumeName AND v.mounted = 1 AND v.reconcileState = 'READY'
             AND v.committedAccessEpoch = a.accessEpoch
            WHERE ((m.kind = 'IMAGE' AND a.imageGrant != 'DENIED')
                OR (m.kind = 'VIDEO' AND a.videoGrant != 'DENIED'))
        """
    }
}
