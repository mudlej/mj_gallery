package com.mudlej.mjgallery.feature.browse

import androidx.compose.runtime.Immutable
import androidx.paging.PagingData
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.AlbumCatalogItem
import com.mudlej.mjgallery.library.AlbumCatalogPosition
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.LibraryVisibility
import kotlinx.coroutines.flow.Flow

@Immutable
data class AlbumCatalogIdentity(val generationId: Long, val presentationRevision: Long)

@Immutable
data class AlbumCatalogPagingItem(
    val identity: AlbumCatalogIdentity,
    val item: AlbumCatalogItem,
)

@Immutable
data class AlbumLandingAnchor(
    val album: AlbumId,
    val globalOrdinal: Int,
    val pixelOffset: Int,
    val identity: AlbumCatalogIdentity,
    val catalogPosition: AlbumCatalogPosition? = null,
)

sealed interface AlbumsScreenState {
    data object Bootstrapping : AlbumsScreenState
    data object Opening : AlbumsScreenState
    data class PermissionRequired(val scope: MediaAccessScope) : AlbumsScreenState
    data class Empty(val scope: MediaAccessScope) : AlbumsScreenState
    data class Content(
        val scope: MediaAccessScope,
        val itemCount: Int,
        val identity: AlbumCatalogIdentity,
        val resolvedAnchor: AlbumLandingAnchor,
        val refreshFailed: Boolean,
        val refreshing: Boolean = false,
        val initialItems: List<AlbumCatalogPagingItem> = emptyList(),
        val visibility: LibraryVisibility? = null,
        val catalogOutdated: Boolean = false,
    ) : AlbumsScreenState
    data object Unavailable : AlbumsScreenState
}

internal data class AlbumsUiPresentation(
    val state: AlbumsScreenState,
    val pages: Flow<PagingData<AlbumCatalogPagingItem>>,
)

@Immutable
data class AlbumContentIdentity(
    val generationId: Long,
    val presentationRevision: Long,
    val album: AlbumId,
    val timeZoneId: String,
)

@Immutable
data class AlbumMediaPagingItem(
    val identity: AlbumContentIdentity,
    val item: TimelinePageItem,
)

@Immutable
data class AlbumMediaAnchor(
    val position: TimelinePosition,
    val globalOrdinal: Int,
    val pixelOffset: Int,
    val identity: AlbumContentIdentity,
)

enum class AlbumDetailPlacement {
    START_GROUP_HEADER,
    RESTORED_MEDIA,
}

sealed interface AlbumDetailScreenState {
    data object Bootstrapping : AlbumDetailScreenState
    data class PermissionRequired(val scope: MediaAccessScope) : AlbumDetailScreenState
    data class Empty(val album: AlbumId, val scope: MediaAccessScope) : AlbumDetailScreenState
    data class Content(
        val album: AlbumId,
        val scope: MediaAccessScope,
        val itemCount: Int,
        val identity: AlbumContentIdentity,
        val resolvedAnchor: AlbumMediaAnchor,
        val placement: AlbumDetailPlacement,
        val refreshFailed: Boolean,
        val refreshing: Boolean = false,
        val visibility: LibraryVisibility? = null,
        val outdated: Boolean = false,
        val initialItems: List<AlbumMediaPagingItem> = emptyList(),
        val previousViewport: AlbumMediaAnchor? = null,
    ) : AlbumDetailScreenState
    data class Unavailable(val album: AlbumId?) : AlbumDetailScreenState
}

internal data class AlbumDetailUiPresentation(
    val state: AlbumDetailScreenState,
    val pages: Flow<PagingData<AlbumMediaPagingItem>>,
)

internal fun LibraryState.sameExceptRefreshActivity(other: LibraryState): Boolean =
    if (this is LibraryState.Ready && other is LibraryState.Ready) {
        copy(refreshing = other.refreshing) == other
    } else {
        this == other
    }
