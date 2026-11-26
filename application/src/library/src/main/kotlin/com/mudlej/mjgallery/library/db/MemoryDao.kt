package com.mudlej.mjgallery.library.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import com.mudlej.mjgallery.domain.media.MediaKind

@Entity(tableName = "memory_progress")
data class MemoryProgressEntity(
    @PrimaryKey val cohortId: String,
    val localEpochDay: Long,
    val timeZoneId: String,
    val resumeVolumeName: String? = null,
    val resumeKind: MediaKind? = null,
    val resumeMediaStoreId: Long? = null,
    @ColumnInfo(defaultValue = "0") val resumePositionMillis: Long = 0,
    @ColumnInfo(defaultValue = "0") val completed: Boolean = false,
)

@Entity(tableName = "memory_seen_item", primaryKeys = ["cohortId", "volumeName", "kind", "mediaStoreId"])
data class MemorySeenItemEntity(
    val cohortId: String,
    val volumeName: String,
    val kind: MediaKind,
    val mediaStoreId: Long,
)

data class MemoryKeyRow(val volumeName: String, val kind: MediaKind, val mediaStoreId: Long)

data class MemoryDayCount(val epochDay: Long, val count: Int)

internal object MemorySql {
    private const val AFTER_BOUND = " AND m.timelineSortInstant > :afterSort"
    private const val THROUGH_BOUND = " AND m.timelineSortInstant <= :throughSort"
    private const val DAY = AFTER_BOUND + THROUGH_BOUND
    private const val ROWS = TimelineSql.ACTIVE_ROWS + MemorySourceSql.SOURCE_ROW
    private const val SELECT = TimelineSql.SELECT_ACTIVE + MemorySourceSql.SOURCE_ROW
    private const val TUPLE = "(m.timelineSortInstant, m.dateAddedSortValue, m.volumeName, m.kind, m.mediaStoreIdSortValue)"
    private const val ANCHOR = "(:timelineSortInstant, :dateAddedSortValue, :volumeName, :kind, :mediaStoreIdSortValue)"

    const val PLAY = SELECT + DAY + TimelineSql.OLDEST_ORDER + " LIMIT :limit OFFSET :offset"
    const val FIRST_CAMERA = SELECT + DAY + " AND " + MemorySourceSql.CAMERA_ROW + TimelineSql.OLDEST_ORDER + " LIMIT 1"
    const val PLAY_KEYS = "SELECT m.volumeName, m.kind, m.mediaStoreId " + ROWS + DAY + TimelineSql.OLDEST_ORDER

    const val DAY_COUNTS = "SELECT m.timelineInstant / 86400000 AS epochDay, COUNT(*) AS count " + ROWS + DAY + " GROUP BY epochDay"
    const val MEMBER = SELECT + DAY +
        " AND m.volumeName = :volumeName AND m.kind = :kind AND m.mediaStoreId = :mediaStoreId LIMIT 1"
    const val DAY_KEYS = "SELECT m.volumeName, m.kind, m.mediaStoreId " + TimelineSql.ACTIVE_ROWS + DAY

    const val EARLIER = "SELECT m.timelineInstant " + ROWS + " AND m.timelineSortInstant > :throughSort" +
        " ORDER BY m.timelineSortInstant ASC LIMIT 1"
    const val LATER = "SELECT m.timelineInstant " + ROWS + " AND m.timelineSortInstant <= :afterSort" +
        " ORDER BY m.timelineSortInstant DESC LIMIT 1"

    const val COUNT_BEFORE = "SELECT COUNT(*) " + ROWS + THROUGH_BOUND + " AND $TUPLE > $ANCHOR"

    private const val NOT_SEEN = """
        AND NOT EXISTS (SELECT 1 FROM memory_seen_item AS s WHERE s.cohortId = :cohortId
            AND s.volumeName = m.volumeName AND s.kind = m.kind
            AND s.mediaStoreId = 9223372036854775807 - m.mediaStoreIdSortValue)
    """
    const val HAS_UNSEEN = "SELECT EXISTS (SELECT 1 " + ROWS + DAY + NOT_SEEN + ")"
}

@Dao
abstract class MemoryDao {
    @Query(MemorySql.PLAY)
    abstract suspend fun playRows(expectedRevision: Long, afterSort: Long, throughSort: Long, limit: Int, offset: Int): List<TimelinePageRow>

    @Query(MemorySql.FIRST_CAMERA)
    abstract suspend fun firstCameraRow(expectedRevision: Long, afterSort: Long, throughSort: Long): TimelinePageRow?

    @Query(MemorySql.PLAY_KEYS)
    abstract suspend fun playKeys(expectedRevision: Long, afterSort: Long, throughSort: Long): List<MemoryKeyRow>

    @Query(MemorySql.DAY_COUNTS)
    abstract suspend fun dayCounts(expectedRevision: Long, afterSort: Long, throughSort: Long): List<MemoryDayCount>

    @Query(MemorySql.DAY_KEYS)
    abstract suspend fun dayKeys(expectedRevision: Long, afterSort: Long, throughSort: Long): List<MemoryKeyRow>

    @Query(MemorySql.EARLIER)
    abstract suspend fun earlierInstant(expectedRevision: Long, throughSort: Long): Long?

    @Query(MemorySql.LATER)
    abstract suspend fun laterInstant(expectedRevision: Long, afterSort: Long): Long?

    @Query(MemorySql.MEMBER)
    abstract suspend fun member(
        expectedRevision: Long,
        afterSort: Long,
        throughSort: Long,
        volumeName: String,
        kind: MediaKind,
        mediaStoreId: Long,
    ): TimelinePageRow?

    @Query(MemorySql.COUNT_BEFORE)
    abstract suspend fun countBefore(
        expectedRevision: Long,
        throughSort: Long,
        timelineSortInstant: Long,
        dateAddedSortValue: Long,
        volumeName: String,
        kind: MediaKind,
        mediaStoreIdSortValue: Long,
    ): Int

    @Query(MemorySql.HAS_UNSEEN)
    abstract suspend fun hasUnseen(expectedRevision: Long, afterSort: Long, throughSort: Long, cohortId: String): Boolean

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertSeen(rows: List<MemorySeenItemEntity>)

    @Query("SELECT * FROM memory_progress WHERE localEpochDay = :localEpochDay")
    abstract suspend fun progress(localEpochDay: Long): List<MemoryProgressEntity>

    @Query("SELECT * FROM memory_progress WHERE cohortId = :cohortId")
    abstract suspend fun progressOf(cohortId: String): MemoryProgressEntity?

    @Upsert abstract suspend fun write(row: MemoryProgressEntity)

    @Query("""
        UPDATE memory_progress SET resumeVolumeName = NULL, resumeKind = NULL, resumeMediaStoreId = NULL, resumePositionMillis = 0
        WHERE cohortId = :cohortId
    """)
    abstract suspend fun clearResume(cohortId: String)

    @Query("DELETE FROM memory_seen_item WHERE cohortId = :cohortId")
    abstract suspend fun deleteSeen(cohortId: String)

    @Query("DELETE FROM memory_progress WHERE localEpochDay != :localEpochDay")
    abstract suspend fun deleteObsoleteProgress(localEpochDay: Long)

    @Query("DELETE FROM memory_seen_item WHERE cohortId NOT IN (SELECT cohortId FROM memory_progress)")
    abstract suspend fun deleteSeenWithoutProgress()
}
