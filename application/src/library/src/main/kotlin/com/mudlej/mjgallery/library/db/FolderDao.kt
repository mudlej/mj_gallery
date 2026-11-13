package com.mudlej.mjgallery.library.db

import androidx.room.Dao
import androidx.room.Query
import com.mudlej.mjgallery.domain.media.MediaKind

@Dao
interface FolderDao {
    @Query("SELECT sortKeyVersion FROM collection_projection_control WHERE singletonId = 1")
    suspend fun collectionSortKeyVersion(): String?

    @Query(FolderSql.ROOT_SECTIONS)
    suspend fun rootSections(expectedRevision: Long): List<FolderSectionRow>

    @Query(FolderSql.NODE)
    suspend fun node(expectedRevision: Long, volumeName: String, parent: String): FolderNodeEntity?

    @Query(FolderSql.CHILD_COUNT)
    suspend fun childCount(expectedRevision: Long, volumeName: String, parent: String): Int

    @Query(FolderSql.CHILDREN_EN_START)
    suspend fun childrenEnglishStart(
        expectedRevision: Long,
        volumeName: String,
        parent: String,
        limit: Int,
    ): List<FolderChildPageRow>

    @Query(FolderSql.CHILDREN_AR_START)
    suspend fun childrenArabicStart(
        expectedRevision: Long,
        volumeName: String,
        parent: String,
        limit: Int,
    ): List<FolderChildPageRow>

    @Query(FolderSql.CHILDREN_EN_AFTER)
    suspend fun childrenEnglishAfter(
        expectedRevision: Long,
        volumeName: String,
        parent: String,
        sortKey: ByteArray,
        relativePath: String,
        limit: Int,
    ): List<FolderChildPageRow>

    @Query(FolderSql.CHILDREN_AR_AFTER)
    suspend fun childrenArabicAfter(
        expectedRevision: Long,
        volumeName: String,
        parent: String,
        sortKey: ByteArray,
        relativePath: String,
        limit: Int,
    ): List<FolderChildPageRow>

    @Query(FolderSql.CHILDREN_EN_BEFORE)
    suspend fun childrenEnglishBefore(
        expectedRevision: Long,
        volumeName: String,
        parent: String,
        sortKey: ByteArray,
        relativePath: String,
        limit: Int,
    ): List<FolderChildPageRow>

    @Query(FolderSql.CHILDREN_AR_BEFORE)
    suspend fun childrenArabicBefore(
        expectedRevision: Long,
        volumeName: String,
        parent: String,
        sortKey: ByteArray,
        relativePath: String,
        limit: Int,
    ): List<FolderChildPageRow>

    @Query(FolderSql.CHILDREN_EN_END)
    suspend fun childrenEnglishEnd(
        expectedRevision: Long,
        volumeName: String,
        parent: String,
        limit: Int,
    ): List<FolderChildPageRow>

    @Query(FolderSql.CHILDREN_AR_END)
    suspend fun childrenArabicEnd(
        expectedRevision: Long,
        volumeName: String,
        parent: String,
        limit: Int,
    ): List<FolderChildPageRow>

    @Query(FolderSql.CHILD_EXACT)
    suspend fun childExact(
        expectedRevision: Long,
        volumeName: String,
        parent: String,
        relativePath: String,
    ): FolderChildPageRow?

    @Query(FolderSql.CHILDREN_EN_COUNT_BEFORE)
    suspend fun childrenEnglishCountBefore(
        expectedRevision: Long,
        volumeName: String,
        parent: String,
        sortKey: ByteArray,
        relativePath: String,
    ): Int

    @Query(FolderSql.CHILDREN_AR_COUNT_BEFORE)
    suspend fun childrenArabicCountBefore(
        expectedRevision: Long,
        volumeName: String,
        parent: String,
        sortKey: ByteArray,
        relativePath: String,
    ): Int

    @Query(FolderSql.DESCENDANT_COUNT)
    suspend fun descendantCount(expectedRevision: Long, volumeName: String, parent: String): Int

    @Query(FolderSql.DIRECT_START)
    suspend fun directStart(
        expectedRevision: Long,
        volumeName: String,
        parent: String,
        limit: Int,
    ): List<TimelinePageRow>

    @Query(FolderSql.DIRECT_END)
    suspend fun directEnd(
        expectedRevision: Long,
        volumeName: String,
        parent: String,
        limit: Int,
    ): List<TimelinePageRow>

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

internal object FolderSql {
    private const val ACTIVE_MEDIA = """
        FROM media_item AS m
        JOIN access_state AS a ON a.singletonId = 1 AND a.phase = 'READY'
          AND a.albumMetadataReady = 1 AND a.presentationRevision = :expectedRevision
          AND a.accessEpoch = m.accessEpoch
        JOIN volume_checkpoint AS v ON v.volumeName = m.volumeName AND v.mounted = 1
          AND v.reconcileState = 'READY' AND v.committedAccessEpoch = a.accessEpoch
        WHERE m.volumeName = :volumeName
          AND ((m.kind = 'IMAGE' AND a.imageGrant != 'DENIED')
            OR (m.kind = 'VIDEO' AND a.videoGrant != 'DENIED'))
    """ + NOT_HIDDEN
    private const val ACTIVE_NODES = """
        FROM folder_node AS n
        JOIN access_state AS a ON a.singletonId = 1 AND a.phase = 'READY'
          AND a.albumMetadataReady = 1 AND a.presentationRevision = :expectedRevision
        JOIN volume_checkpoint AS v ON v.volumeName = n.volumeName AND v.mounted = 1
          AND v.reconcileState = 'READY' AND v.committedAccessEpoch = a.accessEpoch
    """
    private const val MEDIA = """
        SELECT m.volumeName, m.kind, m.mediaStoreId, m.displayName, m.mimeType, m.width,
               m.height, m.durationMillis, m.timelineInstant, m.dateAdded,
               m.generationModified, m.size
    """
    private const val DIRECT = ACTIVE_MEDIA + """
        AND ((:parent = '' AND (m.relativePath IS NULL OR m.relativePath = ''))
          OR (:parent != '' AND m.relativePath = :parent))
    """
    private const val MEDIA_ORDER = """
        ORDER BY m.timelineSortInstant, m.dateAddedSortValue, m.volumeName, m.kind, m.mediaStoreIdSortValue
    """
    private const val CHILD_SELECT = """
        SELECT n.volumeName, n.relativePath, n.itemCount, s.englishKey, s.arabicKey,
               c.kind AS coverKind, c.mediaStoreId AS coverMediaStoreId,
               c.displayName AS coverDisplayName, c.mimeType AS coverMimeType,
               c.width AS coverWidth, c.height AS coverHeight,
               c.durationMillis AS coverDurationMillis,
               c.timelineInstant AS coverTimelineInstant, c.dateAdded AS coverDateAdded,
               c.generationModified AS coverGenerationModified, c.size AS coverSize
    """
    private const val CHILD_JOINS = """
        JOIN folder_node AS n ON n.volumeName = s.volumeName AND n.relativePath = s.relativePath
        JOIN access_state AS a ON a.singletonId = 1 AND a.phase = 'READY'
          AND a.albumMetadataReady = 1 AND a.presentationRevision = :expectedRevision
        JOIN volume_checkpoint AS v ON v.volumeName = n.volumeName AND v.mounted = 1
          AND v.reconcileState = 'READY' AND v.committedAccessEpoch = a.accessEpoch
        JOIN folder_membership AS f ON f.rowid = (
            SELECT cover.rowid FROM folder_membership AS cover
            WHERE cover.folderVolumeName = n.volumeName
              AND cover.folderRelativePath = n.relativePath
            ORDER BY cover.timelineSortInstant, cover.dateAddedSortValue,
                     cover.kind, cover.mediaStoreIdSortValue LIMIT 1
        )
        JOIN media_item AS c ON c.volumeName = f.folderVolumeName AND c.kind = f.kind
          AND c.mediaStoreId = f.mediaStoreId AND c.accessEpoch = a.accessEpoch
        WHERE s.volumeName = :volumeName AND s.parentPath = :parent AND s.keysReady = 1
    """
    private const val CHILD_FROM_EN = """
        FROM folder_sort_key AS s INDEXED BY index_folder_sort_key_en
    """ + CHILD_JOINS
    private const val CHILD_FROM_AR = """
        FROM folder_sort_key AS s INDEXED BY index_folder_sort_key_ar
    """ + CHILD_JOINS
    private const val CHILD_COUNT_FROM_EN = """
        FROM folder_sort_key AS s INDEXED BY index_folder_sort_key_en
        JOIN folder_node AS n ON n.volumeName = s.volumeName AND n.relativePath = s.relativePath
        JOIN access_state AS a ON a.singletonId = 1 AND a.phase = 'READY'
          AND a.albumMetadataReady = 1 AND a.presentationRevision = :expectedRevision
        JOIN volume_checkpoint AS v ON v.volumeName = n.volumeName AND v.mounted = 1
          AND v.reconcileState = 'READY' AND v.committedAccessEpoch = a.accessEpoch
        WHERE s.volumeName = :volumeName AND s.parentPath = :parent AND s.keysReady = 1
    """
    private const val CHILD_COUNT_FROM_AR = """
        FROM folder_sort_key AS s INDEXED BY index_folder_sort_key_ar
        JOIN folder_node AS n ON n.volumeName = s.volumeName AND n.relativePath = s.relativePath
        JOIN access_state AS a ON a.singletonId = 1 AND a.phase = 'READY'
          AND a.albumMetadataReady = 1 AND a.presentationRevision = :expectedRevision
        JOIN volume_checkpoint AS v ON v.volumeName = n.volumeName AND v.mounted = 1
          AND v.reconcileState = 'READY' AND v.committedAccessEpoch = a.accessEpoch
        WHERE s.volumeName = :volumeName AND s.parentPath = :parent AND s.keysReady = 1
    """
    private const val CHILD_EXACT_FROM = """
        FROM folder_node AS n INDEXED BY sqlite_autoindex_folder_node_1
        JOIN folder_sort_key AS s
          ON s.volumeName = n.volumeName AND s.relativePath = n.relativePath AND s.keysReady = 1
        JOIN access_state AS a ON a.singletonId = 1 AND a.phase = 'READY'
          AND a.albumMetadataReady = 1 AND a.presentationRevision = :expectedRevision
        JOIN volume_checkpoint AS v ON v.volumeName = n.volumeName AND v.mounted = 1
          AND v.reconcileState = 'READY' AND v.committedAccessEpoch = a.accessEpoch
        JOIN folder_membership AS f ON f.rowid = (
            SELECT cover.rowid FROM folder_membership AS cover
            WHERE cover.folderVolumeName = n.volumeName
              AND cover.folderRelativePath = n.relativePath
            ORDER BY cover.timelineSortInstant, cover.dateAddedSortValue,
                     cover.kind, cover.mediaStoreIdSortValue LIMIT 1
        )
        JOIN media_item AS c ON c.volumeName = f.folderVolumeName AND c.kind = f.kind
          AND c.mediaStoreId = f.mediaStoreId AND c.accessEpoch = a.accessEpoch
        WHERE n.volumeName = :volumeName AND n.parentPath = :parent
          AND n.relativePath = :relativePath
    """

    const val ROOT_SECTIONS = """
        SELECT n.volumeName,
               (SELECT COUNT(*) FROM folder_node AS child
                WHERE child.volumeName = n.volumeName AND child.parentPath = '') AS childCount,
               n.directItemCount
    """ + ACTIVE_NODES + """
        WHERE n.relativePath = ''
        ORDER BY n.volumeName != 'external_primary', n.volumeName COLLATE BINARY
    """
    const val NODE = "SELECT n.* " + ACTIVE_NODES +
        " WHERE n.volumeName = :volumeName AND n.relativePath = :parent LIMIT 1"
    const val CHILD_COUNT = "SELECT COUNT(*) " + ACTIVE_NODES +
        " WHERE n.volumeName = :volumeName AND n.parentPath = :parent"
    const val DESCENDANT_COUNT = "SELECT COALESCE((SELECT n.itemCount " + ACTIVE_NODES +
        " WHERE n.volumeName = :volumeName AND n.relativePath = :parent), 0)"

    const val CHILDREN_EN_START = CHILD_SELECT + CHILD_FROM_EN +
        " ORDER BY s.englishKey, s.relativePath COLLATE BINARY LIMIT :limit"
    const val CHILDREN_AR_START = CHILD_SELECT + CHILD_FROM_AR +
        " ORDER BY s.arabicKey, s.relativePath COLLATE BINARY LIMIT :limit"
    const val CHILDREN_EN_AFTER = CHILD_SELECT + CHILD_FROM_EN +
        " AND (s.englishKey, s.relativePath) > (:sortKey, :relativePath)" +
        " ORDER BY s.englishKey, s.relativePath COLLATE BINARY LIMIT :limit"
    const val CHILDREN_AR_AFTER = CHILD_SELECT + CHILD_FROM_AR +
        " AND (s.arabicKey, s.relativePath) > (:sortKey, :relativePath)" +
        " ORDER BY s.arabicKey, s.relativePath COLLATE BINARY LIMIT :limit"
    const val CHILDREN_EN_BEFORE = CHILD_SELECT + CHILD_FROM_EN +
        " AND (s.englishKey, s.relativePath) < (:sortKey, :relativePath)" +
        " ORDER BY s.englishKey DESC, s.relativePath COLLATE BINARY DESC LIMIT :limit"
    const val CHILDREN_AR_BEFORE = CHILD_SELECT + CHILD_FROM_AR +
        " AND (s.arabicKey, s.relativePath) < (:sortKey, :relativePath)" +
        " ORDER BY s.arabicKey DESC, s.relativePath COLLATE BINARY DESC LIMIT :limit"
    const val CHILDREN_EN_END = CHILD_SELECT + CHILD_FROM_EN +
        " ORDER BY s.englishKey DESC, s.relativePath COLLATE BINARY DESC LIMIT :limit"
    const val CHILDREN_AR_END = CHILD_SELECT + CHILD_FROM_AR +
        " ORDER BY s.arabicKey DESC, s.relativePath COLLATE BINARY DESC LIMIT :limit"
    const val CHILD_EXACT = CHILD_SELECT + CHILD_EXACT_FROM + " LIMIT 1"
    const val CHILDREN_EN_COUNT_BEFORE = "SELECT COUNT(*) " + CHILD_COUNT_FROM_EN +
        " AND (s.englishKey, s.relativePath) < (:sortKey, :relativePath)"
    const val CHILDREN_AR_COUNT_BEFORE = "SELECT COUNT(*) " + CHILD_COUNT_FROM_AR +
        " AND (s.arabicKey, s.relativePath) < (:sortKey, :relativePath)"

    const val DIRECT_START = MEDIA + DIRECT + MEDIA_ORDER + " LIMIT :limit"
    const val DIRECT_END = MEDIA + DIRECT + """
        ORDER BY m.timelineSortInstant DESC, m.dateAddedSortValue DESC,
                 m.volumeName DESC, m.kind DESC, m.mediaStoreIdSortValue DESC LIMIT :limit
    """
    const val DIRECT_COUNT = "SELECT COUNT(*) " + DIRECT
    const val DIRECT_EXACT = MEDIA + DIRECT +
        " AND m.kind = :kind AND m.mediaStoreId = :mediaStoreId LIMIT 1"
    const val DIRECT_AFTER = MEDIA + DIRECT + """
        AND (m.timelineSortInstant, m.dateAddedSortValue, m.volumeName, m.kind,
             m.mediaStoreIdSortValue) >
            (:timelineSortInstant, :dateAddedSortValue, :volumeName, :kind, :mediaStoreIdSortValue)
    """ + MEDIA_ORDER + " LIMIT :limit"
    const val DIRECT_BEFORE = MEDIA + DIRECT + """
        AND (m.timelineSortInstant, m.dateAddedSortValue, m.volumeName, m.kind,
             m.mediaStoreIdSortValue) <
            (:timelineSortInstant, :dateAddedSortValue, :volumeName, :kind, :mediaStoreIdSortValue)
        ORDER BY m.timelineSortInstant DESC, m.dateAddedSortValue DESC,
                 m.volumeName DESC, m.kind DESC, m.mediaStoreIdSortValue DESC LIMIT :limit
    """
    const val DIRECT_COUNT_BEFORE = "SELECT COUNT(*) " + DIRECT + """
        AND (m.timelineSortInstant, m.dateAddedSortValue, m.volumeName, m.kind,
             m.mediaStoreIdSortValue) <
            (:timelineSortInstant, :dateAddedSortValue, :volumeName, :kind, :mediaStoreIdSortValue)
    """
}
