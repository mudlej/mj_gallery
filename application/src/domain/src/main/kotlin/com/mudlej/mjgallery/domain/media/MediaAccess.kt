package com.mudlej.mjgallery.domain.media

enum class MediaGrant { DENIED, SELECTED, FULL }

data class MediaAccessScope(
    val images: MediaGrant,
    val videos: MediaGrant,
) {
    val bothDenied: Boolean get() = images == MediaGrant.DENIED && videos == MediaGrant.DENIED
    val isPartial: Boolean get() = images != MediaGrant.FULL || videos != MediaGrant.FULL
    val imagesDenied: Boolean get() = images == MediaGrant.DENIED
    val videosDenied: Boolean get() = videos == MediaGrant.DENIED
    val hasSelectedAccess: Boolean get() = images == MediaGrant.SELECTED || videos == MediaGrant.SELECTED
}
