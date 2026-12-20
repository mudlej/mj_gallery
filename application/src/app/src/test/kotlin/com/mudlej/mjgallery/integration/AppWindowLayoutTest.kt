package com.mudlej.mjgallery.integration

import androidx.compose.ui.unit.LayoutDirection
import com.mudlej.mjgallery.design.MjHingeOrientation
import com.mudlej.mjgallery.design.MjLayoutBounds
import com.mudlej.mjgallery.design.MjSafeInsets
import com.mudlej.mjgallery.design.MjSeparatingHinge
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class AppWindowLayoutTest {
    @Test fun `gate uses the full safe window without a separating hinge`() {
        LayoutDirection.entries.forEach { direction ->
            listOf(320f, 1000f).forEach { width ->
                listOf(1f, 2f).forEach { fontScale ->
                    val decision = resolveAppWindowLayout(width, 800f, fontScale, direction, insets, null)
                    val left = if (direction == LayoutDirection.Ltr) 12f else 20f
                    val right = width - if (direction == LayoutDirection.Ltr) 20f else 12f
                    assertEquals(MjLayoutBounds(left, 24f, right, 768f), decision.contentRegions.single().bounds)
                }
            }
        }
    }

    @Test fun `gate first region follows reading direction on a vertical hinge`() {
        val hinge = MjSeparatingHinge(MjHingeOrientation.VERTICAL, 340f, 360f)
        val ltr = resolveAppWindowLayout(700f, 800f, 2f, LayoutDirection.Ltr, insets, hinge)
        val rtl = resolveAppWindowLayout(700f, 800f, 2f, LayoutDirection.Rtl, insets, hinge)
        assertEquals(MjLayoutBounds(12f, 24f, 340f, 768f), ltr.contentRegions.first().bounds)
        assertEquals(MjLayoutBounds(360f, 24f, 688f, 768f), rtl.contentRegions.first().bounds)
    }

    @Test fun `gate first region follows reading direction on a zero-width vertical hinge`() {
        val hinge = MjSeparatingHinge(MjHingeOrientation.VERTICAL, 350f, 350f)
        val ltr = resolveAppWindowLayout(700f, 800f, 2f, LayoutDirection.Ltr, insets, hinge)
        val rtl = resolveAppWindowLayout(700f, 800f, 2f, LayoutDirection.Rtl, insets, hinge)
        assertEquals(2, ltr.contentRegions.size)
        assertEquals(MjLayoutBounds(12f, 24f, 350f, 768f), ltr.contentRegions.first().bounds)
        assertEquals(MjLayoutBounds(350f, 24f, 688f, 768f), rtl.contentRegions.first().bounds)
    }

    @Test fun `gate stays above a horizontal hinge in either direction`() {
        LayoutDirection.entries.forEach { direction ->
            val decision = resolveAppWindowLayout(700f, 800f, 2f, direction, insets,
                MjSeparatingHinge(MjHingeOrientation.HORIZONTAL, 340f, 360f))
            val region = decision.contentRegions.first().bounds
            assertEquals(24f, region.topDp)
            assertEquals(340f, region.bottomDp)
        }
    }

    @Test fun `measured transfer height preserves the physical RTL region across a zero-width vertical hinge`() {
        val hinge = MjSeparatingHinge(MjHingeOrientation.VERTICAL, 350f, 350f)
        listOf(0f, 32f, 160f, 240f).forEach { height ->
            val decision = resolveAppWindowLayout(700f, 800f, 1f, LayoutDirection.Rtl, insets, hinge,
                transferBarHeightDp = height)
            val region = resolveAppRouteLayout(decision).rootRegions.first().bounds
            assertEquals(350f, decision.safeBounds.leftDp + region.leftDp)
            assertEquals(338f, region.widthDp)
            assertEquals(800f - maxOf(32f, height), decision.safeBounds.bottomDp)
        }
    }

    @Test fun `measured transfer height reserves space once and preserves the physical RTL region`() {
        val hinge = MjSeparatingHinge(MjHingeOrientation.VERTICAL, 340f, 360f)
        listOf(0f, 32f, 160f, 240f).forEach { height ->
            val decision = resolveAppWindowLayout(700f, 800f, 1f, LayoutDirection.Rtl, insets, hinge,
                transferBarHeightDp = height)
            val region = resolveAppRouteLayout(decision).rootRegions.first().bounds
            assertEquals(360f, decision.safeBounds.leftDp + region.leftDp)
            assertEquals(328f, region.widthDp)
            assertEquals(800f - maxOf(32f, height), decision.safeBounds.bottomDp)
        }
    }

    private val insets = MjSafeInsets(startDp = 12f, topDp = 24f, endDp = 20f, bottomDp = 32f)
}
