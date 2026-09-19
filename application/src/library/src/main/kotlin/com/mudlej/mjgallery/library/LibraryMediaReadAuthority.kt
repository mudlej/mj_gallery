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

@Singleton
class LibraryMediaReadAuthority internal constructor(
    private val states: StateFlow<LibraryState>,
    private val permissions: MediaPermissionGateway,
    private val provider: MediaStoreGateway,
) : MediaReadAuthority {
    @Inject constructor(coordinator: LibraryCoordinator, permissions: MediaPermissionGateway, provider: MediaStoreGateway) :
        this(coordinator.state, permissions, provider)

    override fun volumeVersion(volumeName: String): String? {
        val ready = states.value as? LibraryState.Ready ?: return null
        if (permissions.currentScope() != ready.scope) return null
        return ready.visibility?.volumeVersions?.get(volumeName)
    }

    override suspend fun authorize(source: MediaReadIdentity): Either<MediaReadFailure, MediaReadPermit> {
        val ready = states.value as? LibraryState.Ready ?: return MediaReadFailure.UNAVAILABLE.left()
        val visibility = ready.visibility ?: return MediaReadFailure.UNAVAILABLE.left()
        val version = visibility.volumeVersions[source.key.volumeName] ?: return MediaReadFailure.UNAVAILABLE.left()
        if (permissions.currentScope() != ready.scope || !ready.scope.allows(source.key.kind)) {
            return MediaReadFailure.UNAVAILABLE.left()
        }
        val row = provider.queryExact(source.key).getOrNull() ?: return MediaReadFailure.UNAVAILABLE.left()
        if (row.isPending || row.isTrashed) return MediaReadFailure.UNAVAILABLE.left()
        if (row.generationModified != source.generationModified || row.size != source.size) {
            return MediaReadFailure.CHANGED.left()
        }
        val fence = provider.currentFence(setOf(source.key.volumeName)).getOrNull()
            ?.volumes?.get(source.key.volumeName) ?: return MediaReadFailure.UNAVAILABLE.left()
        val current = states.value as? LibraryState.Ready
        if (current?.visibility != visibility || current.scope != ready.scope ||
            permissions.currentScope() != ready.scope || fence.opaqueVersion != version
        ) return MediaReadFailure.CHANGED.left()
        return MediaReadPermit(version, visibility.accessEpoch).right()
    }
}
