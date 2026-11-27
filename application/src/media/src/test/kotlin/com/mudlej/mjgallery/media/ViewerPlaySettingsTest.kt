package com.mudlej.mjgallery.media

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ViewerPlaySettingsTest {
    @Test fun `an animation plays by itself unless autoplay is off`() {
        val intent = AnimationPlayIntent()
        intent.selected()
        assertTrue(intent.wanted)
        assertFalse(intent.awaiting)
    }

    @Test fun `without autoplay each selected animation waits for its first play`() {
        val intent = AnimationPlayIntent().apply { autoplay = false }
        intent.selected()
        assertFalse(intent.wanted)
        assertTrue(intent.awaiting)
        intent.set(false)
        assertTrue(intent.awaiting)
        intent.set(true)
        assertTrue(intent.wanted)
        assertFalse(intent.awaiting)
        intent.set(false)
        assertFalse(intent.wanted)
        assertFalse(intent.awaiting)
        intent.selected()
        assertFalse(intent.wanted)
        assertTrue(intent.awaiting)
    }

    @Test fun `a double tap zooms to the chosen scale within the pinch limit`() {
        assertEquals(2f, doubleTapTarget(2f))
        assertEquals(3f, doubleTapTarget(3f))
        assertEquals(4f, doubleTapTarget(4f))
        assertEquals(DOUBLE_TAP_ZOOM, doubleTapTarget(0.5f))
        assertEquals(MAXIMUM_ZOOM, doubleTapTarget(20f))
        assertEquals(8f, MAXIMUM_ZOOM)
    }
}
