package com.mudlej.mjgallery.domain.media

data class MediaCollection(
    val membership: MediaCollectionMembership,
    val direction: TimelineDirection = TimelineDirection.NEWEST_FIRST,
    val field: MediaSortField = MediaSortField.DATE_TAKEN,
) {
    val surface: MediaCollectionSurface
        get() = membership.surface
}

enum class MediaCollectionSurface { TIMELINE, ALBUM, FOLDER, TRASH, HIDDEN, SEARCH, LOCKED, PINNED, FAVORITES }

sealed interface MediaCollectionMembership {
    val surface: MediaCollectionSurface

    data class Trash(val query: String = "", val order: TrashSortField = TrashSortField.DATE_DELETED) : MediaCollectionMembership {
        override val surface = MediaCollectionSurface.TRASH
    }

    data object Timeline : MediaCollectionMembership {
        override val surface = MediaCollectionSurface.TIMELINE
    }

    data class Album(val album: AlbumId) : MediaCollectionMembership {
        override val surface = MediaCollectionSurface.ALBUM
    }

    data class Folder(val folder: FolderId) : MediaCollectionMembership {
        override val surface = MediaCollectionSurface.FOLDER
    }

    data class Hidden(val album: AlbumId? = null) : MediaCollectionMembership {
        override val surface = MediaCollectionSurface.HIDDEN
    }

    data class Search(val query: String) : MediaCollectionMembership {
        override val surface = MediaCollectionSurface.SEARCH
    }

    data object Locked : MediaCollectionMembership {
        override val surface = MediaCollectionSurface.LOCKED
    }

    data class Pinned(val scope: PinScope, val origin: PinOrigin = PinOrigin.ALBUM) : MediaCollectionMembership {
        override val surface = MediaCollectionSurface.PINNED
    }

    data object Favorites : MediaCollectionMembership {
        override val surface = MediaCollectionSurface.FAVORITES
    }
}

val MediaCollectionMembership.offersFavorite: Boolean
    get() = when (this) {
        MediaCollectionMembership.Timeline, is MediaCollectionMembership.Album, is MediaCollectionMembership.Folder,
        is MediaCollectionMembership.Pinned, MediaCollectionMembership.Favorites -> true
        is MediaCollectionMembership.Trash, is MediaCollectionMembership.Hidden, is MediaCollectionMembership.Search,
        MediaCollectionMembership.Locked -> false
    }

const val MEDIA_COLLECTION_DESCRIPTOR_VERSION = 8

data class MediaViewingRequest(val collection: MediaCollection, val item: MediaTile)
