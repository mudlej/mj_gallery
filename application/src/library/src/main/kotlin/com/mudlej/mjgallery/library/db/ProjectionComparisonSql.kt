package com.mudlej.mjgallery.library.db

internal const val REPLACEMENT_ROWS_DIFFER = """
    WITH active_rows AS (
        SELECT m.volumeName, m.kind, m.mediaStoreId, m.relativePath, m.displayName, m.mimeType,
               m.width, m.height, m.durationMillis, m.timelineInstant, m.dateAdded,
               m.generationModified, m.size
        FROM media_item AS m
        JOIN access_state AS a
          ON a.singletonId = 1 AND a.phase = 'READY'
         AND a.accessEpoch = :expectedEpoch AND a.accessEpoch = m.accessEpoch
        JOIN volume_checkpoint AS v
          ON v.volumeName = m.volumeName AND v.mounted = 1
         AND v.reconcileState = 'READY' AND v.committedAccessEpoch = a.accessEpoch
        WHERE (:volumeName IS NULL OR m.volumeName = :volumeName)
          AND ((m.kind = 'IMAGE' AND a.imageGrant != 'DENIED')
            OR (m.kind = 'VIDEO' AND a.videoGrant != 'DENIED'))
    ), staged_rows AS (
        SELECT s.volumeName, s.kind, s.mediaStoreId, s.relativePath, s.displayName, s.mimeType,
               s.width, s.height, s.durationMillis, s.timelineInstant, s.dateAdded,
               s.generationModified, s.size
        FROM reconcile_staging AS s
        WHERE s.runId = :runId AND s.candidateAccessEpoch = :expectedEpoch
          AND s.isPending = 0 AND s.isTrashed = 0
          AND (:volumeName IS NULL OR s.volumeName = :volumeName)
          AND s.volumeName IN (:readyVolumeNames)
          AND ((s.kind = 'IMAGE' AND :imageGrant != 'DENIED')
            OR (s.kind = 'VIDEO' AND :videoGrant != 'DENIED'))
    )
    SELECT EXISTS(SELECT * FROM active_rows EXCEPT SELECT * FROM staged_rows)
        OR EXISTS(SELECT * FROM staged_rows EXCEPT SELECT * FROM active_rows)
"""

internal const val STAGED_VOLUME_ROWS_DIFFER = """
    SELECT EXISTS(
        SELECT 1
        FROM reconcile_staging AS s
        WHERE s.runId = :runId AND s.volumeName = :volumeName
          AND s.candidateAccessEpoch = :expectedEpoch
          AND s.isPending = 0 AND s.isTrashed = 0
          AND ((s.kind = 'IMAGE' AND :imageGrant != 'DENIED')
            OR (s.kind = 'VIDEO' AND :videoGrant != 'DENIED'))
          AND NOT EXISTS(
              SELECT 1
              FROM media_item AS m
              WHERE m.volumeName = s.volumeName AND m.kind = s.kind
                AND m.mediaStoreId = s.mediaStoreId
                AND m.accessEpoch = s.candidateAccessEpoch
                AND m.relativePath IS s.relativePath
                AND m.displayName = s.displayName AND m.mimeType = s.mimeType
                AND m.width = s.width AND m.height = s.height
                AND m.durationMillis = s.durationMillis
                AND m.timelineInstant = s.timelineInstant
                AND m.dateAdded = s.dateAdded
                AND m.generationModified = s.generationModified
                AND m.size = s.size
          )
    )
"""
