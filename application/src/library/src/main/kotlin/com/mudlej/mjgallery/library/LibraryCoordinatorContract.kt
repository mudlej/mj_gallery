package com.mudlej.mjgallery.library

import com.mudlej.mjgallery.domain.media.MediaAccessScope

sealed interface LibraryState {
    data object Bootstrapping : LibraryState
    data class Denied(val scope: MediaAccessScope) : LibraryState
    data class Ready(
        val scope: MediaAccessScope,
        val itemCount: Int,
        val presentationRevision: Long,
        val refreshFailed: Boolean = false,
        val refreshing: Boolean = false,
        val visibility: LibraryVisibility? = null,
    ) : LibraryState {
        init {
            require(itemCount >= 0)
            require(presentationRevision >= 0L)
        }
    }

    data class Unavailable(val scope: MediaAccessScope?, val diagnosticId: String?) : LibraryState
}

data class LibraryVisibility(val accessEpoch: Long, val volumeVersions: Map<String, String>)

enum class RefreshTrigger { PROCESS_START, RESUME, PERMISSION_RESULT, RETRY }

internal fun RefreshTrigger?.merge(incoming: RefreshTrigger): RefreshTrigger =
    if (this != null && priority >= incoming.priority) this else incoming

private val RefreshTrigger.priority: Int
    get() = when (this) {
        RefreshTrigger.PERMISSION_RESULT -> 3
        RefreshTrigger.PROCESS_START -> 2
        RefreshTrigger.RESUME -> 1
        RefreshTrigger.RETRY -> 0
    }

internal fun com.mudlej.mjgallery.library.db.PublishedProjection.visibility() = LibraryVisibility(
    accessEpoch,
    checkpoints.filter { it.isTimelineReady(accessEpoch) }
        .associate { it.volumeName to it.opaqueVersion },
)

internal fun LibraryState.advancedTo(projection: com.mudlej.mjgallery.library.db.PublishedProjection): LibraryState =
    if (this is LibraryState.Ready && scope == projection.scope && visibility == projection.visibility() &&
        presentationRevision < projection.presentationRevision
    ) copy(itemCount = projection.itemCount, presentationRevision = projection.presentationRevision) else this

internal fun LibraryState.keepingNewerRevision(candidate: LibraryState): LibraryState =
    if (this is LibraryState.Ready && candidate is LibraryState.Ready && scope == candidate.scope &&
        visibility == candidate.visibility && presentationRevision > candidate.presentationRevision
    ) copy(refreshFailed = candidate.refreshFailed, refreshing = candidate.refreshing) else candidate

internal fun <T> drainSet(values: MutableSet<T>): Set<T> = buildSet {
    values.forEach { value ->
        if (values.remove(value)) add(value)
    }
}
