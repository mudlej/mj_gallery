package com.mudlej.mjgallery.feature.browse

import androidx.paging.PagingData
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.TimelineQuery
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

internal fun TimelineQuery.sameExceptSort(other: TimelineQuery): Boolean =
    copy(direction = other.direction, field = other.field) == other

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
            it.timeZoneId == identity.query.dayZoneId && it.itemCount == itemCount
    },
    navigationUnavailable = preparationFailed || index != null && index.itemCount != itemCount,
    navigationRequest = navigation,
    acceptedRequestCursor = acceptedRequestCursor,
    libraryItemCount = library.itemCount,
)

internal fun TimelineGeneration.matchesOpening(library: LibraryState.Ready, query: TimelineQuery,
    membership: MediaCollectionMembership, navigation: TimelineNavigationRequest?): Boolean =
    this.query == query && presentationRevision == library.presentationRevision &&
        (if (membership == MediaCollectionMembership.Timeline) itemCount == library.itemCount else itemCount <= library.itemCount) &&
        (navigation == null || resolvedTarget?.let {
            it.globalOrdinal == navigation.position.globalOrdinal &&
                query.sectionDay(it.position) == navigation.position.epochDay
        } == true)

internal fun TimelineDayIndex.matchesOpening(library: LibraryState.Ready, query: TimelineQuery,
    membership: MediaCollectionMembership): Boolean = presentationRevision == library.presentationRevision &&
    timeZoneId == query.dayZoneId &&
    (if (membership == MediaCollectionMembership.Timeline) itemCount == library.itemCount else itemCount <= library.itemCount)

internal fun TimelineScreenState.Content.withNavigationIndex(index: TimelineDayIndex?): TimelineScreenState.Content {
    val matching = index?.takeIf { it.presentationRevision == presentationRevision &&
        it.timeZoneId == generationIdentity.query.dayZoneId && it.itemCount == itemCount }
    return copy(navigationIndex = matching, navigationUnavailable = matching == null)
}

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
