package com.mudlej.mjgallery.library.db

import androidx.room.Dao
import androidx.room.Query
import com.mudlej.mjgallery.domain.media.MediaKind

private const val LOCKED_ROWS = """
    SELECT m.volumeName, m.kind, m.mediaStoreId, m.relativePath, m.displayName, m.mimeType, m.width,
           m.height, m.durationMillis, m.timelineInstant, m.dateAdded, m.generationModified, m.size
    FROM media_item AS m
    JOIN access_state AS a ON a.singletonId = 1 AND a.phase = 'READY' AND a.accessEpoch = m.accessEpoch
    JOIN volume_checkpoint AS v ON v.volumeName = m.volumeName AND v.mounted = 1
      AND v.reconcileState = 'READY' AND v.committedAccessEpoch = a.accessEpoch
    WHERE ((m.kind = 'IMAGE' AND a.imageGrant != 'DENIED') OR (m.kind = 'VIDEO' AND a.videoGrant != 'DENIED'))
""" + NOT_HIDDEN_MEDIA + NOT_IN_HIDDEN_ALBUM

@Dao
abstract class LockedDao {
    @Query("$LOCKED_ROWS AND m.volumeName = :volume AND m.kind = :kind AND m.mediaStoreId IN (:ids)")
    abstract suspend fun items(volume: String, kind: MediaKind, ids: List<Long>): List<HiddenMediaRow>

    @Query("$LOCKED_ROWS AND m.volumeName = :volume AND m.relativePath = :path")
    abstract suspend fun album(volume: String, path: String): List<HiddenMediaRow>

    @Query("$LOCKED_ROWS AND m.volumeName = :volume AND substr(COALESCE(m.relativePath, ''), 1, length(:path)) = :path")
    abstract suspend fun folder(volume: String, path: String): List<HiddenMediaRow>
}
