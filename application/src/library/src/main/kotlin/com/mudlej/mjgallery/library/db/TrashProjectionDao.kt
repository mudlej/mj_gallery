package com.mudlej.mjgallery.library.db

import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKind

abstract class TrashProjectionDao {
    @Upsert
    internal abstract suspend fun upsertMediaItem(item: MediaItemEntity)

    @Query(
        """
        SELECT * FROM media_item
        WHERE volumeName = :volumeName AND kind = :kind AND mediaStoreId = :mediaStoreId
        """,
    )
    internal abstract suspend fun mediaItem(volumeName: String, kind: MediaKind, mediaStoreId: Long): MediaItemEntity?

    @Query(
        "DELETE FROM media_item WHERE volumeName = :volumeName AND kind = :kind AND mediaStoreId = :mediaStoreId",
    )
    internal abstract suspend fun deleteMediaItem(volumeName: String, kind: MediaKind, mediaStoreId: Long)

    @Query("DELETE FROM media_item WHERE volumeName = :volumeName")
    protected abstract suspend fun deleteVolumeItems(volumeName: String)
    @Query("SELECT kind, mediaStoreId, timelineInstant FROM media_item WHERE volumeName = :volumeName AND accessEpoch = :accessEpoch")
    protected abstract suspend fun volumeMediaIdentities(volumeName: String, accessEpoch: Long): List<MediaIdentityRow>
    @Query("""
        SELECT EXISTS (SELECT 1 FROM media_item WHERE volumeName = :volume AND kind = :kind AND mediaStoreId = :id
            AND generationModified > :generation)
          OR EXISTS (SELECT 1 FROM exact_tombstone WHERE volumeName = :volume AND kind = :kind AND mediaStoreId = :id
            AND generation > :generation)
    """)
    protected abstract suspend fun mediaItemNewerThan(volume: String, kind: MediaKind, id: Long, generation: Long): Boolean
    @Query(
        """
        SELECT CASE WHEN m.accessEpoch = :expectedEpoch AND NOT EXISTS (SELECT 1 FROM hidden_item AS h
                   WHERE h.volumeName = m.volumeName AND h.kind = m.kind AND h.mediaStoreId = m.mediaStoreId
                     AND h.dateAdded = m.dateAdded) AND NOT EXISTS (SELECT 1 FROM hidden_album AS ha
                   WHERE ha.volumeName = m.volumeName AND ha.relativePath = m.relativePath)
                 THEN m.timelineInstant ELSE NULL END AS previousTimelineInstant,
               CASE WHEN EXISTS (SELECT 1 FROM hidden_item AS h WHERE h.volumeName = s.volumeName AND h.kind = s.kind
                   AND h.mediaStoreId = s.mediaStoreId AND h.dateAdded = s.dateAdded)
                 OR EXISTS (SELECT 1 FROM hidden_album AS ha WHERE ha.volumeName = s.volumeName
                   AND ha.relativePath = s.relativePath) THEN NULL ELSE s.timelineInstant END AS nextTimelineInstant
        FROM reconcile_staging AS s
        LEFT JOIN media_item AS m
          ON m.volumeName = s.volumeName
         AND m.kind = s.kind
         AND m.mediaStoreId = s.mediaStoreId
        WHERE s.runId = :runId AND s.volumeName = :volumeName
          AND s.isPending = 0 AND s.isTrashed = 0
        """,
    )
    protected abstract suspend fun canonicalTimelineChanges(
        runId: String, volumeName: String, expectedEpoch: Long,
    ): List<CanonicalTimelineChangeRow>

    @Query("""SELECT EXISTS (SELECT 1 FROM hidden_item WHERE volumeName = :volume AND kind = :kind AND mediaStoreId = :id
        AND dateAdded = :dateAdded) OR EXISTS (SELECT 1 FROM hidden_album WHERE volumeName = :volume AND relativePath = :path)""")
    protected abstract suspend fun hiddenMatch(volume: String, kind: MediaKind, id: Long, dateAdded: Long, path: String?): Boolean
    internal suspend fun MediaItemEntity.hidden() = hiddenMatch(volumeName, kind, mediaStoreId, dateAdded, relativePath)

    @Query("SELECT * FROM trash_item WHERE volumeName = :volume AND kind = :kind AND mediaStoreId = :id")
    abstract suspend fun trashItem(volume: String, kind: MediaKind, id: Long): TrashItemEntity?
    @Upsert abstract suspend fun upsertTrashItem(item: TrashItemEntity)
    @Query("DELETE FROM trash_item WHERE volumeName = :volume AND kind = :kind AND mediaStoreId = :id")
    abstract suspend fun deleteTrashItem(volume: String, kind: MediaKind, id: Long)
    @Query("SELECT initialized FROM trash_state WHERE singletonId = 1")
    abstract suspend fun trashInitialized(): Boolean?
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun writeTrashState(state: TrashStateEntity)
    @Query("INSERT INTO trash_state(singletonId,initialized,revision) VALUES(1,0,1) ON CONFLICT(singletonId) DO UPDATE SET revision=revision+1")
    abstract suspend fun advanceTrashRevision()
    @Query("INSERT INTO trash_state(singletonId,initialized,revision) VALUES(1,1,1) ON CONFLICT(singletonId) DO UPDATE SET initialized=1,revision=revision+1 WHERE initialized=0")
    abstract suspend fun markTrashInitialized()
    @Query("UPDATE trash_item SET trashedAtMillis=NULL,dateUnknown=1 WHERE volumeName=:volume AND EXISTS (SELECT 1 FROM volume_checkpoint v WHERE v.volumeName=:volume AND v.opaqueVersion!=:version)")
    protected abstract suspend fun clearTrashDatesOnVersion(volume: String, version: String)
    @Query("DELETE FROM trash_item WHERE :volume IS NULL OR volumeName = :volume")
    protected abstract suspend fun clearTrash(volume: String?)
    @Query("SELECT kind, mediaStoreId, timelineInstant FROM trash_item WHERE volumeName = :volume AND accessEpoch = :epoch")
    protected abstract suspend fun trashIdentities(volume: String, epoch: Long): List<MediaIdentityRow>
    @Query("""
        SELECT EXISTS (SELECT 1 FROM trash_item WHERE volumeName = :volume AND kind = :kind AND mediaStoreId = :id
            AND generationModified > :generation)
          OR EXISTS (SELECT 1 FROM exact_tombstone WHERE volumeName = :volume AND kind = :kind AND mediaStoreId = :id
            AND generation > :generation)
    """)
    protected abstract suspend fun trashItemNewerThan(volume: String, kind: MediaKind, id: Long, generation: Long): Boolean
    @Query("DELETE FROM media_item WHERE (volumeName, kind, mediaStoreId) IN (SELECT volumeName, kind, mediaStoreId FROM reconcile_staging WHERE runId = :run AND (:volume IS NULL OR volumeName = :volume) AND (isPending = 1 OR isTrashed = 1))")
    protected abstract suspend fun deleteStagedInactive(run: String, volume: String?)
    @Query("DELETE FROM trash_item WHERE (volumeName, kind, mediaStoreId) IN (SELECT volumeName, kind, mediaStoreId FROM reconcile_staging WHERE runId = :run AND (:volume IS NULL OR volumeName = :volume) AND (isPending = 1 OR isTrashed = 0))")
    protected abstract suspend fun deleteStagedNonTrash(run: String, volume: String?): Int
    @Query("""
        DELETE FROM trash_item WHERE (:volume IS NULL OR volumeName = :volume)
        AND ((kind = 'IMAGE' AND :images = 1) OR (kind = 'VIDEO' AND :videos = 1)) AND NOT EXISTS
        (SELECT 1 FROM reconcile_staging s WHERE s.runId = :run AND s.volumeName = trash_item.volumeName
         AND s.kind = trash_item.kind AND s.mediaStoreId = trash_item.mediaStoreId AND s.isPending = 0 AND s.isTrashed = 1)
    """)
    protected abstract suspend fun deleteTrashOutsideRun(
        run: String,
        volume: String?,
        images: Boolean,
        videos: Boolean,
    ): Int
    @Query("""
        INSERT INTO trash_item (volumeName,kind,mediaStoreId,relativePath,displayName,mimeType,width,height,
          durationMillis,timelineInstant,dateAdded,generationModified,size,accessEpoch,generationAdded,expiresAtSeconds,trashedAtMillis,displayNameSearch,displayNameTurkic,dateUnknown,dateTakenMillis,nameSortKey)
        SELECT volumeName,kind,mediaStoreId,relativePath,displayName,mimeType,width,height,durationMillis,
          timelineInstant,dateAdded,generationModified,size,candidateAccessEpoch,generationAdded,expiresAtSeconds,trashedAtMillis,displayNameSearch,displayNameTurkic,CASE WHEN trashedAtMillis IS NULL THEN 1 ELSE 0 END,dateTakenMillis,nameSortKey
        FROM reconcile_staging WHERE runId = :run AND (:volume IS NULL OR volumeName = :volume) AND isPending = 0 AND isTrashed = 1
        ON CONFLICT(volumeName,kind,mediaStoreId) DO UPDATE SET
          relativePath=excluded.relativePath,displayName=excluded.displayName,mimeType=excluded.mimeType,width=excluded.width,
          height=excluded.height,durationMillis=excluded.durationMillis,timelineInstant=excluded.timelineInstant,
          dateAdded=excluded.dateAdded,generationModified=excluded.generationModified,size=excluded.size,accessEpoch=excluded.accessEpoch,
          trashedAtMillis=CASE WHEN trash_item.generationModified=excluded.generationModified AND trash_item.generationAdded IS excluded.generationAdded AND trash_item.expiresAtSeconds IS excluded.expiresAtSeconds
            THEN COALESCE(excluded.trashedAtMillis,trash_item.trashedAtMillis) ELSE excluded.trashedAtMillis END,
          dateUnknown=CASE WHEN trash_item.generationModified=excluded.generationModified AND trash_item.generationAdded IS excluded.generationAdded
            AND trash_item.expiresAtSeconds IS excluded.expiresAtSeconds THEN CASE WHEN COALESCE(excluded.trashedAtMillis,trash_item.trashedAtMillis) IS NULL THEN 1 ELSE 0 END
            ELSE excluded.dateUnknown END,
          generationAdded=excluded.generationAdded,expiresAtSeconds=excluded.expiresAtSeconds,
          displayNameSearch=excluded.displayNameSearch,displayNameTurkic=excluded.displayNameTurkic,dateTakenMillis=excluded.dateTakenMillis,
          nameSortKey=CASE WHEN excluded.nameSortKey='' AND trash_item.displayName=excluded.displayName THEN trash_item.nameSortKey ELSE excluded.nameSortKey END
    """)
    protected abstract suspend fun copyTrashRun(run: String, volume: String?)
    @Query("SELECT EXISTS(SELECT 1 FROM reconcile_staging WHERE runId=:run AND (:volume IS NULL OR volumeName=:volume) AND isPending=0 AND isTrashed=1)")
    protected abstract suspend fun hasStagedTrash(run: String, volume: String?): Boolean
    protected suspend fun routeTrashRun(
        run: String,
        volume: String?,
        replacement: Boolean,
        scope: MediaAccessScope,
    ) {
        deleteStagedInactive(run, volume)
        val removed = deleteStagedNonTrash(run, volume) + if (replacement) {
            deleteTrashOutsideRun(
                run,
                volume,
                images = scope.images != MediaGrant.DENIED,
                videos = scope.videos != MediaGrant.DENIED,
            )
        } else 0
        val staged = hasStagedTrash(run, volume)
        if (staged) copyTrashRun(run, volume)
        if (removed > 0 || staged) advanceTrashRevision()
    }
    @Query("""
        INSERT OR REPLACE INTO reconcile_staging (runId,volumeName,kind,mediaStoreId,relativePath,displayName,mimeType,
          width,height,durationMillis,timelineInstant,dateAdded,generationModified,size,isPending,isTrashed,
          candidateAccessEpoch,seenInFinalFence,generationAdded,expiresAtSeconds,trashedAtMillis,displayNameSearch,displayNameTurkic,dateTakenMillis,nameSortKey)
        SELECT :run,volumeName,kind,mediaStoreId,relativePath,displayName,mimeType,width,height,durationMillis,
          timelineInstant,dateAdded,generationModified,size,0,1,accessEpoch,1,generationAdded,expiresAtSeconds,trashedAtMillis,displayNameSearch,displayNameTurkic,dateTakenMillis,nameSortKey
        FROM trash_item WHERE volumeName = :volume
    """)
    abstract suspend fun stageTrashBackup(run: String, volume: String)
    @Query(
        """
        INSERT INTO media_item (
            volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width, height,
            durationMillis, timelineInstant, dateAdded, generationModified, size, accessEpoch,
            timelineSortInstant, dateAddedSortValue, mediaStoreIdSortValue, nameSortKey, dateTakenMillis, displayNameSearch,
            isFavorite
        )
        SELECT volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width, height,
            durationMillis, timelineInstant, dateAdded, generationModified, size, candidateAccessEpoch,
            9223372036854775807 - timelineInstant,
            9223372036854775807 - dateAdded,
            9223372036854775807 - mediaStoreId, nameSortKey, dateTakenMillis, displayNameSearch, isFavorite
        FROM reconcile_staging
        WHERE runId = :runId AND volumeName = :volumeName
          AND isPending = 0 AND isTrashed = 0
        ON CONFLICT(volumeName, kind, mediaStoreId) DO UPDATE SET
            relativePath = excluded.relativePath, displayName = excluded.displayName,
            mimeType = excluded.mimeType, width = excluded.width, height = excluded.height,
            durationMillis = excluded.durationMillis, timelineInstant = excluded.timelineInstant,
            dateAdded = excluded.dateAdded, generationModified = excluded.generationModified,
            size = excluded.size, accessEpoch = excluded.accessEpoch,
            timelineSortInstant = excluded.timelineSortInstant,
            dateAddedSortValue = excluded.dateAddedSortValue,
            mediaStoreIdSortValue = excluded.mediaStoreIdSortValue,
            nameSortKey = CASE WHEN media_item.displayName = excluded.displayName AND excluded.nameSortKey = ''
                THEN media_item.nameSortKey ELSE excluded.nameSortKey END,
            dateTakenMillis = excluded.dateTakenMillis, displayNameSearch = excluded.displayNameSearch,
            isFavorite = excluded.isFavorite,
            contentGeneration = CASE WHEN $SAME_CONTENT AND (media_item.generationModified = excluded.generationModified
                    OR media_item.isFavorite != excluded.isFavorite)
                THEN NULLIF(IFNULL(media_item.contentGeneration, media_item.generationModified), excluded.generationModified)
                ELSE NULL END
        WHERE media_item.relativePath IS NOT excluded.relativePath
           OR media_item.dateTakenMillis IS NOT excluded.dateTakenMillis
           OR media_item.displayName != excluded.displayName OR media_item.mimeType != excluded.mimeType
           OR media_item.width != excluded.width OR media_item.height != excluded.height
           OR media_item.durationMillis != excluded.durationMillis
           OR media_item.timelineInstant != excluded.timelineInstant OR media_item.dateAdded != excluded.dateAdded
           OR media_item.generationModified != excluded.generationModified OR media_item.size != excluded.size
           OR media_item.accessEpoch != excluded.accessEpoch OR media_item.isFavorite != excluded.isFavorite
        """,
    )
    protected abstract suspend fun copyVolumeRun(runId: String, volumeName: String)
    @Query(
        """
        INSERT OR REPLACE INTO reconcile_staging (
            runId, volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width,
            height, durationMillis, timelineInstant, dateAdded, generationModified, size,
            isPending, isTrashed, candidateAccessEpoch, seenInFinalFence, nameSortKey, dateTakenMillis, displayNameSearch, isFavorite
        ) SELECT :runId, volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width,
            height, durationMillis, timelineInstant, dateAdded, generationModified, size,
            0, 0, accessEpoch, 1, nameSortKey, dateTakenMillis, displayNameSearch, isFavorite FROM media_item WHERE volumeName = :volumeName
        """,
    )
    abstract suspend fun stageVolumeBackup(runId: String, volumeName: String)
    @Query("""
        SELECT m.timelineInstant FROM media_item m JOIN reconcile_staging s ON m.volumeName=s.volumeName
        AND m.kind=s.kind AND m.mediaStoreId=s.mediaStoreId WHERE s.runId=:run AND s.volumeName=:volume
        AND m.accessEpoch=:epoch AND (s.isPending=1 OR s.isTrashed=1) $NOT_HIDDEN $NOT_IN_HIDDEN_ALBUM
    """)
    protected abstract suspend fun stagedRemovedInstants(run: String, volume: String, epoch: Long): List<Long>
    @Query("""
        UPDATE media_item SET isFavorite = 1 WHERE volumeName = :volume AND kind = :kind AND mediaStoreId IN (:ids)
          AND isFavorite = 0 AND accessEpoch = :epoch AND generationModified <= :generation
    """)
    protected abstract suspend fun backfillFavorites(volume: String, kind: MediaKind, ids: List<Long>, epoch: Long, generation: Long): Int
    protected suspend fun backfillFavorites(volume: String, favorites: Map<MediaKind, List<Long>>, epoch: Long, generation: Long) =
        favorites.forEach { (kind, ids) -> ids.chunked(900).forEach { backfillFavorites(volume, kind, it, epoch, generation) } }
}

private const val SAME_CONTENT = """media_item.relativePath IS excluded.relativePath
    AND media_item.dateTakenMillis IS excluded.dateTakenMillis AND media_item.displayName = excluded.displayName
    AND media_item.mimeType = excluded.mimeType AND media_item.width = excluded.width AND media_item.height = excluded.height
    AND media_item.durationMillis = excluded.durationMillis AND media_item.dateAdded = excluded.dateAdded
    AND media_item.size = excluded.size"""
