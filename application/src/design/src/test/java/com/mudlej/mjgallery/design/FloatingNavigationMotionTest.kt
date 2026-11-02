package com.mudlej.mjgallery.design

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class FloatingNavigationMotionTest {
    @Test
    fun `indicator always resolves the latest measured icon bounds`() {
        val timeline = RootIndicatorBounds(8f, 8f, 112f, 64f)
        val albums = RootIndicatorBounds(116f, 8f, 220f, 64f)
        val bounds = mapOf(
            MjRootDestination.TIMELINE to timeline,
            MjRootDestination.ALBUMS to albums,
        )

        assertEquals(albums, resolveRootIndicatorTarget(MjRootDestination.ALBUMS, bounds))
        assertEquals(timeline, resolveRootIndicatorTarget(MjRootDestination.TIMELINE, bounds))
        assertNull(resolveRootIndicatorTarget(MjRootDestination.TRASH, bounds))
    }
}
