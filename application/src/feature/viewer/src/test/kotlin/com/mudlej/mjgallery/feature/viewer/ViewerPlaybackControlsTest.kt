package com.mudlej.mjgallery.feature.viewer

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ViewerPlaybackControlsTest {
    @Test
    fun `a failed hidden player shows its centered retry target`() {
        val state = ViewerPlaybackControlsState(key = 1, failed = true, initialPlay = false)

        assertTrue(state.showsCenteredTarget(visible = false))
        assertFalse(state.showsCenteredTarget(visible = true))
    }

    @Test
    fun `a healthy hidden player keeps its controls hidden`() {
        val state = ViewerPlaybackControlsState(key = 1)

        assertFalse(state.showsCenteredTarget(visible = false))
        assertFalse(state.showsCenteredTarget(visible = true))
    }

    @Test
    fun `an unstarted player keeps its centered play target`() {
        val state = ViewerPlaybackControlsState(key = 1, failed = false, initialPlay = true)

        assertTrue(state.showsCenteredTarget(visible = false))
    }
}
