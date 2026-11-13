package com.mudlej.mjgallery.library.db

internal object TimelineSql {
    private const val ACTIVE_MEMBERSHIP = """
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
    """ + NOT_HIDDEN

    private const val SELECT_ACTIVE = """
        SELECT m.volumeName, m.kind, m.mediaStoreId, m.displayName, m.mimeType,
               m.width, m.height, m.durationMillis, m.timelineInstant, m.dateAdded,
               m.generationModified, m.size
    """ + ACTIVE_MEMBERSHIP

    private const val NEWEST_ORDER = """
        ORDER BY m.timelineSortInstant ASC, m.dateAddedSortValue ASC,
                 m.volumeName ASC, m.kind ASC, m.mediaStoreIdSortValue ASC
    """

    private const val OLDEST_ORDER = """
        ORDER BY m.timelineSortInstant DESC, m.dateAddedSortValue DESC,
                 m.volumeName DESC, m.kind DESC, m.mediaStoreIdSortValue DESC
    """

    const val NEWEST_START = SELECT_ACTIVE + NEWEST_ORDER + " LIMIT :limit"
    const val OLDEST_START = SELECT_ACTIVE + OLDEST_ORDER + " LIMIT :limit"

    private const val SEEK_SELECT = "SELECT m.volumeName, m.kind, m.mediaStoreId, m.timelineInstant, m.dateAdded " + ACTIVE_MEMBERSHIP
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

    const val NEWEST_COUNT_BEFORE = "SELECT COUNT(*) " + ACTIVE_MEMBERSHIP + """
        AND (m.timelineSortInstant, m.dateAddedSortValue, m.volumeName, m.kind,
             m.mediaStoreIdSortValue)
            < (:timelineSortInstant, :dateAddedSortValue, :volumeName, :kind,
               :mediaStoreIdSortValue)
    """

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
