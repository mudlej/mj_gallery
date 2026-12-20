package com.mudlej.mjgallery.library.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.mudlej.mjgallery.domain.media.MediaKind

@Dao
abstract class TimelineDao {
    @androidx.room.RawQuery
    abstract suspend fun coverCandidate(query: androidx.sqlite.db.SupportSQLiteQuery): TimelinePageRow?

    @Query("""
        SELECT ${TimelineSql.TILE_GENERATIONS}, a.accessEpoch, v.opaqueVersion AS volumeVersion
        FROM media_item AS m
        JOIN access_state AS a ON a.singletonId = 1 AND a.phase = 'READY' AND a.accessEpoch = m.accessEpoch
        JOIN volume_checkpoint AS v ON v.volumeName = m.volumeName AND v.mounted = 1
          AND v.reconcileState = 'READY' AND v.committedAccessEpoch = a.accessEpoch
        WHERE m.volumeName = :volumeName AND m.kind = :kind AND m.mediaStoreId = :mediaStoreId
          AND ((m.kind = 'IMAGE' AND a.imageGrant != 'DENIED') OR (m.kind = 'VIDEO' AND a.videoGrant != 'DENIED'))
    """)
    abstract fun observePreviewSource(volumeName: String, kind: MediaKind, mediaStoreId: Long):
        kotlinx.coroutines.flow.Flow<PreviewReadSnapshot?>

    @Query("""
        SELECT generationModified FROM media_item
        WHERE volumeName = :volumeName AND kind = :kind AND mediaStoreId = :mediaStoreId
          AND IFNULL(contentGeneration, generationModified) = :generation AND size = :size
    """)
    abstract suspend fun storeGeneration(volumeName: String, kind: MediaKind, mediaStoreId: Long, generation: Long, size: Long): Long?

    @Query(
        """
        SELECT imageGrant, videoGrant, accessEpoch, phase, diagnosticId,
               presentationRevision, timelineItemCount AS itemCount, albumMetadataReady
        FROM access_state
        WHERE singletonId = 1
        """,
    )
    abstract suspend fun presentationSnapshot(): TimelinePresentationSnapshot?

    @Query(TimelineSql.NEWEST_START)
    abstract suspend fun newestRows(expectedRevision: Long, limit: Int): List<TimelinePageRow>

    @Query(TimelineSql.OLDEST_START)
    abstract suspend fun oldestRows(expectedRevision: Long, limit: Int): List<TimelinePageRow>

    @Query(TimelineSql.NAVIGATION_START)
    abstract suspend fun navigationStart(expectedRevision: Long, limit: Int): List<TimelineSeekRow>

    @Query(TimelineSql.NAVIGATION_AFTER)
    abstract suspend fun navigationAfter(
        expectedRevision: Long,
        timelineSortInstant: Long,
        dateAddedSortValue: Long,
        volumeName: String,
        kind: MediaKind,
        mediaStoreIdSortValue: Long,
        limit: Int,
    ): List<TimelineSeekRow>

    @Query(TimelineSql.SEEK_START)
    abstract suspend fun seekBatchStart(expectedRevision: Long, limit: Int): List<TimelineSeekRow>

    @Query(TimelineSql.SEEK_AFTER)
    abstract suspend fun seekBatchAfter(
        expectedRevision: Long,
        timelineSortInstant: Long,
        dateAddedSortValue: Long,
        volumeName: String,
        kind: MediaKind,
        mediaStoreIdSortValue: Long,
        limit: Int,
    ): List<TimelineSeekRow>

    @Query(TimelineSql.NEWEST_AFTER)
    abstract suspend fun newestRowsAfter(
        expectedRevision: Long,
        timelineSortInstant: Long,
        dateAddedSortValue: Long,
        volumeName: String,
        kind: MediaKind,
        mediaStoreIdSortValue: Long,
        limit: Int,
    ): List<TimelinePageRow>

    @Query(TimelineSql.NEWEST_AT_OR_AFTER)
    abstract suspend fun newestRowsAtOrAfter(
        expectedRevision: Long,
        timelineSortInstant: Long,
        dateAddedSortValue: Long,
        volumeName: String,
        kind: MediaKind,
        mediaStoreIdSortValue: Long,
        limit: Int,
    ): List<TimelinePageRow>

    @Query(TimelineSql.NEWEST_BEFORE)
    abstract suspend fun newestRowsBefore(
        expectedRevision: Long,
        timelineSortInstant: Long,
        dateAddedSortValue: Long,
        volumeName: String,
        kind: MediaKind,
        mediaStoreIdSortValue: Long,
        limit: Int,
    ): List<TimelinePageRow>

    @Query(TimelineSql.OLDEST_AT_OR_AFTER)
    abstract suspend fun oldestRowsAtOrAfter(
        expectedRevision: Long,
        timelineSortInstant: Long,
        dateAddedSortValue: Long,
        volumeName: String,
        kind: MediaKind,
        mediaStoreIdSortValue: Long,
        limit: Int,
    ): List<TimelinePageRow>

    @Query(TimelineSql.EXACT_KEY)
    abstract suspend fun activeRow(
        expectedRevision: Long,
        volumeName: String,
        kind: MediaKind,
        mediaStoreId: Long,
    ): TimelinePageRow?

    @Query(TimelineSql.EXACT_KEYS)
    abstract suspend fun activeRows(
        expectedRevision: Long,
        volumeName: String,
        kind: MediaKind,
        mediaStoreIds: List<Long>,
    ): List<TimelinePageRow>

    @Query(TimelineSql.NEWEST_COUNT_BEFORE)
    abstract suspend fun newestRowsBeforeCount(
        expectedRevision: Long,
        timelineSortInstant: Long,
        dateAddedSortValue: Long,
        volumeName: String,
        kind: MediaKind,
        mediaStoreIdSortValue: Long,
    ): Int

    @Query("SELECT * FROM timeline_seek_state WHERE singletonId = 1")
    abstract suspend fun seekState(): TimelineSeekStateEntity?

    @Query("SELECT * FROM timeline_day_state WHERE singletonId = 1")
    abstract suspend fun dayState(): TimelineDayStateEntity?

    @Query("SELECT * FROM timeline_day_aggregate WHERE itemCount > 0 ORDER BY epochDay")
    abstract suspend fun dayRows(): List<TimelineDayAggregateEntity>

    @Query(
        "SELECT * FROM timeline_day_aggregate WHERE changedRevision > :afterRevision ORDER BY epochDay",
    )
    abstract suspend fun changedDayRows(afterRevision: Long): List<TimelineDayAggregateEntity>

    @Query(TimelineSql.ANCHOR_BY_ORDINAL)
    abstract suspend fun seekAnchorAtOrBeforeOrdinal(
        expectedRevision: Long,
        expectedEpoch: Long,
        targetOrdinal: Int,
    ): TimelineSeekAnchorEntity?

    @Query(TimelineSql.ANCHOR_BY_POSITION)
    abstract suspend fun seekAnchorAtOrBeforePosition(
        expectedRevision: Long,
        expectedEpoch: Long,
        timelineSortInstant: Long,
        dateAddedSortValue: Long,
        volumeName: String,
        kind: MediaKind,
        mediaStoreIdSortValue: Long,
    ): TimelineSeekAnchorEntity?

    @Query(TimelineSql.ANCHOR_BY_DATE)
    abstract suspend fun seekAnchorAtDateBoundary(
        expectedRevision: Long,
        expectedEpoch: Long,
        timelineSortBoundary: Long,
    ): TimelineSeekAnchorEntity?

    @Query("DELETE FROM timeline_seek_anchor")
    protected abstract suspend fun deleteSeekAnchors()

    @Insert(onConflict = OnConflictStrategy.ABORT)
    protected abstract suspend fun insertSeekAnchors(anchors: List<TimelineSeekAnchorEntity>)

    @Query("DELETE FROM timeline_day_aggregate")
    protected abstract suspend fun deleteDayRows()

    @Insert(onConflict = OnConflictStrategy.ABORT)
    protected abstract suspend fun insertDayRows(rows: List<TimelineDayAggregateEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun writeDayState(state: TimelineDayStateEntity)

    @Query(
        """
        UPDATE timeline_seek_state
        SET status = 'READY'
        WHERE singletonId = 1
          AND presentationRevision = :expectedRevision
          AND accessEpoch = :expectedEpoch
          AND itemCount = :expectedItemCount
          AND stride = :expectedStride
          AND status = 'DIRTY'
        """,
    )
    protected abstract suspend fun markSeekReady(
        expectedRevision: Long,
        expectedEpoch: Long,
        expectedItemCount: Int,
        expectedStride: Int,
    ): Int

    @Transaction
    open suspend fun publishSeekAnchors(
        expectedRevision: Long,
        expectedEpoch: Long,
        expectedItemCount: Int,
        expectedStride: Int,
        anchors: List<TimelineSeekAnchorEntity>,
    ): Boolean {
        val presentation = presentationSnapshot()
        val state = seekState()
        if (!presentation.matchesSeek(expectedRevision, expectedEpoch, expectedItemCount) ||
            !state.matchesDirtySeek(expectedRevision, expectedEpoch, expectedItemCount, expectedStride)
        ) {
            return false
        }
        require(expectedStride > 0)
        require(anchors.size == expectedAnchorCount(expectedItemCount, expectedStride))
        anchors.forEachIndexed { index, anchor ->
            require(anchor.ordinal == index * expectedStride)
            require(anchor.presentationRevision == expectedRevision)
            require(anchor.accessEpoch == expectedEpoch)
        }
        deleteSeekAnchors()
        if (anchors.isNotEmpty()) insertSeekAnchors(anchors)
        check(markSeekReady(expectedRevision, expectedEpoch, expectedItemCount, expectedStride) == 1) {
            "Timeline seek state changed inside publication"
        }
        return true
    }

    @Transaction
    open suspend fun publishDayRows(
        expectedRevision: Long,
        expectedEpoch: Long,
        expectedItemCount: Int,
        rows: List<TimelineDayAggregateEntity>,
    ): Boolean {
        val presentation = presentationSnapshot()
        if (!presentation.matchesSeek(expectedRevision, expectedEpoch, expectedItemCount)) return false
        require(rows.all { it.itemCount > 0 && it.changedRevision == expectedRevision })
        require(rows.zipWithNext().all { (first, second) -> first.epochDay < second.epochDay })
        require(rows.sumOf { it.itemCount.toLong() } == expectedItemCount.toLong())
        deleteDayRows()
        if (rows.isNotEmpty()) insertDayRows(rows)
        writeDayState(
            TimelineDayStateEntity(
                presentationRevision = expectedRevision,
                accessEpoch = expectedEpoch,
                itemCount = expectedItemCount,
                baseRevision = expectedRevision,
                status = TimelineSeekStatus.READY,
            ),
        )
        return true
    }
}

data class PreviewReadSnapshot(
    val generationModified: Long,
    val size: Long,
    val accessEpoch: Long,
    val volumeVersion: String,
    val storeGeneration: Long = generationModified,
)

private fun TimelinePresentationSnapshot?.matchesSeek(
    revision: Long,
    epoch: Long,
    itemCount: Int,
): Boolean = this != null && phase == AccessPhase.READY &&
    presentationRevision == revision && accessEpoch == epoch && this.itemCount == itemCount

private fun TimelineSeekStateEntity?.matchesDirtySeek(
    revision: Long,
    epoch: Long,
    itemCount: Int,
    stride: Int,
): Boolean = this != null && presentationRevision == revision && accessEpoch == epoch &&
    this.itemCount == itemCount && this.stride == stride && status == TimelineSeekStatus.DIRTY

private fun expectedAnchorCount(itemCount: Int, stride: Int): Int =
    if (itemCount == 0) 0 else ((itemCount - 1) / stride) + 1
