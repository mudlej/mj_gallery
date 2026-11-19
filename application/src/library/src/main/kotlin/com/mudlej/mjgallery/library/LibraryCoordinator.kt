package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteException
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.library.db.AccessPhase
import com.mudlej.mjgallery.library.db.LibraryProjectionDao
import com.mudlej.mjgallery.library.db.ReconcileState
import com.mudlej.mjgallery.library.db.VolumeCheckpointEntity
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.selects.select

@Singleton
class LibraryCoordinator @Inject internal constructor(
    private val permissionGateway: MediaPermissionGateway,
    private val mountedVolumeGateway: MountedVolumeGateway,
    private val mediaStoreGateway: MediaStoreGateway,
    private val invalidationSource: LibraryInvalidationSource,
    private val dao: LibraryProjectionDao,
    private val volumeGates: VolumeGateRegistry,
) {
    private val mutableState = MutableStateFlow<LibraryState>(LibraryState.Bootstrapping)
    val state: StateFlow<LibraryState> = mutableState.asStateFlow()
    private val workRunning = AtomicBoolean(false)
    private val accessCheckRunning = AtomicBoolean(false)
    private val pendingRefresh = AtomicReference<RefreshTrigger?>(null)
    private val pendingAccessCheck = AtomicReference<RefreshTrigger?>(null)
    private val activeRefreshJob = AtomicReference<Job?>(null)
    private val activeRefreshTrigger = AtomicReference<RefreshTrigger?>(null)
    private val started = AtomicBoolean(false)
    private val exactInvalidations = ConcurrentHashMap.newKeySet<MediaKey>()
    private val canonicalInvalidations = ConcurrentHashMap.newKeySet<String>()
    private val deltaInvalidations = ConcurrentHashMap.newKeySet<String>()
    private val exactRetries = ConcurrentHashMap<MediaKey, Int>()
    private val volumesChanged = AtomicBoolean(false)
    private val drainRunning = AtomicBoolean(false)
    private val mountedVolumeNames = AtomicReference<Set<String>>(emptySet())
    private val volumeJobs = ConcurrentHashMap<String, Job>()
    private val canonicalPreemption = CanonicalPreemption()
    private var stagingCleaned = false
    private val reconciliation = ProjectionReconciliation(
        permissionGateway, mountedVolumeGateway, mediaStoreGateway, dao, volumeGates,
    )
    private lateinit var processScope: CoroutineScope
    fun start(scope: CoroutineScope) {
        if (!started.compareAndSet(false, true)) return
        processScope = scope
        invalidationSource.start(::enqueueInvalidation)
        requestRefresh(RefreshTrigger.PROCESS_START)
    }
    fun requestRefresh(trigger: RefreshTrigger) {
        check(started.get()) { "LibraryCoordinator must be started by the application owner" }
        rememberRefresh(trigger)
        pendingAccessCheck.updateAndGet { previous -> previous.merge(trigger) }
        scheduleAccessCheck()
    }
    private fun scheduleAccessCheck() {
        if (!accessCheckRunning.compareAndSet(false, true)) return
        processScope.launch {
            try {
                while (true) {
                    val trigger = pendingAccessCheck.getAndSet(null) ?: break
                    val scope = permissionGateway.currentScope()
                    val reselected = scope.hasSelectedAccess && trigger != RefreshTrigger.RETRY
                    if (dao.gateAccess(scope, reselected)) {
                        mutableState.value = if (scope.bothDenied) LibraryState.Denied(scope)
                        else LibraryState.Bootstrapping
                        activeRefreshJob.get()?.cancel()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SQLiteException) {
                mutableState.value = LibraryState.Unavailable(permissionGateway.currentScope(), null)
            } catch (_: SecurityException) {
                mutableState.value = LibraryState.Unavailable(null, null)
            } finally {
                accessCheckRunning.set(false)
                if (processScope.coroutineContext.job.isActive) {
                    if (pendingAccessCheck.get() != null) scheduleAccessCheck() else schedulePendingWork()
                }
            }
        }
    }

    private fun rememberRefresh(trigger: RefreshTrigger) {
        pendingRefresh.updateAndGet { previous -> previous.merge(trigger) }
    }

    private fun scheduleRefresh() {
        if (
            accessCheckRunning.get() || pendingAccessCheck.get() != null ||
            !workRunning.compareAndSet(false, true)
        ) return
        processScope.launch {
            try {
                val refreshJob = currentCoroutineContext().job
                check(activeRefreshJob.compareAndSet(null, refreshJob))
                try {
                    while (true) {
                        if (accessCheckRunning.get() || pendingAccessCheck.get() != null) break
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
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SQLiteException) {
                publishUnexpectedFailure()
            } catch (_: SecurityException) {
                publishUnexpectedFailure()
            } finally {
                workRunning.set(false)
                schedulePendingWork()
            }
        }
    }

    fun retry() = requestRefresh(RefreshTrigger.RETRY)

    internal suspend fun refreshForTest(trigger: RefreshTrigger = RefreshTrigger.RETRY) {
        refreshWithOneStaleRetry(trigger)
    }

    private suspend fun refreshWithOneStaleRetry(
        trigger: RefreshTrigger,
        priorFailure: Boolean = false,
    ) {
        var failed = priorFailure
        try {
            if (!stagingCleaned) {
                dao.discardAllStaging()
                stagingCleaned = true
            }
            repeat(2) {
                val result = refreshOnce(trigger)
                failed = failed || result.failed
                if (!result.stale) {
                    if (failed) publishUnexpectedFailure() else publishLiveProjection(refreshFailed = false)
                    return
                }
            }
            publishUnexpectedFailure()
        } catch (cancelled: CancellationException) {
            val ready = mutableState.value as? LibraryState.Ready
            if (ready != null) {
                withContext(NonCancellable) {
                    gateUnsafeProjection()
                    publishLiveProjection(failed || ready.refreshFailed)
                }
            }
            throw cancelled
        } finally {
            mutableState.update { (it as? LibraryState.Ready)?.takeIf(LibraryState.Ready::refreshing)?.copy(refreshing = false) ?: it }
        }
    }

    private suspend fun refreshOnce(trigger: RefreshTrigger): RefreshResult {
        val initialScope = permissionGateway.currentScope()
        val initialVolumes = mountedVolumeGateway.currentSpecificVolumes()
        mountedVolumeNames.set(initialVolumes)
        dao.gateMountedVolumes(initialVolumes)
        var published = dao.readPublishedProjection()
        val cachedProjection = published
        if (cachedProjection?.scope == initialScope && !cachedProjection.albumMetadataReady) {
            publish(LibraryState.Ready(initialScope, cachedProjection.itemCount,
                cachedProjection.presentationRevision, refreshing = true, visibility = cachedProjection.visibility()))
            if (dao.rebuildCachedCollectionProjectionIfRequired()) published = dao.readPublishedProjection()
        }

        if (initialScope.bothDenied) {
            updateRegistrations(initialScope, emptySet())
            if (published?.scope == initialScope) {
                mutableState.value = LibraryState.Denied(initialScope)
                return RefreshResult()
            }
            mutableState.value = LibraryState.Bootstrapping
            val epoch = dao.beginScopeReplacement(initialScope)
            if (dao.commitDenied(epoch)) mutableState.value = LibraryState.Denied(initialScope)
            return RefreshResult()
        }

        val selectedRetry = initialScope.hasSelectedAccess && trigger == RefreshTrigger.RETRY
        val backgroundProjection = published?.takeIf {
            it.scope == initialScope && (!initialScope.hasSelectedAccess || selectedRetry) &&
                it.albumMetadataReady
        }
        if (backgroundProjection != null) {
            val fence = mediaStoreGateway.currentFence(initialVolumes)
            if (trigger == RefreshTrigger.PROCESS_START) {
                pendingRefresh.compareAndSet(RefreshTrigger.RESUME, null)
            }
            if (
                mountedVolumeGateway.currentSpecificVolumes() != initialVolumes ||
                permissionGateway.currentScope() != initialScope
            ) return RefreshResult(stale = true)
            if (
                fence is Either.Right &&
                backgroundProjection.compatibleWith(fence.value, initialVolumes, selectedRetry)
            ) {
                updateRegistrations(initialScope, initialVolumes)
                publish(LibraryState.Ready(
                    scope = initialScope,
                    itemCount = backgroundProjection.itemCount,
                    presentationRevision = backgroundProjection.presentationRevision,
                    refreshFailed = (mutableState.value as? LibraryState.Ready)?.refreshFailed == true,
                    refreshing = true,
                    visibility = backgroundProjection.visibility(),
                ))
                return reconcileCanonicalBatch(initialVolumes)
            }
        }
        mutableState.value = LibraryState.Bootstrapping
        val epoch = dao.beginScopeReplacement(initialScope)
        updateRegistrations(initialScope, initialVolumes)
        val outcome = reconciliation.replace(initialScope, initialVolumes, epoch)
        if (outcome == ReconciliationOutcome.FAILED) dao.markUnavailable(epoch, null)
        return RefreshResult(
            stale = outcome != ReconciliationOutcome.COMPLETE && outcome != ReconciliationOutcome.FAILED,
            failed = outcome == ReconciliationOutcome.FAILED,
        )
    }

    private suspend fun publishUnexpectedFailure() {
        gateUnsafeProjection()
        publishLiveProjection(refreshFailed = true)
    }

    private suspend fun gateUnsafeProjection(
        resetRequired: Boolean = false,
        recheckFence: Boolean = true,
    ) {
        val projection = dao.readPublishedProjection() ?: return
        var scope = permissionGateway.currentScope()
        if (resetRequired || projection.scope != scope) {
            mutableState.value = LibraryState.Bootstrapping
            dao.beginScopeReplacement(scope)
            return
        }
        val ready = mutableState.value as? LibraryState.Ready
        val refreshing = ready?.refreshing == true
        val refreshFailed = ready?.refreshFailed == true
        publishLiveProjection(refreshFailed, refreshing)
        if (!recheckFence || dao.readPublishedProjection() == null || scope.bothDenied) return
        val volumes = mountedVolumeNames.get()
        val fence = try {
            mediaStoreGateway.currentFence(volumes).getOrNull()
        } catch (_: SQLiteException) {
            null
        } catch (_: SecurityException) {
            null
        }
        publishLiveProjection(refreshFailed, refreshing)
        if (dao.readPublishedProjection() == null) return
        scope = permissionGateway.currentScope()
        val stillMounted = volumes.intersect(mountedVolumeNames.get())
        val liveFence = fence?.let { SnapshotFence(it.volumes.filterKeys(stillMounted::contains)) }
        if (
            projection.scope != scope || liveFence == null ||
            !projection.compatibleWith(liveFence, stillMounted, allowSelected = true)
        ) {
            mutableState.value = LibraryState.Bootstrapping
            dao.beginScopeReplacement(scope)
        }
    }

    private fun updateRegistrations(scope: MediaAccessScope, volumes: Set<String>) {
        if (started.get()) invalidationSource.updateRegistrations(scope, volumes)
    }

    private fun enqueueInvalidation(invalidation: LibraryInvalidation) {
        when (invalidation) {
            is LibraryInvalidation.Exact -> {
                exactInvalidations.add(invalidation.key)
                scheduleExactDrain(invalidation.key.volumeName)
                canonicalPreemption.preempt()
            }
            is LibraryInvalidation.Collection ->
                canonicalInvalidations.add(invalidation.volumeName)
            LibraryInvalidation.VolumesChanged -> volumesChanged.set(true)
        }
        if (mutableState.value is LibraryState.Ready) {
            val refreshJob = activeRefreshJob.get()
            val refreshTrigger = activeRefreshTrigger.get()
            if (refreshJob != null && refreshTrigger != null) {
                rememberRefresh(refreshTrigger)
                refreshJob.cancel()
            }
        }
        scheduleInvalidationDrain()
    }

    private fun scheduleInvalidationDrain() {
        if (
            !started.get() || accessCheckRunning.get() || pendingAccessCheck.get() != null || volumeJobs.isNotEmpty() ||
            !workRunning.compareAndSet(false, true)
        ) return
        check(drainRunning.compareAndSet(false, true))
        processScope.launch {
            try {
                while (true) {
                    val hadVolumeChange = volumesChanged.getAndSet(false)
                    val canonicalBatch = drainSet(canonicalInvalidations)
                    val deltaBatch = drainSet(deltaInvalidations)
                    if (!hadVolumeChange && canonicalBatch.isEmpty() && deltaBatch.isEmpty()) break
                    if (hadVolumeChange) reconcileMountedVolumes()
                    val batch = canonicalBatch + drainSet(canonicalInvalidations)
                    val deltaOnly = deltaBatch - batch
                    val result = canonicalPreemption.run { reconcileCanonicalBatch(batch + deltaOnly, deltaOnly) }
                    if (result == null) { canonicalInvalidations.addAll(batch); deltaInvalidations.addAll(deltaOnly); break }
                    if (result.stale) {
                        refreshWithOneStaleRetry(RefreshTrigger.RETRY, result.failed)
                    } else if (result.failed) {
                        publishUnexpectedFailure()
                    } else {
                        publishLiveProjection(refreshFailed = false)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SQLiteException) {
                publishUnexpectedFailure()
            } catch (_: SecurityException) {
                publishUnexpectedFailure()
            } finally {
                drainRunning.set(false)
                workRunning.set(false)
                schedulePendingWork()
            }
        }
    }

    private fun schedulePendingWork() {
        if (!started.get() || !processScope.coroutineContext.job.isActive) return
        exactInvalidations.map(MediaKey::volumeName).toSet().forEach(::scheduleExactDrain)
        if (volumesChanged.get() || canonicalInvalidations.isNotEmpty() || deltaInvalidations.isNotEmpty()) {
            scheduleInvalidationDrain()
        } else if (pendingRefresh.get() != null) {
            scheduleRefresh()
        }
    }

    private suspend fun reconcileMountedVolumes() {
        val currentVolumes = mountedVolumeGateway.currentSpecificVolumes()
        val previousVolumes = mountedVolumeNames.getAndSet(currentVolumes)
        (previousVolumes - currentVolumes).forEach { volume ->
            volumeJobs.remove(volume)?.cancel()
        }
        dao.gateMountedVolumes(currentVolumes)
        val projection = dao.readPublishedProjection()
        val scope = permissionGateway.currentScope()
        if (projection != null && projection.scope != scope) {
            requestRefresh(RefreshTrigger.PERMISSION_RESULT)
            return
        }
        val registeredVolumes = projection?.readyVolumeNames(currentVolumes).orEmpty()
        updateRegistrations(scope, registeredVolumes)
        canonicalInvalidations.addAll(currentVolumes)
        publishLiveProjection(refreshFailed = false)
    }

    private fun scheduleExactDrain(volumeName: String) {
        if (!started.get() || !processScope.coroutineContext.job.isActive) return
        val work = volumeJobs.computeIfAbsent(volumeName) {
            processScope.launch(start = CoroutineStart.LAZY) {
                val job = currentCoroutineContext().job
                try {
                    while (true) {
                        val keys = drainExact(volumeName)
                        if (keys.isEmpty()) break
                        keys.sortedWith(compareBy({ it.kind.name }, { it.mediaStoreId }))
                            .forEach { reconcileExact(it) }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: SQLiteException) {
                    publishLiveProjection(refreshFailed = true)
                } catch (_: SecurityException) {
                    publishLiveProjection(refreshFailed = true)
                } finally {
                    volumeJobs.remove(volumeName, job)
                    if (exactInvalidations.any { it.volumeName == volumeName }) {
                        scheduleExactDrain(volumeName)
                    }
                    scheduleInvalidationDrain()
                }
            }
        }
        work.start()
    }

    private suspend fun reconcileExact(key: MediaKey) {
        if (key.volumeName !in mountedVolumeNames.get()) return
        val projection = dao.projectionSnapshot()?.takeIf { it.phase == AccessPhase.READY }
        if (projection == null) { canonicalInvalidations.add(key.volumeName); return }
        val scope = permissionGateway.currentScope()
        if (projection.scope != scope || !scope.allows(key.kind)) return
        val beforeFence = mediaStoreGateway.currentFence(setOf(key.volumeName))
        if (beforeFence is Either.Left) { canonicalInvalidations.add(key.volumeName); return }
        val exact = mediaStoreGateway.queryExact(key)
        if (exact is Either.Left) { canonicalInvalidations.add(key.volumeName); return }
        val currentFence = mediaStoreGateway.currentFence(setOf(key.volumeName))
        if (currentFence is Either.Left) { canonicalInvalidations.add(key.volumeName); return }
        if (currentFence != beforeFence) return retryExact(key)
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
        var fenceMoved = false
        val committed = volumeGates.withVolume(key.volumeName) {
            fenceMoved = mediaStoreGateway.currentFence(setOf(key.volumeName)) != currentFence
            if (
                fenceMoved ||
                key.volumeName !in mountedVolumeGateway.currentSpecificVolumes() ||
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
                    trashItem = row?.takeIf { !it.isPending && it.isTrashed }?.toTrashItem(projection.accessEpoch),
                    fileDated = row?.fileDated == true,
                )
            }
        }
        if (fenceMoved) return retryExact(key)
        exactRetries.remove(key)
        if (committed) publishLiveProjection(refreshFailed = false)
        (if (committed) deltaInvalidations else canonicalInvalidations).add(key.volumeName)
    }

    private fun retryExact(key: MediaKey) {
        if (exactRetries.merge(key, 1, Int::plus)!! <= MAX_EXACT_RETRIES) exactInvalidations.add(key)
        else canonicalInvalidations.add(key.volumeName).also { exactRetries.remove(key) }
    }

    private suspend fun reconcileCanonicalBatch(volumeNames: Set<String>, deltaOnly: Set<String> = emptySet()): RefreshResult {
        if (volumeNames.isEmpty()) return RefreshResult()
        val projection = dao.readPublishedProjection() ?: return RefreshResult(stale = true)
        if (projection.scope != permissionGateway.currentScope() || !projection.albumMetadataReady) {
            return RefreshResult(stale = true)
        }
        val failureObserved = AtomicBoolean(false)
        val outcomes = try {
            supervisorScope {
                val pending = volumeNames.intersect(mountedVolumeNames.get()).sorted().associateWith { volume ->
                    async {
                        reconciliation.canonical(volume, projection, volume !in deltaOnly).also {
                            if (it == ReconciliationOutcome.FAILED) failureObserved.set(true)
                        }
                    }
                }.toMutableMap()
                buildList<ReconciliationOutcome> {
                    while (pending.isNotEmpty()) {
                        val (volume, outcome) = select<Pair<String, ReconciliationOutcome>> {
                            pending.forEach { (volume, work) -> work.onAwait { volume to it } }
                        }
                        pending.remove(volume)
                        add(outcome)
                        if (outcome == ReconciliationOutcome.COMPLETE) {
                            val ready = mutableState.value as? LibraryState.Ready
                            if (ready != null) {
                                publishLiveProjection(
                                    refreshFailed = ready.refreshFailed || failureObserved.get(),
                                    refreshing = ready.refreshing,
                                )
                            }
                        } else {
                            if (outcome == ReconciliationOutcome.UNMOUNTED) {
                                dao.gateMountedVolumes(mountedVolumeNames.get() - volume)
                            }
                            gateUnsafeProjection(
                                resetRequired = outcome == ReconciliationOutcome.RESET_REQUIRED,
                                recheckFence = false,
                            )
                        }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            if (failureObserved.get()) mutableState.update { (it as? LibraryState.Ready)?.copy(refreshFailed = true) ?: it }
            throw cancelled
        }
        if (outcomes.all { it == ReconciliationOutcome.COMPLETE } && volumeNames.containsAll(mountedVolumeNames.get())) dao.markTrashInitialized()
        return RefreshResult(
            stale = outcomes.any { it != ReconciliationOutcome.COMPLETE && it != ReconciliationOutcome.FAILED },
            failed = ReconciliationOutcome.FAILED in outcomes,
        )
    }

    private suspend fun publishLiveProjection(refreshFailed: Boolean, refreshing: Boolean = false) {
        val volumes = mountedVolumeGateway.currentSpecificVolumes()
        mountedVolumeNames.set(volumes)
        dao.gateMountedVolumes(volumes)
        val projection = dao.readPublishedProjection()
        val scope = permissionGateway.currentScope()
        if (projection == null || projection.scope != scope) {
            if (projection != null) {
                val epoch = dao.beginScopeReplacement(scope)
                dao.markUnavailable(epoch, null)
            }
            updateRegistrations(scope, emptySet())
            mutableState.value = LibraryState.Unavailable(scope, null)
            return
        }
        val readyVolumes = projection.readyVolumeNames(mountedVolumeNames.get())
        updateRegistrations(projection.scope, readyVolumes)
        publish(if (scope.bothDenied) {
            LibraryState.Denied(scope)
        } else if (refreshFailed && projection.itemCount == 0) {
            LibraryState.Unavailable(projection.scope, null)
        } else {
            LibraryState.Ready(
                scope = projection.scope,
                itemCount = projection.itemCount,
                presentationRevision = projection.presentationRevision,
                refreshFailed = refreshFailed,
                refreshing = refreshing,
                visibility = projection.visibility(),
            )
        })
    }

    private fun publish(candidate: LibraryState) = mutableState.update { it.keepingNewerRevision(candidate) }

    private fun drainExact(volumeName: String): Set<MediaKey> = buildSet {
        exactInvalidations.forEach { key ->
            if (key.volumeName == volumeName && exactInvalidations.remove(key)) add(key)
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

    internal suspend fun republish() { dao.readPublishedProjection()?.let { projection -> mutableState.update { it.advancedTo(projection) } } }

    private data class RefreshResult(val stale: Boolean = false, val failed: Boolean = false)
}

private const val MAX_EXACT_RETRIES = 3
