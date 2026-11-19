package com.mudlej.mjgallery.feature.browse

import com.mudlej.mjgallery.domain.media.searchFold
import com.mudlej.mjgallery.library.AlbumSummary
import com.mudlej.mjgallery.library.SearchCollections
import com.mudlej.mjgallery.library.SearchFolder
import java.text.Collator
import java.util.Locale

internal data class SearchNaming(val internalVolume: String, val externalVolume: String, val locale: Locale)

internal data class SearchAlbumMatch(val album: AlbumSummary, val name: AlbumDisplayName, val collides: Boolean)

internal data class SearchCollectionMatches(val albums: List<SearchAlbumMatch> = emptyList(), val folders: List<SearchFolder> = emptyList()) {
    val isEmpty: Boolean get() = albums.isEmpty() && folders.isEmpty()
}

internal fun rankSearchCollections(query: String, collections: SearchCollections, naming: SearchNaming): SearchCollectionMatches {
    val folded = searchFold(query.trim())
    if (folded.isEmpty()) return SearchCollectionMatches()
    val colliding = collidingAlbums(collections.albums.map { it.id })
    val names = resolveAlbumDisplayNames(colliding,
        volumeLabel = { naming.volumeLabel(it) },
        uniqueVolumeLabel = { "${naming.volumeLabel(it)} ($it)" })
    val collator = Collator.getInstance(naming.locale)
    val albums = collections.albums.mapNotNull { album ->
        val name = names[album.id] ?: AlbumDisplayName(listOf(album.id.ordinaryDisplayName()))
        val plain = name.plain()
        matchRank(searchFold(plain), folded)?.let { Ranked(SearchAlbumMatch(album, name, album.id in names), it, plain,
            album.id.volumeName, album.id.relativePath) }
    }
    val folders = collections.folders.mapNotNull { folder ->
        matchRank(searchFold(folder.displayName), folded)?.let { Ranked(folder, it, folder.displayName, folder.id.volumeName,
            folder.id.relativePath) }
    }
    return SearchCollectionMatches(albums.sortedWith(rankOrder(collator)).map { it.value },
        folders.sortedWith(rankOrder(collator)).map { it.value })
}

internal fun AlbumDisplayName.plain(): String = segments.joinToString("/")

private fun SearchNaming.volumeLabel(volume: String) = if (volume == "external_primary") internalVolume else externalVolume

private fun matchRank(name: String, query: String): Int? = when {
    name == query -> 0
    name.startsWith(query) -> 1
    name.contains(query) -> 2
    else -> null
}

private class Ranked<T>(val value: T, val rank: Int, val name: String, val volume: String, val path: String)

private fun <T> rankOrder(collator: Collator): Comparator<Ranked<T>> = compareBy<Ranked<T>> { it.rank }
    .thenComparator { left, right -> collator.compare(left.name, right.name) }
    .thenBy { it.volume }
    .thenBy { it.path }
