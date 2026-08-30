package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteException
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.map
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelineDay
import com.mudlej.mjgallery.domain.media.TimelineIndex
import com.mudlej.mjgallery.library.db.LibraryDao
import com.mudlej.mjgallery.library.db.MediaTileRow
import com.mudlej.mjgallery.library.db.MediaItemEntity
import com.mudlej.mjgallery.library.db.ReconcileStagingEntity
import com.mudlej.mjgallery.library.db.ReconcileState
import com.mudlej.mjgallery.library.db.VolumeCheckpointEntity
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed interface LibraryState {
    data object Bootstrapping : LibraryState
    data class Denied(val scope: MediaAccessScope) : LibraryState
    data class Ready(
        val scope: MediaAccessScope,
        val timelineIndex: TimelineIndex,
        val refreshFailed: Boolean = false,
    ) : LibraryState

    data class Unavailable(val scope: MediaAccessScope?, val diagnosticId: String?) : LibraryState
}

enum class RefreshTrigger { PROCESS_START, RESUME, PERMISSION_RESULT, RETRY }

@Singleton
class LibraryCoordinator @Inject constructor(
    private val permissionGateway: MediaPermissionGateway,
    private val mountedVolumeGateway: MountedVolumeGateway,
    private val mediaStoreGateway: MediaStoreGateway,
    private val invalidationSource: LibraryInvalidationSource,
    private val dao: LibraryDao,
) {
    private val mutableState = MutableStateFlow<LibraryState>(LibraryState.Bootstrapping)
    val state: StateFlow<LibraryState> = mutableState.asStateFlow()

    val timeline: Flow<PagingData<MediaTile>> = Pager(
        config = PagingConfig(
            pageSize = TIMELINE_PAGE_SIZE,
            initialLoadSize = TIMELINE_PAGE_SIZE,
            enablePlaceholders = true,
        ),
        pagingSourceFactory = dao::timelinePagingSource,
    ).flow.map { pagingData -> pagingData.map(MediaTileRow::toMediaTile) }

    private val refreshMutex = Mutex()
    private val pendingRefresh = AtomicReference<RefreshTrigger?>(null)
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
                    while (true) {
                        val activeTrigger = pendingRefresh.getAndSet(null) ?: break
                        refreshWithOneStaleRetry(activeTrigger)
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
            volumes = backgroundProjection
                ?.checkpoints
                ?.asSequence()
                ?.filter { it.mounted && it.reconcileState == ReconcileState.READY }
                ?.map(VolumeCheckpointEntity::volumeName)
                ?.filter { it in initialVolumes }
                ?.toSet()
                .orEmpty(),
        )
        val replacingScope = backgroundProjection == null
        val epoch = if (backgroundProjection != null) {
            mutableState.value = LibraryState.Ready(
                scope = initialScope,
                timelineIndex = readTimelineIndex(),
            )
            backgroundProjection.accessEpoch
        } else {
            mutableState.value = LibraryState.Bootstrapping
            dao.beginScopeReplacement(initialScope)
        }

        val runId = UUID.randomUUID().toString()
        val sink = RoomSnapshotRunSink(dao, runId, epoch)
        try {
            val candidate = mediaStoreGateway.stageFullReplacement(initialVolumes, initialScope, sink)
            if (candidate is Either.Left) {
                if (candidate.value is MediaStoreFailure.StaleSnapshot) {
                    dao.discardRun(runId)
                    return RefreshOutcome.STALE
                }
                refreshFailed(runId, epoch, initialScope, replacingScope)
                return RefreshOutcome.COMPLETE
            }
            val candidateFence = (candidate as Either.Right).value
            val currentScope = permissionGateway.currentScope()
            val currentVolumes = mountedVolumeGateway.currentSpecificVolumes()
            if (currentScope != initialScope || currentVolumes != initialVolumes) {
                dao.discardRun(runId)
                return RefreshOutcome.STALE
            }
            val currentFence = mediaStoreGateway.currentFence(currentVolumes)
            if (currentFence is Either.Left) {
                refreshFailed(runId, epoch, currentScope, replacingScope)
                return RefreshOutcome.COMPLETE
            }
            if ((currentFence as Either.Right).value != candidateFence) {
                dao.discardRun(runId)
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
                dao.publishSnapshot(runId, epoch, volumes)
            } else {
                dao.publishBackgroundSnapshot(runId, epoch, initialScope, volumes)
            }
            if (!committed) {
                dao.discardRun(runId)
                return RefreshOutcome.STALE
            }
            mountedVolumeNames.set(currentVolumes)
            updateRegistrations(currentScope, currentVolumes)
            mutableState.value = LibraryState.Ready(currentScope, readTimelineIndex())
            return RefreshOutcome.COMPLETE
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { dao.discardRun(runId) }
            throw cancelled
        } catch (_: RoomStagingException) {
            refreshFailed(runId, epoch, initialScope, replacingScope)
            return RefreshOutcome.COMPLETE
        } catch (_: SQLiteException) {
            refreshFailed(runId, epoch, initialScope, replacingScope)
            return RefreshOutcome.COMPLETE
        } catch (_: SecurityException) {
            refreshFailed(runId, epoch, initialScope, replacingScope)
            return RefreshOutcome.COMPLETE
        }
    }

    private suspend fun refreshFailed(
        runId: String,
        epoch: Long,
        scope: MediaAccessScope,
        replacingScope: Boolean,
    ) {
        dao.discardRun(runId)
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
                timelineIndex = readTimelineIndex(),
                refreshFailed = true,
            )
        } else {
            LibraryState.Unavailable(permissionGateway.currentScope(), null)
        }

    }
    private suspend fun readTimelineIndex(): TimelineIndex {
        var startIndex = 0
        val days = dao.timelineDayRows().map { row ->
            TimelineDay(
                startIndex = startIndex,
                itemCount = row.itemCount,
                timelineInstant = row.timelineInstant,
            ).also { day -> startIndex += day.itemCount }
        }
        return TimelineIndex(itemCount = startIndex, days = days)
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
        val registeredVolumes = projection
            ?.checkpoints
            ?.asSequence()
            ?.filter {
                it.mounted &&
                    it.reconcileState == ReconcileState.READY &&
                    it.volumeName in currentVolumes
            }
            ?.map(VolumeCheckpointEntity::volumeName)
            ?.toSet()
            .orEmpty()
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

        val runId = UUID.randomUUID().toString()
        val sink = CanonicalSnapshotRunSink(dao, runId, projection.accessEpoch)
        try {
            val candidate = mediaStoreGateway.stageCanonicalDelta(
                volumeName = volumeName,
                scope = scope,
                opaqueVersion = checkpoint.opaqueVersion,
                durableGeneration = checkpoint.durableGeneration,
                runSink = sink,
            )
            if (candidate is Either.Left) {
                dao.discardRun(runId)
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
                        runId = runId,
                        expectedEpoch = projection.accessEpoch,
                        expectedScope = scope,
                        remounting = remounting,
                        volumeFence = nextCheckpoint,
                        activeIds = sink.activeIds(),
                    )
                }
            }
            if (!committed) dao.discardRun(runId)
            publishLiveProjection(refreshFailed = !committed)
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { dao.discardRun(runId) }
            throw cancelled
        }
    }

    private suspend fun reconcileFullVolume(
        volumeName: String,
        accessEpoch: Long,
        scope: MediaAccessScope,
    ) {
        if (volumeName !in mountedVolumeNames.get()) return
        val runId = UUID.randomUUID().toString()
        val sink = RoomSnapshotRunSink(dao, runId, accessEpoch)
        try {
            val candidate = mediaStoreGateway.stageFullReplacement(
                volumeNames = setOf(volumeName),
                scope = scope,
                runSink = sink,
            )
            if (candidate is Either.Left) {
                dao.discardRun(runId)
                publishLiveProjection(refreshFailed = true)
                return
            }
            val candidateFence = (candidate as Either.Right).value
            val currentFence = mediaStoreGateway.currentFence(setOf(volumeName))
            if (
                currentFence is Either.Left ||
                (currentFence as Either.Right).value != candidateFence
            ) {
                dao.discardRun(runId)
                publishLiveProjection(refreshFailed = true)
                return
            }
            val fence = candidateFence.volumes[volumeName]
            if (fence == null) {
                dao.discardRun(runId)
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
                        runId = runId,
                        expectedEpoch = accessEpoch,
                        expectedScope = scope,
                        volumeFence = checkpoint,
                    )
                }
            }
            if (!committed) dao.discardRun(runId)
            publishLiveProjection(refreshFailed = !committed)
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { dao.discardRun(runId) }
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
        val readyVolumes = projection.checkpoints
            .asSequence()
            .filter {
                it.mounted &&
                    it.reconcileState == ReconcileState.READY &&
                    it.volumeName in mountedVolumeNames.get()
            }
            .map(VolumeCheckpointEntity::volumeName)
            .toSet()
        updateRegistrations(projection.scope, readyVolumes)
        mutableState.value = if (refreshFailed && projection.itemCount == 0) {
            LibraryState.Unavailable(projection.scope, null)
        } else {
            LibraryState.Ready(
                scope = projection.scope,
                timelineIndex = readTimelineIndex(),
                refreshFailed = refreshFailed,
            )
        }
    }

    private fun <T> drainSet(values: MutableSet<T>): Set<T> = buildSet {
        values.forEach { value ->
            if (values.remove(value)) add(value)
        }
    }

    private enum class RefreshOutcome { COMPLETE, STALE }

    private class RoomSnapshotRunSink(
        private val dao: LibraryDao,
        private val runId: String,
        private val accessEpoch: Long,
    ) : SnapshotRunSink {
        override suspend fun stage(rows: List<StagedMedia>) {
            if (rows.isEmpty()) return
            roomWrite {
                dao.insertStaging(rows.map { row -> row.toStaging(runId, accessEpoch) })
            }
        }

        override suspend fun markAccessible(
            volumeName: String,
            kind: com.mudlej.mjgallery.domain.media.MediaKind,
            mediaStoreIds: List<Long>,
        ) {
            if (mediaStoreIds.isNotEmpty()) {
                roomWrite { dao.markAccessible(runId, volumeName, kind, mediaStoreIds) }
            }
        }

        override suspend fun discardInaccessible(
            volumeName: String,
            kind: com.mudlej.mjgallery.domain.media.MediaKind,
        ) {
            roomWrite { dao.discardInaccessible(runId, volumeName, kind) }
        }

        private suspend fun roomWrite(write: suspend () -> Unit) {
            try {
                write()
            } catch (failure: SQLiteException) {
                throw RoomStagingException(failure)
            }
        }
    }

    private class CanonicalSnapshotRunSink(
        private val dao: LibraryDao,
        private val runId: String,
        private val accessEpoch: Long,
    ) : SnapshotRunSink {
        private val accessibleIds = LinkedHashMap<MediaKind, MutableSet<Long>>()

        override suspend fun stage(rows: List<StagedMedia>) {
            if (rows.isEmpty()) return
            roomWrite {
                dao.insertStaging(rows.map { row -> row.toStaging(runId, accessEpoch) })
            }
        }

        override suspend fun markAccessible(
            volumeName: String,
            kind: MediaKind,
            mediaStoreIds: List<Long>,
        ) {
            accessibleIds.getOrPut(kind, ::LinkedHashSet).addAll(mediaStoreIds)
        }

        override suspend fun discardInaccessible(volumeName: String, kind: MediaKind) {
            accessibleIds.getOrPut(kind, ::LinkedHashSet)
        }

        fun activeIds(): Map<MediaKind, Set<Long>> =
            accessibleIds.mapValues { (_, ids) -> ids.toSet() }

        private suspend fun roomWrite(write: suspend () -> Unit) {
            try {
                write()
            } catch (failure: SQLiteException) {
                throw RoomStagingException(failure)
            }
        }
    }

    private companion object { const val TIMELINE_PAGE_SIZE = 60 }
}

private class RoomStagingException(cause: SQLiteException) : RuntimeException(cause)

private class VolumeGateRegistry {
    private val gates = ConcurrentHashMap<String, Mutex>()

    suspend fun <T> withVolume(volumeName: String, block: suspend () -> T): T =
        gates.computeIfAbsent(volumeName) { Mutex() }.withLock { block() }
}

private fun MediaAccessScope.allows(kind: MediaKind): Boolean = when (kind) {
    MediaKind.IMAGE -> !imagesDenied
    MediaKind.VIDEO -> !videosDenied
}

private fun StagedMedia.toStaging(runId: String, epoch: Long) = ReconcileStagingEntity(
    runId = runId,
    volumeName = volumeName,
    kind = kind,
    mediaStoreId = mediaStoreId,
    displayName = displayName,
    mimeType = mimeType,
    width = width,
    height = height,
    durationMillis = durationMillis,
    timelineInstant = timelineInstant,
    dateAdded = dateAdded,
    generationModified = generationModified,
    size = size,
    isPending = isPending,
    isTrashed = isTrashed,
    candidateAccessEpoch = epoch,
)

private fun StagedMedia.toMediaItem(epoch: Long) = MediaItemEntity(
    volumeName = volumeName,
    kind = kind,
    mediaStoreId = mediaStoreId,
    displayName = displayName,
    mimeType = mimeType,
    width = width,
    height = height,
    durationMillis = durationMillis,
    timelineInstant = timelineInstant,
    dateAdded = dateAdded,
    generationModified = generationModified,
    size = size,
    accessEpoch = epoch,
)

private fun MediaTileRow.toMediaTile(): MediaTile {
    val key = MediaKey.create(volumeName, kind, mediaStoreId).getOrNull()
        ?: error("Invalid MediaKey persisted in the library projection")
    return MediaTile(
        key = key,
        displayName = displayName,
        mimeType = mimeType,
        width = width,
        height = height,
        durationMillis = durationMillis,
        timelineInstant = timelineInstant,
        dateAdded = dateAdded,
        generationModified = generationModified,
        size = size,
    )
}
