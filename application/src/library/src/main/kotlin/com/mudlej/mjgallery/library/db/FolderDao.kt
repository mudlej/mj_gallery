package com.mudlej.mjgallery.library.db

import androidx.room.Dao
import androidx.room.Query

@Dao
interface FolderDao {
    @Query(FolderSql.CHILDREN)
    suspend fun children(expectedRevision: Long, volumeName: String?, parent: String): List<FolderChildRow>

    @Query(FolderSql.DIRECT_COUNTS)
    suspend fun directCounts(expectedRevision: Long, volumeName: String?, parent: String): List<FolderDirectCount>

    @Query(FolderSql.DESCENDANT_COUNT)
    suspend fun descendantCount(expectedRevision: Long, volumeName: String, parent: String): Int

    @Query(FolderSql.COVER)
    suspend fun cover(expectedRevision: Long, volumeName: String, parent: String): TimelinePageRow?

    @Query(FolderSql.DIRECT_PAGE)
    suspend fun directPage(expectedRevision: Long, volumeName: String, parent: String, limit: Int, offset: Int): List<TimelinePageRow>
}

data class FolderChildRow(val volumeName: String, val relativePath: String, val itemCount: Int)
data class FolderDirectCount(val volumeName: String, val itemCount: Int)

internal object FolderSql {
    private const val ACTIVE = """
        FROM media_item m JOIN access_state a ON a.singletonId = 1
          AND a.phase = 'READY' AND a.albumMetadataReady = 1
          AND a.presentationRevision = :expectedRevision AND a.accessEpoch = m.accessEpoch
        JOIN volume_checkpoint v ON v.volumeName = m.volumeName AND v.mounted = 1
          AND v.reconcileState = 'READY' AND v.committedAccessEpoch = a.accessEpoch
        WHERE (:volumeName IS NULL OR m.volumeName = :volumeName)
          AND ((m.kind = 'IMAGE' AND a.imageGrant != 'DENIED')
            OR (m.kind = 'VIDEO' AND a.videoGrant != 'DENIED'))
    """
    private const val DESCENDANTS = ACTIVE + """
        AND m.relativePath >= :parent COLLATE BINARY
        AND (:parent = '' OR substr(:parent, -1) != '/' OR
             m.relativePath < substr(:parent, 1, length(:parent) - 1) || '0' COLLATE BINARY)
        AND substr(m.relativePath, 1, length(:parent)) = :parent COLLATE BINARY
        AND (:parent = '' OR substr(:parent, -1) = '/' OR m.relativePath = :parent)
    """
    const val CHILDREN = """
        SELECT volumeName, :parent || CASE WHEN instr(remainder, '/') = 0 THEN remainder
            ELSE substr(remainder, 1, instr(remainder, '/')) END AS relativePath, COUNT(*) AS itemCount
        FROM (SELECT m.volumeName, substr(m.relativePath, length(:parent) + 1) AS remainder
    """ + DESCENDANTS + """
          AND length(m.relativePath) > length(:parent))
        GROUP BY volumeName, relativePath
    """
    const val DIRECT_COUNTS = "SELECT m.volumeName, COUNT(*) AS itemCount " + ACTIVE +
        " AND m.relativePath = :parent GROUP BY m.volumeName"
    private const val FOLDER_RANGE = """
        AND m.volumeName = :volumeName
        AND m.relativePath < CASE WHEN substr(:parent, -1) = '/'
            THEN substr(:parent, 1, length(:parent) - 1) || '0' ELSE :parent || char(0) END COLLATE BINARY
    """
    const val DESCENDANT_COUNT = "SELECT COUNT(*) " + DESCENDANTS + FOLDER_RANGE
    private const val MEDIA = """
        SELECT m.volumeName, m.kind, m.mediaStoreId, m.displayName, m.mimeType, m.width,
            m.height, m.durationMillis, m.timelineInstant, m.dateAdded, m.generationModified, m.size
    """
    private const val ORDER = """
        ORDER BY m.timelineSortInstant, m.dateAddedSortValue, m.volumeName, m.kind, m.mediaStoreIdSortValue
    """
    const val COVER = MEDIA + DESCENDANTS + FOLDER_RANGE + ORDER + " LIMIT 1"
    const val DIRECT_PAGE = MEDIA + ACTIVE + " AND m.volumeName = :volumeName AND m.relativePath = :parent " + ORDER + " LIMIT :limit OFFSET :offset"
}
