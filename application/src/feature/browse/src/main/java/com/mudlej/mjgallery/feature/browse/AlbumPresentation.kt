package com.mudlej.mjgallery.feature.browse

import androidx.compose.runtime.Immutable
import androidx.paging.PagingData
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaAccessScope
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
        val nameCollisions: List<AlbumId> = emptyList(),
    ) : AlbumsScreenState
    data object Unavailable : AlbumsScreenState
}

internal data class AlbumsUiPresentation(
    val state: AlbumsScreenState,
    val pages: Flow<PagingData<AlbumCatalogPagingItem>>,
)

internal fun LibraryState.sameExceptRefreshActivity(other: LibraryState): Boolean =
    if (this is LibraryState.Ready && other is LibraryState.Ready) {
        copy(refreshing = other.refreshing) == other
    } else {
        this == other
    }
