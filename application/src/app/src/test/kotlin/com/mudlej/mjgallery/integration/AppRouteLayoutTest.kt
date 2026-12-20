package com.mudlej.mjgallery.integration

import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.LayoutDirection
import com.mudlej.mjgallery.design.MjHingeOrientation
import com.mudlej.mjgallery.design.MjLayoutBounds
import com.mudlej.mjgallery.design.MjSafeInsets
import com.mudlej.mjgallery.design.MjSeparatingHinge
import com.mudlej.mjgallery.design.resolveMjNavigationLayout
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.navigation.AlbumKey
import com.mudlej.mjgallery.navigation.FolderKey
import com.mudlej.mjgallery.navigation.RootKey
import com.mudlej.mjgallery.navigation.SettingsKey
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class AppRouteLayoutTest {
    private val root = RootKey(RootDestination.FOLDERS)
    private val folder = FolderKey(FolderId("external_primary", "Pictures/"))
    private val album = AlbumKey(AlbumId("external_primary", "Pictures/"))

    @Test fun `horizontal and vertical hinges keep each route inside its own host in either direction`() {
        MjHingeOrientation.entries.forEach { orientation ->
            LayoutDirection.entries.forEach { direction ->
                val decision = decision(orientation, direction)
                val layout = resolveAppRouteLayout(decision)
                assertEquals(decision.safeBounds, layout.sceneBounds)
                listOf(root, folder).forEach { assertEquals(decision.safeBounds, layout.boundsFor(it)) }
                listOf(SettingsKey, album).forEach { assertEquals(decision.paneBounds, layout.boundsFor(it)) }
                listOf(root, folder, SettingsKey, album).forEach { route ->
                    val local = layout.localBoundsFor(route)
                    assertTrue(local.leftDp >= 0 && local.topDp >= 0)
                    assertTrue(local.rightDp <= layout.sceneBounds.widthDp && local.bottomDp <= layout.sceneBounds.heightDp)
                }
                assertEquals(2, layout.folderRegions.size)
                assertTrue(layout.folderRegions.all { it.bottomOverlayClearanceDp == 0f })
                assertEquals(decision.contentRegions.map { it.bounds.leftDp - decision.safeBounds.leftDp },
                    layout.folderRegions.map { it.bounds.leftDp })
                assertEquals(decision.contentRegions.map { it.bounds.topDp - decision.safeBounds.topDp },
                    layout.folderRegions.map { it.bounds.topDp })
            }
        }
    }

    @Test fun `horizontal pane starts below the hinge while revealed root retains the upper band`() {
        val layout = resolveAppRouteLayout(decision(MjHingeOrientation.HORIZONTAL, LayoutDirection.Ltr))
        assertEquals(0f, layout.localBoundsFor(root).topDp)
        assertEquals(336f, layout.localBoundsFor(SettingsKey).topDp)
        assertEquals(0f, layout.folderRegions.first().bounds.topDp)
        assertEquals(336f, layout.folderRegions.last().bounds.topDp)
    }

    @Test fun `vertical RTL preserves logical reading order without translating an unrelated pane`() {
        val layout = resolveAppRouteLayout(decision(MjHingeOrientation.VERTICAL, LayoutDirection.Rtl))
        assertTrue(layout.folderRegions.first().bounds.leftDp > layout.folderRegions.last().bounds.leftDp)
        val settings = layout.localBoundsFor(SettingsKey)
        assertTrue(layout.folderRegions.any { it.bounds == settings })
        assertEquals(MjLayoutBounds(500f, 0f, 968f, 744f), layout.folderRegions.first().bounds)
        assertEquals(MjLayoutBounds(0f, 0f, 460f, 744f), layout.folderRegions.last().bounds)
        assertEquals(MjLayoutBounds(500f, 0f, 968f, 744f), settings)
        assertEquals(MjLayoutBounds(0f, 0f, 968f, 744f), layout.localBoundsFor(root))
        assertTrue(layout.folderRegions.all { it.bottomOverlayClearanceDp == 0f })
        assertTrue(layout.rootRegions.any { it.bottomOverlayClearanceDp > 0f })
    }

    @Test fun `push and Back keep the covering page's actual pane size and vertical origin`() {
        MjHingeOrientation.entries.forEach { orientation ->
            LayoutDirection.entries.forEach { direction ->
                val rtl = direction == LayoutDirection.Rtl
                val layout = resolveAppRouteLayout(decision(orientation, direction))
                val rootFrame = layout.localBoundsFor(root).toPixels(1f)
                val pane = layout.localBoundsFor(SettingsKey).toPixels(1f)
                listOf(0f, .5f, 1f).forEach { progress ->
                    val push = routeMotionFrames(RouteMotionKind.PUSH, progress, rootFrame, pane, rtl)
                    assertEquals(pane.top, push.incoming.top)
                    assertEquals(pane.width, push.incoming.width)
                    assertEquals(pane.height, push.incoming.height)
                    assertEquals(rootFrame.top, push.outgoing.top)
                    val pop = routeMotionFrames(RouteMotionKind.POP, progress, pane, rootFrame, rtl)
                    assertEquals(pane.top, pop.outgoing.top)
                    assertEquals(pane.width, pop.outgoing.width)
                    assertEquals(pane.height, pop.outgoing.height)
                    assertEquals(rootFrame.top, pop.incoming.top)
                }
            }
        }
    }

    @Test fun `pane coverage stays on the physical side of a vertical hinge in RTL`() {
        val root = IntRect(0, 0, 1000, 700)
        val rightPane = IntRect(520, 0, 1000, 700)
        val push = routeMotionFrames(RouteMotionKind.PUSH, .5f, root, rightPane, rtl = true)
        assertEquals(IntRect(513, 0, 993, 700), push.incoming)
        assertEquals(root, push.outgoing)
        val pop = routeMotionFrames(RouteMotionKind.POP, .5f, rightPane, root, rtl = true)
        assertTrue(pop.outgoing.left < rightPane.left && pop.outgoing.width == rightPane.width)
        assertEquals(root, pop.incoming)
    }

    private fun decision(orientation: MjHingeOrientation, direction: LayoutDirection) = resolveMjNavigationLayout(
        widthDp = 1000f, heightDp = 800f, fontScale = 1f, layoutDirection = direction,
        safeInsets = MjSafeInsets(startDp = 12f, topDp = 24f, endDp = 20f, bottomDp = 32f),
        hinge = MjSeparatingHinge(orientation, if (orientation == MjHingeOrientation.HORIZONTAL) 320f else 480f,
            if (orientation == MjHingeOrientation.HORIZONTAL) 360f else 520f),
    )
}
