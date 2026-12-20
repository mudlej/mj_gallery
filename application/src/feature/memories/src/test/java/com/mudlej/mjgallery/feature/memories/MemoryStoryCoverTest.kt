package com.mudlej.mjgallery.feature.memories

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MemoryStoryCoverTest {
    private var now = 0L
    private val photos = (1L..4L).map { storyTile(it) }

    @Test
    fun `covering stops advancing and uncovering lets it advance again`() {
        val story = MemoryStoryMachine({ now }, null, false).also { it.hostStarted() }
        story.window(null, storyWindow(photos, 0))
        story.displayed(photos[0].key)
        now = 1_000
        story.covered(true)
        assertTrue(story.state.playing)
        assertFalse(story.state.advancing)
        now = 10_000
        assertEquals(1_000, story.positionMillis())
        assertEquals(emptyList<StoryEffect>(), story.tick())
        story.covered(false)
        assertTrue(story.state.advancing)
        assertEquals(4_000L, story.stillRemainingMillis())
        now = 14_000
        story.tick()
        assertEquals(photos[1], story.state.item)
    }
}
