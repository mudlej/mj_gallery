package com.mudlej.mjgallery.preferences

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class GridFitTest {
    private fun narrow(surface: MediaGridSurface?, width: Int) =
        GridSetting(surface, null, null).maximumColumns(TimelineGridProfile.COMPACT, width)

    @Test
    fun `narrow screens offer only the columns that fit`() {
        for (surface in listOf(MediaGridSurface.ALBUM_CONTENT, MediaGridSurface.FOLDER_MEDIA)) {
            assertEquals(listOf(7, 7, 8, 9, 10), listOf(360, 393, 411, 480, 506).map { narrow(surface, it) })
        }
        assertEquals(listOf(5, 6, 6), listOf(360, 393, 411).map { narrow(MediaGridSurface.ALBUMS, it) })
        assertEquals(listOf(4, 5, 5), listOf(240, 320, 411).map { narrow(null, it) })
        assertEquals(2, narrow(MediaGridSurface.ALBUMS, 80))
    }

    @Test
    fun `wide screens and an unknown narrow width keep the full range`() {
        for (surface in MediaGridSurface.entries) {
            assertEquals(10, GridSetting(surface, null, null).maximumColumns(TimelineGridProfile.EXPANDED, 393))
            assertEquals(listOf(10, 10), listOf(0, 800).map { narrow(surface, it) })
        }
        assertEquals(5, narrow(null, 800))
        assertEquals(10, GridSetting(null, null, null).maximumColumns(TimelineGridProfile.EXPANDED, 393))
    }
}
