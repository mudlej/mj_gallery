package com.mudlej.mjgallery.feature.browse

import com.mudlej.mjgallery.preferences.AppPreferences
import com.mudlej.mjgallery.preferences.CollectionLayout
import com.mudlej.mjgallery.preferences.MediaGridDensity
import com.mudlej.mjgallery.preferences.MediaGridSurface
import com.mudlej.mjgallery.preferences.TimelineGridProfile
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

    @Test
    fun `startup album cover edge matches the grid columns padding and layout`() {
        val phone = AppPreferences()
        assertEquals(resolveTimelineTileEdgePx(1_080, 2, 42, 32), albumsCoverEdgePx(1_080, 2.625f, phone))
        assertEquals(resolveTimelineTileEdgePx(1_080, 3, 42, 32),
            albumsCoverEdgePx(1_080, 2.625f, AppPreferences(albumsGridDensity = MediaGridDensity.THREE)))
        assertEquals(168, albumsCoverEdgePx(1_080, 2.625f, AppPreferences(albumsLayout = CollectionLayout.LIST)))
        assertEquals(168, folderCoverEdgePx(2.625f))
        assertEquals(resolveTimelineTileEdgePx(2_400, 5, 32, 24), albumsCoverEdgePx(2_400, 2f, phone))
        assertEquals(resolveTimelineTileEdgePx(2_400, 7, 32, 24),
            albumsCoverEdgePx(2_400, 2f, AppPreferences(expandedAlbumsGridDensity = MediaGridDensity.SEVEN)))
    }

    @Test
    fun `startup Timeline edge and two-page count match the Timeline grid`() {
        val preferences = AppPreferences()
        val columns = resolveTimelineColumnCount(1_080 / 2.625f,
            TimelineGridConfiguration(TimelineGridProfile.COMPACT, preferences.timelineGridColumns(TimelineGridProfile.COMPACT)))
        val edge = resolveTimelineTileEdgePx(1_080, columns, 11, 11)
        assertEquals(edge, timelineTileEdgePx(1_080, 2.625f, preferences))
        assertEquals(columns * 2 * ((2_000 + edge + 10) / (edge + 11)), timelineStartTileCount(1_080, 2_000, 2.625f, preferences))
    }
}
