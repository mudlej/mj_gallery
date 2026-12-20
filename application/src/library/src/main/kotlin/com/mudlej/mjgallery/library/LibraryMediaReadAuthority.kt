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
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.domain.media.MediaReadContext

@Singleton
class LibraryMediaReadAuthority internal constructor(
    private val states: StateFlow<LibraryState>,
    private val permissions: MediaPermissionGateway,
    private val provider: MediaStoreGateway,
    private val snapshots: (MediaReadIdentity) -> Flow<PreviewReadSnapshot?>,
    private val storeGeneration: suspend (MediaReadIdentity) -> Long? = { null },
) : MediaReadAuthority {
    @Inject constructor(coordinator: LibraryCoordinator, permissions: MediaPermissionGateway, provider: MediaStoreGateway, database: LibraryDatabase) :
        this(coordinator.state, permissions, provider, {
            if (it.context == MediaReadContext.TRASH) database.trashDao().observePreviewSource(it.key.volumeName, it.key.kind, it.key.mediaStoreId)
            else database.timelineDao().observePreviewSource(it.key.volumeName, it.key.kind, it.key.mediaStoreId)
        }, {
            if (it.context == MediaReadContext.TRASH) null
            else database.timelineDao().storeGeneration(it.key.volumeName, it.key.kind, it.key.mediaStoreId, it.generationModified, it.size)
        })

    private val reads = Semaphore(4)
    private val verified = object : LinkedHashMap<MediaReadIdentity, VerifiedRead>(256, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<MediaReadIdentity, VerifiedRead>?) = size > VERIFIED_READ_LIMIT
    }

    private data class VerifiedRead(val permit: MediaReadPermit, val scope: com.mudlej.mjgallery.domain.media.MediaAccessScope)

    override fun currentPermit(source: MediaReadIdentity): MediaReadPermit? {
        val ready = states.value as? LibraryState.Ready ?: return null
        if (permissions.currentScope() != ready.scope || !ready.scope.allows(source.key.kind)) return null
        val visibility = ready.visibility ?: return null
        val current = MediaReadPermit(visibility.volumeVersions[source.key.volumeName] ?: return null, visibility.accessEpoch)
        val record = synchronized(verified) { verified[source] } ?: return null
        return record.permit.takeIf { it == current && record.scope == ready.scope }
    }

    private fun remember(source: MediaReadIdentity, permit: MediaReadPermit, scope: com.mudlej.mjgallery.domain.media.MediaAccessScope) {
        synchronized(verified) { verified[source] = VerifiedRead(permit, scope) }
    }

    private fun forget(source: MediaReadIdentity) {
        synchronized(verified) { verified.remove(source) }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun observe(source: MediaReadIdentity): Flow<MediaReadPermit?> = flow {
        var previous: Pair<PreviewReadSnapshot, com.mudlej.mjgallery.domain.media.MediaAccessScope>? = null
        var granted = false
        emitAll(combine(
            states.map { (it as? LibraryState.Ready)?.let { ready -> ready.scope to ready.visibility } }.distinctUntilChanged(),
            snapshots(source).distinctUntilChanged(),
        ) { state, row ->
            row?.takeIf { state != null && state.first == permissions.currentScope() && state.first.allows(source.key.kind) &&
                state.second?.accessEpoch == row.accessEpoch && state.second?.volumeVersions?.get(source.key.volumeName) == row.volumeVersion &&
                row.size == source.size && (row.generationModified == source.generationModified || row.storeGeneration == source.generationModified)
            }?.let { (it.copy(generationModified = source.generationModified, storeGeneration = source.generationModified) to
                checkNotNull(state).first) to it.storeGeneration }
        }.distinctUntilChanged().transformLatest { observed ->
            val current = observed?.first
            if (current != null && current == previous && granted) return@transformLatest
            if (current == null || previous != null && previous != current) {
                forget(source)
                granted = false
                emit(null)
            }
            previous = current
            if (current != null) {
                val permit = (currentPermit(source) ?: authorize(source).getOrNull())?.takeIf {
                    it == MediaReadPermit(current.first.volumeVersion, current.first.accessEpoch)
                }
                if (permit != null) remember(source, permit, current.second)
                granted = permit != null
                emit(permit)
            }
        })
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
        authorizeCurrent(source).also { result -> if (result.isLeft()) forget(source) }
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
            if (row.isPending || row.isTrashed != (source.context == MediaReadContext.TRASH)) return MediaReadFailure.UNAVAILABLE.left()
            if (row.size != source.size) return MediaReadFailure.CHANGED.left()
            if (row.generationModified != source.generationModified) {
                val stored = try { storeGeneration(source) } catch (failure: android.database.sqlite.SQLiteException) {
                    if (!failure.isKnownStorageFailure()) throw failure
                    return MediaReadFailure.UNAVAILABLE.left()
                }
                if (row.generationModified != stored) return MediaReadFailure.CHANGED.left()
            }
            val afterRead = provider.currentFence(setOf(source.key.volumeName))
            val fence = afterRead.getOrNull()?.volumes?.get(source.key.volumeName)
                ?: return afterRead.leftOrNull().readFailure().left()
            val current = states.value as? LibraryState.Ready
            if (current?.visibility != visibility || current.scope != ready.scope ||
                permissions.currentScope() != ready.scope || fence.opaqueVersion != version
            ) return MediaReadFailure.CHANGED.left()
            if (fence != before) return@repeat
            return MediaReadPermit(version, visibility.accessEpoch).also { remember(source, it, ready.scope) }.right()
        }
        return MediaReadFailure.CHANGED.left()
    }
}

internal const val VERIFIED_READ_LIMIT = 8_192

private fun MediaStoreFailure?.readFailure() = when (this) {
    is MediaStoreFailure.ProviderUnavailable, is MediaStoreFailure.QueryUnavailable -> MediaReadFailure.TEMPORARY
    else -> MediaReadFailure.UNAVAILABLE
}
