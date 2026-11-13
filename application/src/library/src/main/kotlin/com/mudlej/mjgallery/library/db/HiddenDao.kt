package com.mudlej.mjgallery.library.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.mudlej.mjgallery.domain.media.MediaKind

data class HiddenMediaRow(
    val volumeName: String,
    val kind: MediaKind,
    val mediaStoreId: Long,
    val relativePath: String?,
    val displayName: String,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val durationMillis: Long,
    val timelineInstant: Long,
    val dateAdded: Long,
    val generationModified: Long,
    val size: Long,
)

private const val VISIBLE = """
    FROM media_item AS m
    JOIN access_state AS a ON a.singletonId = 1 AND a.phase = 'READY' AND a.accessEpoch = m.accessEpoch
    JOIN volume_checkpoint AS v ON v.volumeName = m.volumeName AND v.mounted = 1
      AND v.reconcileState = 'READY' AND v.committedAccessEpoch = a.accessEpoch
    WHERE ((m.kind = 'IMAGE' AND a.imageGrant != 'DENIED') OR (m.kind = 'VIDEO' AND a.videoGrant != 'DENIED'))
"""

@Dao
abstract class HiddenDao {
    @Query("SELECT dateAdded FROM media_item WHERE volumeName = :volume AND kind = :kind AND mediaStoreId = :id")
    abstract suspend fun mediaDateAdded(volume: String, kind: MediaKind, id: Long): Long?

    @Query("SELECT m.timelineInstant $VISIBLE AND m.volumeName = :volume AND m.kind = :kind AND m.mediaStoreId = :id $NOT_HIDDEN")
    abstract suspend fun visibleInstant(volume: String, kind: MediaKind, id: Long): Long?

    @Upsert abstract suspend fun upsert(row: HiddenItemEntity)

    @Query("DELETE FROM hidden_item WHERE volumeName = :volume AND kind = :kind AND mediaStoreId = :id")
    abstract suspend fun delete(volume: String, kind: MediaKind, id: Long): Int

    @Query("UPDATE media_item SET accessEpoch = accessEpoch WHERE volumeName = :volume AND kind = :kind AND mediaStoreId = :id")
    abstract suspend fun touch(volume: String, kind: MediaKind, id: Long)

    @Query("""
        SELECT m.volumeName, m.kind, m.mediaStoreId, m.relativePath, m.displayName, m.mimeType, m.width,
               m.height, m.durationMillis, m.timelineInstant, m.dateAdded, m.generationModified, m.size
        $VISIBLE
          AND EXISTS (SELECT 1 FROM hidden_item AS h WHERE h.volumeName = m.volumeName AND h.kind = m.kind
              AND h.mediaStoreId = m.mediaStoreId AND h.dateAdded = m.dateAdded)
        ORDER BY m.volumeName, m.relativePath, m.timelineSortInstant, m.dateAddedSortValue, m.kind, m.mediaStoreIdSortValue
    """)
    abstract suspend fun hiddenRows(): List<HiddenMediaRow>

    @Query("""
        DELETE FROM hidden_item WHERE volumeName IN (
            SELECT v.volumeName FROM volume_checkpoint AS v
            JOIN access_state AS a ON a.singletonId = 1 AND a.phase = 'READY'
              AND a.imageGrant = 'FULL' AND a.videoGrant = 'FULL' AND v.committedAccessEpoch = a.accessEpoch
            WHERE v.mounted = 1 AND v.reconcileState = 'READY')
        AND NOT EXISTS (SELECT 1 FROM media_item AS m WHERE m.volumeName = hidden_item.volumeName
            AND m.kind = hidden_item.kind AND m.mediaStoreId = hidden_item.mediaStoreId AND m.dateAdded = hidden_item.dateAdded)
        AND NOT EXISTS (SELECT 1 FROM trash_item AS t WHERE t.volumeName = hidden_item.volumeName
            AND t.kind = hidden_item.kind AND t.mediaStoreId = hidden_item.mediaStoreId AND t.dateAdded = hidden_item.dateAdded)
    """)
    abstract suspend fun pruneMissing(): Int
}
