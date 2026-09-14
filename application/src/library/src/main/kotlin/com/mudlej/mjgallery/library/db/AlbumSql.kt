package com.mudlej.mjgallery.library.db

internal object AlbumSql {
    private const val ACTIVE_ROWS = """
        FROM media_item AS m
        JOIN access_state AS a
          ON a.singletonId = 1
         AND a.phase = 'READY'
         AND a.albumMetadataReady = 1
         AND a.presentationRevision = :expectedRevision
         AND a.accessEpoch = m.accessEpoch
        JOIN volume_checkpoint AS v
          ON v.volumeName = m.volumeName
         AND v.mounted = 1
         AND v.reconcileState = 'READY'
         AND v.committedAccessEpoch = a.accessEpoch
        WHERE ((m.kind = 'IMAGE' AND a.imageGrant != 'DENIED')
            OR (m.kind = 'VIDEO' AND a.videoGrant != 'DENIED'))
    """

    private const val ALBUM_ROWS = ACTIVE_ROWS + """
        AND m.volumeName = :volumeName
        AND m.relativePath = :relativePath
    """

    private const val SELECT_MEDIA = """
        SELECT m.volumeName, m.kind, m.mediaStoreId, m.displayName, m.mimeType,
               m.width, m.height, m.durationMillis, m.timelineInstant, m.dateAdded,
               m.generationModified, m.size
    """

    private const val NEWEST_ORDER = """
        ORDER BY m.timelineSortInstant ASC, m.dateAddedSortValue ASC,
                 m.volumeName ASC, m.kind ASC, m.mediaStoreIdSortValue ASC
    """

    private const val OLDEST_ORDER = """
        ORDER BY m.timelineSortInstant DESC, m.dateAddedSortValue DESC,
                 m.volumeName DESC, m.kind DESC, m.mediaStoreIdSortValue DESC
    """

    private const val GROUP_ROWS = """
            SELECT m.volumeName, m.relativePath, m.accessEpoch, a.imageGrant, a.videoGrant,
                   COUNT(*) AS itemCount,
                   MIN(m.timelineSortInstant) AS newestSortInstant,
                   CASE
                     WHEN lower(rtrim(m.relativePath, '/')) = 'camera'
                       OR lower(rtrim(m.relativePath, '/')) LIKE '%/camera' THEN 0
                     WHEN lower(rtrim(m.relativePath, '/')) = 'screenshots'
                       OR lower(rtrim(m.relativePath, '/')) LIKE '%/screenshots' THEN 1
                     ELSE 2
                   END AS pinRank
             """ + ACTIVE_ROWS + """
               AND m.relativePath IS NOT NULL
    """
    private const val GROUP_BY = " GROUP BY m.volumeName, m.relativePath "
    private const val GROUPS = GROUP_ROWS + GROUP_BY

    private const val COVERS = """
        SELECT g.volumeName, g.relativePath, g.itemCount,
               9223372036854775807 - g.newestSortInstant AS newestTimelineInstant, g.pinRank,
               m.kind AS coverKind, m.mediaStoreId AS coverMediaStoreId,
               m.displayName AS coverDisplayName, m.mimeType AS coverMimeType,
               m.width AS coverWidth, m.height AS coverHeight,
               m.durationMillis AS coverDurationMillis,
               m.timelineInstant AS coverTimelineInstant, m.dateAdded AS coverDateAdded,
               m.generationModified AS coverGenerationModified, m.size AS coverSize
        FROM albums AS g
        JOIN media_item AS m ON m.rowid = (
            SELECT c.rowid FROM media_item AS c
            WHERE c.accessEpoch = g.accessEpoch AND c.volumeName = g.volumeName
              AND c.relativePath = g.relativePath
              AND ((c.kind = 'IMAGE' AND g.imageGrant != 'DENIED')
                OR (c.kind = 'VIDEO' AND g.videoGrant != 'DENIED'))
            ORDER BY c.timelineSortInstant, c.dateAddedSortValue, c.kind, c.mediaStoreIdSortValue
            LIMIT 1
        )
    """

    private const val CATALOG_ORDER = """
        ORDER BY pinRank ASC, newestSortInstant ASC,
                  m.volumeName COLLATE BINARY ASC, m.relativePath COLLATE BINARY ASC
    """

    const val CATALOG_IDENTITIES = "SELECT DISTINCT m.volumeName, m.relativePath " + ACTIVE_ROWS +
        " AND m.relativePath IS NOT NULL"
    const val CATALOG_COUNT = "SELECT COUNT(*) FROM (" + CATALOG_IDENTITIES + ")"
    const val CATALOG_PAGE = "WITH albums AS (" + GROUPS + CATALOG_ORDER +
        " LIMIT :limit OFFSET :offset) " + COVERS + """
        ORDER BY g.pinRank, g.newestSortInstant, g.volumeName COLLATE BINARY, g.relativePath COLLATE BINARY
    """
    const val CATALOG_EXACT = "WITH albums AS (" + GROUP_ROWS +
        " AND m.volumeName = :volumeName AND m.relativePath = :relativePath " + GROUP_BY + ") " + COVERS
    const val CATALOG_ORDINAL = "SELECT COUNT(*) FROM (" + GROUPS + """
        ) WHERE pinRank < :pinRank
           OR (pinRank = :pinRank AND newestSortInstant < 9223372036854775807 - :newestTimelineInstant)
           OR (pinRank = :pinRank AND newestSortInstant = 9223372036854775807 - :newestTimelineInstant
                AND volumeName COLLATE BINARY < :volumeName)
           OR (pinRank = :pinRank AND newestSortInstant = 9223372036854775807 - :newestTimelineInstant
               AND volumeName = :volumeName AND relativePath COLLATE BINARY < :relativePath)
    """

    const val CONTENT_COUNT = "SELECT COUNT(*) " + ALBUM_ROWS
    const val CONTENT_START = SELECT_MEDIA + ALBUM_ROWS + NEWEST_ORDER + " LIMIT :limit"
    const val CONTENT_AFTER = SELECT_MEDIA + ALBUM_ROWS + """
        AND (m.timelineSortInstant, m.dateAddedSortValue, m.volumeName, m.kind,
             m.mediaStoreIdSortValue)
            > (:timelineSortInstant, :dateAddedSortValue, :volumeName, :kind,
               :mediaStoreIdSortValue)
    """ + NEWEST_ORDER + " LIMIT :limit"
    const val CONTENT_AT_OR_AFTER = SELECT_MEDIA + ALBUM_ROWS + """
        AND (m.timelineSortInstant, m.dateAddedSortValue, m.volumeName, m.kind,
             m.mediaStoreIdSortValue)
            >= (:timelineSortInstant, :dateAddedSortValue, :volumeName, :kind,
                :mediaStoreIdSortValue)
    """ + NEWEST_ORDER + " LIMIT :limit"
    const val CONTENT_BEFORE = SELECT_MEDIA + ALBUM_ROWS + """
        AND (m.timelineSortInstant, m.dateAddedSortValue, m.volumeName, m.kind,
             m.mediaStoreIdSortValue)
            < (:timelineSortInstant, :dateAddedSortValue, :volumeName, :kind,
               :mediaStoreIdSortValue)
    """ + OLDEST_ORDER + " LIMIT :limit"
    const val CONTENT_EXACT = SELECT_MEDIA + ALBUM_ROWS + """
        AND m.kind = :kind AND m.mediaStoreId = :mediaStoreId LIMIT 1
    """
    const val CONTENT_COUNT_BEFORE = "SELECT COUNT(*) " + ALBUM_ROWS + """
        AND (m.timelineSortInstant, m.dateAddedSortValue, m.volumeName, m.kind,
             m.mediaStoreIdSortValue)
            < (:timelineSortInstant, :dateAddedSortValue, :volumeName, :kind,
               :mediaStoreIdSortValue)
    """
}
