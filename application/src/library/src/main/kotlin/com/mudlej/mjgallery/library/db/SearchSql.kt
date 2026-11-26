package com.mudlej.mjgallery.library.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.RawQuery
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteQuery
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelinePosition

@Dao
interface SearchDao {
    @RawQuery suspend fun rows(query: SupportSQLiteQuery): List<TimelinePageRow>
    @RawQuery suspend fun row(query: SupportSQLiteQuery): TimelinePageRow?
    @RawQuery suspend fun count(query: SupportSQLiteQuery): Int

    @Query(AlbumSql.CATALOG_ALL)
    suspend fun albums(expectedRevision: Long): List<AlbumSummaryRow>

    @Query(FolderSql.ALL_DIRECTORIES)
    suspend fun folders(expectedRevision: Long): List<SearchFolderRow>
}

data class SearchFolderRow(
    val volumeName: String,
    val relativePath: String,
    val displayName: String,
    val itemCount: Int,
    val coverKind: MediaKind,
    val coverMediaStoreId: Long,
    val coverDisplayName: String,
    val coverMimeType: String,
    val coverWidth: Int,
    val coverHeight: Int,
    val coverDurationMillis: Long,
    val coverTimelineInstant: Long,
    val coverDateAdded: Long,
    val coverGenerationModified: Long,
    val coverSize: Long,
)

internal class SearchSql(private val revision: Long, private val folded: String) {
    init {
        require(folded.isNotEmpty())
    }

    fun count(): SupportSQLiteQuery = query("SELECT COUNT(*) $RANGE", emptyList())
    fun countBefore(position: TimelinePosition): SupportSQLiteQuery =
        query("SELECT COUNT(*) $RANGE AND $TUPLE < (?, ?, ?, ?, ?)", cursor(position))
    fun start(limit: Int): SupportSQLiteQuery = query("$SELECT_RANGE ${TimelineSql.NEWEST_ORDER} LIMIT ?", listOf(limit))
    fun after(position: TimelinePosition, limit: Int) = ranged(">", position, limit)
    fun atOrAfter(position: TimelinePosition, limit: Int) = ranged(">=", position, limit)
    fun before(position: TimelinePosition, limit: Int) = ranged("<", position, limit)

    fun exact(key: MediaKey): SupportSQLiteQuery =
        query("$SELECT_KEYED AND m.volumeName = ? AND m.kind = ? AND m.mediaStoreId = ? LIMIT 1",
            listOf(key.volumeName, key.kind.name, key.mediaStoreId))

    fun keys(volumeName: String, kind: MediaKind, ids: List<Long>): SupportSQLiteQuery =
        query("$SELECT_KEYED AND m.volumeName = ? AND m.kind = ? AND m.mediaStoreId IN (${ids.joinToString(",") { "?" }})",
            listOf(volumeName, kind.name) + ids)

    private fun ranged(comparison: String, position: TimelinePosition, limit: Int): SupportSQLiteQuery {
        val order = if (comparison == "<") TimelineSql.OLDEST_ORDER else TimelineSql.NEWEST_ORDER
        return query("$SELECT_RANGE AND $TUPLE $comparison (?, ?, ?, ?, ?) $order LIMIT ?", cursor(position) + limit)
    }

    private fun query(sql: String, extra: List<Any>) =
        SimpleSQLiteQuery(sql, (listOf<Any>(revision, folded) + extra).toTypedArray())

    private fun cursor(position: TimelinePosition): List<Any> = listOf(descendingTimelineComponent(position.timelineInstant),
        descendingTimelineComponent(position.dateAdded), position.key.volumeName, position.key.kind.name,
        descendingTimelineComponent(position.key.mediaStoreId))

    internal companion object {
        private const val TABLE = "FROM media_item AS m"
        private const val MATCH = " AND instr(m.displayNameSearch, ?) > 0 "
        private const val TUPLE = "(m.timelineSortInstant, m.dateAddedSortValue, m.volumeName, m.kind, m.mediaStoreIdSortValue)"

        private fun searched(timeline: String, indexed: Boolean): String {
            check(timeline.split(TABLE).size == 2 && timeline.split(":expectedRevision").size == 2)
            val from = if (indexed) "$TABLE INDEXED BY $MEDIA_SEARCH_INDEX" else TABLE
            return timeline.replace(TABLE, from).replace(":expectedRevision", "?") + MATCH
        }

        val RANGE = searched(TimelineSql.ACTIVE_ROWS, indexed = true)
        val SELECT_RANGE = searched(TimelineSql.SELECT_ACTIVE, indexed = true)
        val SELECT_KEYED = searched(TimelineSql.SELECT_ACTIVE, indexed = false)
    }
}
