package com.mudlej.mjgallery.domain.media

sealed interface ShareLock {
    data class Items(val keys: List<MediaKey>) : ShareLock
    data class Album(val album: AlbumId) : ShareLock
    data class Folder(val folder: FolderId) : ShareLock
}
