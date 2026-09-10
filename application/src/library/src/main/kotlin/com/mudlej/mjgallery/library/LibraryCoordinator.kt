package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteException
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.library.db.LibraryProjectionDao
import com.mudlej.mjgallery.library.db.ReconcileState
import com.mudlej.mjgallery.library.db.VolumeCheckpointEntity
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Singleton
class LibraryCoordinator @Inject constructor(
    private val permissionGateway: MediaPermissionGateway,
    private val mountedVolumeGateway: MountedVolumeGateway,
    private val mediaStoreGateway: MediaStoreGateway,
    private val invalidationSource: LibraryInvalidationSource,
    private val dao: LibraryProjectionDao,
) {
    private val mutableState = MutableStateFlow<LibraryState>(LibraryState.Bootstrapping)
    val state: StateFlow<LibraryState> = mutableState.asStateFlow()

    private val refreshMutex = Mutex()
    private val pendingRefresh = AtomicReference<RefreshTrigger?>(null)
    private val activeRefreshJob = AtomicReference<Job?>(null)
    private val activeRefreshTrigger = AtomicReference<RefreshTrigger?>(null)
    private val started = AtomicBoolean(false)
    private val exactInvalidations = ConcurrentHashMap.newKeySet<MediaKey>()
    private val canonicalInvalidations = ConcurrentHashMap.newKeySet<String>()
    private val volumesChanged = AtomicBoolean(false)
    private val drainRunning = AtomicBoolean(false)
    private val mountedVolumeNames = AtomicReference<Set<String>>(emptySet())
    private val volumeJobs = ConcurrentHashMap<String, Job>()
    private val volumeGates = VolumeGateRegistry()
    private lateinit var processScope: CoroutineScope

    fun start(scope: CoroutineScope) {
        if (!started.compareAndSet(false, true)) return
        processScope = scope
        invalidationSource.start(::enqueueInvalidation)
        requestRefresh(RefreshTrigger.PROCESS_START)
    }

    fun requestRefresh(trigger: RefreshTrigger) {
        check(started.get()) { "LibraryCoordinator must be started by the application owner" }
        pendingRefresh.set(trigger)
        processScope.launch {
            try {
                refreshMutex.withLock {
                    val refreshJob = currentCoroutineContext().job
                    check(activeRefreshJob.compareAndSet(null, refreshJob))
                    try {
                        while (true) {
                            val activeTrigger = pendingRefresh.getAndSet(null) ?: break
                            activeRefreshTrigger.set(activeTrigger)
                            try {
                                refreshWithOneStaleRetry(activeTrigger)
                            } finally {
                                activeRefreshTrigger.compareAndSet(activeTrigger, null)
                            }
                        }
                    } finally {
                        activeRefreshJob.compareAndSet(refreshJob, null)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SQLiteException) {
                publishUnexpectedFailure()
            } catch (_: SecurityException) {
                publishUnexpectedFailure()
            }
        }
    }

    fun retry() = requestRefresh(RefreshTrigger.RETRY)

    internal suspend fun refreshForTest(trigger: RefreshTrigger = RefreshTrigger.RETRY) {
        refreshMutex.withLock { refreshWithOneStaleRetry(trigger) }
    }

    private suspend fun refreshWithOneStaleRetry(trigger: RefreshTrigger) {
        if (refreshOnce(trigger) != RefreshOutcome.STALE) return
        if (refreshOnce(trigger) == RefreshOutcome.STALE) publishUnexpectedFailure()
    }

    @Suppress("UNUSED_PARAMETER")
    private suspend fun refreshOnce(trigger: RefreshTrigger): RefreshOutcome {
        val initialScope = permissionGateway.currentScope()
        val initialVolumes = mountedVolumeGateway.currentSpecificVolumes()
        mountedVolumeNames.set(initialVolumes)
        dao.gateMountedVolumes(initialVolumes)
        val published = dao.readPublishedProjection()

        if (initialScope.bothDenied) {
            updateRegistrations(initialScope, emptySet())
            if (published?.scope == initialScope) {
                mutableState.value = LibraryState.Denied(initialScope)
                return RefreshOutcome.COMPLETE
            }
            mutableState.value = LibraryState.Bootstrapping
            val epoch = dao.beginScopeReplacement(initialScope)
            if (dao.commitDenied(epoch)) mutableState.value = LibraryState.Denied(initialScope)
            return RefreshOutcome.COMPLETE
        }

        val backgroundProjection = published?.takeIf {
            it.scope == initialScope && !initialScope.hasSelectedAccess
        }
        updateRegistrations(
            scope = initialScope,
            volumes = backgroundProjection?.readyVolumeNames(initialVolumes).orEmpty(),
        )
        val replacingScope = backgroundProjection == null
        val epoch = if (backgroundProjection != null) {
            mutableState.value = LibraryState.Ready(
                scope = initialScope,
                itemCount = backgroundProjection.itemCount,
                presentationRevision = backgroundProjection.presentationRevision,
            )
            backgroundProjection.accessEpoch
        } else {
            mutableState.value = LibraryState.Bootstrapping
            dao.beginScopeReplacement(initialScope)
        }

        val run = FullReplacementRun(dao, epoch)
        try {
            val candidate = mediaStoreGateway.stageFullReplacement(initialVolumes, initialScope, run)
            if (candidate is Either.Left) {
                if (candidate.value is MediaStoreFailure.StaleSnapshot) {
                    run.discard()
                    return RefreshOutcome.STALE
                }
                refreshFailed(run, epoch, initialScope, replacingScope)
                return RefreshOutcome.COMPLETE
            }
            val candidateFence = (candidate as Either.Right).value
            val currentScope = permissionGateway.currentScope()
            val currentVolumes = mountedVolumeGateway.currentSpecificVolumes()
            if (currentScope != initialScope || currentVolumes != initialVolumes) {
                run.discard()
                return RefreshOutcome.STALE
            }
            val currentFence = mediaStoreGateway.currentFence(currentVolumes)
            if (currentFence is Either.Left) {
                refreshFailed(run, epoch, currentScope, replacingScope)
                return RefreshOutcome.COMPLETE
            }
            if ((currentFence as Either.Right).value != candidateFence) {
                run.discard()
                return RefreshOutcome.STALE
            }
            val volumes = candidateFence.volumes.entries.sortedBy { it.key }.map { (name, fence) ->
                VolumeCheckpointEntity(
                    volumeName = name,
                    mounted = true,
                    opaqueVersion = fence.opaqueVersion,
                    durableGeneration = fence.generation,
                    reconcileState = ReconcileState.READY,
                    committedAccessEpoch = epoch,
                )
            }
            val committed = if (replacingScope) {
                dao.publishSnapshot(run.id, epoch, volumes)
            } else {
                dao.publishBackgroundSnapshot(run.id, epoch, initialScope, volumes)
            }
            if (!committed) {
                run.discard()
                return RefreshOutcome.STALE
            }
            mountedVolumeNames.set(currentVolumes)
            updateRegistrations(currentScope, currentVolumes)
            publishLiveProjection(refreshFailed = false)
            return RefreshOutcome.COMPLETE
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { run.discard() }
            throw cancelled
        } catch (_: RoomStagingException) {
            refreshFailed(run, epoch, initialScope, replacingScope)
            return RefreshOutcome.COMPLETE
        } catch (_: SQLiteException) {
            refreshFailed(run, epoch, initialScope, replacingScope)
            return RefreshOutcome.COMPLETE
        } catch (_: SecurityException) {
            refreshFailed(run, epoch, initialScope, replacingScope)
            return RefreshOutcome.COMPLETE
        }
    }

    private suspend fun refreshFailed(
        run: ReconciliationRun,
        epoch: Long,
        scope: MediaAccessScope,
        replacingScope: Boolean,
    ) {
        run.discard()
        if (replacingScope) {
            dao.markUnavailable(epoch, null)
            mutableState.value = LibraryState.Unavailable(scope, null)
        } else {
            publishUnexpectedFailure()
        }
    }

    private suspend fun publishUnexpectedFailure() {
        val projection = dao.readPublishedProjection()
        mutableState.value = if (projection != null && projection.itemCount > 0) {
            LibraryState.Ready(
                scope = projection.scope,
                itemCount = projection.itemCount,
                presentationRevision = projection.presentationRevision,
                refreshFailed = true,
            )
        } else {
            LibraryState.Unavailable(permissionGateway.currentScope(), null)
        }

    }
    private fun updateRegistrations(scope: MediaAccessScope, volumes: Set<String>) {
        if (started.get()) invalidationSource.updateRegistrations(scope, volumes)
    }

    private fun enqueueInvalidation(invalidation: LibraryInvalidation) {
        when (invalidation) {
            is LibraryInvalidation.Exact -> exactInvalidations.add(invalidation.key)
            is LibraryInvalidation.Collection ->
                canonicalInvalidations.add(invalidation.volumeName)
            LibraryInvalidation.VolumesChanged -> volumesChanged.set(true)
        }
        if (
            invalidation !is LibraryInvalidation.VolumesChanged &&
            mutableState.value is LibraryState.Ready
        ) {
            val refreshJob = activeRefreshJob.get()
            val refreshTrigger = activeRefreshTrigger.get()
            if (refreshJob != null && refreshTrigger != null) {
                pendingRefresh.compareAndSet(null, refreshTrigger)
                refreshJob.cancel()
            }
        }
        scheduleInvalidationDrain()
    }

    private fun scheduleInvalidationDrain() {
        if (!started.get() || !drainRunning.compareAndSet(false, true)) return
        processScope.launch {
            try {
                while (true) {
                    val hadVolumeChange = volumesChanged.getAndSet(false)
                    val exactBatch = drainSet(exactInvalidations)
                    val canonicalBatch = drainSet(canonicalInvalidations)
                    if (!hadVolumeChange && exactBatch.isEmpty() && canonicalBatch.isEmpty()) break
                    refreshMutex.withLock {
                        if (hadVolumeChange) reconcileMountedVolumes()
                        reconcileExactBatch(exactBatch)
                        reconcileCanonicalBatch(canonicalBatch + drainSet(canonicalInvalidations))
                    }
                }
            } finally {
                drainRunning.set(false)
                if (
                    volumesChanged.get() ||
                    exactInvalidations.isNotEmpty() ||
                    canonicalInvalidations.isNotEmpty()
                ) {
                    scheduleInvalidationDrain()
                } else {
                    pendingRefresh.get()?.let(::requestRefresh)
                }
            }
        }
    }

    private suspend fun reconcileMountedVolumes() {
        val currentVolumes = mountedVolumeGateway.currentSpecificVolumes()
        val previousVolumes = mountedVolumeNames.getAndSet(currentVolumes)
        (previousVolumes - currentVolumes).forEach { volume ->
            volumeJobs.remove(volume)?.cancel()
        }
        dao.gateMountedVolumes(currentVolumes)
        val scope = permissionGateway.currentScope()
        val projection = dao.readPublishedProjection()
        if (projection != null && projection.scope != scope) {
            pendingRefresh.set(RefreshTrigger.PERMISSION_RESULT)
            requestRefresh(RefreshTrigger.PERMISSION_RESULT)
            return
        }
        val registeredVolumes = projection?.readyVolumeNames(currentVolumes).orEmpty()
        updateRegistrations(scope, registeredVolumes)
        canonicalInvalidations.addAll(currentVolumes)
        publishLiveProjection(refreshFailed = false)
    }

    private suspend fun reconcileExactBatch(keys: Set<MediaKey>) {
        if (keys.isEmpty()) return
        supervisorScope {
            keys.groupBy(MediaKey::volumeName).map { (volumeName, volumeKeys) ->
                launchTrackedVolume(volumeName) {
                    for (key in volumeKeys.sortedWith(compareBy({ it.kind.name }, { it.mediaStoreId }))) {
                        reconcileExact(key)
                    }
                }
            }.joinAll()
        }
    }

    private suspend fun reconcileExact(key: MediaKey) {
        if (key.volumeName !in mountedVolumeNames.get()) return
        val projection = dao.readPublishedProjection() ?: return
        val scope = permissionGateway.currentScope()
        if (projection.scope != scope || !scope.allows(key.kind)) return
        val exact = mediaStoreGateway.queryExact(key)
        if (exact is Either.Left) {
            canonicalInvalidations.add(key.volumeName)
            return
        }
        val currentFence = mediaStoreGateway.currentFence(setOf(key.volumeName))
        if (currentFence is Either.Left) {
            canonicalInvalidations.add(key.volumeName)
            return
        }
        val checkpoint = dao.checkpoint(key.volumeName)
        val fence = (currentFence as Either.Right).value.volumes[key.volumeName]
        if (checkpoint == null || fence == null) {
            canonicalInvalidations.add(key.volumeName)
            return
        }
        val row = (exact as Either.Right).value
        val activeItem = row
            ?.takeUnless { it.isPending || it.isTrashed }
            ?.toMediaItem(projection.accessEpoch)
        val observedFence = checkpoint.copy(
            opaqueVersion = fence.opaqueVersion,
            durableGeneration = fence.generation,
        )
        val committed = volumeGates.withVolume(key.volumeName) {
            if (
                key.volumeName !in mountedVolumeNames.get() ||
                permissionGateway.currentScope() != scope
            ) {
                false
            } else {
                dao.commitExact(
                    expectedEpoch = projection.accessEpoch,
                    expectedScope = scope,
                    expectedFence = observedFence,
                    item = activeItem,
                    keyKind = key.kind,
                    keyId = key.mediaStoreId,
                )
            }
        }
        if (committed) publishLiveProjection(refreshFailed = false)
        canonicalInvalidations.add(key.volumeName)
    }

    private suspend fun reconcileCanonicalBatch(volumeNames: Set<String>) {
        if (volumeNames.isEmpty()) return
        supervisorScope {
            volumeNames.sorted().map { volumeName ->
                launchTrackedVolume(volumeName) { reconcileCanonical(volumeName) }
            }.joinAll()
        }
    }

    private suspend fun reconcileCanonical(volumeName: String) {
        if (volumeName !in mountedVolumeNames.get()) return
        val projection = dao.readPublishedProjection() ?: return
        val scope = permissionGateway.currentScope()
        if (projection.scope != scope || scope.bothDenied) return
        val checkpoint = dao.checkpoint(volumeName)
        if (checkpoint == null || checkpoint.opaqueVersion.isEmpty()) {
            reconcileFullVolume(volumeName, projection.accessEpoch, scope)
            return
        }

        val run = CanonicalDeltaRun(dao, projection.accessEpoch, volumeName)
        try {
            val candidate = mediaStoreGateway.stageCanonicalDelta(
                volumeName = volumeName,
                scope = scope,
                opaqueVersion = checkpoint.opaqueVersion,
                durableGeneration = checkpoint.durableGeneration,
                runSink = run,
            )
            if (candidate is Either.Left) {
                run.discard()
                if (candidate.value is MediaStoreFailure.StaleSnapshot) {
                    reconcileFullVolume(volumeName, projection.accessEpoch, scope)
                } else {
                    publishLiveProjection(refreshFailed = true)
                }
                return
            }
            val fence = (candidate as Either.Right).value
            val remounting =
                !checkpoint.mounted || checkpoint.reconcileState != ReconcileState.READY
            val nextCheckpoint = checkpoint.copy(
                opaqueVersion = fence.opaqueVersion,
                durableGeneration = fence.generation,
                mounted = true,
                reconcileState = ReconcileState.READY,
                committedAccessEpoch = projection.accessEpoch,
            )
            val committed = volumeGates.withVolume(volumeName) {
                if (
                    volumeName !in mountedVolumeNames.get() ||
                    permissionGateway.currentScope() != scope
                ) {
                    false
                } else {
                    dao.commitCanonicalDelta(
                        runId = run.id,
                        expectedEpoch = projection.accessEpoch,
                        expectedScope = scope,
                        remounting = remounting,
                        volumeFence = nextCheckpoint,
                        activeIds = run.activeIds(),
                    )
                }
            }
            if (!committed) run.discard()
            publishLiveProjection(refreshFailed = !committed)
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { run.discard() }
            throw cancelled
        }
    }

    private suspend fun reconcileFullVolume(
        volumeName: String,
        accessEpoch: Long,
        scope: MediaAccessScope,
    ) {
        if (volumeName !in mountedVolumeNames.get()) return
        val run = FullReplacementRun(dao, accessEpoch)
        try {
            val candidate = mediaStoreGateway.stageFullReplacement(
                volumeNames = setOf(volumeName),
                scope = scope,
                runSink = run,
            )
            if (candidate is Either.Left) {
                run.discard()
                publishLiveProjection(refreshFailed = true)
                return
            }
            val candidateFence = (candidate as Either.Right).value
            val currentFence = mediaStoreGateway.currentFence(setOf(volumeName))
            if (
                currentFence is Either.Left ||
                (currentFence as Either.Right).value != candidateFence
            ) {
                run.discard()
                publishLiveProjection(refreshFailed = true)
                return
            }
            val fence = candidateFence.volumes[volumeName]
            if (fence == null) {
                run.discard()
                return
            }
            val checkpoint = VolumeCheckpointEntity(
                volumeName = volumeName,
                opaqueVersion = fence.opaqueVersion,
                durableGeneration = fence.generation,
                mounted = true,
                reconcileState = ReconcileState.READY,
                committedAccessEpoch = accessEpoch,
            )
            val committed = volumeGates.withVolume(volumeName) {
                if (
                    volumeName !in mountedVolumeNames.get() ||
                    permissionGateway.currentScope() != scope
                ) {
                    false
                } else {
                    dao.commitVolumeReplacement(
                        runId = run.id,
                        expectedEpoch = accessEpoch,
                        expectedScope = scope,
                        volumeFence = checkpoint,
                    )
                }
            }
            if (!committed) run.discard()
            publishLiveProjection(refreshFailed = !committed)
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { run.discard() }
            throw cancelled
        }
    }

    private fun CoroutineScope.launchTrackedVolume(
        volumeName: String,
        block: suspend () -> Unit,
    ): Job = launch {
        val job = currentCoroutineContext().job
        volumeJobs[volumeName] = job
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: SQLiteException) {
            publishLiveProjection(refreshFailed = true)
        } catch (_: SecurityException) {
            publishLiveProjection(refreshFailed = true)
        } finally {
            volumeJobs.remove(volumeName, job)
        }
    }

    private suspend fun publishLiveProjection(refreshFailed: Boolean) {
        val projection = dao.readPublishedProjection()
        if (projection == null) {
            mutableState.value = LibraryState.Unavailable(permissionGateway.currentScope(), null)
            return
        }
        val readyVolumes = projection.readyVolumeNames(mountedVolumeNames.get())
        updateRegistrations(projection.scope, readyVolumes)
        mutableState.value = if (refreshFailed && projection.itemCount == 0) {
            LibraryState.Unavailable(projection.scope, null)
        } else {
            LibraryState.Ready(
                scope = projection.scope,
                itemCount = projection.itemCount,
                presentationRevision = projection.presentationRevision,
                refreshFailed = refreshFailed,
            )
        }
    }

    private fun <T> drainSet(values: MutableSet<T>): Set<T> = buildSet {
        values.forEach { value ->
            if (values.remove(value)) add(value)
        }
    }

    private fun com.mudlej.mjgallery.library.db.PublishedProjection.readyVolumeNames(
        mountedVolumeNames: Set<String>,
    ): Set<String> = checkpoints
        .asSequence()
        .filter { checkpoint ->
            checkpoint.mounted &&
                checkpoint.reconcileState == ReconcileState.READY &&
                checkpoint.volumeName in mountedVolumeNames
        }
        .map(VolumeCheckpointEntity::volumeName)
        .toSet()

    private enum class RefreshOutcome { COMPLETE, STALE }

}
