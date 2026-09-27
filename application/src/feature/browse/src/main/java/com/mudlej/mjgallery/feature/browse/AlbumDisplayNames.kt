package com.mudlej.mjgallery.feature.browse

import android.text.BidiFormatter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import com.mudlej.mjgallery.domain.media.AlbumId

internal data class AlbumDisplayName(val segments: List<String>) {
    init {
        require(segments.isNotEmpty())
    }
}

internal fun resolveAlbumDisplayNames(
    albums: Collection<AlbumId>,
    volumeLabel: (String) -> String,
    uniqueVolumeLabel: (String) -> String,
): Map<AlbumId, AlbumDisplayName> = buildMap {
    albums.distinct().groupBy { it.pathSegments().last() }.values.forEach { collisions ->
        if (collisions.size == 1) {
            val album = collisions.single()
            put(album, AlbumDisplayName(listOf(album.pathSegments().last())))
            return@forEach
        }
        val byVolume = collisions.groupBy(AlbumId::volumeName)
        val candidates = collisions.associateWith { album ->
            val sameVolume = byVolume.getValue(album.volumeName)
            if (sameVolume.size == 1) {
                listOf(volumeLabel(album.volumeName), album.pathSegments().last())
            } else {
                album.shortestUniqueSuffix(sameVolume)
            }
        }.toMutableMap()
        candidates.values.groupBy { it }.filterValues { it.size > 1 }.keys.forEach { duplicate ->
            val duplicateAlbums = candidates.filterValues { it == duplicate }.keys
            duplicateAlbums.forEach { album ->
                val suffix = album.shortestUniqueSuffixOrNull(duplicateAlbums.toList())
                candidates[album] = when {
                    byVolume.getValue(album.volumeName).size > 1 ->
                        listOf(volumeLabel(album.volumeName)) + duplicate
                    suffix != null -> suffix
                    else -> listOf(uniqueVolumeLabel(album.volumeName), album.pathSegments().last())
                }
            }
        }
        candidates.values.groupBy { it }.filterValues { it.size > 1 }.keys.forEach { duplicate ->
            candidates.filterValues { it == duplicate }.keys.forEach { album ->
                candidates[album] = listOf(uniqueVolumeLabel(album.volumeName)) + album.pathSegments()
            }
        }
        candidates.forEach { (album, segments) -> put(album, AlbumDisplayName(segments)) }
    }
}

internal fun collidingAlbums(albums: List<AlbumId>): List<AlbumId> =
    albums.groupBy { it.ordinaryDisplayName() }.values.filter { it.size > 1 }.flatten()

internal fun AlbumId.ordinaryDisplayName(): String = pathSegments().last()

@Composable
internal fun AlbumId.isolatedDisplayName(): String {
    val locale = LocalConfiguration.current.locales[0]
    return remember(this, locale) {
        BidiFormatter.getInstance(locale).unicodeWrap(ordinaryDisplayName())
    }
}

@Composable
internal fun resolvedAlbumDisplayNames(albums: List<AlbumId>): Map<AlbumId, String> {
    val internal = stringResource(R.string.browse_album_volume_internal)
    val external = stringResource(R.string.browse_album_volume_external)
    val bidi = BidiFormatter.getInstance(LocalConfiguration.current.locales[0])
    return remember(albums, internal, external, bidi) {
        resolveAlbumDisplayNames(
            albums = albums,
            volumeLabel = { volume -> if (volume == "external_primary") internal else external },
            uniqueVolumeLabel = { volume ->
                val label = if (volume == "external_primary") internal else external
                "$label (${bidi.unicodeWrap(volume)})"
            },
        ).mapValues { (_, name) ->
            name.segments.joinToString("/") { bidi.unicodeWrap(it) }
        }
    }
}

private fun AlbumId.shortestUniqueSuffix(collisions: List<AlbumId>): List<String> =
    shortestUniqueSuffixOrNull(collisions) ?: pathSegments()

private fun AlbumId.shortestUniqueSuffixOrNull(collisions: List<AlbumId>): List<String>? {
    val own = pathSegments()
    return (2..own.size).firstNotNullOfOrNull { depth ->
        own.takeLast(depth).takeIf { candidate ->
            collisions.none { it != this && it.pathSegments().takeLast(depth) == candidate }
        }
    }
}

private fun AlbumId.pathSegments(): List<String> = relativePath.split('/').filter(String::isNotEmpty)
    .ifEmpty { listOf(volumeName) }
