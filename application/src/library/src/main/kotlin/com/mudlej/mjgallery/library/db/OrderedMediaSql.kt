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

    fun atOffset(offset: Int): SupportSQLiteQuery = query(ordered = true) {
        append(order(forward = true)).append(" LIMIT 1 OFFSET ?")
        args += offset
    }

    fun count(): SupportSQLiteQuery = query(ordered = true, select = "SELECT COUNT(*)") {}

    fun countBefore(position: TimelinePosition): SupportSQLiteQuery =
        query(ordered = true, select = "SELECT COUNT(*)") { cursor(position, "<") }

    fun exact(volumeName: String, kind: MediaKind, mediaStoreId: Long): SupportSQLiteQuery = query(ordered = false) {
        if (scope.timeline) {
            append(" AND m.volumeName = ?")
            args += volumeName
        }
        append(" AND m.kind = ? AND m.mediaStoreId = ? LIMIT 1")
        args += kind.name
        args += mediaStoreId
    }

    private fun rows(position: TimelinePosition?, displayComparison: String?, forward: Boolean, limit: Int,
        select: String = SELECT) = query(ordered = true, select = select) {
            if (position != null) cursor(position, requireNotNull(displayComparison))
            append(order(forward)).append(" LIMIT ?")
            args += limit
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

    private fun order(forward: Boolean): String {
        val word = if (forward == ascending) "ASC" else "DESC"
        return " ORDER BY " + columns.joinToString { "$it $word" }
    }

    private class Builder {
        val sql = StringBuilder()
        val args = ArrayList<Any>()
        fun append(text: String) = apply { sql.append(text) }
    }

    private fun query(ordered: Boolean, select: String = SELECT, body: Builder.() -> Unit): SupportSQLiteQuery {
        val builder = Builder()
        builder.append(select).append(" FROM media_item AS m")
        if (ordered && !scope.folderRoot) builder.append(" INDEXED BY ").append(index)
        builder.append(if (scope.timeline) ACTIVE.replace(" AND a.albumMetadataReady = 1", "") else ACTIVE)
        builder.args += revision
        builder.append(NOT_HIDDEN)
        when {
            scope.timeline -> Unit
            scope.folderRoot -> builder.append(" AND m.volumeName = ? AND (m.relativePath IS NULL OR m.relativePath = '')")
            else -> builder.append(" AND m.volumeName = ? AND m.relativePath = ?")
        }
        if (!scope.timeline) builder.args += scope.volumeName
        if (!scope.timeline && !scope.folderRoot) builder.args += scope.relativePath
        builder.body()
        return SimpleSQLiteQuery(builder.sql.toString(), builder.args.toTypedArray())
    }

    fun nameKeysCurrent(accessEpoch: Long): SupportSQLiteQuery {
        val path = if (scope.folderRoot) "(relativePath IS NULL OR relativePath = '')" else "relativePath = ?"
        val args = listOfNotNull<Any>(accessEpoch, scope.volumeName, scope.relativePath.takeUnless { scope.folderRoot },
            NAME_SORT_KEY_VERSION)
        return SimpleSQLiteQuery("SELECT NOT EXISTS(SELECT 1 FROM media_item INDEXED BY index_media_item_album_name " +
            "WHERE accessEpoch = ? AND volumeName = ? AND $path AND nameSortKey < ?)", args.toTypedArray())
    }

    private companion object {
        val TIMELINE_ADDED_COLUMNS = listOf("m.dateAddedSortValue", "m.timelineSortInstant", "m.volumeName", "m.kind",
            "m.mediaStoreIdSortValue")
        const val SECTION_SELECT = "SELECT m.volumeName, m.kind, m.mediaStoreId, m.timelineInstant, m.dateAdded"
        const val SELECT = """
            SELECT m.volumeName, m.kind, m.mediaStoreId, m.displayName, m.mimeType, m.width, m.height,
                   m.durationMillis, m.timelineInstant, m.dateAdded, m.generationModified, m.size, m.nameSortKey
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
