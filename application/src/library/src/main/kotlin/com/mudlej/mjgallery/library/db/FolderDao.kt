package com.mudlej.mjgallery.library.db

import androidx.room.Dao
import androidx.room.Query
import com.mudlej.mjgallery.domain.media.MediaKind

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

    @Query(FolderSql.DIRECT_COUNT)
    suspend fun directCount(expectedRevision: Long, volumeName: String, parent: String): Int

    @Query(FolderSql.DIRECT_EXACT)
    suspend fun directExact(
        expectedRevision: Long,
        volumeName: String,
        parent: String,
        kind: MediaKind,
        mediaStoreId: Long,
    ): TimelinePageRow?

    @Query(FolderSql.DIRECT_BEFORE)
    suspend fun directBefore(
        expectedRevision: Long,
        volumeName: String,
        parent: String,
        timelineSortInstant: Long,
        dateAddedSortValue: Long,
        kind: MediaKind,
        mediaStoreIdSortValue: Long,
        limit: Int,
    ): List<TimelinePageRow>

    @Query(FolderSql.DIRECT_AFTER)
    suspend fun directAfter(
        expectedRevision: Long,
        volumeName: String,
        parent: String,
        timelineSortInstant: Long,
        dateAddedSortValue: Long,
        kind: MediaKind,
        mediaStoreIdSortValue: Long,
        limit: Int,
    ): List<TimelinePageRow>

    @Query(FolderSql.DIRECT_COUNT_BEFORE)
    suspend fun directCountBefore(
        expectedRevision: Long,
        volumeName: String,
        parent: String,
        timelineSortInstant: Long,
        dateAddedSortValue: Long,
        kind: MediaKind,
        mediaStoreIdSortValue: Long,
    ): Int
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
    private const val DIRECT = ACTIVE + """
        AND ((:parent = '' AND (m.relativePath IS NULL OR m.relativePath = ''))
          OR (:parent != '' AND m.relativePath = :parent))
    """
    const val DIRECT_COUNTS = "SELECT m.volumeName, COUNT(*) AS itemCount " + DIRECT +
        " GROUP BY m.volumeName"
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
    const val DIRECT_PAGE = MEDIA + DIRECT + ORDER + " LIMIT :limit OFFSET :offset"
    const val DIRECT_COUNT = "SELECT COUNT(*) " + DIRECT
    const val DIRECT_EXACT = MEDIA + DIRECT +
        " AND m.kind = :kind AND m.mediaStoreId = :mediaStoreId LIMIT 1"
    const val DIRECT_AFTER = MEDIA + DIRECT + """
        AND (m.timelineSortInstant, m.dateAddedSortValue, m.volumeName, m.kind,
             m.mediaStoreIdSortValue)
            > (:timelineSortInstant, :dateAddedSortValue, :volumeName, :kind,
               :mediaStoreIdSortValue)
    """ + ORDER + " LIMIT :limit"
    const val DIRECT_BEFORE = MEDIA + DIRECT + """
        AND (m.timelineSortInstant, m.dateAddedSortValue, m.volumeName, m.kind,
             m.mediaStoreIdSortValue)
            < (:timelineSortInstant, :dateAddedSortValue, :volumeName, :kind,
               :mediaStoreIdSortValue)
        ORDER BY m.timelineSortInstant DESC, m.dateAddedSortValue DESC,
                 m.volumeName DESC, m.kind DESC, m.mediaStoreIdSortValue DESC
        LIMIT :limit
    """
    const val DIRECT_COUNT_BEFORE = "SELECT COUNT(*) " + DIRECT + """
        AND (m.timelineSortInstant, m.dateAddedSortValue, m.volumeName, m.kind,
             m.mediaStoreIdSortValue)
            < (:timelineSortInstant, :dateAddedSortValue, :volumeName, :kind,
               :mediaStoreIdSortValue)
    """
}
