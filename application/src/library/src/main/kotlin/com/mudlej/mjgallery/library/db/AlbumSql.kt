package com.mudlej.mjgallery.library.db

internal object AlbumSql {
    private const val SHOWN_ALBUM = """
        AND (NOT EXISTS (SELECT 1 FROM hidden_album) OR NOT EXISTS (SELECT 1 FROM hidden_album AS ha
            WHERE ha.volumeName = g.volumeName AND ha.relativePath = g.relativePath))
    """

    private const val ACTIVE_MEDIA = """
        FROM media_item AS m
        JOIN access_state AS a
          ON a.singletonId = 1 AND a.phase = 'READY' AND a.albumMetadataReady = 1
         AND a.presentationRevision = :expectedRevision AND a.accessEpoch = m.accessEpoch
        JOIN volume_checkpoint AS v
          ON v.volumeName = m.volumeName AND v.mounted = 1 AND v.reconcileState = 'READY'
         AND v.committedAccessEpoch = a.accessEpoch
        WHERE ((m.kind = 'IMAGE' AND a.imageGrant != 'DENIED')
            OR (m.kind = 'VIDEO' AND a.videoGrant != 'DENIED'))
    """ + NOT_HIDDEN_MEDIA

    private const val ALBUM_ROWS = ACTIVE_MEDIA + """
        AND m.volumeName = :volumeName AND m.relativePath = :relativePath
        AND NOT EXISTS (SELECT 1 FROM hidden_album AS ha WHERE ha.volumeName = :volumeName AND ha.relativePath = :relativePath)
    """

    private const val SELECT_MEDIA = """
        SELECT m.volumeName, m.kind, m.mediaStoreId, m.displayName, m.mimeType,
               m.width, m.height, m.durationMillis, m.timelineInstant, m.dateAdded,
               ${TimelineSql.TILE_GENERATIONS}
    """

    private const val NEWEST_ORDER = """
        ORDER BY m.timelineSortInstant ASC, m.dateAddedSortValue ASC,
                 m.volumeName ASC, m.kind ASC, m.mediaStoreIdSortValue ASC
    """

    private const val OLDEST_ORDER = """
        ORDER BY m.timelineSortInstant DESC, m.dateAddedSortValue DESC,
                 m.volumeName DESC, m.kind DESC, m.mediaStoreIdSortValue DESC
    """

    private const val ACTIVE_ALBUMS = """
        FROM album_aggregate AS g INDEXED BY index_album_aggregate_catalog_order
        CROSS JOIN access_state AS a
          ON a.singletonId = 1 AND a.phase = 'READY' AND a.albumMetadataReady = 1
         AND a.presentationRevision = :expectedRevision
        CROSS JOIN volume_checkpoint AS v
          ON v.volumeName = g.volumeName AND v.mounted = 1 AND v.reconcileState = 'READY'
         AND v.committedAccessEpoch = a.accessEpoch $SHOWN_ALBUM
    """

    private const val CATALOG_SELECT = """
        SELECT g.volumeName, g.relativePath, g.itemCount,
               c.timelineInstant AS newestTimelineInstant, g.pinRank,
               EXISTS (SELECT 1 FROM album_pin) AS manualPins,
               c.kind AS coverKind, c.mediaStoreId AS coverMediaStoreId,
               c.displayName AS coverDisplayName, c.mimeType AS coverMimeType,
               c.width AS coverWidth, c.height AS coverHeight,
               c.durationMillis AS coverDurationMillis,
               c.timelineInstant AS coverTimelineInstant, c.dateAdded AS coverDateAdded,
               IFNULL(c.contentGeneration, c.generationModified) AS coverGenerationModified, c.size AS coverSize
    """

    private const val CATALOG_FROM = ACTIVE_ALBUMS + """
        CROSS JOIN media_item AS c
          ON c.volumeName = g.volumeName AND c.kind = g.coverKind
         AND c.mediaStoreId = g.coverMediaStoreId AND c.accessEpoch = a.accessEpoch
    """
    private const val CATALOG_EXACT_FROM = """
        FROM album_aggregate AS g INDEXED BY sqlite_autoindex_album_aggregate_1
        CROSS JOIN access_state AS a
          ON a.singletonId = 1 AND a.phase = 'READY' AND a.albumMetadataReady = 1
         AND a.presentationRevision = :expectedRevision
        CROSS JOIN volume_checkpoint AS v
          ON v.volumeName = g.volumeName AND v.mounted = 1 AND v.reconcileState = 'READY'
         AND v.committedAccessEpoch = a.accessEpoch $SHOWN_ALBUM
        CROSS JOIN media_item AS c
          ON c.volumeName = g.volumeName AND c.kind = g.coverKind
         AND c.mediaStoreId = g.coverMediaStoreId AND c.accessEpoch = a.accessEpoch
    """

    private const val CATALOG_ORDER = """
        ORDER BY g.pinRank, g.coverTimelineSortInstant,
                 g.volumeName COLLATE BINARY, g.relativePath COLLATE BINARY
    """

    private const val CATALOG_REVERSE_ORDER = """
        ORDER BY g.pinRank DESC, g.coverTimelineSortInstant DESC,
                 g.volumeName COLLATE BINARY DESC, g.relativePath COLLATE BINARY DESC
    """

    private const val AFTER_CATALOG_POSITION = """
        WHERE (g.pinRank, g.coverTimelineSortInstant, g.volumeName, g.relativePath) >
              (:pinRank, :coverTimelineSortInstant, :volumeName, :relativePath)
    """

    private const val BEFORE_CATALOG_POSITION = """
        WHERE (g.pinRank, g.coverTimelineSortInstant, g.volumeName, g.relativePath) <
              (:pinRank, :coverTimelineSortInstant, :volumeName, :relativePath)
    """

    const val CATALOG_COUNT = "SELECT COUNT(*) " + ACTIVE_ALBUMS
    const val CATALOG_IDENTITIES = "SELECT g.volumeName, g.relativePath " + ACTIVE_ALBUMS
    const val CATALOG_START = CATALOG_SELECT + CATALOG_FROM + CATALOG_ORDER + " LIMIT :limit"
    const val CATALOG_ALL = CATALOG_SELECT + CATALOG_FROM + CATALOG_ORDER
    const val CATALOG_AFTER = CATALOG_SELECT + CATALOG_FROM + AFTER_CATALOG_POSITION +
        CATALOG_ORDER + " LIMIT :limit"
    const val CATALOG_BEFORE = CATALOG_SELECT + CATALOG_FROM + BEFORE_CATALOG_POSITION +
        CATALOG_REVERSE_ORDER + " LIMIT :limit"
    const val CATALOG_EXACT = CATALOG_SELECT + CATALOG_EXACT_FROM +
        " WHERE g.volumeName = :volumeName AND g.relativePath = :relativePath LIMIT 1"
    const val CATALOG_ORDINAL = "SELECT COUNT(*) " + ACTIVE_ALBUMS + """
        WHERE g.pinRank < :pinRank
           OR (g.pinRank = :pinRank AND g.coverTimelineSortInstant < :coverTimelineSortInstant)
           OR (g.pinRank = :pinRank AND g.coverTimelineSortInstant = :coverTimelineSortInstant
               AND g.volumeName COLLATE BINARY < :volumeName)
           OR (g.pinRank = :pinRank AND g.coverTimelineSortInstant = :coverTimelineSortInstant
               AND g.volumeName = :volumeName AND g.relativePath COLLATE BINARY < :relativePath)
    """

    const val CONTENT_COUNT = "SELECT COUNT(*) " + ALBUM_ROWS
    const val CONTENT_DETAILS = """
        SELECT COALESCE(SUM(m.kind = 'IMAGE'), 0) AS photos, COALESCE(SUM(m.kind = 'VIDEO'), 0) AS videos,
               COALESCE(SUM(m.size), 0) AS bytes, MIN(m.timelineInstant) AS oldestInstant,
               MAX(m.timelineInstant) AS newestInstant
    """ + ALBUM_ROWS
    const val CONTENT_START = SELECT_MEDIA + ALBUM_ROWS + NEWEST_ORDER + " LIMIT :limit"
    const val CONTENT_AFTER = SELECT_MEDIA + ALBUM_ROWS + """
        AND (m.timelineSortInstant, m.dateAddedSortValue, m.volumeName, m.kind,
             m.mediaStoreIdSortValue) >
            (:timelineSortInstant, :dateAddedSortValue, :volumeName, :kind, :mediaStoreIdSortValue)
    """ + NEWEST_ORDER + " LIMIT :limit"
    const val CONTENT_AT_OR_AFTER = SELECT_MEDIA + ALBUM_ROWS + """
        AND (m.timelineSortInstant, m.dateAddedSortValue, m.volumeName, m.kind,
             m.mediaStoreIdSortValue) >=
            (:timelineSortInstant, :dateAddedSortValue, :volumeName, :kind, :mediaStoreIdSortValue)
    """ + NEWEST_ORDER + " LIMIT :limit"
    const val CONTENT_BEFORE = SELECT_MEDIA + ALBUM_ROWS + """
        AND (m.timelineSortInstant, m.dateAddedSortValue, m.volumeName, m.kind,
             m.mediaStoreIdSortValue) <
            (:timelineSortInstant, :dateAddedSortValue, :volumeName, :kind, :mediaStoreIdSortValue)
    """ + OLDEST_ORDER + " LIMIT :limit"
    const val CONTENT_EXACT = SELECT_MEDIA + ALBUM_ROWS +
        " AND m.kind = :kind AND m.mediaStoreId = :mediaStoreId LIMIT 1"
    const val CONTENT_EXACT_IDS = SELECT_MEDIA + ALBUM_ROWS +
        " AND m.kind = :kind AND m.mediaStoreId IN (:mediaStoreIds)"
    const val CONTENT_AT_OFFSET = SELECT_MEDIA + ALBUM_ROWS + NEWEST_ORDER + " LIMIT 1 OFFSET :offset"
    private const val DAY_SELECT = "SELECT m.timelineInstant, m.timelineSortInstant, m.dateAddedSortValue, m.kind, m.mediaStoreIdSortValue "
    const val DAY_START = DAY_SELECT + ALBUM_ROWS + OLDEST_ORDER + " LIMIT :limit"
    const val DAY_AFTER = DAY_SELECT + ALBUM_ROWS + """
        AND (m.timelineSortInstant, m.dateAddedSortValue, m.volumeName, m.kind,
             m.mediaStoreIdSortValue) <
            (:timelineSortInstant, :dateAddedSortValue, :volumeName, :kind, :mediaStoreIdSortValue)
    """ + OLDEST_ORDER + " LIMIT :limit"
    const val CONTENT_COUNT_BEFORE = "SELECT COUNT(*) " + ALBUM_ROWS + """
        AND (m.timelineSortInstant, m.dateAddedSortValue, m.volumeName, m.kind,
             m.mediaStoreIdSortValue) <
            (:timelineSortInstant, :dateAddedSortValue, :volumeName, :kind, :mediaStoreIdSortValue)
    """
}
