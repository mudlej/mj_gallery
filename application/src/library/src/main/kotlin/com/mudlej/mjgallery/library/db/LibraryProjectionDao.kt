package com.mudlej.mjgallery.library.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.library.allows
@Dao
abstract class LibraryProjectionDao : TrashProjectionDao() {
    @Query("SELECT * FROM access_state WHERE singletonId = 1")
    abstract suspend fun accessState(): AccessStateEntity?

    @Query(
        """
        SELECT imageGrant, videoGrant, accessEpoch, phase, diagnosticId,
               presentationRevision, timelineItemCount AS itemCount, albumMetadataReady
        FROM access_state
        WHERE singletonId = 1
        """,
    )
    abstract suspend fun projectionSnapshot(): TimelinePresentationSnapshot?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    internal abstract suspend fun writeAccessState(state: AccessStateEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    internal abstract suspend fun writeTimelineSeekState(state: TimelineSeekStateEntity)
    @Insert(onConflict = OnConflictStrategy.REPLACE) internal abstract suspend fun writeTimelineDayState(
        state: TimelineDayStateEntity,
    )
    @Query("SELECT * FROM timeline_day_state WHERE singletonId = 1") internal abstract suspend fun timelineDayState(): TimelineDayStateEntity?
    @Query("SELECT * FROM timeline_day_aggregate WHERE epochDay IN (:epochDays)") internal abstract suspend fun timelineDays(
        epochDays: List<Long>,
    ): List<TimelineDayAggregateEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE) internal abstract suspend fun upsertTimelineDays(rows: List<TimelineDayAggregateEntity>)
    @Query(
        """
        UPDATE access_state
        SET presentationRevision = :nextRevision, timelineItemCount = :itemCount
        WHERE singletonId = 1 AND presentationRevision = :expectedRevision
        """,
    )
    internal abstract suspend fun writePresentationMetadata(
        expectedRevision: Long,
        nextRevision: Long,
        itemCount: Int,
    ): Int

    @Query("DELETE FROM reconcile_staging")
    abstract suspend fun discardAllStaging()

    @Transaction
    open suspend fun gateAccess(scope: MediaAccessScope, reselected: Boolean): Boolean =
        gateAccessTransaction(scope, reselected)

    @Transaction
    open suspend fun beginScopeReplacement(scope: MediaAccessScope): Long {
        clearExactTombstones(null)
        return beginScopeReplacementTransaction(scope)
    }

    @Upsert protected abstract suspend fun upsertExactTombstone(row: ExactTombstoneEntity)
    @Query("DELETE FROM exact_tombstone WHERE :volume IS NULL OR volumeName = :volume")
    protected abstract suspend fun clearExactTombstones(volume: String?)
    @Query("DELETE FROM exact_tombstone WHERE volumeName = :volume AND generation <= :generation")
    protected abstract suspend fun pruneExactTombstones(volume: String, generation: Long)
    @Query("""
        DELETE FROM reconcile_staging WHERE runId = :run AND volumeName = :volume AND (
          EXISTS (SELECT 1 FROM media_item AS m WHERE m.volumeName = reconcile_staging.volumeName
            AND m.kind = reconcile_staging.kind AND m.mediaStoreId = reconcile_staging.mediaStoreId
            AND m.generationModified > :generation)
          OR EXISTS (SELECT 1 FROM trash_item AS t WHERE t.volumeName = reconcile_staging.volumeName
            AND t.kind = reconcile_staging.kind AND t.mediaStoreId = reconcile_staging.mediaStoreId
            AND t.generationModified > :generation)
          OR EXISTS (SELECT 1 FROM exact_tombstone AS e WHERE e.volumeName = reconcile_staging.volumeName
            AND e.kind = reconcile_staging.kind AND e.mediaStoreId = reconcile_staging.mediaStoreId
            AND e.generation > :generation))
    """)
    protected abstract suspend fun discardSupersededStaging(run: String, volume: String, generation: Long)

    @Query("SELECT * FROM volume_checkpoint WHERE committedAccessEpoch = :accessEpoch ORDER BY volumeName")
    abstract suspend fun checkpoints(accessEpoch: Long): List<VolumeCheckpointEntity>

    @Query("SELECT * FROM volume_checkpoint WHERE volumeName = :volumeName")
    abstract suspend fun checkpoint(volumeName: String): VolumeCheckpointEntity?

    @Query("SELECT * FROM volume_checkpoint ORDER BY volumeName")
    protected abstract suspend fun allCheckpoints(): List<VolumeCheckpointEntity>
    @Query(
        """
        UPDATE volume_checkpoint
        SET mounted = 0, reconcileState = 'UNAVAILABLE'
        WHERE volumeName = :volumeName AND mounted = 1
        """,
    )
    protected abstract suspend fun gateVolume(volumeName: String): Int

    @Transaction
    open suspend fun gateMountedVolumes(mountedVolumeNames: Set<String>) {
        val access = accessState()
        val gatedVolumes = allCheckpoints()
            .asSequence()
            .filter { it.volumeName !in mountedVolumeNames && it.mounted }
            .toList()
        var presentationChanged = false
        for (checkpoint in gatedVolumes) {
            if (
                gateVolume(checkpoint.volumeName) > 0 &&
                access?.phase == AccessPhase.READY &&
                checkpoint.committedAccessEpoch == access.accessEpoch
            ) {
                presentationChanged = true
            }
        }
        if (presentationChanged) advancePresentationRevision()
    }

    @Transaction
    open suspend fun readPublishedProjection(): PublishedProjection? {
        val snapshot = projectionSnapshot()
            ?.takeIf { it.phase == AccessPhase.READY }
            ?: return null
        return PublishedProjection(
            scope = snapshot.scope,
            accessEpoch = snapshot.accessEpoch,
            presentationRevision = snapshot.presentationRevision,
            checkpoints = checkpoints(snapshot.accessEpoch),
            itemCount = snapshot.itemCount,
            albumMetadataReady = snapshot.albumMetadataReady,
            trashInitialized = trashInitialized() == true,
        )
    }
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertStaging(items: List<ReconcileStagingEntity>)
    @Query(CARRY_INDEXED_INTO_STAGING)
    abstract suspend fun carryIndexedDates(runId: String, volume: String, kind: MediaKind, ids: List<Long>)
    @Query(CARRY_TRASHED_INTO_STAGING)
    abstract suspend fun carryTrashedDates(runId: String, volume: String, kind: MediaKind, ids: List<Long>)
    @Query("SELECT n.volumeName, n.relativePath, n.parentPath, n.displayName FROM folder_node AS n LEFT JOIN folder_sort_key AS s ON s.volumeName = n.volumeName AND s.relativePath = n.relativePath WHERE (s.volumeName IS NULL OR s.keysReady = 0 OR s.keyVersion != :keyVersion) AND (n.volumeName, n.relativePath) > (:afterVolume, :afterPath) ORDER BY n.volumeName, n.relativePath LIMIT :limit")
    abstract suspend fun missingFolderSortKeys(keyVersion: String, afterVolume: String, afterPath: String, limit: Int): List<FolderSortKeyInput>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun writeFolderSortKeys(keys: List<FolderSortKeyEntity>)
    @Query(CollectionProjectionSql.SET_TRIGGERS) abstract suspend fun setCollectionTriggers(enabled: Boolean)
    @Query(CollectionProjectionSql.CLEAR_ALBUMS) abstract suspend fun clearAlbumProjection(volumeName: String?)
    @Query(CollectionProjectionSql.CLEAR_FOLDERS) abstract suspend fun clearFolderProjection(volumeName: String?)
    @Query("DELETE FROM folder_membership WHERE :volumeName IS NULL OR folderVolumeName = :volumeName") abstract suspend fun clearFolderMembershipProjection(volumeName: String?)
    @Query(CollectionProjectionSql.REBUILD_ALBUMS) abstract suspend fun rebuildAlbumProjection(volumeName: String?)
    @Query(CollectionProjectionSql.REBUILD_MEMBERSHIPS) abstract suspend fun rebuildFolderMemberships(volumeName: String?)
    @Query(CollectionProjectionSql.REBUILD_NODES) abstract suspend fun rebuildFolderNodes(volumeName: String?)
    @Query(CollectionProjectionSql.UPDATE_NODE_COUNTS) abstract suspend fun updateFolderNodeCounts(volumeName: String?)
    @Query("SELECT cachedRebuildAllowed FROM collection_projection_control WHERE singletonId = 1") protected abstract suspend fun cachedCollectionRebuildAllowed(): Boolean?
    @Query("SELECT sortKeyVersion FROM collection_projection_control WHERE singletonId = 1") abstract suspend fun collectionSortKeyVersion(): String?
    @Query("UPDATE collection_projection_control SET sortKeyVersion = :version WHERE singletonId = 1") abstract suspend fun writeCollectionSortKeyVersion(version: String)
    @Query("UPDATE reconcile_staging SET seenInFinalFence = 1 WHERE runId = :runId AND volumeName = :volumeName AND kind = :kind AND mediaStoreId IN (:mediaStoreIds)")
    abstract suspend fun markAccessible(runId: String, volumeName: String, kind: MediaKind, mediaStoreIds: List<Long>)
    @Query("DELETE FROM reconcile_staging WHERE runId = :runId AND volumeName = :volumeName AND kind = :kind AND seenInFinalFence = 0")
    abstract suspend fun discardInaccessible(runId: String, volumeName: String, kind: MediaKind)
    @Query("DELETE FROM reconcile_staging WHERE runId = :runId")
    abstract suspend fun discardRun(runId: String)
    @Query("DELETE FROM media_item")
    protected abstract suspend fun clearMediaItems()
    @Query(
        """
        INSERT INTO media_item (
            volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width, height,
            durationMillis, timelineInstant, dateAdded, generationModified, size, accessEpoch,
            timelineSortInstant, dateAddedSortValue, mediaStoreIdSortValue, nameSortKey, dateTakenMillis, displayNameSearch
        )
        SELECT volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width, height,
            durationMillis, timelineInstant, dateAdded, generationModified, size, candidateAccessEpoch,
            9223372036854775807 - timelineInstant,
            9223372036854775807 - dateAdded,
            9223372036854775807 - mediaStoreId, nameSortKey, dateTakenMillis, displayNameSearch
        FROM reconcile_staging
        WHERE runId = :runId AND isPending = 0 AND isTrashed = 0
        """,
    )
    protected abstract suspend fun copyPublishedRun(runId: String)
    @Query("DELETE FROM volume_checkpoint")
    protected abstract suspend fun clearVolumeCheckpoints()
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun insertVolumeCheckpoints(states: List<VolumeCheckpointEntity>)
    @Query(REPLACEMENT_ROWS_DIFFER)
    protected abstract suspend fun replacementRowsDiffer(
        runId: String,
        expectedEpoch: Long,
        volumeName: String?,
        readyVolumeNames: List<String>,
        imageGrant: MediaGrant,
        videoGrant: MediaGrant,
    ): Boolean

    @Query(STAGED_VOLUME_ROWS_DIFFER)
    protected abstract suspend fun stagedVolumeRowsDiffer(
        runId: String,
        volumeName: String,
        expectedEpoch: Long,
        imageGrant: MediaGrant,
        videoGrant: MediaGrant,
    ): Boolean

    @Query("UPDATE access_state SET phase = 'READY', diagnosticId = NULL, albumMetadataReady = 1 WHERE singletonId = 1 AND accessEpoch = :expectedEpoch AND phase = 'EVALUATING'")
    protected abstract suspend fun setReady(expectedEpoch: Long): Int

    @Transaction
    open suspend fun commitEvaluatingVolume(
        runId: String,
        expectedScope: MediaAccessScope,
        checkpoint: VolumeCheckpointEntity,
    ): Boolean {
        val access = accessState() ?: return false
        if (access.accessEpoch != checkpoint.committedAccessEpoch || access.phase != AccessPhase.EVALUATING ||
            access.imageGrant != expectedScope.images || access.videoGrant != expectedScope.videos
        ) return false
        clearExactTombstones(checkpoint.volumeName)
        clearTrashDatesOnVersion(checkpoint.volumeName, checkpoint.opaqueVersion)
        setCollectionTriggers(false)
        deleteVolumeItems(checkpoint.volumeName)
        copyVolumeRun(runId, checkpoint.volumeName)
        routeTrashRun(runId, checkpoint.volumeName, true)
        setCollectionTriggers(true)
        insertVolumeCheckpoints(listOf(checkpoint))
        return true
    }

    @Transaction
    open suspend fun finishEvaluatingSnapshot(
        expectedEpoch: Long,
        volumes: List<VolumeCheckpointEntity>,
    ): Boolean {
        val access = accessState() ?: return false
        if (access.accessEpoch != expectedEpoch || access.phase != AccessPhase.EVALUATING ||
            checkpoints(expectedEpoch).toSet() != volumes.toSet()
        ) return false
        beginBulkCollectionProjection(null)
        finishBulkCollectionProjection(null)
        markTrashInitialized()
        check(setReady(expectedEpoch) == 1)
        advancePresentationRevision()
        return true
    }

    @Query("DELETE FROM volume_checkpoint WHERE volumeName = :volume AND committedAccessEpoch = :epoch")
    protected abstract suspend fun deleteEvaluatingCheckpoint(volume: String, epoch: Long)
    @Transaction
    open suspend fun restoreEvaluatingCheckpoint(
        candidate: VolumeCheckpointEntity,
        previous: VolumeCheckpointEntity?,
        backupRunId: String,
    ) {
        if (checkpoint(candidate.volumeName) != candidate) return
        val access = accessState()
        if (access?.accessEpoch == candidate.committedAccessEpoch && access.phase == AccessPhase.READY) return
        setCollectionTriggers(false)
        deleteVolumeItems(candidate.volumeName)
        copyVolumeRun(backupRunId, candidate.volumeName)
        routeTrashRun(backupRunId, candidate.volumeName, true)
        setCollectionTriggers(true)
        deleteEvaluatingCheckpoint(candidate.volumeName, candidate.committedAccessEpoch)
        if (previous != null) insertVolumeCheckpoints(listOf(previous))
    }

    @Query("UPDATE access_state SET albumMetadataReady = 1 WHERE singletonId = 1 AND accessEpoch = :expectedEpoch AND phase = 'READY'")
    protected abstract suspend fun markAlbumMetadataReady(expectedEpoch: Long): Int
    @Transaction
    open suspend fun rebuildCachedCollectionProjectionIfRequired(): Boolean {
        val access = accessState() ?: return false
        if (access.phase != AccessPhase.READY || access.albumMetadataReady || cachedCollectionRebuildAllowed() != true) return false
        beginBulkCollectionProjection(null)
        finishBulkCollectionProjection(null)
        check(markAlbumMetadataReady(access.accessEpoch) == 1)
        advancePresentationRevision(TimelineDayAdvance.Unchanged)
        return true
    }

    @Transaction
    open suspend fun publishSnapshot(
        runId: String,
        expectedEpoch: Long,
        volumes: List<VolumeCheckpointEntity>,
    ): Boolean {
        val current = accessState()
        if (current?.accessEpoch != expectedEpoch || current.phase != AccessPhase.EVALUATING) return false
        clearExactTombstones(null)
        volumes.forEach { clearTrashDatesOnVersion(it.volumeName, it.opaqueVersion) }
        beginBulkCollectionProjection(null)
        clearMediaItems()
        copyPublishedRun(runId)
        routeTrashRun(runId, null, true)
        finishBulkCollectionProjection(null)
        clearVolumeCheckpoints()
        if (volumes.isNotEmpty()) insertVolumeCheckpoints(volumes)
        markTrashInitialized()
        check(setReady(expectedEpoch) == 1) { "Evaluation epoch changed inside publication" }
        discardRun(runId)
        advancePresentationRevision()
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
        val readyVolumeNames = volumes
            .filter { it.isTimelineReady(expectedEpoch) }
            .map(VolumeCheckpointEntity::volumeName)
        val rowsDiffer = replacementRowsDiffer(
            runId = runId,
            expectedEpoch = expectedEpoch,
            volumeName = null,
            readyVolumeNames = readyVolumeNames,
            imageGrant = expectedScope.images,
            videoGrant = expectedScope.videos,
        )
        val checkpointPresentationChanged = checkpointsDiffer(allCheckpoints(), volumes, expectedEpoch)
        val presentationChanged = !current.albumMetadataReady || rowsDiffer || checkpointPresentationChanged
        clearExactTombstones(null)
        volumes.forEach { clearTrashDatesOnVersion(it.volumeName, it.opaqueVersion) }
        beginBulkCollectionProjection(null)
        clearMediaItems()
        copyPublishedRun(runId)
        routeTrashRun(runId, null, true)
        finishBulkCollectionProjection(null)
        clearVolumeCheckpoints()
        if (volumes.isNotEmpty()) insertVolumeCheckpoints(volumes)
        check(markAlbumMetadataReady(expectedEpoch) == 1)
        discardRun(runId)
        if (presentationChanged) {
            advancePresentationRevision(
                if (rowsDiffer || checkpointPresentationChanged) {
                    TimelineDayAdvance.Dirty
                } else {
                    TimelineDayAdvance.Unchanged
                },
            )
        }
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
        trashItem: TrashItemEntity? = null,
        fileDated: Boolean = false,
    ): Boolean {
        val access = accessState()
        val checkpoint = checkpoint(expectedFence.volumeName)
        if (
            access?.matches(expectedEpoch, expectedScope) != true ||
            checkpoint == null ||
            !checkpoint.mounted ||
            checkpoint.reconcileState != ReconcileState.READY ||
            checkpoint.opaqueVersion != expectedFence.opaqueVersion ||
            checkpoint.durableGeneration > expectedFence.durableGeneration ||
            !expectedScope.allows(keyKind)
        ) {
            return false
        }
        require(item == null || trashItem == null)
        val previousTrash = this.trashItem(expectedFence.volumeName, keyKind, keyId)
        val existing = mediaItem(expectedFence.volumeName, keyKind, keyId)
        val nextTrash = trashItem?.let { candidate ->
            require(candidate.volumeName == expectedFence.volumeName && candidate.kind == keyKind &&
                candidate.mediaStoreId == keyId && candidate.accessEpoch == expectedEpoch)
            candidate.copy(trashedAtMillis = candidate.trashedAtMillis ?: previousTrash?.takeIf {
                it.generationModified == candidate.generationModified && it.generationAdded == candidate.generationAdded && it.expiresAtSeconds == candidate.expiresAtSeconds
            }?.trashedAtMillis).carriedFrom(existing, previousTrash, fileDated)
        }
        if (nextTrash == null) deleteTrashItem(expectedFence.volumeName, keyKind, keyId)
        else if (nextTrash != previousTrash) upsertTrashItem(nextTrash.copy(dateUnknown = if (nextTrash.trashedAtMillis == null) 1 else 0))
        if (nextTrash != previousTrash) advanceTrashRevision()
        val next = item?.carriedFrom(existing, previousTrash, fileDated)
        val previous = existing?.takeIf { it.accessEpoch == expectedEpoch && !it.hidden() }?.timelineInstant
        val presentationChanged = if (next == null) {
            existing?.accessEpoch == expectedEpoch
        } else {
            require(
                next.volumeName == expectedFence.volumeName &&
                    next.kind == keyKind &&
                    next.mediaStoreId == keyId &&
                    next.accessEpoch == expectedEpoch,
            )
            existing?.copy(nameSortKey = next.nameSortKey) != next
        }
        if (next == null && existing != null) {
            deleteMediaItem(expectedFence.volumeName, keyKind, keyId)
        } else if (next != null && presentationChanged) {
            upsertMediaItem(next)
        }
        if (next == null && trashItem == null) {
            upsertExactTombstone(ExactTombstoneEntity(expectedFence.volumeName, keyKind, keyId, expectedFence.durableGeneration))
        }
        if (presentationChanged) {
            publishMissingFolderSortKeys()
            val shown = next?.takeIf { !it.hidden() }?.timelineInstant
            if (previous != null || shown != null) {
                advancePresentationRevision(TimelineDayAdvance.Delta(listOfNotNull(previous), listOfNotNull(shown)))
            }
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
            access?.matches(expectedEpoch, expectedScope) != true ||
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
        discardSupersededStaging(runId, volumeFence.volumeName, volumeFence.durableGeneration)
        val currentReady = checkpoint.isTimelineReady(expectedEpoch)
        val nextReady = volumeFence.isTimelineReady(expectedEpoch)
        val stagedRowsChanged = stagedVolumeRowsDiffer(
            runId = runId,
            volumeName = volumeFence.volumeName,
            expectedEpoch = expectedEpoch,
            imageGrant = expectedScope.images,
            videoGrant = expectedScope.videos,
        )
        var rowsChanged = currentReady && nextReady && stagedRowsChanged
        val stagedTimelineChanges = canonicalTimelineChanges(runId, volumeFence.volumeName, expectedEpoch)
        val removedTimelineInstants = ArrayList(stagedRemovedInstants(runId, volumeFence.volumeName, expectedEpoch))
        if (removedTimelineInstants.isNotEmpty() && currentReady) rowsChanged = true
        (if (activeIds.isEmpty()) emptyList() else volumeMediaIdentities(volumeFence.volumeName, expectedEpoch)).forEach { identity ->
            val activeKindIds = activeIds[identity.kind] ?: return@forEach
            if (identity.mediaStoreId !in activeKindIds && !mediaItemNewerThan(volumeFence.volumeName, identity.kind,
                    identity.mediaStoreId, volumeFence.durableGeneration)) {
                val visible = mediaItem(volumeFence.volumeName, identity.kind, identity.mediaStoreId)?.hidden() == false
                deleteMediaItem(volumeFence.volumeName, identity.kind, identity.mediaStoreId)
                if (currentReady) {
                    rowsChanged = true
                    if (visible) removedTimelineInstants += identity.timelineInstant
                }
            }
        }
        (if (activeIds.isEmpty()) emptyList() else trashIdentities(volumeFence.volumeName, expectedEpoch)).forEach { identity ->
            val ids = activeIds[identity.kind] ?: return@forEach
            if (identity.mediaStoreId !in ids && !trashItemNewerThan(volumeFence.volumeName, identity.kind,
                    identity.mediaStoreId, volumeFence.durableGeneration)) {
                deleteTrashItem(volumeFence.volumeName, identity.kind, identity.mediaStoreId)
                advanceTrashRevision()
            }
        }
        if (stagedRowsChanged) copyVolumeRun(runId, volumeFence.volumeName)
        routeTrashRun(runId, volumeFence.volumeName, false)
        pruneExactTombstones(volumeFence.volumeName, volumeFence.durableGeneration)
        publishMissingFolderSortKeys()
        if (checkpoint != volumeFence) insertVolumeCheckpoints(listOf(volumeFence))
        discardRun(runId)
        if (
            rowsChanged ||
            checkpoint.presentationAt(expectedEpoch) != volumeFence.presentationAt(expectedEpoch)
        ) {
            val canApplyDelta = currentReady && nextReady
            advancePresentationRevision(
                if (canApplyDelta) {
                    TimelineDayAdvance.Delta(
                        previousTimelineInstants = stagedTimelineChanges.mapNotNull {
                            it.previousTimelineInstant
                        } + removedTimelineInstants,
                        nextTimelineInstants = stagedTimelineChanges.mapNotNull {
                            it.nextTimelineInstant
                        },
                    )
                } else {
                    TimelineDayAdvance.Dirty
                },
            )
        }
        return true
    }

    @Transaction
    open suspend fun commitVolumeReplacement(
        runId: String,
        expectedEpoch: Long,
        expectedScope: MediaAccessScope,
        volumeFence: VolumeCheckpointEntity,
    ): Boolean {
        if (accessState()?.matches(expectedEpoch, expectedScope) != true) return false
        val currentCheckpoint = checkpoint(volumeFence.volumeName)
        val readyVolumeNames = if (volumeFence.isTimelineReady(expectedEpoch)) {
            listOf(volumeFence.volumeName)
        } else {
            emptyList()
        }
        val presentationChanged = replacementRowsDiffer(
            runId = runId,
            expectedEpoch = expectedEpoch,
            volumeName = volumeFence.volumeName,
            readyVolumeNames = readyVolumeNames,
            imageGrant = expectedScope.images,
            videoGrant = expectedScope.videos,
        ) || currentCheckpoint?.presentationAt(expectedEpoch) !=
            volumeFence.presentationAt(expectedEpoch)
        clearTrashDatesOnVersion(volumeFence.volumeName, volumeFence.opaqueVersion)
        clearExactTombstones(volumeFence.volumeName)
        beginBulkCollectionProjection(volumeFence.volumeName)
        deleteVolumeItems(volumeFence.volumeName)
        copyVolumeRun(runId, volumeFence.volumeName)
        routeTrashRun(runId, volumeFence.volumeName, true)
        finishBulkCollectionProjection(volumeFence.volumeName)
        insertVolumeCheckpoints(listOf(volumeFence))
        discardRun(runId)
        if (presentationChanged) advancePresentationRevision()
        return true
    }
    @Transaction
    open suspend fun commitDenied(expectedEpoch: Long): Boolean {
        val current = accessState()
        if (current?.accessEpoch != expectedEpoch || current.phase != AccessPhase.EVALUATING) return false
        clearVolumeCheckpoints()
        markTrashInitialized()
        check(setReady(expectedEpoch) == 1) { "Evaluation epoch changed inside denied publication" }
        advancePresentationRevision()
        return true
    }

    @Query("UPDATE access_state SET phase = 'UNAVAILABLE', diagnosticId = :diagnosticId WHERE singletonId = 1 AND accessEpoch = :expectedEpoch AND phase = 'EVALUATING'")
    protected abstract suspend fun setUnavailable(expectedEpoch: Long, diagnosticId: String?): Int

    @Transaction
    open suspend fun markUnavailable(expectedEpoch: Long, diagnosticId: String?): Int {
        val changed = setUnavailable(expectedEpoch, diagnosticId)
        if (changed == 1) advancePresentationRevision()
        return changed
    }

    @Query("SELECT (SELECT COUNT(*) FROM media_item AS m $ACTIVE_TIMELINE) - (SELECT COUNT(*) FROM hidden_item AS h " +
        "CROSS JOIN media_item AS m ON m.volumeName = h.volumeName AND m.kind = h.kind AND m.mediaStoreId = h.mediaStoreId " +
        "AND m.dateAdded = h.dateAdded $ACTIVE_TIMELINE) - (" + HIDDEN_ALBUM_COUNT + ")")
    abstract suspend fun timelineCount(): Int

    private suspend fun advancePresentationRevision(dayAdvance: TimelineDayAdvance = TimelineDayAdvance.Dirty) =
        advancePresentationRevisionTransaction(dayAdvance)

    @Query("SELECT * FROM media_item ORDER BY timelineInstant DESC, dateAdded DESC, volumeName ASC, kind ASC, mediaStoreId DESC")
    abstract suspend fun mediaRowsForTest(): List<MediaItemEntity>

    @Query("SELECT COUNT(*) FROM reconcile_staging WHERE runId = :runId")
    abstract suspend fun stagingCountForTest(runId: String): Int
}

private const val ACTIVE_TIMELINE = """
    JOIN access_state AS a ON a.singletonId = 1 AND a.phase = 'READY' AND a.accessEpoch = m.accessEpoch
    JOIN volume_checkpoint AS v ON v.volumeName = m.volumeName AND v.mounted = 1 AND v.reconcileState = 'READY'
     AND v.committedAccessEpoch = a.accessEpoch
    WHERE ((m.kind = 'IMAGE' AND a.imageGrant != 'DENIED') OR (m.kind = 'VIDEO' AND a.videoGrant != 'DENIED'))
"""
