package com.mudlej.mjgallery.library.db

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

@Entity(tableName = "memory_source_state")
data class MemorySourceStateEntity(@PrimaryKey val singletonId: Int = 1)

@Entity(tableName = "memory_source_album", primaryKeys = ["volumeName", "relativePath"])
data class MemorySourceAlbumEntity(val volumeName: String, val relativePath: String)

data class MemoryChoiceRow(@Embedded val album: AlbumSummaryRow, val included: Boolean)

internal object MemorySourceSql {
    private const val CUSTOMIZED = "EXISTS (SELECT 1 FROM memory_source_state)"
    private const val PINNED = "EXISTS (SELECT 1 FROM album_aggregate AS g WHERE g.volumeName = m.volumeName AND g.relativePath = m.relativePath"
    const val CAMERA_ROW = "$PINNED AND g.pinRank = 0)"

    const val SOURCE_ROW = """
        AND (CASE WHEN $CUSTOMIZED THEN EXISTS (SELECT 1 FROM memory_source_album AS ms
                WHERE ms.volumeName = m.volumeName AND ms.relativePath = m.relativePath)
            ELSE $PINNED AND g.pinRank < 2) END)
    """

    const val CHOICES = """
        SELECT g.volumeName, g.relativePath, g.itemCount,
               c.timelineInstant AS newestTimelineInstant, g.pinRank,
               c.kind AS coverKind, c.mediaStoreId AS coverMediaStoreId,
               c.displayName AS coverDisplayName, c.mimeType AS coverMimeType,
               c.width AS coverWidth, c.height AS coverHeight,
               c.durationMillis AS coverDurationMillis,
               c.timelineInstant AS coverTimelineInstant, c.dateAdded AS coverDateAdded,
               c.generationModified AS coverGenerationModified, c.size AS coverSize,
               CASE WHEN $CUSTOMIZED THEN EXISTS (SELECT 1 FROM memory_source_album AS ms
                       WHERE ms.volumeName = g.volumeName AND ms.relativePath = g.relativePath)
                   ELSE g.pinRank < 2 END AS included
        FROM album_aggregate AS g
        CROSS JOIN access_state AS a
          ON a.singletonId = 1 AND a.phase = 'READY' AND a.albumMetadataReady = 1
         AND a.presentationRevision = :expectedRevision
        CROSS JOIN volume_checkpoint AS v
          ON v.volumeName = g.volumeName AND v.mounted = 1 AND v.reconcileState = 'READY'
         AND v.committedAccessEpoch = a.accessEpoch
        CROSS JOIN media_item AS c
          ON c.volumeName = g.volumeName AND c.kind = g.coverKind
         AND c.mediaStoreId = g.coverMediaStoreId AND c.accessEpoch = a.accessEpoch
        WHERE NOT EXISTS (SELECT 1 FROM hidden_album AS ha WHERE ha.volumeName = g.volumeName AND ha.relativePath = g.relativePath)
        ORDER BY g.pinRank, lower(g.relativePath), g.relativePath, g.volumeName
    """
}

@Dao
abstract class MemorySourceDao {
    @Query(MemorySourceSql.CHOICES)
    abstract suspend fun choices(expectedRevision: Long): List<MemoryChoiceRow>

    @Query("SELECT COUNT(*) FROM memory_source_state")
    abstract suspend fun customized(): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun markCustomized(row: MemorySourceStateEntity)

    @Query(
        """INSERT OR IGNORE INTO memory_source_album (volumeName, relativePath)
        SELECT volumeName, relativePath FROM album_aggregate WHERE pinRank < 2""",
    )
    abstract suspend fun copyDefaults()

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun include(row: MemorySourceAlbumEntity)

    @androidx.room.Delete
    abstract suspend fun exclude(row: MemorySourceAlbumEntity)

    @Query("DELETE FROM memory_source_album")
    abstract suspend fun clearAlbums()

    @Query("DELETE FROM memory_source_state")
    abstract suspend fun clearCustomized()
}
