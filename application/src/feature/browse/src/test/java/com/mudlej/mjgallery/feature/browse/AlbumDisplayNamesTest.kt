package com.mudlej.mjgallery.feature.browse

import com.mudlej.mjgallery.domain.media.AlbumId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class AlbumDisplayNamesTest {
    @Test
    fun `unique basename remains unchanged`() {
        val album = album("external_primary", "Pictures/Trips/")

        assertEquals(listOf("Trips"), resolve(listOf(album)).getValue(album).segments)
    }

    @Test
    fun `same volume collision uses only distinguishing parent segments`() {
        val dcim = album("external_primary", "DCIM/Camera/")
        val pictures = album("external_primary", "Pictures/Camera/")

        val names = resolve(listOf(dcim, pictures))

        assertEquals(listOf("DCIM", "Camera"), names.getValue(dcim).segments)
        assertEquals(listOf("Pictures", "Camera"), names.getValue(pictures).segments)
    }

    @Test
    fun `cross volume collision prefers localized volume over unnecessary ancestry`() {
        val internal = album("external_primary", "DCIM/Camera/")
        val external = album("card-a", "Pictures/Camera/")

        val names = resolve(listOf(internal, external))

        assertEquals(listOf("Internal", "Camera"), names.getValue(internal).segments)
        assertEquals(listOf("External", "Camera"), names.getValue(external).segments)
    }

    @Test
    fun `removable volumes with different parents add only minimum path context`() {
        val first = album("card-a", "DCIM/Camera/")
        val second = album("card-b", "Pictures/Camera/")
        val names = resolve(listOf(first, second))

        assertEquals(listOf("DCIM", "Camera"), names.getValue(first).segments)
        assertEquals(listOf("Pictures", "Camera"), names.getValue(second).segments)
    }

    @Test
    fun `removable volumes with identical paths add exact volume identity only when required`() {
        val first = album("card-a", "DCIM/Camera/")
        val second = album("card-b", "DCIM/Camera/")
        val names = resolve(listOf(first, second))

        assertEquals(listOf("External (card-a)", "Camera"), names.getValue(first).segments)
        assertEquals(listOf("External (card-b)", "Camera"), names.getValue(second).segments)
    }

    @Test
    fun `collision beyond first page participates and removal or rename invalidates result`() {
        val visible = album("external_primary", "DCIM/Camera/")
        val outsideFirstPage = album("card-a", "Archive/Camera/")
        val catalog = List(60) { album("external_primary", "Pictures/Album$it/") } +
            visible + outsideFirstPage

        assertEquals(listOf("Internal", "Camera"), resolve(catalog).getValue(visible).segments)
        assertEquals(listOf("Camera"), resolve(catalog - outsideFirstPage).getValue(visible).segments)

        val renamed = album("card-a", "Archive/Renamed/")
        assertEquals(listOf("Camera"), resolve(catalog - outsideFirstPage + renamed).getValue(visible).segments)
    }

    @Test
    fun `only albums that share a simple name need resolving`() {
        val dcim = album("external_primary", "DCIM/Camera/")
        val pictures = album("external_primary", "Pictures/Camera/")
        val trips = album("external_primary", "Pictures/Trips/")

        assertEquals(listOf(dcim, pictures), collidingAlbums(listOf(dcim, trips, pictures)))
        assertEquals(emptyList<AlbumId>(), collidingAlbums(listOf(dcim, trips)))
    }

    @Test
    fun `names differing only by case or surrounding whitespace collide`() {
        val dcim = album("external_primary", "DCIM/Camera/")
        val pictures = album("external_primary", "Pictures/camera /")
        val trips = album("external_primary", "Pictures/Trips/")

        assertEquals(listOf(dcim, pictures), collidingAlbums(listOf(dcim, trips, pictures)))
        val names = resolve(listOf(dcim, pictures))
        assertEquals(listOf("DCIM", "Camera"), names.getValue(dcim).segments)
        assertEquals(listOf("Pictures", "camera "), names.getValue(pictures).segments)
    }

    @Test
    fun `parents differing only by case need further context`() {
        val first = album("external_primary", "Phone/DCIM/Camera/")
        val second = album("external_primary", "Backup/dcim/camera/")

        val names = resolve(listOf(first, second))

        assertEquals(listOf("Phone", "DCIM", "Camera"), names.getValue(first).segments)
        assertEquals(listOf("Backup", "dcim", "camera"), names.getValue(second).segments)
    }

    @Test
    fun `cross volume names differing only by case use the volume`() {
        val internal = album("external_primary", "DCIM/Camera/")
        val external = album("card-a", "Pictures/CAMERA/")

        val names = resolve(listOf(internal, external))

        assertEquals(listOf("Internal", "Camera"), names.getValue(internal).segments)
        assertEquals(listOf("External", "CAMERA"), names.getValue(external).segments)
    }

    @Test
    fun `same volume paths equal except case show the full path`() {
        val first = album("external_primary", "Pictures/Camera/")
        val second = album("external_primary", "pictures/camera/")

        val names = resolve(listOf(first, second))

        assertEquals(listOf("Pictures", "Camera"), names.getValue(first).segments)
        assertEquals(listOf("pictures", "camera"), names.getValue(second).segments)
    }

    @Test
    fun `empty provider path uses the exact volume as its simple name`() {
        assertEquals("card-a", AlbumId("card-a", "").ordinaryDisplayName())
    }

    private fun resolve(albums: List<AlbumId>) = resolveAlbumDisplayNames(
        albums,
        volumeLabel = { volume -> if (volume == "external_primary") "Internal" else "External" },
        uniqueVolumeLabel = { volume ->
            if (volume == "external_primary") "Internal ($volume)" else "External ($volume)"
        },
    )

    private fun album(volume: String, path: String) = AlbumId(volume, path)
}
