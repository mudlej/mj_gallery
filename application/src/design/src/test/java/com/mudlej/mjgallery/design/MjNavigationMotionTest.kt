package com.mudlej.mjgallery.design

import androidx.compose.animation.core.SnapSpec
import androidx.compose.animation.core.TweenSpec
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MjNavigationMotionTest {
    @Test
    fun `indicator token is contracted and disabled motion snaps`() {
        assertTrue(MjMotion.NavigationPillDurationMillis in 240..280)

        val animated = MjMotion.navigationSpec<RootIndicatorBounds>(enabled = true)
        val disabled = MjMotion.navigationSpec<RootIndicatorBounds>(enabled = false)

        assertEquals(MjMotion.NavigationPillDurationMillis, (animated as TweenSpec<*>).durationMillis)
        assertTrue(disabled is SnapSpec<*>)
    }

    @Test
    fun `one indicator target follows latest selection and reverses to prior bounds`() {
        val timeline = RootIndicatorBounds(8f, 4f, 72f, 60f)
        val albums = RootIndicatorBounds(76f, 4f, 140f, 60f)
        val trash = RootIndicatorBounds(144f, 64f, 244f, 120f)
        val bounds = mapOf(
            MjRootDestination.TIMELINE to timeline,
            MjRootDestination.ALBUMS to albums,
            MjRootDestination.TRASH to trash,
        )

        assertEquals(albums, resolveRootIndicatorTarget(MjRootDestination.ALBUMS, bounds))
        assertEquals(trash, resolveRootIndicatorTarget(MjRootDestination.TRASH, bounds))
        assertEquals(albums, resolveRootIndicatorTarget(MjRootDestination.ALBUMS, bounds))
        assertNull(resolveRootIndicatorTarget(MjRootDestination.FOLDERS, bounds))
    }

    @Test
    fun `indicator vector preserves physical bounds for rtl and reflow motion`() {
        val physicalBounds = RootIndicatorBounds(144f, 64f, 244f, 120f)

        val vector = RootIndicatorBoundsVectorConverter.convertToVector(physicalBounds)

        assertEquals(physicalBounds, RootIndicatorBoundsVectorConverter.convertFromVector(vector))
    }

    @Test
    fun `single-row indicator maps logical destinations to physical rtl positions`() {
        val ltrTimeline = resolveSingleRowIndicatorTarget(
            selected = MjRootDestination.TIMELINE,
            layoutDirection = androidx.compose.ui.unit.LayoutDirection.Ltr,
            width = 352f,
            height = 72f,
            outerPadding = 8f,
            itemGap = 4f,
        )
        val rtlTimeline = resolveSingleRowIndicatorTarget(
            selected = MjRootDestination.TIMELINE,
            layoutDirection = androidx.compose.ui.unit.LayoutDirection.Rtl,
            width = 352f,
            height = 72f,
            outerPadding = 8f,
            itemGap = 4f,
        )
        val rtlAlbums = resolveSingleRowIndicatorTarget(
            selected = MjRootDestination.ALBUMS,
            layoutDirection = androidx.compose.ui.unit.LayoutDirection.Rtl,
            width = 352f,
            height = 72f,
            outerPadding = 8f,
            itemGap = 4f,
        )

        assertEquals(RootIndicatorBounds(8f, 8f, 72f, 64f), ltrTimeline)
        assertEquals(RootIndicatorBounds(280f, 8f, 344f, 64f), rtlTimeline)
        assertEquals(RootIndicatorBounds(212f, 8f, 276f, 64f), rtlAlbums)
    }

    @Test
    fun `root fade-through completes in contract and disabled phases snap`() {
        assertTrue(MjMotion.ContentFadeDurationMillis in 160..200)
        val outgoing = MjMotion.contentSpec<Float>(
            enabled = true,
            phase = MjMotion.ContentFadePhase.OUTGOING,
        ) as TweenSpec<*>
        val incoming = MjMotion.contentSpec<Float>(
            enabled = true,
            phase = MjMotion.ContentFadePhase.INCOMING,
        ) as TweenSpec<*>

        assertEquals(0, outgoing.delay)
        assertEquals(MjMotion.ContentFadeOutDurationMillis, outgoing.durationMillis)
        assertEquals(MjMotion.ContentFadeInDelayMillis, incoming.delay)
        assertEquals(MjMotion.ContentFadeInDurationMillis, incoming.durationMillis)
        assertEquals(MjMotion.ContentFadeDurationMillis, incoming.delay + incoming.durationMillis)
        assertTrue(
            MjMotion.contentSpec<Float>(false, MjMotion.ContentFadePhase.OUTGOING) is SnapSpec<*>,
        )
        assertTrue(
            MjMotion.contentSpec<Float>(false, MjMotion.ContentFadePhase.INCOMING) is SnapSpec<*>,
        )
    }
}
