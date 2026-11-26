package com.mudlej.mjgallery.feature.browse

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ViewerReturnViewportTest {
    @Test fun `a fully visible returned row keeps the viewport unchanged`() {
        assertEquals(null, viewerReturnScrollOffset(140, 340, 0, 800, 200))
        assertEquals(null, viewerReturnScrollOffset(0, 200, 0, 800, 200))
    }

    @Test fun `clipped and offscreen rows prefer the middle of the viewport`() {
        assertEquals(-300, viewerReturnScrollOffset(700, 900, 0, 800, 200))
        assertEquals(-300, viewerReturnScrollOffset(null, null, 0, 800, 200))
        assertEquals(-250, viewerReturnScrollOffset(null, null, -50, 750, 200))
    }

    @Test fun `a row inside the band hidden by the expanded header is not visible`() {
        assertEquals(-250, viewerReturnScrollOffset(600, 800, 0, 800, 200, headerOffset = 100))
    }

    @Test fun `a row fully above the hidden band is visible`() {
        assertEquals(null, viewerReturnScrollOffset(140, 340, 0, 800, 200, headerOffset = 100))
        assertEquals(null, viewerReturnScrollOffset(500, 700, 0, 800, 200, headerOffset = 100))
    }

    @Test fun `no header offset keeps the old behaviour`() {
        assertEquals(null, viewerReturnScrollOffset(140, 340, 0, 800, 200, headerOffset = 0))
        assertEquals(-300, viewerReturnScrollOffset(700, 900, 0, 800, 200, headerOffset = 0))
    }
}
