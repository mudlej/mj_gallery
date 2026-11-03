package com.mudlej.mjgallery.feature.browse

import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.MediaAccessKind
import com.mudlej.mjgallery.library.TimelineTarget

internal fun LibraryState.sameOpenGeneration(other: LibraryState): Boolean = when {
    this is LibraryState.Ready && other is LibraryState.Ready ->
        scope == other.scope && itemCount == other.itemCount &&
            presentationRevision == other.presentationRevision && visibility == other.visibility
    else -> this == other
}

internal fun TimelineScreenState.Content.matches(library: LibraryState): Boolean = library is LibraryState.Ready &&
    scope == library.scope && presentationRevision == library.presentationRevision &&
    libraryItemCount == library.itemCount && visibility == library.visibility && !contentOutdated

internal fun LibraryState.toScreenState(): TimelineScreenState = when (this) {
    LibraryState.Bootstrapping -> TimelineScreenState.Bootstrapping
    is LibraryState.Denied -> TimelineScreenState.PermissionRequired(scope)
    is LibraryState.Ready -> if (itemCount == 0) emptyTimelineState() else TimelineScreenState.Bootstrapping
    is LibraryState.Unavailable -> TimelineScreenState.Unavailable
}

internal fun TimelineViewportAnchor.toReaderTarget() = TimelineTarget.Media(position.key, position)

internal fun TimelineViewportAnchor.atTimelineStart() = globalOrdinal == 0 && pixelOffset >= 0

internal fun TimelineViewportAnchor.revisionTarget() = if (atTimelineStart()) TimelineTarget.Start else toReaderTarget()

internal fun LibraryState.Ready.emptyTimelineState(): TimelineScreenState =
    if (refreshFailed) TimelineScreenState.Unavailable else TimelineScreenState.Empty(
        if (scope.hasSelectedAccess) TimelineEmptyReason.SELECTED_SET_EMPTY else TimelineEmptyReason.NO_ACCESSIBLE_MEDIA, scope)

internal fun MediaAccessScope.missingKinds(): Set<MediaAccessKind> = buildSet(2) {
    if (imagesDenied) add(MediaAccessKind.IMAGE)
    if (videosDenied) add(MediaAccessKind.VIDEO)
}
