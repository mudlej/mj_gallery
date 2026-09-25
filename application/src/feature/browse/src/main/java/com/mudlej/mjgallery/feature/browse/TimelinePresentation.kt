package com.mudlej.mjgallery.feature.browse

import androidx.paging.PagingData
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.MediaAccessKind
import com.mudlej.mjgallery.library.TimelineGeneration
import com.mudlej.mjgallery.library.TimelineResolvedTarget
import com.mudlej.mjgallery.library.TimelineReaderSnapshot
import kotlinx.coroutines.flow.flowOf

internal val EMPTY_TIMELINE_PRESENTATION = TimelineUiPresentation(
    TimelineScreenState.Bootstrapping,
    flowOf(PagingData.empty()),
    0,
)

internal fun TimelineUiPresentation.matchesAnchor(
    anchor: TimelineViewportAnchor,
    library: LibraryState,
): Boolean = (state as? TimelineScreenState.Content)?.let {
    it.generationIdentity == anchor.generationIdentity &&
        it.presentationRevision == anchor.presentationRevision && it.matches(library)
} == true

internal fun TimelineScreenState.requiredAccessKinds(): Set<MediaAccessKind> = when (this) {
    is TimelineScreenState.PermissionRequired -> scope.missingKinds()
    is TimelineScreenState.Content -> scope.missingKinds()
    is TimelineScreenState.Empty -> scope.missingKinds()
    else -> setOf(MediaAccessKind.IMAGE, MediaAccessKind.VIDEO)
}

internal fun TimelineReaderSnapshot.forContent(content: TimelineScreenState.Content) = takeIf {
    query == content.generationIdentity.query &&
        presentationRevision == content.presentationRevision && itemCount == content.itemCount
}

internal fun TimelineGeneration.timelineContent(
    library: LibraryState.Ready,
    identity: TimelineGenerationIdentity,
    placement: TimelineSettledPlacement?,
    latestLibrary: LibraryState.Ready?,
    index: TimelineDayIndex?,
    preparationFailed: Boolean,
    navigation: TimelineNavigationRequest?,
    acceptedRequestCursor: Long,
) = TimelineScreenState.Content(
    scope = library.scope,
    itemCount = itemCount,
    presentationRevision = presentationRevision,
    generationIdentity = identity,
    settledPlacement = placement,
    refreshFailed = latestLibrary?.refreshFailed == true,
    refreshing = latestLibrary?.refreshing == true,
    initialItems = initialItems.map { TimelinePagingItem(identity, it) },
    visibility = library.visibility,
    navigationIndex = index?.takeIf {
        it.presentationRevision == presentationRevision &&
            it.timeZoneId == identity.query.timeZoneId && it.itemCount == itemCount
    },
    navigationUnavailable = preparationFailed,
    navigationRequest = navigation,
    acceptedRequestCursor = acceptedRequestCursor,
)

internal fun TimelineResolvedTarget.timelinePlacement(
    placementId: Long,
    navigation: TimelineNavigationRequest?,
    pixelOffset: Int?,
    header: Boolean,
    viewerReturn: Boolean = false,
    previousViewport: TimelineViewportAnchor? = null,
) = TimelineSettledPlacement(
    placementId = placementId,
    position = TimelinePlacementTarget(position, globalOrdinal, snapshot.presentationRevision),
    pixelOffset = navigation?.position?.scrollOffset?.let { -it } ?: pixelOffset ?: 0,
    navigationRequestId = navigation?.requestId,
    header = navigation?.position?.header ?: header,
    viewerReturn = viewerReturn,
    previousViewport = previousViewport.takeIf { viewerReturn },
)
