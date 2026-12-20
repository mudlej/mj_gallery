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

    @Query(FolderSql.PINNED_CHILDREN)
    suspend fun pinnedChildren(
        expectedRevision: Long,
        volumeName: String?,
        parent: String,
    ): List<FolderChildPageRow>

    @Query(FolderSql.SHORTCUTS)
    suspend fun shortcuts(expectedRevision: Long): List<FolderChildPageRow>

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

    @Query(FolderSql.DIRECT_EXACT_IDS)
    suspend fun directExactIds(
        expectedRevision: Long,
        volumeName: String,
        parent: String,
        kind: MediaKind,
        mediaStoreIds: List<Long>,
    ): List<TimelinePageRow>
}

internal object FolderSql {
    private const val NO_HIDDEN_ALBUM = "NOT EXISTS (SELECT 1 FROM hidden_album)"
    private const val HIDDEN_BELOW = """(SELECT COALESCE(SUM(hn.directItemCount), 0) FROM hidden_album AS ha
        JOIN folder_node AS hn ON hn.volumeName = ha.volumeName AND hn.relativePath = ha.relativePath
        WHERE ha.volumeName = n.volumeName AND substr(ha.relativePath, 1, length(n.relativePath)) = n.relativePath)"""
    private const val HIDDEN_BELOW_CHILD = """(SELECT COALESCE(SUM(hn.directItemCount), 0) FROM hidden_album AS ha
        JOIN folder_node AS hn ON hn.volumeName = ha.volumeName AND hn.relativePath = ha.relativePath
        WHERE ha.volumeName = child.volumeName AND substr(ha.relativePath, 1, length(child.relativePath)) = child.relativePath)"""
    private const val VISIBLE_COUNT = "CASE WHEN $NO_HIDDEN_ALBUM THEN n.itemCount ELSE n.itemCount - $HIDDEN_BELOW END"
    private const val SHOWN_NODE = " AND ($NO_HIDDEN_ALBUM OR n.itemCount > $HIDDEN_BELOW) "
    private const val VISIBLE_DIRECT = """CASE WHEN $NO_HIDDEN_ALBUM OR NOT EXISTS (SELECT 1 FROM hidden_album AS ha
        WHERE ha.volumeName = n.volumeName AND ha.relativePath = n.relativePath) THEN n.directItemCount ELSE 0 END"""
    private const val PINNED_CHILD_OF = """SELECT 1 FROM folder_pin AS lp WHERE lp.volumeName = :volumeName
        AND length(lp.relativePath) > length(:parent) AND substr(lp.relativePath, 1, length(:parent)) = :parent
        AND instr(rtrim(substr(lp.relativePath, length(:parent) + 1), '/'), '/') = 0"""
    private const val PINNED_CHILD_OF_ROOT = """SELECT 1 FROM folder_pin AS lp WHERE lp.volumeName = n.volumeName
        AND instr(rtrim(lp.relativePath, '/'), '/') = 0 AND lp.relativePath != ''"""
    private const val NOT_PINNED_NODE = " AND (NOT EXISTS ($PINNED_CHILD_OF) OR NOT EXISTS (SELECT 1 FROM folder_pin AS fp " +
        "WHERE fp.volumeName = n.volumeName AND fp.relativePath = n.relativePath)) "
    private const val ROOT_CHILDREN = """FROM folder_node AS child
                WHERE child.volumeName = n.volumeName AND child.parentPath = ''
                  AND ($NO_HIDDEN_ALBUM OR child.itemCount > $HIDDEN_BELOW_CHILD)"""

    private const val COVER_ROW = """CASE WHEN $NO_HIDDEN_ALBUM OR NOT EXISTS (SELECT 1 FROM hidden_album AS ha
            WHERE ha.volumeName = n.volumeName AND substr(ha.relativePath, 1, length(n.relativePath)) = n.relativePath)
        THEN (
            SELECT cover.rowid FROM folder_membership AS cover
            WHERE cover.folderVolumeName = n.volumeName
              AND cover.folderRelativePath = n.relativePath
            ORDER BY cover.timelineSortInstant, cover.dateAddedSortValue,
                     cover.kind, cover.mediaStoreIdSortValue LIMIT 1
        ) ELSE (
            SELECT hc.rowid FROM album_aggregate AS g CROSS JOIN folder_membership AS hc
            WHERE g.volumeName = n.volumeName AND substr(g.relativePath, 1, length(n.relativePath)) = n.relativePath
              AND NOT EXISTS (SELECT 1 FROM hidden_album AS ha WHERE ha.volumeName = g.volumeName AND ha.relativePath = g.relativePath)
              AND hc.folderVolumeName = n.volumeName AND hc.folderRelativePath = n.relativePath
              AND hc.kind = g.coverKind AND hc.mediaStoreId = g.coverMediaStoreId
            ORDER BY g.coverTimelineSortInstant, g.coverDateAddedSortValue, g.coverKind, g.coverMediaStoreIdSortValue LIMIT 1
        ) END"""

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
    """ + NOT_HIDDEN_MEDIA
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
               ${TimelineSql.TILE_GENERATIONS}
    """
    private const val DIRECT = ACTIVE_MEDIA + """
        AND ((:parent = '' AND (m.relativePath IS NULL OR m.relativePath = ''))
          OR (:parent != '' AND m.relativePath = :parent))
        AND NOT EXISTS (SELECT 1 FROM hidden_album AS ha WHERE ha.volumeName = :volumeName AND ha.relativePath = :parent)
    """
    private const val COVER_COLUMNS = """
               c.kind AS coverKind, c.mediaStoreId AS coverMediaStoreId,
               c.displayName AS coverDisplayName, c.mimeType AS coverMimeType,
               c.width AS coverWidth, c.height AS coverHeight,
               c.durationMillis AS coverDurationMillis,
               c.timelineInstant AS coverTimelineInstant, c.dateAdded AS coverDateAdded,
               IFNULL(c.contentGeneration, c.generationModified) AS coverGenerationModified, c.size AS coverSize
    """
    private const val CHILD_SELECT = """
        SELECT n.volumeName, n.relativePath, $VISIBLE_COUNT AS itemCount, s.englishKey, s.arabicKey,
    """ + COVER_COLUMNS
    private const val NODE_COVER_TABLES = """
        JOIN access_state AS a ON a.singletonId = 1 AND a.phase = 'READY'
          AND a.albumMetadataReady = 1 AND a.presentationRevision = :expectedRevision
        JOIN volume_checkpoint AS v ON v.volumeName = n.volumeName AND v.mounted = 1
          AND v.reconcileState = 'READY' AND v.committedAccessEpoch = a.accessEpoch
        JOIN folder_membership AS f ON f.rowid = ($COVER_ROW)
        JOIN media_item AS c ON c.volumeName = f.folderVolumeName AND c.kind = f.kind
          AND c.mediaStoreId = f.mediaStoreId AND c.accessEpoch = a.accessEpoch
    """
    private const val CHILD_TABLES = """
        JOIN folder_node AS n ON n.volumeName = s.volumeName AND n.relativePath = s.relativePath
""" + NODE_COVER_TABLES
    private const val CHILD_JOINS = CHILD_TABLES + """
        WHERE s.volumeName = :volumeName AND s.parentPath = :parent AND s.keysReady = 1 $SHOWN_NODE $NOT_PINNED_NODE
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
        WHERE s.volumeName = :volumeName AND s.parentPath = :parent AND s.keysReady = 1 $SHOWN_NODE $NOT_PINNED_NODE
    """
    private const val CHILD_COUNT_FROM_AR = """
        FROM folder_sort_key AS s INDEXED BY index_folder_sort_key_ar
        JOIN folder_node AS n ON n.volumeName = s.volumeName AND n.relativePath = s.relativePath
        JOIN access_state AS a ON a.singletonId = 1 AND a.phase = 'READY'
          AND a.albumMetadataReady = 1 AND a.presentationRevision = :expectedRevision
        JOIN volume_checkpoint AS v ON v.volumeName = n.volumeName AND v.mounted = 1
          AND v.reconcileState = 'READY' AND v.committedAccessEpoch = a.accessEpoch
        WHERE s.volumeName = :volumeName AND s.parentPath = :parent AND s.keysReady = 1 $SHOWN_NODE $NOT_PINNED_NODE
    """
    private const val CHILD_EXACT_FROM = """
        FROM folder_node AS n INDEXED BY sqlite_autoindex_folder_node_1
        JOIN folder_sort_key AS s
          ON s.volumeName = n.volumeName AND s.relativePath = n.relativePath AND s.keysReady = 1
        JOIN access_state AS a ON a.singletonId = 1 AND a.phase = 'READY'
          AND a.albumMetadataReady = 1 AND a.presentationRevision = :expectedRevision
        JOIN volume_checkpoint AS v ON v.volumeName = n.volumeName AND v.mounted = 1
          AND v.reconcileState = 'READY' AND v.committedAccessEpoch = a.accessEpoch
        JOIN folder_membership AS f ON f.rowid = ($COVER_ROW)
        JOIN media_item AS c ON c.volumeName = f.folderVolumeName AND c.kind = f.kind
          AND c.mediaStoreId = f.mediaStoreId AND c.accessEpoch = a.accessEpoch
        WHERE n.volumeName = :volumeName AND n.parentPath = :parent
          AND n.relativePath = :relativePath $SHOWN_NODE $NOT_PINNED_NODE
    """

    const val ROOT_SECTIONS = """
        SELECT n.volumeName,
               CASE WHEN NOT EXISTS ($PINNED_CHILD_OF_ROOT) THEN (SELECT COUNT(*) $ROOT_CHILDREN)
                    ELSE (SELECT COUNT(*) $ROOT_CHILDREN AND NOT EXISTS (SELECT 1 FROM folder_pin AS fp
                    WHERE fp.volumeName = child.volumeName AND fp.relativePath = child.relativePath)) END AS childCount,
               $VISIBLE_DIRECT AS directItemCount
    """ + ACTIVE_NODES + """
        WHERE n.relativePath = '' $SHOWN_NODE
        ORDER BY n.volumeName != 'external_primary', n.volumeName COLLATE BINARY
    """
    const val NODE = "SELECT n.volumeName, n.relativePath, n.parentPath, n.displayName, $VISIBLE_COUNT AS itemCount, " +
        "$VISIBLE_DIRECT AS directItemCount " + ACTIVE_NODES +
        " WHERE n.volumeName = :volumeName AND n.relativePath = :parent $SHOWN_NODE LIMIT 1"
    const val CHILD_COUNT = "SELECT COUNT(*) " + ACTIVE_NODES +
        " WHERE n.volumeName = :volumeName AND n.parentPath = :parent $SHOWN_NODE $NOT_PINNED_NODE"
    const val DESCENDANT_COUNT = "SELECT COALESCE((SELECT $VISIBLE_COUNT " + ACTIVE_NODES +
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

    const val ALL_DIRECTORIES = "SELECT n.volumeName, n.relativePath, n.displayName, $VISIBLE_COUNT AS itemCount, " +
        COVER_COLUMNS + " FROM folder_node AS n " + NODE_COVER_TABLES + " WHERE n.parentPath IS NOT NULL $SHOWN_NODE"

    const val DIRECT_COUNT = "SELECT COUNT(*) " + DIRECT
    const val DIRECT_EXACT = MEDIA + DIRECT +
        " AND m.kind = :kind AND m.mediaStoreId = :mediaStoreId LIMIT 1"
    const val DIRECT_EXACT_IDS = MEDIA + DIRECT +
        " AND m.kind = :kind AND m.mediaStoreId IN (:mediaStoreIds)"

    const val PINNED_CHILDREN = CHILD_SELECT + """
        FROM folder_pin AS p
        CROSS JOIN folder_node AS n ON n.volumeName = p.volumeName AND n.relativePath = p.relativePath
        JOIN folder_sort_key AS s
          ON s.volumeName = n.volumeName AND s.relativePath = n.relativePath AND s.keysReady = 1
        JOIN access_state AS a ON a.singletonId = 1 AND a.phase = 'READY'
          AND a.albumMetadataReady = 1 AND a.presentationRevision = :expectedRevision
        JOIN volume_checkpoint AS v ON v.volumeName = n.volumeName AND v.mounted = 1
          AND v.reconcileState = 'READY' AND v.committedAccessEpoch = a.accessEpoch
        JOIN folder_membership AS f ON f.rowid = ($COVER_ROW)
        JOIN media_item AS c ON c.volumeName = f.folderVolumeName AND c.kind = f.kind
          AND c.mediaStoreId = f.mediaStoreId AND c.accessEpoch = a.accessEpoch
        WHERE (:volumeName IS NULL OR n.volumeName = :volumeName) AND n.parentPath = :parent $SHOWN_NODE
        ORDER BY p.sequence
    """

    const val SHORTCUTS = CHILD_SELECT + """
        FROM folder_shortcut AS p
        CROSS JOIN folder_node AS n ON n.volumeName = p.volumeName AND n.relativePath = p.relativePath
        JOIN folder_sort_key AS s
          ON s.volumeName = n.volumeName AND s.relativePath = n.relativePath AND s.keysReady = 1
        JOIN access_state AS a ON a.singletonId = 1 AND a.phase = 'READY'
          AND a.albumMetadataReady = 1 AND a.presentationRevision = :expectedRevision
        JOIN volume_checkpoint AS v ON v.volumeName = n.volumeName AND v.mounted = 1
          AND v.reconcileState = 'READY' AND v.committedAccessEpoch = a.accessEpoch
        JOIN folder_membership AS f ON f.rowid = ($COVER_ROW)
        JOIN media_item AS c ON c.volumeName = f.folderVolumeName AND c.kind = f.kind
          AND c.mediaStoreId = f.mediaStoreId AND c.accessEpoch = a.accessEpoch
        WHERE 1 = 1 $SHOWN_NODE
        ORDER BY p.sequence
    """
}
