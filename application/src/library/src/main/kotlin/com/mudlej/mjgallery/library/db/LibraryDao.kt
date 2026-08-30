package com.mudlej.mjgallery.library.db

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKind

@Dao
abstract class LibraryDao {
    @Query("SELECT * FROM access_state WHERE singletonId = 1")
    abstract suspend fun accessState(): AccessStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun writeAccessState(state: AccessStateEntity)

    @Query("DELETE FROM reconcile_staging")
    abstract suspend fun discardAllStaging()

    @Transaction
    open suspend fun beginScopeReplacement(scope: MediaAccessScope): Long {
        discardAllStaging()
        val previous = accessState()?.accessEpoch ?: 0L
        check(previous < Long.MAX_VALUE) { "Access epoch exhausted" }
        val epoch = previous + 1L
        writeAccessState(
            AccessStateEntity(
                imageGrant = scope.images,
                videoGrant = scope.videos,
                accessEpoch = epoch,
                phase = AccessPhase.EVALUATING,
                diagnosticId = null,
            ),
        )
        return epoch
    }

    @Query("SELECT * FROM volume_checkpoint WHERE committedAccessEpoch = :accessEpoch ORDER BY volumeName")
    abstract suspend fun checkpoints(accessEpoch: Long): List<VolumeCheckpointEntity>

    @Query("SELECT * FROM volume_checkpoint WHERE volumeName = :volumeName")
    abstract suspend fun checkpoint(volumeName: String): VolumeCheckpointEntity?

    @Query("SELECT * FROM volume_checkpoint ORDER BY volumeName")
    protected abstract suspend fun allCheckpoints(): List<VolumeCheckpointEntity>

    @Query(
        "UPDATE volume_checkpoint SET mounted = 0, reconcileState = 'UNAVAILABLE' WHERE volumeName = :volumeName",
    )
    protected abstract suspend fun gateVolume(volumeName: String)

    @Transaction
    open suspend fun gateMountedVolumes(mountedVolumeNames: Set<String>) {
        allCheckpoints()
            .asSequence()
            .filter { it.volumeName !in mountedVolumeNames && it.mounted }
            .forEach { gateVolume(it.volumeName) }
    }

    @Transaction
    open suspend fun readPublishedProjection(): PublishedProjection? {
        val access = accessState()?.takeIf { it.phase == AccessPhase.READY } ?: return null
        return PublishedProjection(
            scope = MediaAccessScope(access.imageGrant, access.videoGrant),
            accessEpoch = access.accessEpoch,
            checkpoints = checkpoints(access.accessEpoch),
            itemCount = timelineCount(),
        )
    }


    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun upsertMediaItem(item: MediaItemEntity)

    @Query(
        "DELETE FROM media_item WHERE volumeName = :volumeName AND kind = :kind AND mediaStoreId = :mediaStoreId",
    )
    protected abstract suspend fun deleteMediaItem(
        volumeName: String,
        kind: MediaKind,
        mediaStoreId: Long,
    )

    @Query("DELETE FROM media_item WHERE volumeName = :volumeName")
    protected abstract suspend fun deleteVolumeItems(volumeName: String)

    @Query(
        "SELECT kind, mediaStoreId FROM media_item WHERE volumeName = :volumeName AND accessEpoch = :accessEpoch",
    )
    protected abstract suspend fun volumeMediaIdentities(
        volumeName: String,
        accessEpoch: Long,
    ): List<MediaIdentityRow>

    @Query(
        """
        INSERT OR REPLACE INTO media_item (
            volumeName, kind, mediaStoreId, displayName, mimeType, width, height,
            durationMillis, timelineInstant, dateAdded, generationModified, size, accessEpoch
        )
        SELECT volumeName, kind, mediaStoreId, displayName, mimeType, width, height,
            durationMillis, timelineInstant, dateAdded, generationModified, size, candidateAccessEpoch
        FROM reconcile_staging
        WHERE runId = :runId AND volumeName = :volumeName
          AND isPending = 0 AND isTrashed = 0
        """,
    )
    protected abstract suspend fun copyVolumeRun(runId: String, volumeName: String)
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertStaging(items: List<ReconcileStagingEntity>)

    @Query("UPDATE reconcile_staging SET seenInFinalFence = 1 WHERE runId = :runId AND volumeName = :volumeName AND kind = :kind AND mediaStoreId IN (:mediaStoreIds)")
    abstract suspend fun markAccessible(
        runId: String,
        volumeName: String,
        kind: MediaKind,
        mediaStoreIds: List<Long>,
    )

    @Query("DELETE FROM reconcile_staging WHERE runId = :runId AND volumeName = :volumeName AND kind = :kind AND seenInFinalFence = 0")
    abstract suspend fun discardInaccessible(runId: String, volumeName: String, kind: MediaKind)

    @Query("DELETE FROM reconcile_staging WHERE runId = :runId")
    abstract suspend fun discardRun(runId: String)

    @Query("DELETE FROM media_item")
    protected abstract suspend fun clearMediaItems()

    @Query(
        """
        INSERT INTO media_item (
            volumeName, kind, mediaStoreId, displayName, mimeType, width, height,
            durationMillis, timelineInstant, dateAdded, generationModified, size, accessEpoch
        )
        SELECT volumeName, kind, mediaStoreId, displayName, mimeType, width, height,
            durationMillis, timelineInstant, dateAdded, generationModified, size, candidateAccessEpoch
        FROM reconcile_staging
        WHERE runId = :runId AND isPending = 0 AND isTrashed = 0
        """,
    )
    protected abstract suspend fun copyPublishedRun(runId: String)

    @Query("DELETE FROM volume_checkpoint")
    protected abstract suspend fun clearVolumeCheckpoints()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun insertVolumeCheckpoints(states: List<VolumeCheckpointEntity>)

    @Query("UPDATE access_state SET phase = 'READY', diagnosticId = NULL WHERE singletonId = 1 AND accessEpoch = :expectedEpoch AND phase = 'EVALUATING'")
    protected abstract suspend fun setReady(expectedEpoch: Long): Int

    @Transaction
    open suspend fun publishSnapshot(
        runId: String,
        expectedEpoch: Long,
        volumes: List<VolumeCheckpointEntity>,
    ): Boolean {
        val current = accessState()
        if (current?.accessEpoch != expectedEpoch || current.phase != AccessPhase.EVALUATING) return false
        clearMediaItems()
        copyPublishedRun(runId)
        clearVolumeCheckpoints()
        if (volumes.isNotEmpty()) insertVolumeCheckpoints(volumes)
        check(setReady(expectedEpoch) == 1) { "Evaluation epoch changed inside publication" }
        discardRun(runId)
        return true
    }

    @Transaction
    open suspend fun publishBackgroundSnapshot(
        runId: String,
        expectedEpoch: Long,
        expectedScope: MediaAccessScope,
        volumes: List<VolumeCheckpointEntity>,
    ): Boolean {
        val current = accessState()
        if (
            current?.accessEpoch != expectedEpoch ||
            current.phase != AccessPhase.READY ||
            current.imageGrant != expectedScope.images ||
            current.videoGrant != expectedScope.videos
        ) {
            return false
        }
        clearMediaItems()
        copyPublishedRun(runId)
        clearVolumeCheckpoints()
        if (volumes.isNotEmpty()) insertVolumeCheckpoints(volumes)
        discardRun(runId)
        return true
    }


    @Transaction
    open suspend fun commitExact(
        expectedEpoch: Long,
        expectedScope: MediaAccessScope,
        expectedFence: VolumeCheckpointEntity,
        item: MediaItemEntity?,
        keyKind: MediaKind,
        keyId: Long,
    ): Boolean {
        val access = accessState()
        val checkpoint = checkpoint(expectedFence.volumeName)
        if (
            !access.matches(expectedEpoch, expectedScope) ||
            checkpoint == null ||
            !checkpoint.mounted ||
            checkpoint.reconcileState != ReconcileState.READY ||
            checkpoint.opaqueVersion != expectedFence.opaqueVersion ||
            checkpoint.durableGeneration > expectedFence.durableGeneration ||
            !expectedScope.allows(keyKind)
        ) {
            return false
        }
        if (item == null) {
            deleteMediaItem(expectedFence.volumeName, keyKind, keyId)
        } else {
            require(
                item.volumeName == expectedFence.volumeName &&
                    item.kind == keyKind &&
                    item.mediaStoreId == keyId &&
                    item.accessEpoch == expectedEpoch,
            )
            upsertMediaItem(item)
        }
        return true
    }

    @Transaction
    open suspend fun commitCanonicalDelta(
        runId: String,
        expectedEpoch: Long,
        expectedScope: MediaAccessScope,
        remounting: Boolean = false,
        volumeFence: VolumeCheckpointEntity,
        activeIds: Map<MediaKind, Set<Long>>,
    ): Boolean {
        val access = accessState()
        val checkpoint = checkpoint(volumeFence.volumeName)
        if (
            !access.matches(expectedEpoch, expectedScope) ||
            checkpoint == null ||
            (!checkpoint.mounted && !remounting) ||
            (
                checkpoint.reconcileState != ReconcileState.READY &&
                    !remounting
                ) ||
            checkpoint.opaqueVersion != volumeFence.opaqueVersion ||
            checkpoint.durableGeneration > volumeFence.durableGeneration
        ) {
            return false
        }
        volumeMediaIdentities(volumeFence.volumeName, expectedEpoch).forEach { identity ->
            val activeKindIds = activeIds[identity.kind] ?: return@forEach
            if (identity.mediaStoreId !in activeKindIds) {
                deleteMediaItem(volumeFence.volumeName, identity.kind, identity.mediaStoreId)
            }
        }
        copyVolumeRun(runId, volumeFence.volumeName)
        insertVolumeCheckpoints(listOf(volumeFence))
        discardRun(runId)
        return true
    }

    @Transaction
    open suspend fun commitVolumeReplacement(
        runId: String,
        expectedEpoch: Long,
        expectedScope: MediaAccessScope,
        volumeFence: VolumeCheckpointEntity,
    ): Boolean {
        if (!accessState().matches(expectedEpoch, expectedScope)) return false
        deleteVolumeItems(volumeFence.volumeName)
        copyVolumeRun(runId, volumeFence.volumeName)
        insertVolumeCheckpoints(listOf(volumeFence))
        discardRun(runId)
        return true
    }
    @Transaction
    open suspend fun commitDenied(expectedEpoch: Long): Boolean {
        val current = accessState()
        if (current?.accessEpoch != expectedEpoch || current.phase != AccessPhase.EVALUATING) return false
        clearVolumeCheckpoints()
        return setReady(expectedEpoch) == 1
    }

    @Query("UPDATE access_state SET phase = 'UNAVAILABLE', diagnosticId = :diagnosticId WHERE singletonId = 1 AND accessEpoch = :expectedEpoch AND phase = 'EVALUATING'")
    abstract suspend fun markUnavailable(expectedEpoch: Long, diagnosticId: String?): Int

    @Query(
        """
        SELECT m.volumeName, m.kind, m.mediaStoreId, m.displayName, m.mimeType,
               m.width, m.height, m.durationMillis, m.timelineInstant, m.dateAdded,
               m.generationModified, m.size
        FROM media_item AS m
        JOIN access_state AS a
          ON a.singletonId = 1 AND a.phase = 'READY' AND a.accessEpoch = m.accessEpoch
        JOIN volume_checkpoint AS v
          ON v.volumeName = m.volumeName AND v.mounted = 1 AND v.reconcileState = 'READY'
         AND v.committedAccessEpoch = a.accessEpoch
        WHERE (m.kind = 'IMAGE' AND a.imageGrant != 'DENIED')
           OR (m.kind = 'VIDEO' AND a.videoGrant != 'DENIED')
        ORDER BY m.timelineInstant DESC, m.dateAdded DESC,
                 m.volumeName ASC, m.kind ASC, m.mediaStoreId DESC
        """,
    )
    abstract fun timelinePagingSource(): PagingSource<Int, MediaTileRow>

    @Query(
        """
        SELECT MAX(m.timelineInstant) AS timelineInstant, COUNT(*) AS itemCount
        FROM media_item AS m
        JOIN access_state AS a
          ON a.singletonId = 1 AND a.phase = 'READY' AND a.accessEpoch = m.accessEpoch
        JOIN volume_checkpoint AS v
          ON v.volumeName = m.volumeName AND v.mounted = 1 AND v.reconcileState = 'READY'
         AND v.committedAccessEpoch = a.accessEpoch
        WHERE (m.kind = 'IMAGE' AND a.imageGrant != 'DENIED')
           OR (m.kind = 'VIDEO' AND a.videoGrant != 'DENIED')
        GROUP BY strftime('%Y-%m-%d', m.timelineInstant / 1000, 'unixepoch', 'localtime')
        ORDER BY MAX(m.timelineInstant) DESC
        """,
    )
    abstract suspend fun timelineDayRows(): List<TimelineDayRow>

    @Query(
        """
        SELECT COUNT(*) FROM media_item AS m
        JOIN access_state AS a
          ON a.singletonId = 1 AND a.phase = 'READY' AND a.accessEpoch = m.accessEpoch
        JOIN volume_checkpoint AS v
          ON v.volumeName = m.volumeName AND v.mounted = 1 AND v.reconcileState = 'READY'
         AND v.committedAccessEpoch = a.accessEpoch
        WHERE (m.kind = 'IMAGE' AND a.imageGrant != 'DENIED')
           OR (m.kind = 'VIDEO' AND a.videoGrant != 'DENIED')
        """,
    )
    abstract suspend fun timelineCount(): Int

    @Query("SELECT * FROM media_item ORDER BY timelineInstant DESC, dateAdded DESC, volumeName ASC, kind ASC, mediaStoreId DESC")
    abstract suspend fun mediaRowsForTest(): List<MediaItemEntity>

    @Query("SELECT COUNT(*) FROM reconcile_staging WHERE runId = :runId")
    abstract suspend fun stagingCountForTest(runId: String): Int
}

private fun AccessStateEntity?.matches(
    expectedEpoch: Long,
    expectedScope: MediaAccessScope,
): Boolean = this != null &&
    accessEpoch == expectedEpoch &&
    phase == AccessPhase.READY &&
    imageGrant == expectedScope.images &&
    videoGrant == expectedScope.videos

private fun MediaAccessScope.allows(kind: MediaKind): Boolean = when (kind) {
    MediaKind.IMAGE -> images != MediaGrant.DENIED
    MediaKind.VIDEO -> videos != MediaGrant.DENIED
}
