package com.mudlej.mjgallery.domain.media

data class MediaCollection(
    val surface: MediaCollectionSurface,
    val directory: AlbumId? = null,
    val direction: TimelineDirection = TimelineDirection.NEWEST_FIRST,
) {
    init {
        require((surface == MediaCollectionSurface.TIMELINE) == (directory == null))
    }
}

enum class MediaCollectionSurface { TIMELINE, ALBUM, FOLDER }

data class MediaViewingRequest(val collection: MediaCollection, val item: MediaTile)
