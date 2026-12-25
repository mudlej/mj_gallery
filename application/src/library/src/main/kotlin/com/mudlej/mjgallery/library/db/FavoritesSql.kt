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
interface FavoritesDao {
    @RawQuery suspend fun rows(query: SupportSQLiteQuery): List<TimelinePageRow>
    @RawQuery suspend fun row(query: SupportSQLiteQuery): TimelinePageRow?
    @RawQuery suspend fun count(query: SupportSQLiteQuery): Int

    @Query("SELECT isFavorite FROM media_item WHERE volumeName = :volumeName AND kind = :kind AND mediaStoreId = :mediaStoreId")
    suspend fun favorite(volumeName: String, kind: MediaKind, mediaStoreId: Long): Boolean?

    @Query("""
        SELECT mediaStoreId FROM media_item
        WHERE volumeName = :volumeName AND kind = :kind AND mediaStoreId IN (:ids) AND isFavorite = 1
    """)
    suspend fun favoriteIds(volumeName: String, kind: MediaKind, ids: List<Long>): List<Long>

    @Query("""
        UPDATE media_item SET isFavorite = :favorite
        WHERE volumeName = :volumeName AND kind = :kind AND mediaStoreId IN (:ids) AND isFavorite != :favorite
    """)
    suspend fun setFavorite(volumeName: String, kind: MediaKind, ids: List<Long>, favorite: Boolean): Int

    @Query("""
        UPDATE media_item SET contentGeneration = NULLIF(IFNULL(contentGeneration, generationModified), :generation),
            generationModified = :generation
        WHERE volumeName = :volumeName AND kind = :kind AND mediaStoreId = :mediaStoreId
          AND isFavorite = :favorite AND generationModified < :generation AND size = :size
    """)
    suspend fun storeFavorite(volumeName: String, kind: MediaKind, mediaStoreId: Long, favorite: Boolean, generation: Long, size: Long): Int
}

internal class FavoritesSql(private val revision: Long) {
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

    fun visible(key: MediaKey): SupportSQLiteQuery =
        query("$SELECT_VISIBLE AND m.volumeName = ? AND m.kind = ? AND m.mediaStoreId = ? LIMIT 1",
            listOf(key.volumeName, key.kind.name, key.mediaStoreId))

    fun exactIds(volumeName: String, kind: MediaKind, ids: List<Long>): SupportSQLiteQuery =
        query("$SELECT_KEYED AND m.volumeName = ? AND m.kind = ? AND m.mediaStoreId IN (${ids.joinToString(",") { "?" }})",
            listOf(volumeName, kind.name) + ids)

    private fun ranged(comparison: String, position: TimelinePosition, limit: Int): SupportSQLiteQuery {
        val order = if (comparison == "<") TimelineSql.OLDEST_ORDER else TimelineSql.NEWEST_ORDER
        return query("$SELECT_RANGE AND $TUPLE $comparison (?, ?, ?, ?, ?) $order LIMIT ?", cursor(position) + limit)
    }

    private fun query(sql: String, extra: List<Any>) = SimpleSQLiteQuery(sql, (listOf<Any>(revision) + extra).toTypedArray())

    private fun cursor(position: TimelinePosition): List<Any> = listOf(descendingTimelineComponent(position.timelineInstant),
        descendingTimelineComponent(position.dateAdded), position.key.volumeName, position.key.kind.name,
        descendingTimelineComponent(position.key.mediaStoreId))

    internal companion object {
        private const val TABLE = "FROM media_item AS m"
        private const val TUPLE = "(m.timelineSortInstant, m.dateAddedSortValue, m.volumeName, m.kind, m.mediaStoreIdSortValue)"

        private fun favorites(timeline: String, indexed: Boolean): String {
            check(timeline.split(TABLE).size == 2 && timeline.split(":expectedRevision").size == 2)
            val from = if (indexed) "$TABLE INDEXED BY $MEDIA_FAVORITE_INDEX" else TABLE
            return timeline.replace(TABLE, from).replace(":expectedRevision", "?") + " AND m.isFavorite = 1 "
        }

        val RANGE = favorites(TimelineSql.ACTIVE_ROWS, indexed = true)
        val SELECT_RANGE = favorites(TimelineSql.SELECT_ACTIVE, indexed = true)
        val SELECT_VISIBLE = TimelineSql.SELECT_ACTIVE.replace(":expectedRevision", "?") + " "
        val SELECT_KEYED = favorites(TimelineSql.SELECT_ACTIVE, indexed = false)
    }
}
