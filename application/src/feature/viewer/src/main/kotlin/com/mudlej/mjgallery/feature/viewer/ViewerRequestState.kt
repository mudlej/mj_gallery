package com.mudlej.mjgallery.feature.viewer

import android.os.Bundle
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionSurface
import com.mudlej.mjgallery.domain.media.MediaKeyCodec
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.domain.media.TimelineDirection

fun MediaViewingRequest.toViewerBundle(): Bundle = Bundle().apply {
    putInt("version", 1)
    putString("surface", collection.surface.name)
    putString("directory.volume", collection.directory?.volumeName)
    putString("directory.path", collection.directory?.relativePath)
    putString("direction", collection.direction.name)
    putByteArray("key", MediaKeyCodec().encode(item.key))
    putString("name", item.displayName)
    putString("mime", item.mimeType)
    putInt("width", item.width)
    putInt("height", item.height)
    putLong("duration", item.durationMillis)
    putLong("instant", item.timelineInstant)
    putLong("added", item.dateAdded)
    putLong("generation", item.generationModified)
    putLong("size", item.size)
}

fun Bundle.viewerRequest(): MediaViewingRequest? {
    if (getInt("version") != 1) return null
    val surface = MediaCollectionSurface.entries.firstOrNull { it.name == getString("surface") } ?: return null
    val direction = TimelineDirection.entries.firstOrNull { it.name == getString("direction") } ?: return null
    val volume = getString("directory.volume")
    val path = getString("directory.path")
    val directory = if (surface == MediaCollectionSurface.TIMELINE) null else {
        if (volume.isNullOrBlank() || path == null) return null
        AlbumId(volume, path)
    }
    val key = getByteArray("key")?.let { MediaKeyCodec().decode(it).getOrNull() } ?: return null
    val name = getString("name") ?: return null
    val mime = getString("mime") ?: return null
    if (listOf("duration", "instant", "added", "generation", "size").any { getLong(it) < 0 }) return null
    return MediaViewingRequest(MediaCollection(surface, directory, direction), MediaTile(key, name, mime,
        getInt("width"), getInt("height"), getLong("duration"), getLong("instant"),
        getLong("added"), getLong("generation"), getLong("size")))
}
