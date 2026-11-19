package com.mudlej.mjgallery.library.db

import androidx.room.Entity
import com.mudlej.mjgallery.domain.media.MediaKind

@Entity(tableName = "hidden_item", primaryKeys = ["volumeName", "kind", "mediaStoreId"])
data class HiddenItemEntity(
    val volumeName: String,
    val kind: MediaKind,
    val mediaStoreId: Long,
    val dateAdded: Long,
    val hiddenAtMillis: Long,
)

@Entity(tableName = "hidden_album", primaryKeys = ["volumeName", "relativePath"])
data class HiddenAlbumEntity(
    val volumeName: String,
    val relativePath: String,
    val hiddenAtMillis: Long,
)

internal const val NOT_HIDDEN = """
    AND NOT EXISTS (SELECT 1 FROM hidden_item AS h WHERE h.volumeName = m.volumeName
        AND h.kind = m.kind AND h.mediaStoreId = m.mediaStoreId AND h.dateAdded = m.dateAdded)
"""

internal const val NOT_HIDDEN_MEDIA = """
    AND (NOT EXISTS (SELECT 1 FROM hidden_item) OR NOT EXISTS (SELECT 1 FROM hidden_item AS h
        WHERE h.volumeName = m.volumeName AND h.kind = m.kind
        AND h.mediaStoreId = 9223372036854775807 - m.mediaStoreIdSortValue
        AND h.dateAdded = 9223372036854775807 - m.dateAddedSortValue))
"""

internal const val NOT_IN_HIDDEN_ALBUM = """
    AND (NOT EXISTS (SELECT 1 FROM hidden_album) OR NOT EXISTS (SELECT 1 FROM hidden_album AS ha
        WHERE ha.volumeName = m.volumeName AND ha.relativePath = m.relativePath))
"""

internal const val HIDDEN_ALBUM_JOINS = """
    FROM hidden_album AS ha
    CROSS JOIN access_state AS a ON a.singletonId = 1 AND a.phase = 'READY'
    CROSS JOIN volume_checkpoint AS v ON v.volumeName = ha.volumeName AND v.mounted = 1
      AND v.reconcileState = 'READY' AND v.committedAccessEpoch = a.accessEpoch
"""

internal const val HIDDEN_ALBUM_RANGE = HIDDEN_ALBUM_JOINS + """
    CROSS JOIN media_item AS m INDEXED BY index_media_item_active_album
      ON m.accessEpoch = a.accessEpoch AND m.volumeName = ha.volumeName AND m.relativePath = ha.relativePath
"""

internal const val EVERY_KIND = " WHERE a.imageGrant != 'DENIED' AND a.videoGrant != 'DENIED' "

internal const val SOME_KINDS = """ WHERE NOT (a.imageGrant != 'DENIED' AND a.videoGrant != 'DENIED')
    AND ((m.kind = 'IMAGE' AND a.imageGrant != 'DENIED') OR (m.kind = 'VIDEO' AND a.videoGrant != 'DENIED')) """

internal const val HIDDEN_ONE_BY_ONE_IN_ALBUMS = HIDDEN_ALBUM_JOINS + """
    CROSS JOIN hidden_item AS h ON h.volumeName = ha.volumeName
    CROSS JOIN media_item AS m ON m.volumeName = h.volumeName AND m.kind = h.kind AND m.mediaStoreId = h.mediaStoreId
      AND m.dateAdded = h.dateAdded AND m.relativePath = ha.relativePath AND m.accessEpoch = a.accessEpoch
    WHERE ((m.kind = 'IMAGE' AND a.imageGrant != 'DENIED') OR (m.kind = 'VIDEO' AND a.videoGrant != 'DENIED'))
"""

internal const val HIDDEN_ALBUM_COUNT = "(SELECT COUNT(*) " + HIDDEN_ALBUM_RANGE + EVERY_KIND + ") + (SELECT COUNT(*) " +
    HIDDEN_ALBUM_RANGE + SOME_KINDS + ") - (SELECT COUNT(*) " + HIDDEN_ONE_BY_ONE_IN_ALBUMS + ")"
