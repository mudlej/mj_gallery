package com.mudlej.mjgallery.media

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OutsideVideoStartTest {
    @Test fun `tap opens paused without sound or audio focus`() {
        val state = OutsideVideoStart.TAP.startState()
        assertFalse(state.playWhenReady)
        assertFalse(state.muted)
        assertFalse(state.handlesAudioFocus)
    }

    @Test fun `autoplay muted starts playing silently without audio focus`() {
        val state = OutsideVideoStart.AUTOPLAY_MUTED.startState()
        assertTrue(state.playWhenReady)
        assertTrue(state.muted)
        assertFalse(state.handlesAudioFocus)
    }

    @Test fun `autoplay with sound starts playing with audio focus`() {
        val state = OutsideVideoStart.AUTOPLAY_SOUND.startState()
        assertTrue(state.playWhenReady)
        assertFalse(state.muted)
        assertTrue(state.handlesAudioFocus)
    }
}
