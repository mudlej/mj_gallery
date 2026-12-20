package com.mudlej.mjgallery.integration

import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.AlbumPlace

internal const val ALBUM_OPEN_EXTRA = "com.mudlej.mjgallery.MEMORY_STORY_ALBUM_OPEN"

internal fun encodeAlbumOpen(album: AlbumId, position: TimelinePosition): ArrayList<String> = arrayListOf(
    album.volumeName,
    album.relativePath,
    position.timelineInstant.toString(),
    position.dateAdded.toString(),
    position.key.volumeName,
    position.key.kind.name,
    position.key.mediaStoreId.toString(),
    position.size.toString(),
    position.nameSortKey,
)

internal fun decodeAlbumOpen(fields: List<String>): AlbumPlace? {
    if (fields.size != 9) return null
    val albumVolume = fields[0].takeIf(String::isNotBlank) ?: return null
    val album = runCatching { AlbumId(albumVolume, fields[1]) }.getOrNull() ?: return null
    val instant = fields[2].toLongOrNull() ?: return null
    val added = fields[3].toLongOrNull() ?: return null
    val kind = MediaKind.entries.firstOrNull { it.name == fields[5] } ?: return null
    val id = fields[6].toLongOrNull()?.takeIf { it >= 0L } ?: return null
    val key = MediaKey.create(fields[4], kind, id).getOrNull() ?: return null
    val size = fields[7].toLongOrNull() ?: return null
    val position = runCatching { TimelinePosition(instant, added, key, size, fields[8]) }.getOrNull() ?: return null
    return AlbumPlace(album, position)
}
