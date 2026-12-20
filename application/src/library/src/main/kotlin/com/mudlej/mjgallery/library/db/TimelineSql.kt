package com.mudlej.mjgallery.library.db

internal object TimelineSql {
    const val ACTIVE_MEMBERSHIP = """
        FROM media_item AS m
        JOIN access_state AS a
          ON a.singletonId = 1
         AND a.phase = 'READY'
         AND a.presentationRevision = :expectedRevision
         AND a.accessEpoch = m.accessEpoch
        JOIN volume_checkpoint AS v
          ON v.volumeName = m.volumeName
         AND v.mounted = 1
         AND v.reconcileState = 'READY'
         AND v.committedAccessEpoch = a.accessEpoch
        WHERE ((m.kind = 'IMAGE' AND a.imageGrant != 'DENIED')
            OR (m.kind = 'VIDEO' AND a.videoGrant != 'DENIED'))
    """ + NOT_HIDDEN_MEDIA

    const val ACTIVE_ROWS = ACTIVE_MEMBERSHIP + NOT_IN_HIDDEN_ALBUM

    const val TILE_GENERATIONS =
        "IFNULL(m.contentGeneration, m.generationModified) AS generationModified, m.size, m.generationModified AS storeGeneration"

    const val SELECT_ACTIVE = """
        SELECT m.volumeName, m.kind, m.mediaStoreId, m.displayName, m.mimeType,
               m.width, m.height, m.durationMillis, m.timelineInstant, m.dateAdded,
               $TILE_GENERATIONS
    """ + ACTIVE_ROWS

    const val NEWEST_ORDER = """
        ORDER BY m.timelineSortInstant ASC, m.dateAddedSortValue ASC,
                 m.volumeName ASC, m.kind ASC, m.mediaStoreIdSortValue ASC
    """

    const val OLDEST_ORDER = """
        ORDER BY m.timelineSortInstant DESC, m.dateAddedSortValue DESC,
                 m.volumeName DESC, m.kind DESC, m.mediaStoreIdSortValue DESC
    """

    const val NEWEST_START = SELECT_ACTIVE + NEWEST_ORDER + " LIMIT :limit"
    const val OLDEST_START = SELECT_ACTIVE + OLDEST_ORDER + " LIMIT :limit"

    private const val SEEK_SELECT = "SELECT m.volumeName, m.kind, m.mediaStoreId, m.timelineInstant, m.dateAdded " + ACTIVE_ROWS
    const val SEEK_START = SEEK_SELECT + NEWEST_ORDER + " LIMIT :limit"
    const val SEEK_AFTER = SEEK_SELECT + """
        AND (m.timelineSortInstant, m.dateAddedSortValue, m.volumeName, m.kind, m.mediaStoreIdSortValue)
            > (:timelineSortInstant, :dateAddedSortValue, :volumeName, :kind, :mediaStoreIdSortValue)
    """ + NEWEST_ORDER + " LIMIT :limit"

    const val NAVIGATION_START = SEEK_SELECT + OLDEST_ORDER + " LIMIT :limit"
    const val NAVIGATION_AFTER = SEEK_SELECT + """
        AND (m.timelineSortInstant, m.dateAddedSortValue, m.volumeName, m.kind, m.mediaStoreIdSortValue)
            < (:timelineSortInstant, :dateAddedSortValue, :volumeName, :kind, :mediaStoreIdSortValue)
    """ + OLDEST_ORDER + " LIMIT :limit"

    const val NEWEST_AFTER = SELECT_ACTIVE + """
        AND (m.timelineSortInstant, m.dateAddedSortValue, m.volumeName, m.kind,
             m.mediaStoreIdSortValue)
            > (:timelineSortInstant, :dateAddedSortValue, :volumeName, :kind,
               :mediaStoreIdSortValue)
    """ + NEWEST_ORDER + " LIMIT :limit"

    const val NEWEST_AT_OR_AFTER = SELECT_ACTIVE + """
        AND (m.timelineSortInstant, m.dateAddedSortValue, m.volumeName, m.kind,
             m.mediaStoreIdSortValue)
            >= (:timelineSortInstant, :dateAddedSortValue, :volumeName, :kind,
                :mediaStoreIdSortValue)
    """ + NEWEST_ORDER + " LIMIT :limit"

    const val NEWEST_BEFORE = SELECT_ACTIVE + """
        AND (m.timelineSortInstant, m.dateAddedSortValue, m.volumeName, m.kind,
             m.mediaStoreIdSortValue)
            < (:timelineSortInstant, :dateAddedSortValue, :volumeName, :kind,
               :mediaStoreIdSortValue)
    """ + OLDEST_ORDER + " LIMIT :limit"

    const val OLDEST_AT_OR_AFTER = SELECT_ACTIVE + """
        AND (m.timelineSortInstant, m.dateAddedSortValue, m.volumeName, m.kind,
             m.mediaStoreIdSortValue)
            <= (:timelineSortInstant, :dateAddedSortValue, :volumeName, :kind,
                :mediaStoreIdSortValue)
    """ + OLDEST_ORDER + " LIMIT :limit"

    const val EXACT_KEY = SELECT_ACTIVE + """
        AND m.volumeName = :volumeName
        AND m.kind = :kind
        AND m.mediaStoreId = :mediaStoreId
        LIMIT 1
    """

    const val EXACT_KEYS = SELECT_ACTIVE + """
        AND m.volumeName = :volumeName
        AND m.kind = :kind
        AND m.mediaStoreId IN (:mediaStoreIds)
    """

    private const val REVISION = " AND a.presentationRevision = :expectedRevision "
    private const val BEFORE_DATES = " AND (m.timelineSortInstant, m.dateAddedSortValue) < (:timelineSortInstant, :dateAddedSortValue) "
    private const val AT_DATES = """ AND m.timelineSortInstant = :timelineSortInstant AND m.dateAddedSortValue = :dateAddedSortValue
        AND (+ha.volumeName, +m.kind, +m.mediaStoreIdSortValue) < (:volumeName, :kind, :mediaStoreIdSortValue) """
    private const val BEFORE = """ AND (m.timelineSortInstant, m.dateAddedSortValue, m.volumeName, m.kind, m.mediaStoreIdSortValue)
        < (:timelineSortInstant, :dateAddedSortValue, :volumeName, :kind, :mediaStoreIdSortValue) """

    const val NEWEST_COUNT_BEFORE = "SELECT (SELECT COUNT(*) " + ACTIVE_MEMBERSHIP + BEFORE + ")" +
        " - (SELECT COUNT(*) " + HIDDEN_ALBUM_RANGE + EVERY_KIND + REVISION + BEFORE_DATES + ")" +
        " - (SELECT COUNT(*) " + HIDDEN_ALBUM_RANGE + SOME_KINDS + REVISION + BEFORE_DATES + ")" +
        " - (SELECT COUNT(*) " + HIDDEN_ALBUM_RANGE + EVERY_KIND + REVISION + AT_DATES + ")" +
        " - (SELECT COUNT(*) " + HIDDEN_ALBUM_RANGE + SOME_KINDS + REVISION + AT_DATES + ")" +
        " + (SELECT COUNT(*) " + HIDDEN_ONE_BY_ONE_IN_ALBUMS + REVISION + BEFORE + ")"

    const val ANCHOR_BY_ORDINAL = """
        SELECT * FROM timeline_seek_anchor
        WHERE presentationRevision = :expectedRevision
          AND accessEpoch = :expectedEpoch
          AND ordinal <= :targetOrdinal
        ORDER BY ordinal DESC
        LIMIT 1
    """

    const val ANCHOR_BY_POSITION = """
        SELECT * FROM timeline_seek_anchor
        WHERE presentationRevision = :expectedRevision
          AND accessEpoch = :expectedEpoch
          AND (timelineSortInstant, dateAddedSortValue, volumeName, kind, mediaStoreIdSortValue)
              <= (:timelineSortInstant, :dateAddedSortValue, :volumeName, :kind, :mediaStoreIdSortValue)
        ORDER BY timelineSortInstant DESC, dateAddedSortValue DESC,
                 volumeName DESC, kind DESC, mediaStoreIdSortValue DESC
        LIMIT 1
    """

    const val ANCHOR_BY_DATE = """
        SELECT * FROM timeline_seek_anchor
        WHERE presentationRevision = :expectedRevision
          AND accessEpoch = :expectedEpoch
          AND timelineSortInstant <= :timelineSortBoundary
        ORDER BY timelineSortInstant DESC, dateAddedSortValue DESC,
                 volumeName DESC, kind DESC, mediaStoreIdSortValue DESC
        LIMIT 1
    """

}
