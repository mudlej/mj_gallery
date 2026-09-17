package com.mudlej.mjgallery.domain.media

data class MediaCollection(
    val membership: MediaCollectionMembership,
    val direction: TimelineDirection = TimelineDirection.NEWEST_FIRST,
) {
    val surface: MediaCollectionSurface
        get() = membership.surface
}

enum class MediaCollectionSurface { TIMELINE, ALBUM, FOLDER }

sealed interface MediaCollectionMembership {
    val surface: MediaCollectionSurface

    data object Timeline : MediaCollectionMembership {
        override val surface = MediaCollectionSurface.TIMELINE
    }

    data class Album(val album: AlbumId) : MediaCollectionMembership {
        override val surface = MediaCollectionSurface.ALBUM
    }

    data class Folder(val folder: FolderId) : MediaCollectionMembership {
        override val surface = MediaCollectionSurface.FOLDER
    }
}

const val MEDIA_COLLECTION_DESCRIPTOR_VERSION = 2

data class MediaViewingRequest(val collection: MediaCollection, val item: MediaTile)
