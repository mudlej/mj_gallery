package com.mudlej.mjgallery.library

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaReadAuthority
import com.mudlej.mjgallery.domain.media.MediaReadFailure
import com.mudlej.mjgallery.domain.media.MediaReadIdentity
import com.mudlej.mjgallery.domain.media.MediaReadPermit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import com.mudlej.mjgallery.library.db.PreviewReadSnapshot
import com.mudlej.mjgallery.library.db.TimelineDao

@Singleton
class LibraryMediaReadAuthority internal constructor(
    private val states: StateFlow<LibraryState>,
    private val permissions: MediaPermissionGateway,
    private val provider: MediaStoreGateway,
    private val snapshots: (MediaReadIdentity) -> Flow<PreviewReadSnapshot?>,
) : MediaReadAuthority {
    @Inject constructor(coordinator: LibraryCoordinator, permissions: MediaPermissionGateway, provider: MediaStoreGateway, dao: TimelineDao) :
        this(coordinator.state, permissions, provider, { dao.observePreviewSource(it.key.volumeName, it.key.kind, it.key.mediaStoreId) })

    private val reads = Semaphore(4)
    private val observed = java.util.concurrent.ConcurrentHashMap<Any, ObservedRead>()

    private data class ObservedRead(val source: MediaReadIdentity, val permit: MediaReadPermit,
        val scope: com.mudlej.mjgallery.domain.media.MediaAccessScope)

    override fun currentPermit(source: MediaReadIdentity): MediaReadPermit? {
        val ready = states.value as? LibraryState.Ready ?: return null
        if (permissions.currentScope() != ready.scope || !ready.scope.allows(source.key.kind)) return null
        val visibility = ready.visibility ?: return null
        return observed.values.firstOrNull { it.source == source && it.scope == ready.scope &&
            it.permit.accessEpoch == visibility.accessEpoch &&
            it.permit.volumeVersion == visibility.volumeVersions[source.key.volumeName] }?.permit
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun observe(source: MediaReadIdentity): Flow<MediaReadPermit?> = flow {
        val owner = Any()
        var previous: Pair<PreviewReadSnapshot, com.mudlej.mjgallery.domain.media.MediaAccessScope>? = null
        try { emitAll(combine(
            states.map { (it as? LibraryState.Ready)?.let { ready -> ready.scope to ready.visibility } }.distinctUntilChanged(),
            snapshots(source).distinctUntilChanged(),
        ) { state, row ->
            row?.takeIf { state != null && state.first == permissions.currentScope() && state.first.allows(source.key.kind) &&
                state.second?.accessEpoch == row.accessEpoch && state.second?.volumeVersions?.get(source.key.volumeName) == row.volumeVersion &&
                row.generationModified == source.generationModified && row.size == source.size }?.let { it to checkNotNull(state).first }
        }.distinctUntilChanged().transformLatest { current ->
            if (current == null || previous != null && previous != current) {
                observed.entries.removeIf { it.value.source == source }
                emit(null)
            }
            previous = current
            if (current != null) {
                val permit = (currentPermit(source) ?: authorize(source).getOrNull())?.takeIf {
                    it == MediaReadPermit(current.first.volumeVersion, current.first.accessEpoch)
                }
                if (permit != null) observed[owner] = ObservedRead(source, permit, current.second)
                else observed.remove(owner)
                emit(permit)
            }
        }) } finally { observed.remove(owner) }
    }.catch { failure ->
        if (failure is android.database.sqlite.SQLiteException && failure.toTimelineReaderFailure() != null) emit(null)
        else throw failure
    }

    override fun volumeVersion(volumeName: String): String? {
        val ready = states.value as? LibraryState.Ready ?: return null
        if (permissions.currentScope() != ready.scope) return null
        return ready.visibility?.volumeVersions?.get(volumeName)
    }

    override suspend fun authorize(source: MediaReadIdentity): Either<MediaReadFailure, MediaReadPermit> = reads.withPermit {
        authorizeCurrent(source).also { result ->
            if (result.isLeft()) observed.entries.removeIf { it.value.source == source }
        }
    }

    private suspend fun authorizeCurrent(source: MediaReadIdentity): Either<MediaReadFailure, MediaReadPermit> {
        repeat(2) {
            val ready = states.value as? LibraryState.Ready ?: return MediaReadFailure.UNAVAILABLE.left()
            val visibility = ready.visibility ?: return MediaReadFailure.UNAVAILABLE.left()
            val version = visibility.volumeVersions[source.key.volumeName] ?: return MediaReadFailure.UNAVAILABLE.left()
            if (permissions.currentScope() != ready.scope || !ready.scope.allows(source.key.kind)) {
                return MediaReadFailure.UNAVAILABLE.left()
            }
            val beforeRead = provider.currentFence(setOf(source.key.volumeName))
            val before = beforeRead.getOrNull()?.volumes?.get(source.key.volumeName)
                ?: return beforeRead.leftOrNull().readFailure().left()
            val exact = provider.queryExact(source.key)
            val row = exact.getOrNull() ?: return exact.leftOrNull().readFailure().left()
            if (row.isPending || row.isTrashed) return MediaReadFailure.UNAVAILABLE.left()
            if (row.generationModified != source.generationModified || row.size != source.size) {
                return MediaReadFailure.CHANGED.left()
            }
            val afterRead = provider.currentFence(setOf(source.key.volumeName))
            val fence = afterRead.getOrNull()?.volumes?.get(source.key.volumeName)
                ?: return afterRead.leftOrNull().readFailure().left()
            val current = states.value as? LibraryState.Ready
            if (current?.visibility != visibility || current.scope != ready.scope ||
                permissions.currentScope() != ready.scope || fence.opaqueVersion != version
            ) return MediaReadFailure.CHANGED.left()
            if (fence != before) return@repeat
            return MediaReadPermit(version, visibility.accessEpoch).right()
        }
        return MediaReadFailure.CHANGED.left()
    }
}

private fun MediaStoreFailure?.readFailure() = when (this) {
    is MediaStoreFailure.ProviderUnavailable, is MediaStoreFailure.QueryUnavailable -> MediaReadFailure.TEMPORARY
    else -> MediaReadFailure.UNAVAILABLE
}
