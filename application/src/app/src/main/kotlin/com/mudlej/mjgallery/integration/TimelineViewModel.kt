package com.mudlej.mjgallery.integration

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.feature.browse.TimelineEmptyReason
import com.mudlej.mjgallery.feature.browse.TimelineScreenState
import com.mudlej.mjgallery.library.LibraryCoordinator
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.MediaAccessKind
import com.mudlej.mjgallery.library.RefreshTrigger
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

@HiltViewModel
class TimelineViewModel @Inject constructor(
    private val coordinator: LibraryCoordinator,
) : ViewModel() {
    val state: StateFlow<TimelineScreenState> = coordinator.state
        .map(LibraryState::toScreenState)
        .stateIn(viewModelScope, SharingStarted.Eagerly, TimelineScreenState.Bootstrapping)

    val timeline: Flow<PagingData<MediaTile>> = coordinator.timeline.cachedIn(viewModelScope)

    fun requestAccessKinds(): Set<MediaAccessKind> = when (val current = state.value) {
        is TimelineScreenState.PermissionRequired -> current.scope.missingKinds()
        is TimelineScreenState.Content -> current.scope.missingKinds()
        is TimelineScreenState.Empty -> current.scope.missingKinds()
        TimelineScreenState.Bootstrapping, TimelineScreenState.Unavailable ->
            setOf(MediaAccessKind.IMAGE, MediaAccessKind.VIDEO)
    }

    fun changeAccessKinds(): Set<MediaAccessKind> =
        setOf(MediaAccessKind.IMAGE, MediaAccessKind.VIDEO)

    fun permissionResult() = coordinator.requestRefresh(RefreshTrigger.PERMISSION_RESULT)
    fun resumed() = coordinator.requestRefresh(RefreshTrigger.RESUME)
    fun retry() = coordinator.retry()
}

internal fun LibraryState.toScreenState(): TimelineScreenState = when (this) {
    LibraryState.Bootstrapping -> TimelineScreenState.Bootstrapping
    is LibraryState.Denied -> TimelineScreenState.PermissionRequired(scope)
    is LibraryState.Ready -> when {
        refreshFailed && timelineIndex.itemCount == 0 -> TimelineScreenState.Unavailable
        timelineIndex.itemCount == 0 -> TimelineScreenState.Empty(
            reason = if (scope.hasSelectedAccess) {
                TimelineEmptyReason.SELECTED_SET_EMPTY
            } else {
                TimelineEmptyReason.NO_ACCESSIBLE_MEDIA
            },
            scope = scope,
        )
        else -> TimelineScreenState.Content(
            scope = scope,
            timelineIndex = timelineIndex,
            refreshFailed = refreshFailed,
        )
    }
    is LibraryState.Unavailable -> TimelineScreenState.Unavailable
}

private fun MediaAccessScope.missingKinds(): Set<MediaAccessKind> = buildSet(2) {
    if (imagesDenied) add(MediaAccessKind.IMAGE)
    if (videosDenied) add(MediaAccessKind.VIDEO)
}
