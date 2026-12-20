package com.mudlej.mjgallery.library.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.mudlej.mjgallery.domain.media.MediaKind

data class HiddenMediaRow(
    val volumeName: String,
    val kind: MediaKind,
    val mediaStoreId: Long,
    val relativePath: String?,
    val displayName: String,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val durationMillis: Long,
    val timelineInstant: Long,
    val dateAdded: Long,
    val generationModified: Long,
    val size: Long,
    val storeGeneration: Long,
)

data class MediaDateAdded(val mediaStoreId: Long, val dateAdded: Long)

data class HiddenAlbumRow(val volumeName: String, val relativePath: String, val itemCount: Int)

private const val VISIBLE_JOINS = """
    JOIN access_state AS a ON a.singletonId = 1 AND a.phase = 'READY' AND a.accessEpoch = m.accessEpoch
    JOIN volume_checkpoint AS v ON v.volumeName = m.volumeName AND v.mounted = 1
      AND v.reconcileState = 'READY' AND v.committedAccessEpoch = a.accessEpoch
    WHERE ((m.kind = 'IMAGE' AND a.imageGrant != 'DENIED') OR (m.kind = 'VIDEO' AND a.videoGrant != 'DENIED'))
"""

private const val VISIBLE = """
    FROM media_item AS m
""" + VISIBLE_JOINS

internal const val VISIBLE_INSTANTS = """
    SELECT m.timelineInstant FROM media_item AS m
    CROSS JOIN access_state AS a ON a.singletonId = 1 AND a.phase = 'READY' AND a.accessEpoch = m.accessEpoch
    CROSS JOIN volume_checkpoint AS v ON v.volumeName = m.volumeName AND v.mounted = 1
      AND v.reconcileState = 'READY' AND v.committedAccessEpoch = a.accessEpoch
    WHERE m.volumeName = :volume AND m.kind = :kind AND m.mediaStoreId IN (:ids)
      AND ((m.kind = 'IMAGE' AND a.imageGrant != 'DENIED') OR (m.kind = 'VIDEO' AND a.videoGrant != 'DENIED'))
""" + NOT_HIDDEN_MEDIA + NOT_IN_HIDDEN_ALBUM

private const val HIDDEN_COLUMNS = """
        SELECT m.volumeName, m.kind, m.mediaStoreId, m.relativePath, m.displayName, m.mimeType, m.width,
               m.height, m.durationMillis, m.timelineInstant, m.dateAdded, ${TimelineSql.TILE_GENERATIONS}
"""

private const val HIDDEN_ROWS_FROM = """
        FROM hidden_item AS h CROSS JOIN media_item AS m ON m.volumeName = h.volumeName AND m.kind = h.kind
          AND m.mediaStoreId = h.mediaStoreId AND m.dateAdded = h.dateAdded
        $VISIBLE_JOINS
"""

private const val HIDDEN_ROWS_ORDER = """
        ORDER BY m.volumeName, m.relativePath, m.timelineSortInstant, m.dateAddedSortValue, m.kind, m.mediaStoreIdSortValue
"""

internal const val HIDDEN_ROWS = HIDDEN_COLUMNS + HIDDEN_ROWS_FROM + HIDDEN_ROWS_ORDER

internal const val IN_HIDDEN_ALBUM = """
    EXISTS (SELECT 1 FROM hidden_album AS ha WHERE ha.volumeName = m.volumeName AND ha.relativePath = m.relativePath)
"""

internal const val INDIVIDUAL_HIDDEN_ROWS = HIDDEN_COLUMNS + HIDDEN_ROWS_FROM + " AND NOT " + IN_HIDDEN_ALBUM + HIDDEN_ROWS_ORDER

private const val HIDDEN_ALBUM_FROM = """
        FROM access_state AS a CROSS JOIN volume_checkpoint AS v CROSS JOIN media_item AS m INDEXED BY index_media_item_active_album
        WHERE a.singletonId = 1 AND a.phase = 'READY' AND v.volumeName = :volume AND v.mounted = 1
          AND v.reconcileState = 'READY' AND v.committedAccessEpoch = a.accessEpoch
          AND m.accessEpoch = a.accessEpoch AND m.volumeName = :volume AND m.relativePath = :path
          AND ((m.kind = 'IMAGE' AND a.imageGrant != 'DENIED') OR (m.kind = 'VIDEO' AND a.videoGrant != 'DENIED'))
"""

internal const val ALBUM_TIMELINE_SORT_INSTANTS = "SELECT m.timelineSortInstant " + HIDDEN_ALBUM_FROM + NOT_HIDDEN_MEDIA

internal const val HIDDEN_EXACT = HIDDEN_COLUMNS + """
        FROM media_item AS m
""" + VISIBLE_JOINS + """
        AND m.volumeName = :volume AND m.kind = :kind AND m.mediaStoreId = :id
        AND (EXISTS (SELECT 1 FROM hidden_item AS h WHERE h.volumeName = m.volumeName AND h.kind = m.kind
            AND h.mediaStoreId = m.mediaStoreId AND h.dateAdded = m.dateAdded) OR $IN_HIDDEN_ALBUM)
"""

internal const val HIDDEN_EXACT_IDS = HIDDEN_COLUMNS + """
        FROM media_item AS m
""" + VISIBLE_JOINS + """
        AND m.volumeName = :volume AND m.kind = :kind AND m.mediaStoreId IN (:ids)
        AND (EXISTS (SELECT 1 FROM hidden_item AS h WHERE h.volumeName = m.volumeName AND h.kind = m.kind
            AND h.mediaStoreId = m.mediaStoreId AND h.dateAdded = m.dateAdded) OR $IN_HIDDEN_ALBUM)
"""

internal const val HIDDEN_ALBUM_ROWS = HIDDEN_COLUMNS + HIDDEN_ALBUM_FROM + """
        ORDER BY m.timelineSortInstant, m.dateAddedSortValue, m.kind, m.mediaStoreIdSortValue LIMIT :limit
"""

internal const val HIDDEN_ALBUMS = """
        SELECT ha.volumeName, ha.relativePath, (
            SELECT COUNT(*) FROM media_item AS m INDEXED BY index_media_item_active_album
            WHERE m.accessEpoch = a.accessEpoch AND m.volumeName = ha.volumeName AND m.relativePath = ha.relativePath
              AND ((m.kind = 'IMAGE' AND a.imageGrant != 'DENIED') OR (m.kind = 'VIDEO' AND a.videoGrant != 'DENIED'))
        ) AS itemCount
        FROM access_state AS a CROSS JOIN hidden_album AS ha JOIN volume_checkpoint AS v ON v.volumeName = ha.volumeName
          AND v.mounted = 1 AND v.reconcileState = 'READY' AND v.committedAccessEpoch = a.accessEpoch
        WHERE a.singletonId = 1 AND a.phase = 'READY'
"""

private const val CATALOG_ALBUMS = """
        SELECT g.volumeName, g.relativePath FROM album_aggregate AS g
        CROSS JOIN access_state AS a ON a.singletonId = 1 AND a.phase = 'READY' AND a.albumMetadataReady = 1
        CROSS JOIN volume_checkpoint AS v ON v.volumeName = g.volumeName AND v.mounted = 1 AND v.reconcileState = 'READY'
          AND v.committedAccessEpoch = a.accessEpoch
        WHERE NOT EXISTS (SELECT 1 FROM hidden_album AS ha WHERE ha.volumeName = g.volumeName AND ha.relativePath = g.relativePath)
"""

@Dao
abstract class HiddenDao {
    @Query("SELECT dateAdded FROM media_item WHERE volumeName = :volume AND kind = :kind AND mediaStoreId = :id")
    abstract suspend fun mediaDateAdded(volume: String, kind: MediaKind, id: Long): Long?

    @Query("SELECT m.timelineInstant $VISIBLE AND m.volumeName = :volume AND m.kind = :kind AND m.mediaStoreId = :id $NOT_HIDDEN_MEDIA $NOT_IN_HIDDEN_ALBUM")
    abstract suspend fun visibleInstant(volume: String, kind: MediaKind, id: Long): Long?

    @Upsert abstract suspend fun upsert(row: HiddenItemEntity)

    @Query("SELECT mediaStoreId, dateAdded FROM media_item WHERE volumeName = :volume AND kind = :kind AND mediaStoreId IN (:ids)")
    abstract suspend fun mediaDatesAdded(volume: String, kind: MediaKind, ids: List<Long>): List<MediaDateAdded>

    @Query(VISIBLE_INSTANTS)
    abstract suspend fun visibleInstants(volume: String, kind: MediaKind, ids: List<Long>): List<Long>

    @Upsert abstract suspend fun upsert(rows: List<HiddenItemEntity>)

    @Query("SELECT mediaStoreId FROM hidden_item WHERE volumeName = :volume AND kind = :kind AND mediaStoreId IN (:ids)")
    abstract suspend fun hiddenIds(volume: String, kind: MediaKind, ids: List<Long>): List<Long>

    @Query("""
        SELECT h.mediaStoreId FROM hidden_item AS h
        JOIN media_item AS m ON m.volumeName = h.volumeName AND m.kind = h.kind
          AND m.mediaStoreId = h.mediaStoreId AND m.dateAdded = h.dateAdded
        WHERE h.volumeName = :volume AND h.kind = :kind AND h.mediaStoreId IN (:ids)
    """)
    abstract suspend fun hiddenMatchingDateIds(volume: String, kind: MediaKind, ids: List<Long>): List<Long>

    @Query("DELETE FROM hidden_item WHERE volumeName = :volume AND kind = :kind AND mediaStoreId IN (:ids)")
    abstract suspend fun delete(volume: String, kind: MediaKind, ids: List<Long>): Int

    @Query("DELETE FROM hidden_item WHERE volumeName = :volume AND kind = :kind AND mediaStoreId = :id")
    abstract suspend fun delete(volume: String, kind: MediaKind, id: Long): Int

    @Query("UPDATE media_item SET accessEpoch = accessEpoch WHERE volumeName = :volume AND kind = :kind AND mediaStoreId = :id")
    abstract suspend fun touch(volume: String, kind: MediaKind, id: Long)

    @Query(HIDDEN_ROWS)
    abstract suspend fun hiddenRows(): List<HiddenMediaRow>

    @Query(INDIVIDUAL_HIDDEN_ROWS)
    abstract suspend fun individualHiddenRows(): List<HiddenMediaRow>

    @Query(HIDDEN_ALBUM_ROWS)
    abstract suspend fun hiddenAlbumRows(volume: String, path: String, limit: Int): List<HiddenMediaRow>

    @Query(HIDDEN_ALBUMS)
    abstract suspend fun hiddenAlbums(): List<HiddenAlbumRow>

    @Query(CATALOG_ALBUMS)
    abstract suspend fun catalogAlbums(): List<AlbumIdentityRow>

    @Query("SELECT COUNT(*) $HIDDEN_ROWS_FROM AND m.volumeName = :volume AND m.relativePath = :path")
    abstract suspend fun hiddenOneByOneInAlbum(volume: String, path: String): Int

    @Upsert abstract suspend fun upsertAlbum(row: HiddenAlbumEntity)

    @Query("DELETE FROM hidden_album WHERE volumeName = :volume AND relativePath = :path")
    abstract suspend fun deleteAlbum(volume: String, path: String): Int

    @Query("SELECT EXISTS (SELECT 1 FROM hidden_album WHERE volumeName = :volume AND relativePath = :path)")
    abstract suspend fun albumHidden(volume: String, path: String): Boolean

    @Query("SELECT EXISTS (SELECT 1 FROM hidden_album)")
    abstract suspend fun hasHiddenAlbums(): Boolean

    @Query(ALBUM_TIMELINE_SORT_INSTANTS)
    abstract suspend fun albumTimelineSortInstants(volume: String, path: String): List<Long>

    @Query(HIDDEN_EXACT)
    abstract suspend fun hiddenExact(volume: String, kind: MediaKind, id: Long): HiddenMediaRow?

    @Query(HIDDEN_EXACT_IDS)
    abstract suspend fun hiddenExactIds(volume: String, kind: MediaKind, ids: List<Long>): List<HiddenMediaRow>

    @Query("SELECT m.mediaStoreId FROM media_item AS m WHERE m.volumeName = :volume AND m.kind = :kind AND m.mediaStoreId IN (:ids) AND $IN_HIDDEN_ALBUM")
    abstract suspend fun inHiddenAlbum(volume: String, kind: MediaKind, ids: List<Long>): List<Long>

    @Query("""
        DELETE FROM hidden_item WHERE volumeName IN (
            SELECT v.volumeName FROM volume_checkpoint AS v
            JOIN access_state AS a ON a.singletonId = 1 AND a.phase = 'READY'
              AND a.imageGrant = 'FULL' AND a.videoGrant = 'FULL' AND v.committedAccessEpoch = a.accessEpoch
            WHERE v.mounted = 1 AND v.reconcileState = 'READY')
        AND NOT EXISTS (SELECT 1 FROM media_item AS m WHERE m.volumeName = hidden_item.volumeName
            AND m.kind = hidden_item.kind AND m.mediaStoreId = hidden_item.mediaStoreId AND m.dateAdded = hidden_item.dateAdded)
        AND NOT EXISTS (SELECT 1 FROM trash_item AS t WHERE t.volumeName = hidden_item.volumeName
            AND t.kind = hidden_item.kind AND t.mediaStoreId = hidden_item.mediaStoreId AND t.dateAdded = hidden_item.dateAdded)
    """)
    abstract suspend fun pruneMissing(): Int
}
