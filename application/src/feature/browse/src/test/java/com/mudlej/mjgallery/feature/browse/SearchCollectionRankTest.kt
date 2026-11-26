package com.mudlej.mjgallery.feature.browse

import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.AlbumSummary
import com.mudlej.mjgallery.library.SearchCollections
import com.mudlej.mjgallery.library.SearchFolder
import java.util.Locale
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SearchCollectionRankTest {
    private val english = SearchNaming("Internal", "External", Locale.ENGLISH)

    @Test fun `exact matches come first, then prefixes, then other substrings`() {
        val ranked = rank("trip", albums("Pictures/Road trip/", "DCIM/Trips/", "Pictures/Trip/", "Pictures/Tripod/", "Pictures/Beach/"))
        assertEquals(listOf("Trip", "Tripod", "Trips", "Road trip"), ranked.albumNames())
        assertTrue(java.text.Collator.getInstance(Locale.ENGLISH).compare("2023 trip", "٢٠٢٣") < 0)
        assertEquals(listOf("٢٠٢٣", "2023 trip"), rank("2023", albums("Pictures/2023 trip/", "Pictures/٢٠٢٣/")).albumNames())
    }

    @Test fun `ties follow the locale collator, then the volume and the relative path`() {
        val ranked = rank("e", albums("X/Eden/", "X/the end/", "X/Ébène/", "X/eagle/"))
        assertEquals(listOf("eagle", "Ébène", "Eden", "the end"), ranked.albumNames())
        val folders = rankSearchCollections("cam", SearchCollections(emptyList(), listOf(
            folder("sd1", "DCIM/Camera/", "Camera"), folder("external_primary", "Phone/Camera/", "Camera"),
            folder("external_primary", "DCIM/Camera/", "Camera")), 1), english).folders
        assertEquals(listOf("external_primary" to "DCIM/Camera/", "external_primary" to "Phone/Camera/", "sd1" to "DCIM/Camera/"),
            folders.map { it.id.volumeName to it.id.relativePath })
    }

    @Test fun `Arabic and accented names match under the search fold`() {
        val ranked = rank("احمد", albums("Pictures/أحمد/", "Pictures/رحلة أَحْمَد/", "Pictures/محمد/"))
        assertEquals(listOf("أحمد", "رحلة أَحْمَد"), ranked.albumNames())
        assertEquals(listOf("Été 2023"), rank("ETE", albums("Pictures/Été 2023/", "Pictures/Winter/")).albumNames())
        assertEquals(listOf("صور ٢٠٢٣"), rank("2023", albums("Pictures/صور ٢٠٢٣/")).albumNames())
        val folders = rankSearchCollections("ISTANBUL", SearchCollections(emptyList(), listOf(
            folder("external_primary", "Pictures/İstanbul/", "İstanbul")), 1), english).folders
        assertEquals(listOf("İstanbul"), folders.map { it.displayName })
    }

    @Test fun `colliding album names are matched and shown with the context the Albums page adds`() {
        val ranked = rank("dcim", albums("DCIM/Camera/", "Pictures/Camera/", "DCIM/"))
        assertEquals(listOf("DCIM", "DCIM/Camera"), ranked.albumNames())
        assertEquals(listOf(false, true), ranked.albums.map { it.collides })
        val volumes = rankSearchCollections("internal", SearchCollections(listOf(
            album("external_primary", "DCIM/Camera/"), album("sd1", "DCIM/Camera/")), emptyList(), 1), english)
        assertEquals(listOf("Internal/Camera"), volumes.albums.map { it.name.plain() })
    }

    @Test fun `a blank query or a query of only marks matches nothing`() {
        val all = albums("Pictures/A/", "Pictures/B/")
        assertTrue(rank("", all).isEmpty)
        assertTrue(rank("   ", all).isEmpty)
        assertTrue(rank("ً", all).isEmpty)
    }

    private fun rank(query: String, albums: List<AlbumSummary>) =
        rankSearchCollections(query, SearchCollections(albums, emptyList(), 1), english)

    private fun SearchCollectionMatches.albumNames() = albums.map { it.name.plain() }

    private fun albums(vararg paths: String) = paths.map { album("external_primary", it) }

    private fun album(volume: String, path: String) = AlbumSummary(AlbumId(volume, path), 1, 1, false, cover())

    private fun folder(volume: String, path: String, name: String) = SearchFolder(FolderId(volume, path), name, 1, cover())

    private fun cover() = MediaTile(requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull()),
        "c.jpg", "image/jpeg", 1, 1, 0, 1, 1, 1, 1)
}
