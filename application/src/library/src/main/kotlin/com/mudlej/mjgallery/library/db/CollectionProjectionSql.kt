package com.mudlej.mjgallery.library.db

internal object CollectionProjectionSql {
    const val SET_TRIGGERS = """
        UPDATE collection_projection_control SET triggersEnabled = :enabled WHERE singletonId = 1
    """
    const val CLEAR_ALBUMS = """
        DELETE FROM album_aggregate WHERE :volumeName IS NULL OR volumeName = :volumeName
    """
    const val CLEAR_FOLDERS = """
        DELETE FROM folder_node WHERE :volumeName IS NULL OR volumeName = :volumeName
    """

    private const val ACTIVE_MEDIA = """
        FROM media_item AS m
        JOIN access_state AS a ON a.singletonId = 1 AND a.accessEpoch = m.accessEpoch
        WHERE (:volumeName IS NULL OR m.volumeName = :volumeName)
          AND ((m.kind = 'IMAGE' AND a.imageGrant != 'DENIED')
            OR (m.kind = 'VIDEO' AND a.videoGrant != 'DENIED'))
    """ + NOT_HIDDEN

    const val REBUILD_ALBUMS = """
        WITH ranked AS (
            SELECT m.*,
                   COUNT(*) OVER (PARTITION BY m.volumeName, m.relativePath) AS albumItemCount,
                   ROW_NUMBER() OVER (
                       PARTITION BY m.volumeName, m.relativePath
                       ORDER BY m.timelineSortInstant, m.dateAddedSortValue,
                                m.kind, m.mediaStoreIdSortValue
                   ) AS coverRank
            $ACTIVE_MEDIA
              AND m.relativePath IS NOT NULL
        )
        INSERT INTO album_aggregate (
            volumeName, relativePath, itemCount, pinRank, coverTimelineSortInstant,
            coverDateAddedSortValue, coverKind, coverMediaStoreId, coverMediaStoreIdSortValue
        )
        SELECT volumeName, relativePath, albumItemCount,
               CASE
                 WHEN lower(rtrim(relativePath, '/')) = 'camera'
                   OR lower(rtrim(relativePath, '/')) LIKE '%/camera' THEN 0
                 WHEN lower(rtrim(relativePath, '/')) = 'screenshots'
                   OR lower(rtrim(relativePath, '/')) LIKE '%/screenshots' THEN 1
                 ELSE 2
               END,
               timelineSortInstant, dateAddedSortValue, kind, mediaStoreId, mediaStoreIdSortValue
        FROM ranked WHERE coverRank = 1
    """

    const val REBUILD_MEMBERSHIPS = """
        WITH RECURSIVE folders(
            volumeName, kind, mediaStoreId, timelineSortInstant, dateAddedSortValue,
            mediaStoreIdSortValue, path, remainder, directPath
        ) AS (
            SELECT m.volumeName, m.kind, m.mediaStoreId, m.timelineSortInstant,
                   m.dateAddedSortValue, m.mediaStoreIdSortValue, '',
                   COALESCE(m.relativePath, ''), COALESCE(m.relativePath, '')
            $ACTIVE_MEDIA
            UNION ALL
            SELECT volumeName, kind, mediaStoreId, timelineSortInstant, dateAddedSortValue,
                   mediaStoreIdSortValue,
                   path || CASE WHEN instr(remainder, '/') = 0 THEN remainder
                               ELSE substr(remainder, 1, instr(remainder, '/')) END,
                   CASE WHEN instr(remainder, '/') = 0 THEN ''
                        ELSE substr(remainder, instr(remainder, '/') + 1) END,
                   directPath
            FROM folders WHERE remainder != ''
        )
        INSERT INTO folder_membership (
            folderVolumeName, folderRelativePath, kind, mediaStoreId,
            timelineSortInstant, dateAddedSortValue, mediaStoreIdSortValue, direct
        )
        SELECT volumeName, path, kind, mediaStoreId, timelineSortInstant,
               dateAddedSortValue, mediaStoreIdSortValue, path = directPath
        FROM folders
    """

    const val REBUILD_NODES = """
        WITH RECURSIVE paths(volumeName, path, parentPath, displayName, remainder) AS (
            SELECT DISTINCT m.volumeName, '', NULL, '/', COALESCE(m.relativePath, '')
            $ACTIVE_MEDIA
            UNION ALL
            SELECT volumeName,
                   path || CASE WHEN instr(remainder, '/') = 0 THEN remainder
                               ELSE substr(remainder, 1, instr(remainder, '/')) END,
                   path,
                   CASE WHEN rtrim(CASE WHEN instr(remainder, '/') = 0 THEN remainder
                                        ELSE substr(remainder, 1, instr(remainder, '/')) END, '/') = ''
                        THEN '/'
                        ELSE rtrim(CASE WHEN instr(remainder, '/') = 0 THEN remainder
                                        ELSE substr(remainder, 1, instr(remainder, '/')) END, '/') END,
                   CASE WHEN instr(remainder, '/') = 0 THEN ''
                        ELSE substr(remainder, instr(remainder, '/') + 1) END
            FROM paths WHERE remainder != ''
        )
        INSERT INTO folder_node (
            volumeName, relativePath, parentPath, displayName, itemCount, directItemCount
        )
        SELECT volumeName, path, MAX(parentPath), MAX(displayName), 0, 0
        FROM paths GROUP BY volumeName, path
    """

    const val UPDATE_NODE_COUNTS = """
        UPDATE folder_node
        SET itemCount = (
                SELECT COUNT(*) FROM folder_membership AS membership
                WHERE membership.folderVolumeName = folder_node.volumeName
                  AND membership.folderRelativePath = folder_node.relativePath
            ),
            directItemCount = (
                SELECT COUNT(*) FROM folder_membership AS membership
                WHERE membership.folderVolumeName = folder_node.volumeName
                  AND membership.folderRelativePath = folder_node.relativePath
                  AND membership.direct = 1
            )
        WHERE :volumeName IS NULL OR volumeName = :volumeName
    """
}
