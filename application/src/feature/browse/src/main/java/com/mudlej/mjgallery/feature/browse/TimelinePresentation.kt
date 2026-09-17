package com.mudlej.mjgallery.feature.browse

import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.TimelineGeneration
import com.mudlej.mjgallery.library.TimelineResolvedTarget
import com.mudlej.mjgallery.library.TimelineReaderSnapshot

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
) = TimelineSettledPlacement(
    placementId = placementId,
    position = TimelinePlacementTarget(position, globalOrdinal, snapshot.presentationRevision),
    pixelOffset = navigation?.position?.scrollOffset?.let { -it } ?: pixelOffset ?: 0,
    navigationRequestId = navigation?.requestId,
    header = navigation?.position?.header ?: header,
)
