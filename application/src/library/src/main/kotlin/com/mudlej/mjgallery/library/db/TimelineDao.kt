package com.mudlej.mjgallery.library.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.mudlej.mjgallery.domain.media.MediaKind

@Dao
abstract class TimelineDao {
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
}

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
