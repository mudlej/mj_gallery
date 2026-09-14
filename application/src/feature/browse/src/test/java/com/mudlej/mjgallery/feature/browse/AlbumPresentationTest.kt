package com.mudlej.mjgallery.feature.browse

import com.mudlej.mjgallery.domain.media.AlbumId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class AlbumPresentationTest {
    @Test
    fun `display helpers preserve exact identity while presenting terminal name and context`() {
        val album = AlbumId("card-1", "Pictures/رحلة/Camera/")

        assertEquals("Camera", album.displayName())
        assertEquals("Pictures/رحلة/Camera/", album.relativePath)
        assertEquals("card-1", album.volumeName)
    }

    @Test
    fun `album surfaces reuse automatic profile resolution and touch safe clamping`() {
        val automatic = TimelineGridConfiguration(
            com.mudlej.mjgallery.preferences.TimelineGridProfile.COMPACT,
            com.mudlej.mjgallery.preferences.TimelineGridColumnChoice.AUTOMATIC,
        )

        assertEquals(1, resolveTimelineColumnCount(48f, automatic))
        assertEquals(3, resolveTimelineColumnCount(320f, automatic))
        assertEquals(5, resolveTimelineColumnCount(720f, automatic))
    }
}
