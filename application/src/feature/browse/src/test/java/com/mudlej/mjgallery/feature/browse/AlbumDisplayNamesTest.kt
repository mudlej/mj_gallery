package com.mudlej.mjgallery.feature.browse

import com.mudlej.mjgallery.domain.media.AlbumId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class AlbumDisplayNamesTest {
    @Test
    fun `same named albums always keep the simple final segment visually`() {
        val internal = AlbumId("external_primary", "DCIM/Camera/")
        val removable = AlbumId("card-a", "Pictures/Camera/")

        assertEquals("Camera", internal.ordinaryDisplayName())
        assertEquals("Camera", removable.ordinaryDisplayName())
    }

    @Test
    fun `empty provider path uses the exact volume as its simple name`() {
        assertEquals("card-a", AlbumId("card-a", "").ordinaryDisplayName())
    }
}
