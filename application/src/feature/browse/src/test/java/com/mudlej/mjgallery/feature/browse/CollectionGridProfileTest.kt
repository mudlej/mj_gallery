package com.mudlej.mjgallery.feature.browse

import com.mudlej.mjgallery.preferences.AppPreferences
import com.mudlej.mjgallery.preferences.MediaGridDensity
import com.mudlej.mjgallery.preferences.MediaGridSurface
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CollectionGridProfileTest {
    @Test
    fun `fold and unfold select separate saved choices for every collection surface`() {
        val preferences = AppPreferences(
            albumsGridDensity = MediaGridDensity.TWO,
            expandedAlbumsGridDensity = MediaGridDensity.SEVEN,
            albumContentGridDensity = MediaGridDensity.THREE,
            expandedAlbumContentGridDensity = MediaGridDensity.EIGHT,
            folderMediaGridDensity = MediaGridDensity.FOUR,
            expandedFolderMediaGridDensity = MediaGridDensity.NINE,
        )
        for ((surface, narrow, wide) in listOf(
            Triple(MediaGridSurface.ALBUMS, MediaGridDensity.TWO, MediaGridDensity.SEVEN),
            Triple(MediaGridSurface.ALBUM_CONTENT, MediaGridDensity.THREE, MediaGridDensity.EIGHT),
            Triple(MediaGridSurface.FOLDER_MEDIA, MediaGridDensity.FOUR, MediaGridDensity.NINE),
        )) {
            assertEquals(narrow, preferences.collectionGridConfiguration(surface, 599f).density)
            assertEquals(wide, preferences.collectionGridConfiguration(surface, 600f).density)
            assertEquals(narrow, preferences.collectionGridConfiguration(surface, 400f).density)
        }
    }
}
