package com.mudlej.mjgallery.library.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import androidx.room.withTransaction
import com.mudlej.mjgallery.domain.media.EmbeddedCaptureDate
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKind

@Entity(tableName = "capture_date", primaryKeys = ["volumeName", "kind", "mediaStoreId"])
data class CaptureDateEntity(
    val volumeName: String,
    val kind: MediaKind,
    val mediaStoreId: Long,
    val dateModifiedSeconds: Long,
    val size: Long,
    val localMillis: Long?,
    val weak: Boolean,
    val offsetSeconds: Int? = null,
) {
    fun embeddedFor(dateModifiedSeconds: Long, size: Long): EmbeddedCaptureDate? =
        if (matches(dateModifiedSeconds, size)) localMillis?.let { EmbeddedCaptureDate(it, weak, offsetSeconds) } else null

    fun matches(dateModifiedSeconds: Long, size: Long): Boolean =
        this.dateModifiedSeconds == dateModifiedSeconds && this.size == size
}

@Entity(tableName = "pending_date", primaryKeys = ["volumeName", "kind", "mediaStoreId"])
data class PendingDateEntity(
    val volumeName: String,
    val kind: MediaKind,
    val mediaStoreId: Long,
    val generationModified: Long,
    val timelineInstant: Long,
)

@Entity(tableName = "date_rule_state")
data class DateRuleStateEntity(
    @PrimaryKey val volumeName: String,
    val ruleVersion: Int,
    val passGeneration: Long? = null,
    val passEpoch: Long? = null,
    val passVersion: String? = null,
    val passImages: MediaGrant? = null,
)

data class IndexedDate(val mediaStoreId: Long, val timelineInstant: Long, val generationModified: Long)

data class PendingDateMove(val previous: Long, val next: Long)

internal const val SAME_SECOND_MILLIS = 1_000L

private const val PENDING_FOR_ITEM = """
    FROM pending_date AS p
    WHERE p.volumeName = media_item.volumeName AND p.kind = media_item.kind
      AND p.mediaStoreId = media_item.mediaStoreId
"""

internal const val EFFECTIVE = """
    FROM pending_date AS p
    CROSS JOIN media_item AS m
      ON m.volumeName = p.volumeName AND m.kind = p.kind AND m.mediaStoreId = p.mediaStoreId
    WHERE m.accessEpoch = :epoch AND m.generationModified = p.generationModified
      AND abs(m.timelineInstant - p.timelineInstant) >= $SAME_SECOND_MILLIS AND p.timelineInstant >= 0
"""

private const val VISIBLE_PENDING = """
      AND EXISTS (
          SELECT 1 FROM access_state AS a
          WHERE a.singletonId = 1 AND a.phase = 'READY' AND a.accessEpoch = m.accessEpoch
            AND ((m.kind = 'IMAGE' AND a.imageGrant != 'DENIED') OR (m.kind = 'VIDEO' AND a.videoGrant != 'DENIED'))
      )
      AND EXISTS (
          SELECT 1 FROM volume_checkpoint AS v
          WHERE v.volumeName = m.volumeName AND v.mounted = 1 AND v.reconcileState = 'READY'
            AND v.committedAccessEpoch = m.accessEpoch
      )
""" + NOT_HIDDEN_MEDIA + NOT_IN_HIDDEN_ALBUM

internal const val INDEXED_DATES = """
    SELECT mediaStoreId, timelineInstant, generationModified FROM media_item
    WHERE volumeName = :volume AND kind = :kind AND +accessEpoch = :epoch AND mediaStoreId IN (:ids)
"""

internal const val MOVE_PENDING = """
    UPDATE media_item
    SET timelineInstant = (SELECT p.timelineInstant $PENDING_FOR_ITEM),
        timelineSortInstant = 9223372036854775807 - (SELECT p.timelineInstant $PENDING_FOR_ITEM)
    WHERE (volumeName, kind, mediaStoreId) IN (SELECT volumeName, kind, mediaStoreId FROM pending_date)
      AND +accessEpoch = :epoch AND EXISTS (
        SELECT 1 $PENDING_FOR_ITEM
          AND p.generationModified = media_item.generationModified
          AND abs(p.timelineInstant - media_item.timelineInstant) >= $SAME_SECOND_MILLIS AND p.timelineInstant >= 0
    )
"""

private const val APPLIED_FOR_STAGED = """
    FROM pending_date AS p CROSS JOIN media_item AS m
      ON m.volumeName = p.volumeName AND m.kind = p.kind AND m.mediaStoreId = p.mediaStoreId
    WHERE p.volumeName = reconcile_staging.volumeName AND p.kind = reconcile_staging.kind
      AND p.mediaStoreId = reconcile_staging.mediaStoreId AND p.generationModified = reconcile_staging.generationModified
      AND m.generationModified = p.generationModified AND m.timelineInstant = p.timelineInstant
      AND m.accessEpoch = reconcile_staging.candidateAccessEpoch
"""

internal const val CARRY_APPLIED_INTO_STAGING = """
    UPDATE reconcile_staging SET timelineInstant = (SELECT p.timelineInstant $APPLIED_FOR_STAGED)
    WHERE isPending = 0 AND isTrashed = 0 AND EXISTS (
        SELECT 1 $APPLIED_FOR_STAGED AND p.timelineInstant != reconcile_staging.timelineInstant
    )
"""

private const val INDEXED_FOR_STAGED = """
    FROM media_item AS m
    WHERE m.volumeName = reconcile_staging.volumeName AND m.kind = reconcile_staging.kind
      AND m.mediaStoreId = reconcile_staging.mediaStoreId AND m.dateAdded = reconcile_staging.dateAdded
      AND (m.generationModified = reconcile_staging.generationModified OR m.dateTakenMillis IS reconcile_staging.dateTakenMillis)
"""

private const val TRASHED_FOR_STAGED = """
    FROM trash_item AS m
    WHERE m.volumeName = reconcile_staging.volumeName AND m.kind = reconcile_staging.kind
      AND m.mediaStoreId = reconcile_staging.mediaStoreId AND m.dateAdded = reconcile_staging.dateAdded
      AND (m.generationModified = reconcile_staging.generationModified OR m.dateTakenMillis IS reconcile_staging.dateTakenMillis)
"""

private const val CARRIED_ROWS = """
    WHERE runId = :runId AND volumeName = :volume AND kind = :kind AND mediaStoreId IN (:ids) AND fileDated = 0
"""

internal const val CARRY_INDEXED_INTO_STAGING = """
    UPDATE reconcile_staging SET timelineInstant = (SELECT m.timelineInstant $INDEXED_FOR_STAGED)
    $CARRIED_ROWS AND EXISTS (SELECT 1 $INDEXED_FOR_STAGED AND m.timelineInstant != reconcile_staging.timelineInstant)
"""

internal const val CARRY_TRASHED_INTO_STAGING = """
    UPDATE reconcile_staging SET timelineInstant = (SELECT m.timelineInstant $TRASHED_FOR_STAGED)
    $CARRIED_ROWS AND EXISTS (SELECT 1 $TRASHED_FOR_STAGED AND m.timelineInstant != reconcile_staging.timelineInstant)
"""

@Dao
abstract class CaptureDateDao {
    @Query("SELECT * FROM capture_date WHERE volumeName = :volume AND kind = :kind AND mediaStoreId = :id")
    abstract suspend fun find(volume: String, kind: MediaKind, id: Long): CaptureDateEntity?

    @Query("SELECT * FROM capture_date WHERE volumeName = :volume AND kind = :kind AND mediaStoreId IN (:ids)")
    abstract suspend fun findIn(volume: String, kind: MediaKind, ids: List<Long>): List<CaptureDateEntity>

    @Query("SELECT * FROM capture_date WHERE volumeName = :volume AND kind = :kind")
    abstract suspend fun all(volume: String, kind: MediaKind): List<CaptureDateEntity>

    @Upsert abstract suspend fun upsert(rows: List<CaptureDateEntity>)

    @Query("""
        DELETE FROM capture_date WHERE volumeName = :volume AND kind = :kind AND mediaStoreId IN (:ids)
          AND NOT EXISTS (
              SELECT 1 FROM trash_item AS t WHERE t.volumeName = capture_date.volumeName AND t.kind = capture_date.kind
                AND t.mediaStoreId = capture_date.mediaStoreId
          )
    """)
    abstract suspend fun delete(volume: String, kind: MediaKind, ids: List<Long>)

    @Query(INDEXED_DATES)
    abstract suspend fun indexed(volume: String, kind: MediaKind, epoch: Long, ids: List<Long>): List<IndexedDate>

    @Upsert abstract suspend fun upsertPending(rows: List<PendingDateEntity>)

    @Query("SELECT EXISTS(SELECT 1 FROM pending_date)") abstract suspend fun hasPending(): Boolean

    @Query("SELECT mediaStoreId FROM pending_date WHERE volumeName = :volume AND kind = :kind AND mediaStoreId IN (:ids)")
    abstract suspend fun pendingIn(volume: String, kind: MediaKind, ids: List<Long>): List<Long>

    @Query("SELECT COUNT(*) $EFFECTIVE") abstract suspend fun pendingCount(epoch: Long): Int

    @Query("SELECT COUNT(*) $EFFECTIVE $VISIBLE_PENDING") abstract suspend fun visiblePendingCount(epoch: Long): Int

    @Query("SELECT m.timelineInstant AS previous, p.timelineInstant AS next $EFFECTIVE $VISIBLE_PENDING")
    internal abstract suspend fun visiblePendingMoves(epoch: Long): List<PendingDateMove>

    @Query(MOVE_PENDING)
    internal abstract suspend fun movePending(epoch: Long): Int

    @Query(CARRY_APPLIED_INTO_STAGING) internal abstract suspend fun carryAppliedIntoStaging(): Int

    @Query("SELECT * FROM date_rule_state WHERE volumeName = :volume")
    abstract suspend fun ruleState(volume: String): DateRuleStateEntity?

    @Query("DELETE FROM pending_date") abstract suspend fun clearPending()

    @Upsert abstract suspend fun markRule(state: DateRuleStateEntity)
}

internal suspend fun LibraryDatabase.applyPendingDates(expectedEpoch: Long): Boolean = withTransaction {
    val dates = captureDateDao()
    val library = libraryDao()
    val access = library.accessState()
    if (access?.phase != AccessPhase.READY || access.accessEpoch != expectedEpoch) return@withTransaction false
    val moves = dates.visiblePendingMoves(expectedEpoch)
    val bulk = dates.pendingCount(expectedEpoch) > BULK_APPLY_THRESHOLD
    if (bulk) library.setCollectionTriggers(false)
    val changed = dates.movePending(expectedEpoch) > 0
    if (bulk && changed) {
        library.beginBulkCollectionProjection(null)
        library.finishBulkCollectionProjection(null)
    } else if (bulk) {
        library.setCollectionTriggers(true)
    }
    if (changed) {
        library.advancePresentationRevisionTransaction(
            TimelineDayAdvance.Delta(moves.map(PendingDateMove::previous), moves.map(PendingDateMove::next)),
        )
        dates.carryAppliedIntoStaging()
    }
    dates.clearPending()
    changed
}

internal const val BULK_APPLY_THRESHOLD = 5_000
