package com.mudlej.mjgallery.media

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class MediaCallbackFenceTest {
    @Test fun `only the current selection can publish callbacks`() {
        val fence = MediaCallbackFence()
        fence.advance()
        val first = fence.generation
        assertTrue(fence.accepts(first))
        fence.advance()
        val second = fence.generation
        assertFalse(fence.accepts(first))
        assertTrue(fence.accepts(second))
        fence.advance()
        assertFalse(fence.accepts(first))
        assertFalse(fence.accepts(second))
        assertTrue(fence.accepts(fence.generation))
    }

    @Test fun `close rejects queued completions and cannot be reopened`() {
        val fence = MediaCallbackFence()
        fence.advance()
        val pending = fence.generation
        fence.close()
        fence.close()
        assertFalse(fence.accepts(pending))
        fence.advance()
        assertFalse(fence.accepts(fence.generation))
    }
}
