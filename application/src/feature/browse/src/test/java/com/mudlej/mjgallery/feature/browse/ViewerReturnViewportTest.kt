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
}
