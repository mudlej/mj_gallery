package com.mudlej.mjgallery.feature.browse

import kotlin.math.roundToInt
import com.mudlej.mjgallery.preferences.AppPreferences
import com.mudlej.mjgallery.preferences.CollectionLayout
import com.mudlej.mjgallery.preferences.MediaGridDensity
import com.mudlej.mjgallery.preferences.MediaGridSurface
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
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
        assertEquals(coverEdge(resolveTimelineTileEdgePx(1_080, 2, 42, 32)), albumsCoverEdgePx(1_080, 2.625f, phone))
        assertEquals(coverEdge(resolveTimelineTileEdgePx(1_080, 3, 42, 32)),
            albumsCoverEdgePx(1_080, 2.625f, AppPreferences(albumsGridDensity = MediaGridDensity.THREE)))
        assertEquals(168, albumsCoverEdgePx(1_080, 2.625f, AppPreferences(albumsLayout = CollectionLayout.LIST)))
        assertEquals(168, folderCoverEdgePx(2.625f))
        assertEquals(coverEdge(resolveTimelineTileEdgePx(2_400, 5, 32, 24)), albumsCoverEdgePx(2_400, 2f, phone))
        assertEquals(coverEdge(resolveTimelineTileEdgePx(2_400, 7, 32, 24)),
            albumsCoverEdgePx(2_400, 2f, AppPreferences(expandedAlbumsGridDensity = MediaGridDensity.SEVEN)))
    }

    @Test
    fun `startup Timeline edge and two-page count match the Timeline grid`() {
        val preferences = AppPreferences()
        val columns = resolveTimelineColumnCount(1_080 / 2.625f,
            TimelineGridConfiguration(TimelineGridProfile.COMPACT, preferences.timelineGridColumns(TimelineGridProfile.COMPACT)))
        val edge = resolveTimelineTileEdgePx(1_080, columns, 11, 5)
        assertEquals(edge, timelineTileEdgePx(1_080, 2.625f, preferences))
        assertEquals(columns * 2 * ((2_000 + edge + 4) / (edge + 5)), timelineStartTileCount(1_080, 2_000, 2.625f, preferences))
    }

    @Test
    fun `album maximum columns leave at least forty eight dp per tile at compact widths`() {
        val configuration = MediaGridConfiguration(MediaGridDensity.TEN)
        for ((width, expected) in listOf(320f to 5, 360f to 5, 411f to 6, 600f to 9, 620f to 10)) {
            val columns = resolveMediaGridColumnCount(width, configuration,
                ALBUM_GRID_SIDE_PADDING_DP.toFloat(), ALBUM_GRID_GAP_DP.toFloat())
            assertEquals(expected, columns, "width=$width")
            val edge = (width - 2 * ALBUM_GRID_SIDE_PADDING_DP - (columns - 1) * ALBUM_GRID_GAP_DP) / columns
            assertTrue(edge >= TIMELINE_GRID_SAFE_EDGE_DP, "width=$width, edge=$edge")
        }
    }

    @Test
    fun `album restored density clamps exactly at each safe edge boundary`() {
        for (columns in 2..10) {
            val width = 2f * ALBUM_GRID_SIDE_PADDING_DP + columns * TIMELINE_GRID_SAFE_EDGE_DP +
                (columns - 1) * ALBUM_GRID_GAP_DP
            val configuration = MediaGridConfiguration(requireNotNull(MediaGridDensity.fixed(columns)))
            assertEquals(columns, resolveMediaGridColumnCount(width, configuration,
                ALBUM_GRID_SIDE_PADDING_DP.toFloat(), ALBUM_GRID_GAP_DP.toFloat()))
            assertEquals(columns - 1, resolveMediaGridColumnCount(width - .01f, configuration,
                ALBUM_GRID_SIDE_PADDING_DP.toFloat(), ALBUM_GRID_GAP_DP.toFloat()))
        }
    }

    @Test
    fun `album warmup uses the clamped restored density in narrow and wide profiles`() {
        val preferences = AppPreferences(albumsGridDensity = MediaGridDensity.TEN,
            expandedAlbumsGridDensity = MediaGridDensity.TEN)
        for ((width, columns) in listOf(320 to 5, 360 to 5, 411 to 6, 600 to 9, 620 to 10)) {
            assertEquals(coverEdge(resolveTimelineTileEdgePx(width, columns, ALBUM_GRID_SIDE_PADDING_DP, ALBUM_GRID_GAP_DP)),
                albumsCoverEdgePx(width, 1f, preferences), "width=$width")
        }
    }

    @Test
    fun `Timeline and Folder media share the two dp grid geometry`() {
        val preferences = AppPreferences(folderMediaGridDensity = MediaGridDensity.TEN,
            expandedFolderMediaGridDensity = MediaGridDensity.TEN)
        for ((width, expected) in listOf(320f to 6, 360f to 7, 411f to 8, 600f to 10)) {
            assertEquals(expected, resolveMediaGridColumnCount(width,
                preferences.collectionGridConfiguration(MediaGridSurface.FOLDER_MEDIA, width)), "Folder width=$width")
            val profile = resolveTimelineGridProfile(width)
            val choice = if (profile == TimelineGridProfile.COMPACT) TimelineGridColumnChoice.FIVE else TimelineGridColumnChoice.TEN
            assertEquals(if (profile == TimelineGridProfile.COMPACT) 5 else 10,
                resolveTimelineColumnCount(width, TimelineGridConfiguration(profile, choice)), "Timeline width=$width")
        }
        for ((width, expected) in listOf(320f to 3, 360f to 3, 411f to 3, 600f to 5)) {
            assertEquals(expected, resolveMediaGridColumnCount(width, MediaGridConfiguration(MediaGridDensity.AUTOMATIC)))
        }
    }

    private fun coverEdge(tileWidth: Int) = (tileWidth / ALBUM_COVER_ASPECT_RATIO).roundToInt()
}
