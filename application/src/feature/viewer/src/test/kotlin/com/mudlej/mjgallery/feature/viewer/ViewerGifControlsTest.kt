package com.mudlej.mjgallery.feature.viewer

import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.media.ViewerGifState
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ViewerGifControlsTest {
    private val key = MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull()!!
    private val other = MediaKey.create("external_primary", MediaKind.IMAGE, 2).getOrNull()!!

    @Test fun `an animation waiting behind its play target keeps the island visible`() {
        assertFalse(ViewerGifState(key = key, animated = true, awaitingPlay = true).controls(key))
        assertTrue(ViewerGifState(key = key, animated = true, playing = true).controls(key))
    }

    @Test fun `only the selected animation can hide the island`() {
        assertFalse(ViewerGifState(key = key, animated = null).controls(key))
        assertFalse(ViewerGifState(key = key, animated = false).controls(key))
        assertFalse(ViewerGifState(key = other, animated = true).controls(key))
    }
}
