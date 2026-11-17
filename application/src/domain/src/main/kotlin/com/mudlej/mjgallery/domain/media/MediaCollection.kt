package com.mudlej.mjgallery.domain.media

data class MediaCollection(
    val membership: MediaCollectionMembership,
    val direction: TimelineDirection = TimelineDirection.NEWEST_FIRST,
    val field: MediaSortField = MediaSortField.DATE_TAKEN,
) {
    val surface: MediaCollectionSurface
        get() = membership.surface
}

enum class MediaCollectionSurface { TIMELINE, ALBUM, FOLDER, TRASH, HIDDEN }

sealed interface MediaCollectionMembership {
    val surface: MediaCollectionSurface

    data class Trash(val query: String = "") : MediaCollectionMembership {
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
}

const val MEDIA_COLLECTION_DESCRIPTOR_VERSION = 4

data class MediaViewingRequest(val collection: MediaCollection, val item: MediaTile)

data class TrashPosition(val trashedAtMillis: Long?, val key: MediaKey) {
    init { require(trashedAtMillis == null || trashedAtMillis >= 0) }
}

fun trashPositionComparator(direction: TimelineDirection): Comparator<TrashPosition> = Comparator { left, right ->
    val a = left.trashedAtMillis
    val b = right.trashedAtMillis
    val date = when {
        a == null && b != null -> 1
        a != null && b == null -> -1
        a == null || b == null -> 0
        direction == TimelineDirection.NEWEST_FIRST -> b.compareTo(a)
        else -> a.compareTo(b)
    }
    if (date != 0) date else compareValuesBy(left.key, right.key,
        { it.volumeName }, { it.kind.name }, { it.mediaStoreId })
}
