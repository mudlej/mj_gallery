package com.mudlej.mjgallery.design

import androidx.compose.ui.unit.LayoutDirection
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class FloatingNavigationMotionTest {
    @Test
    fun `single-row indicator maps logical destinations across ltr and rtl`() {
        val ltrTimeline = resolveSingleRowIndicatorTarget(
            selected = MjRootDestination.TIMELINE,
            layoutDirection = LayoutDirection.Ltr,
            width = 352f,
            height = 68f,
            horizontalPadding = 8f,
            verticalPadding = 8f,
            itemGap = 4f,
        )
        val rtlTimeline = resolveSingleRowIndicatorTarget(
            selected = MjRootDestination.TIMELINE,
            layoutDirection = LayoutDirection.Rtl,
            width = 352f,
            height = 68f,
            horizontalPadding = 8f,
            verticalPadding = 8f,
            itemGap = 4f,
        )
        val rtlAlbums = resolveSingleRowIndicatorTarget(
            selected = MjRootDestination.ALBUMS,
            layoutDirection = LayoutDirection.Rtl,
            width = 352f,
            height = 68f,
            horizontalPadding = 8f,
            verticalPadding = 8f,
            itemGap = 4f,
        )

        assertEquals(RootIndicatorBounds(8f, 8f, 72f, 60f), ltrTimeline)
        assertEquals(RootIndicatorBounds(280f, 8f, 344f, 60f), rtlTimeline)
        assertEquals(RootIndicatorBounds(212f, 8f, 276f, 60f), rtlAlbums)
    }

    @Test
    fun `reflow indicator always resolves the latest measured destination`() {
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
