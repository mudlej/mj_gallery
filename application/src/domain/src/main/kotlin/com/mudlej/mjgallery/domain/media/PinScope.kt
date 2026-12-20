package com.mudlej.mjgallery.domain.media

enum class PinOrigin { ALBUM, FOLDER }

sealed interface PinScope {
    data object Timeline : PinScope
    data class Directory(val volumeName: String, val relativePath: String) : PinScope
}

val MediaCollectionMembership.pinScope: PinScope?
    get() = when (this) {
        is MediaCollectionMembership.Timeline -> PinScope.Timeline
        is MediaCollectionMembership.Album -> PinScope.Directory(album.volumeName, album.relativePath)
        is MediaCollectionMembership.Folder -> if (folder.isRoot) null else PinScope.Directory(folder.volumeName, folder.relativePath)
        is MediaCollectionMembership.Pinned -> scope
        else -> null
    }

val PinScope.identity: Pair<String, String>
    get() = when (this) {
        PinScope.Timeline -> "" to ""
        is PinScope.Directory -> volumeName to relativePath
    }

fun pinnedMembership(volume: String?, path: String?): MediaCollectionMembership.Pinned? = when {
    volume == null || path == null -> null
    volume.isEmpty() && path.isEmpty() -> MediaCollectionMembership.Pinned(PinScope.Timeline)
    volume.isBlank() -> null
    else -> MediaCollectionMembership.Pinned(PinScope.Directory(volume, path))
}
