package com.mudlej.mjgallery.integration

import androidx.navigation3.runtime.NavEntry
import androidx.compose.ui.unit.IntRect
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.navigation.AlbumKey
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.navigation.AppNavKey
import com.mudlej.mjgallery.navigation.RootKey
import com.mudlej.mjgallery.navigation.SettingsKey
import com.mudlej.mjgallery.navigation.AboutKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlinx.coroutines.runBlocking

class RouteMotionTest {
    private val timeline = RootKey(RootDestination.TIMELINE)
    private val albums = RootKey(RootDestination.ALBUMS)

    @Test fun `deeper stacks push, shallower pop, root changes slide by navigation order`() {
        assertEquals(RouteMotionKind.PUSH, routeMotionKind(listOf(timeline), listOf(timeline, SettingsKey)))
        assertEquals(RouteMotionKind.POP, routeMotionKind(listOf(timeline, SettingsKey, AboutKey), listOf(timeline)))
        assertEquals(RouteMotionKind.FORWARD, routeMotionKind(listOf(timeline), listOf(albums)))
        assertEquals(RouteMotionKind.BACKWARD, routeMotionKind(listOf(albums), listOf(timeline)))
        assertNull(routeMotionKind(listOf(timeline, SettingsKey), listOf(timeline, AboutKey)))
        assertNull(routeMotionKind(listOf(timeline, SettingsKey), listOf(albums)))
        assertNull(routeMotionKind(listOf(timeline), listOf(timeline)))
    }

    @Test fun `pages shift only slightly, Back reverses the opening, and RTL mirrors`() {
        assertEquals(30 to 0, routeMotionOffsets(RouteMotionKind.PUSH, 0f, 1000, rtl = false))
        assertEquals(0 to 0, routeMotionOffsets(RouteMotionKind.PUSH, 1f, 1000, rtl = false))
        assertEquals(0 to 0, routeMotionOffsets(RouteMotionKind.POP, 0f, 1000, rtl = false))
        assertEquals(0 to 30, routeMotionOffsets(RouteMotionKind.POP, 1f, 1000, rtl = false))
        assertEquals(12 to 0, routeMotionOffsets(RouteMotionKind.FORWARD, 0.4f, 1000, rtl = false))
        assertEquals(-12 to 0, routeMotionOffsets(RouteMotionKind.BACKWARD, 0.4f, 1000, rtl = false))
        assertEquals(-30 to 0, routeMotionOffsets(RouteMotionKind.PUSH, 0f, 1000, rtl = true))
        assertTrue(RouteMotionKind.POP.outgoingOnTop())
    }

    @Test fun `the page on top fades over an opaque page beneath it`() {
        assertEquals(RouteMotionLooks(RouteLayerLook(0f), RouteLayerLook()), routeMotionLooks(RouteMotionKind.PUSH, 0f))
        assertEquals(RouteMotionLooks(RouteLayerLook(), RouteLayerLook()), routeMotionLooks(RouteMotionKind.PUSH, 1f))
        assertEquals(RouteMotionLooks(RouteLayerLook(), RouteLayerLook()), routeMotionLooks(RouteMotionKind.POP, 0f))
        assertEquals(0.7f, routeMotionLooks(RouteMotionKind.POP, 0.3f).outgoing.alpha, 1e-4f)
        assertEquals(0f, routeMotionLooks(RouteMotionKind.POP, 1f).outgoing.alpha)
        assertEquals(1f, routeMotionLooks(RouteMotionKind.FORWARD, 0.4f).outgoing.alpha)
        assertEquals(1f, routeMotionLooks(RouteMotionKind.FORWARD, 1f).incoming.alpha)
    }

    @Test fun `a released swipe settles by distance or fling and never beyond the ends`() {
        val fling = 1_000f
        assertEquals(RootDestination.ALBUMS, rootSwipeTarget(RootDestination.TIMELINE, -600f, 0f, 1000, fling, 56f))
        assertEquals(RootDestination.ALBUMS, rootSwipeTarget(RootDestination.TIMELINE, -60f, 0f, 1000, fling, 56f))
        assertNull(rootSwipeTarget(RootDestination.TIMELINE, -30f, 0f, 1000, fling, 56f))
        assertEquals(RootDestination.ALBUMS, rootSwipeTarget(RootDestination.TIMELINE, -100f, -1_500f, 1000, fling, 56f))
        assertNull(rootSwipeTarget(RootDestination.TIMELINE, -600f, 1_500f, 1000, fling, 56f))
        assertNull(rootSwipeTarget(RootDestination.TIMELINE, 600f, 0f, 1000, fling, 56f))
        assertEquals(RootDestination.FOLDERS, rootSwipeTarget(RootDestination.ALBUMS, -100f, -1_500f, 1000, fling, 56f))
        assertEquals(0f, rootSwipeOffset(RootDestination.TIMELINE, 300f, 1000))
        assertEquals(0f, rootSwipeOffset(RootDestination.entries.last(), -300f, 1000))
        assertEquals(-1000f, rootSwipeOffset(RootDestination.ALBUMS, -1_400f, 1000))
    }

    @Test fun `album push starts at its origin before the animation coroutine runs`() {
        val album = AlbumKey(AlbumId("external_primary", "Pictures/"))
        val navigation = NavigationTransitionOwner(listOf(albums)) { _, _ -> }
        val motion = RouteMotionState(navigation)
        val pane = IntRect(0, 0, 1000, 1000)
        val bounds = mapOf(navContentKey(albums) to pane, navContentKey(album) to pane)
        navigation.accept(listOf(albums, album))
        assertEquals(RootChromeFrame(), motion.rootChromeFrame(bounds))
    }

    @Test fun `each opening and return initializes its own position`() = runBlocking {
        val album = AlbumKey(AlbumId("external_primary", "Pictures/"))
        val navigation = NavigationTransitionOwner(listOf(albums)) { _, _ -> }
        val motion = RouteMotionState(navigation)
        val pane = IntRect(0, 0, 1000, 1000)
        val bounds = mapOf(navContentKey(albums) to pane, navContentKey(album) to pane)
        repeat(3) {
            navigation.accept(listOf(albums, album))
            assertEquals(RootChromeFrame(), motion.rootChromeFrame(bounds))
            val push = requireNotNull(navigation.state.transition).id
            motion.prepare(push)
            motion.progress.snapTo(.4f)
            assertEquals(RootChromeFrame(pane, .4f), motion.rootChromeFrame(bounds))
            motion.progress.snapTo(1f)
            navigation.animationFinished(push)
            navigation.accept(listOf(albums))
            assertEquals(RootChromeFrame(pane, 1f), motion.rootChromeFrame(bounds))
            val pop = requireNotNull(navigation.state.transition).id
            motion.prepare(pop)
            motion.progress.snapTo(1f)
            navigation.animationFinished(pop)
        }
    }

    @Test fun `predictive cancellation retains the current gesture position`() = runBlocking {
        val navigation = NavigationTransitionOwner(listOf(albums, SettingsKey)) { _, _ -> }
        val motion = RouteMotionState(navigation)
        val id = requireNotNull(navigation.beginPredictive())
        motion.prepare(id)
        motion.progress.snapTo(.6f)
        navigation.endPredictive(id, committed = false)
        assertEquals(.6f, motion.fraction)
    }

    @Test fun `content keys match the ones Navigation 3 derives`() {
        listOf<AppNavKey>(timeline, SettingsKey).forEach { key ->
            assertEquals(NavEntry(key) {}.contentKey, navContentKey(key))
        }
    }
}
