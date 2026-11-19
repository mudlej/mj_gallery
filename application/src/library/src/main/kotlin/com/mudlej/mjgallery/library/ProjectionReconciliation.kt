package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteException
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.library.db.LibraryProjectionDao
import com.mudlej.mjgallery.library.db.PublishedProjection
import com.mudlej.mjgallery.library.db.ReconcileState
import com.mudlej.mjgallery.library.db.VolumeCheckpointEntity
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

internal enum class ReconciliationOutcome { COMPLETE, FAILED, STALE, RESET_REQUIRED, UNMOUNTED }

internal class ProjectionReconciliation(
    private val permissions: MediaPermissionGateway,
    private val mounts: MountedVolumeGateway,
    private val mediaStore: MediaStoreGateway,
    private val dao: LibraryProjectionDao,
    private val gates: VolumeGateRegistry,
) {
    suspend fun replace(
        scope: MediaAccessScope,
        volumes: Set<String>,
        epoch: Long,
    ): ReconciliationOutcome {
        val run = FullReplacementRun(dao, epoch)
        return staged(run) {
            val candidate = mediaStore.stageFullReplacement(volumes, scope, run)
            if (candidate is Either.Left) return@staged candidate.value.outcome()
            val fence = (candidate as Either.Right).value
            val validation = validate(scope, volumes, fence, wholeScope = true)
            if (validation != ReconciliationOutcome.COMPLETE) return@staged validation
            val checkpoints = fence.volumes.toSortedMap().map { (name, value) ->
                VolumeCheckpointEntity(
                    volumeName = name,
                    opaqueVersion = value.opaqueVersion,
                    durableGeneration = value.generation,
                    mounted = true,
                    reconcileState = ReconcileState.READY,
                    committedAccessEpoch = epoch,
                )
            }
            val backupRunId = "${run.id}:previous"
            val committed = ConcurrentHashMap<String, EvaluatingCommit>()
            val publicationFence = gates.openReplacement(volumes)
            var published = false
            try {
                val outcomes = coroutineScope {
                    checkpoints.map { checkpoint ->
                        async {
                            gates.withVolume(checkpoint.volumeName, publicationFence) {
                                val volume = checkpoint.volumeName
                                val checked = validate(
                                    scope,
                                    setOf(volume),
                                    SnapshotFence(mapOf(volume to fence.volumes.getValue(volume))),
                                )
                                if (checked != ReconciliationOutcome.COMPLETE) return@withVolume checked
                                val previous = dao.checkpoint(volume)
                                dao.stageVolumeBackup(backupRunId, volume)
                                dao.stageTrashBackup(backupRunId, volume)
                                committed[volume] = EvaluatingCommit(checkpoint, previous)
                                if (!dao.commitEvaluatingVolume(run.id, scope, checkpoint)) {
                                    return@withVolume ReconciliationOutcome.STALE
                                }
                                ReconciliationOutcome.COMPLETE
                            }
                        }
                    }.awaitAll()
                }
                outcomes.firstOrNull { it != ReconciliationOutcome.COMPLETE }
                    ?.let { return@staged it }
                val finalOutcome = gates.publishReplacement(publicationFence) {
                    finishReplacement(scope, volumes, fence, epoch, checkpoints)
                } ?: ReconciliationOutcome.STALE
                published = finalOutcome == ReconciliationOutcome.COMPLETE
                finalOutcome
            } finally {
                try {
                    if (!published) withContext(NonCancellable) {
                        for (commit in committed.values.sortedBy { it.candidate.volumeName }) {
                            gates.withVolume(commit.candidate.volumeName, publicationFence) {
                                dao.restoreEvaluatingCheckpoint(
                                    commit.candidate,
                                    commit.previous,
                                    backupRunId,
                                )
                            }
                        }
                    }
                    withContext(NonCancellable) { dao.discardRun(backupRunId) }
                } finally {
                    gates.closeReplacement(publicationFence)
                }
            }
        }
    }

    private suspend fun finishReplacement(
        scope: MediaAccessScope,
        volumes: Set<String>,
        fence: SnapshotFence,
        epoch: Long,
        checkpoints: List<VolumeCheckpointEntity>,
    ): ReconciliationOutcome {
        val validation = validate(scope, volumes, fence, wholeScope = true)
        if (validation != ReconciliationOutcome.COMPLETE) return validation
        return if (dao.finishEvaluatingSnapshot(epoch, checkpoints)) {
            ReconciliationOutcome.COMPLETE
        } else {
            ReconciliationOutcome.STALE
        }
    }

    suspend fun canonical(
        volume: String,
        projection: PublishedProjection,
        sweepAllIds: Boolean = true,
    ): ReconciliationOutcome {
        val checkpoint = projection.checkpoints.firstOrNull { it.volumeName == volume }
            ?: return ReconciliationOutcome.RESET_REQUIRED
        if (!checkpoint.isTimelineReady(projection.accessEpoch) || checkpoint.opaqueVersion.isEmpty()) {
            return ReconciliationOutcome.RESET_REQUIRED
        }
        val run = CanonicalDeltaRun(dao, projection.accessEpoch, volume,
            checkpoint.durableGeneration.takeUnless { sweepAllIds || !projection.trashInitialized })
        return staged(run) {
            val candidate = mediaStore.stageCanonicalDelta(
                volumeName = volume,
                scope = projection.scope,
                opaqueVersion = checkpoint.opaqueVersion,
                durableGeneration = if (projection.trashInitialized) checkpoint.durableGeneration else 0L,
                runSink = run,
            )
            if (candidate is Either.Left) {
                return@staged if (candidate.value is MediaStoreFailure.StaleSnapshot) {
                    ReconciliationOutcome.RESET_REQUIRED
                } else {
                    candidate.value.outcome()
                }
            }
            val fence = (candidate as Either.Right).value
            if (!checkpoint.compatibleWith(fence, projection.accessEpoch)) {
                return@staged ReconciliationOutcome.RESET_REQUIRED
            }
            gates.withVolume(volume) {
                val validation = validate(
                    projection.scope, setOf(volume), SnapshotFence(mapOf(volume to fence)),
                )
                if (validation != ReconciliationOutcome.COMPLETE) return@withVolume validation
                if (dao.commitCanonicalDelta(
                        runId = run.id,
                        expectedEpoch = projection.accessEpoch,
                        expectedScope = projection.scope,
                        volumeFence = checkpoint.copy(durableGeneration = fence.generation),
                        activeIds = run.activeIds(),
                    )
                ) {
                    ReconciliationOutcome.COMPLETE
                } else {
                    ReconciliationOutcome.STALE
                }
            }
        }
    }

    private suspend fun validate(
        scope: MediaAccessScope,
        volumes: Set<String>,
        candidate: SnapshotFence,
        wholeScope: Boolean = false,
    ): ReconciliationOutcome {
        val current = mediaStore.currentFence(volumes)
        if (current is Either.Right && candidate.volumes.any { (volume, before) ->
                val after = current.value.volumes[volume]
                after != null && (after.opaqueVersion != before.opaqueVersion || after.generation < before.generation)
            }
        ) {
            return ReconciliationOutcome.RESET_REQUIRED
        }
        val liveVolumes = mounts.currentSpecificVolumes()
        if (permissions.currentScope() != scope) return ReconciliationOutcome.RESET_REQUIRED
        if (!liveVolumes.containsAll(volumes)) return ReconciliationOutcome.UNMOUNTED
        if (wholeScope && liveVolumes != volumes) {
            return ReconciliationOutcome.STALE
        }
        if (current is Either.Left) return current.value.outcome()
        val live = (current as Either.Right).value.volumes
        return if (
            candidate.volumes.keys == volumes &&
            candidate.volumes.values.all { it.opaqueVersion.isNotEmpty() && it.generation >= 0 } &&
            candidate.volumes.all { (volume, fence) -> live[volume]?.opaqueVersion == fence.opaqueVersion }
        ) {
            ReconciliationOutcome.COMPLETE
        } else {
            ReconciliationOutcome.STALE
        }
    }

    private suspend fun staged(
        run: ReconciliationRun,
        block: suspend () -> ReconciliationOutcome,
    ): ReconciliationOutcome = try {
        block()
    } catch (_: RoomStagingException) {
        ReconciliationOutcome.FAILED
    } catch (_: SQLiteException) {
        ReconciliationOutcome.FAILED
    } catch (_: SecurityException) {
        ReconciliationOutcome.FAILED
    } finally {
        withContext(NonCancellable) { run.discard() }
    }
}

private data class EvaluatingCommit(
    val candidate: VolumeCheckpointEntity,
    val previous: VolumeCheckpointEntity?,
)

internal fun PublishedProjection.compatibleWith(
    fence: SnapshotFence,
    volumes: Set<String>,
    allowSelected: Boolean = false,
): Boolean =
    albumMetadataReady && (allowSelected || !scope.hasSelectedAccess) && fence.volumes.keys == volumes &&
        volumes.all { volume ->
            checkpoints.firstOrNull { it.volumeName == volume }
                ?.compatibleWith(fence.volumes.getValue(volume), accessEpoch) == true
        }

private fun VolumeCheckpointEntity.compatibleWith(fence: VolumeFence, epoch: Long): Boolean =
    isTimelineReady(epoch) && opaqueVersion.isNotEmpty() && opaqueVersion == fence.opaqueVersion &&
        durableGeneration >= 0 && fence.generation >= durableGeneration

private fun MediaStoreFailure.outcome(): ReconciliationOutcome =
    if (this is MediaStoreFailure.StaleSnapshot) ReconciliationOutcome.STALE
    else ReconciliationOutcome.FAILED
