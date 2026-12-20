package com.mudlej.mjgallery.design

import androidx.compose.ui.unit.LayoutDirection
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class AdaptiveNavigationPolicyTest {
    @Test fun `measured label height keeps both reflow rows inside the navigation surface`() {
        val result = resolveMjNavigationLayout(392f, 800f, 1.5f, LayoutDirection.Rtl, MjSafeInsets(), null,
            minimumItemHeightDp = 72f)
        assertEquals(72f, result.navigationItemHeightDp)
        assertTrue(result.navigationBounds.heightDp >= 72f * 2f)
        assertTrue(result.contentRegions.first().bottomOverlayClearanceDp >= result.navigationBounds.heightDp)
    }
    @Test
    fun `zero-width vertical hinge does not change whole-window width class`() {
        assertEquals(
            MjWindowWidthClass.MEDIUM,
            decision(
                width = 700f,
                startInset = 80f,
                endInset = 80f,
                hinge = MjSeparatingHinge(MjHingeOrientation.VERTICAL, 350f, 350f),
            ).windowWidthClass,
        )
    }

    @Test
    fun `whole-window width class uses standard boundaries`() {
        assertEquals(MjWindowWidthClass.COMPACT, resolveMjWindowWidthClass(599.99f))
        assertEquals(MjWindowWidthClass.MEDIUM, resolveMjWindowWidthClass(600f))
        assertEquals(MjWindowWidthClass.MEDIUM, resolveMjWindowWidthClass(839.99f))
        assertEquals(MjWindowWidthClass.EXPANDED, resolveMjWindowWidthClass(840f))
    }

    @Test
    fun `insets and hinges do not change whole-window width class`() {
        assertEquals(
            MjWindowWidthClass.MEDIUM,
            decision(
                width = 700f,
                startInset = 80f,
                endInset = 80f,
                hinge = MjSeparatingHinge(MjHingeOrientation.VERTICAL, 340f, 360f),
            ).windowWidthClass,
        )
        assertEquals(
            MjWindowWidthClass.EXPANDED,
            decision(
                width = 1000f,
                topInset = 40f,
                bottomInset = 40f,
                hinge = MjSeparatingHinge(MjHingeOrientation.HORIZONTAL, 480f, 520f),
            ).windowWidthClass,
        )
    }

    @Test
    fun `phone floating strip uses compact capped geometry`() {
        val decision = decision(width = 392f)

        assertEquals(MjNavigationLayout.BOTTOM_ROW, decision.layout)
        assertEquals(MjLayoutBounds(0f, 0f, 392f, 800f), decision.paneBounds)
        assertEquals(MjLayoutBounds(16f, 727f, 376f, 788f), decision.navigationBounds)
        assertEquals(MjLayoutBounds(0f, 0f, 392f, 715f), decision.contentBounds)
        assertEquals(
            listOf(MjRootLayoutRegion(MjLayoutBounds(0f, 0f, 392f, 800f), 85f)),
            decision.contentRegions,
        )
        assertNavigationInsidePane(decision)
    }

    @Test
    fun `panes narrower than a phone reflow the compact floating strip`() {
        val decision = decision(width = 359f)

        assertEquals(MjNavigationLayout.BOTTOM_REFLOW, decision.layout)
        assertEquals(MjLayoutBounds(16f, 676f, 343f, 788f), decision.navigationBounds)
        assertEquals(MjLayoutBounds(0f, 0f, 359f, 664f), decision.contentBounds)
        assertEquals(
            listOf(MjRootLayoutRegion(MjLayoutBounds(0f, 0f, 359f, 800f), 136f)),
            decision.contentRegions,
        )
        assertNavigationInsidePane(decision)
    }

    @Test
    fun `one-line label budget scales with the supported font scale`() {
        assertEquals(
            MjNavigationLayout.BOTTOM_REFLOW,
            decision(width = 415f, fontScale = 1.3f).layout,
        )
        assertEquals(
            MjNavigationLayout.BOTTOM_ROW,
            decision(width = 417f, fontScale = 1.3f).layout,
        )
    }

    @Test
    fun `one-point-three font keeps a single expanded bottom row`() {
        val decision = decision(width = 1200f, height = 900f, fontScale = 1.3f)

        assertEquals(MjNavigationLayout.BOTTOM_ROW, decision.layout)
        assertEquals(52.9f, decision.navigationItemHeightDp, 0.001f)
        assertBounds(MjLayoutBounds(390f, 823.1f, 810f, 888f), decision.navigationBounds)
        assertBounds(MjLayoutBounds(0f, 0f, 1200f, 811.1f), decision.contentBounds)
        assertNavigationInsidePane(decision)
    }

    @Test
    fun `one-point-five font on a wide pane reflows instead of widening past the strip cap`() {
        val decision = decision(width = 1200f, height = 900f, fontScale = 1.5f)

        assertEquals(MjNavigationLayout.BOTTOM_REFLOW, decision.layout)
        assertBounds(MjLayoutBounds(390f, 763f, 810f, 888f), decision.navigationBounds)
        assertBounds(MjLayoutBounds(0f, 0f, 1200f, 751f), decision.contentBounds)
        assertTrue(decision.navigationBounds.widthDp <= MjSizes.navigationMaximumWidth.value)
        assertNavigationInsidePane(decision)
    }

    @Test
    fun `one-point-seven font on a wide pane reflows instead of widening past the strip cap`() {
        val decision = decision(width = 1200f, height = 900f, fontScale = 1.7f)

        assertEquals(MjNavigationLayout.BOTTOM_REFLOW, decision.layout)
        assertBounds(MjLayoutBounds(390f, 757.8f, 810f, 888f), decision.navigationBounds)
        assertBounds(MjLayoutBounds(0f, 0f, 1200f, 745.8f), decision.contentBounds)
        assertTrue(decision.navigationBounds.widthDp <= MjSizes.navigationMaximumWidth.value)
        assertNavigationInsidePane(decision)
    }

    @Test
    fun `two-point-zero font uses exact expanded bottom reflow bounds`() {
        val decision = decision(width = 1000f, height = 900f, fontScale = 2f)

        assertEquals(MjNavigationLayout.BOTTOM_REFLOW, decision.layout)
        assertEquals(62f, decision.navigationItemHeightDp)
        assertEquals(MjLayoutBounds(290f, 750f, 710f, 888f), decision.navigationBounds)
        assertEquals(MjLayoutBounds(0f, 0f, 1000f, 738f), decision.contentBounds)
        assertNavigationInsidePane(decision)
    }

    @Test
    fun `expanded ltr centers the capped floating strip`() {
        val decision = decision(width = 840f, height = 900f, startInset = 16f)

        assertEquals(MjNavigationLayout.BOTTOM_ROW, decision.layout)
        assertEquals(MjLayoutBounds(16f, 0f, 840f, 900f), decision.paneBounds)
        assertEquals(MjLayoutBounds(218f, 827f, 638f, 888f), decision.navigationBounds)
        assertEquals(MjLayoutBounds(16f, 0f, 840f, 815f), decision.contentBounds)
        assertNavigationInsidePane(decision)
    }

    @Test
    fun `expanded rtl centers the capped floating strip within logical insets`() {
        val decision = decision(
            width = 1000f,
            height = 900f,
            direction = LayoutDirection.Rtl,
            startInset = 20f,
            endInset = 8f,
        )

        assertEquals(MjNavigationLayout.BOTTOM_ROW, decision.layout)
        assertEquals(MjLayoutBounds(8f, 0f, 980f, 900f), decision.paneBounds)
        assertEquals(MjLayoutBounds(284f, 827f, 704f, 888f), decision.navigationBounds)
        assertEquals(MjLayoutBounds(8f, 0f, 980f, 815f), decision.contentBounds)
        assertNavigationInsidePane(decision)
    }

    @Test
    fun `vertical hinge constrains compact strip to logical-start ltr pane`() {
        val decision = decision(
            width = 700f,
            hinge = MjSeparatingHinge(MjHingeOrientation.VERTICAL, 340f, 360f),
        )

        assertEquals(MjNavigationLayout.BOTTOM_REFLOW, decision.layout)
        assertEquals(MjLayoutBounds(0f, 0f, 340f, 800f), decision.paneBounds)
        assertEquals(MjLayoutBounds(16f, 676f, 324f, 788f), decision.navigationBounds)
        assertEquals(MjLayoutBounds(0f, 0f, 340f, 664f), decision.contentBounds)
        assertEquals(
            listOf(
                MjRootLayoutRegion(MjLayoutBounds(0f, 0f, 340f, 800f), 136f),
                MjRootLayoutRegion(MjLayoutBounds(360f, 0f, 700f, 800f), 0f),
            ),
            decision.contentRegions,
        )
        assertNavigationInsidePane(decision)
    }

    @Test
    fun `zero-width vertical hinge constrains compact strip to logical-start ltr pane`() {
        val decision = decision(
            width = 700f,
            hinge = MjSeparatingHinge(MjHingeOrientation.VERTICAL, 350f, 350f),
        )

        assertEquals(MjNavigationLayout.BOTTOM_REFLOW, decision.layout)
        assertEquals(MjLayoutBounds(0f, 0f, 350f, 800f), decision.paneBounds)
        assertEquals(MjLayoutBounds(16f, 676f, 334f, 788f), decision.navigationBounds)
        assertEquals(MjLayoutBounds(0f, 0f, 350f, 664f), decision.contentBounds)
        assertEquals(
            listOf(
                MjRootLayoutRegion(MjLayoutBounds(0f, 0f, 350f, 800f), 136f),
                MjRootLayoutRegion(MjLayoutBounds(350f, 0f, 700f, 800f), 0f),
            ),
            decision.contentRegions,
        )
        assertNavigationInsidePane(decision)
    }

    @Test
    fun `vertical hinge tie selects logical-start rtl pane for compact strip`() {
        val decision = decision(
            width = 700f,
            direction = LayoutDirection.Rtl,
            hinge = MjSeparatingHinge(MjHingeOrientation.VERTICAL, 340f, 360f),
        )

        assertEquals(MjNavigationLayout.BOTTOM_REFLOW, decision.layout)
        assertEquals(MjLayoutBounds(360f, 0f, 700f, 800f), decision.paneBounds)
        assertEquals(MjLayoutBounds(376f, 676f, 684f, 788f), decision.navigationBounds)
        assertEquals(
            listOf(
                MjRootLayoutRegion(MjLayoutBounds(360f, 0f, 700f, 800f), 136f),
                MjRootLayoutRegion(MjLayoutBounds(0f, 0f, 340f, 800f), 0f),
            ),
            decision.contentRegions,
        )
        assertNavigationInsidePane(decision)
    }

    @Test
    fun `zero-width vertical hinge tie selects logical-start rtl pane for compact strip`() {
        val decision = decision(
            width = 700f,
            direction = LayoutDirection.Rtl,
            hinge = MjSeparatingHinge(MjHingeOrientation.VERTICAL, 350f, 350f),
        )

        assertEquals(MjNavigationLayout.BOTTOM_REFLOW, decision.layout)
        assertEquals(MjLayoutBounds(350f, 0f, 700f, 800f), decision.paneBounds)
        assertEquals(MjLayoutBounds(366f, 676f, 684f, 788f), decision.navigationBounds)
        assertEquals(
            listOf(
                MjRootLayoutRegion(MjLayoutBounds(350f, 0f, 700f, 800f), 136f),
                MjRootLayoutRegion(MjLayoutBounds(0f, 0f, 350f, 800f), 0f),
            ),
            decision.contentRegions,
        )
        assertNavigationInsidePane(decision)
    }

    @Test
    fun `vertical hinge centers expanded compact strip in one pane`() {
        val decision = decision(
            width = 1800f,
            height = 1000f,
            hinge = MjSeparatingHinge(MjHingeOrientation.VERTICAL, 880f, 920f),
        )

        assertEquals(MjNavigationLayout.BOTTOM_ROW, decision.layout)
        assertEquals(MjLayoutBounds(0f, 0f, 880f, 1000f), decision.paneBounds)
        assertEquals(MjLayoutBounds(230f, 927f, 650f, 988f), decision.navigationBounds)
        assertEquals(MjLayoutBounds(0f, 0f, 880f, 915f), decision.contentBounds)
        assertNavigationInsidePane(decision)
    }

    @Test
    fun `zero-width vertical hinge centers expanded compact strip in one pane`() {
        val decision = decision(
            width = 1800f,
            height = 1000f,
            hinge = MjSeparatingHinge(MjHingeOrientation.VERTICAL, 900f, 900f),
        )

        assertEquals(MjNavigationLayout.BOTTOM_ROW, decision.layout)
        assertEquals(MjLayoutBounds(0f, 0f, 900f, 1000f), decision.paneBounds)
        assertEquals(MjLayoutBounds(240f, 927f, 660f, 988f), decision.navigationBounds)
        assertEquals(MjLayoutBounds(0f, 0f, 900f, 915f), decision.contentBounds)
        assertNavigationInsidePane(decision)
    }

    @Test
    fun `horizontal hinge centers compact strip in safe lower band`() {
        val decision = decision(
            width = 600f,
            height = 800f,
            bottomInset = 20f,
            hinge = MjSeparatingHinge(MjHingeOrientation.HORIZONTAL, 620f, 640f),
        )

        assertEquals(MjNavigationLayout.BOTTOM_ROW, decision.layout)
        assertEquals(MjLayoutBounds(0f, 640f, 600f, 780f), decision.paneBounds)
        assertEquals(MjLayoutBounds(90f, 707f, 510f, 768f), decision.navigationBounds)
        assertEquals(MjLayoutBounds(0f, 640f, 600f, 695f), decision.contentBounds)
        assertEquals(
            listOf(
                MjRootLayoutRegion(MjLayoutBounds(0f, 0f, 600f, 620f), 0f),
                MjRootLayoutRegion(MjLayoutBounds(0f, 640f, 600f, 780f), 85f),
            ),
            decision.contentRegions,
        )
        assertTrue(decision.contentRegions.none {
            it.bounds.topDp < 640f && it.bounds.bottomDp > 620f
        })
        assertTrue(decision.navigationBounds.topDp >= 640f)
        assertNavigationInsidePane(decision)
    }

    @Test
    fun `horizontal hinge keeps high-font compact reflow below hinge and inset`() {
        val decision = decision(
            width = 1000f,
            height = 1000f,
            fontScale = 2f,
            topInset = 40f,
            bottomInset = 24f,
            hinge = MjSeparatingHinge(MjHingeOrientation.HORIZONTAL, 300f, 320f),
        )

        assertEquals(MjNavigationLayout.BOTTOM_REFLOW, decision.layout)
        assertEquals(MjLayoutBounds(0f, 320f, 1000f, 976f), decision.paneBounds)
        assertEquals(MjLayoutBounds(290f, 826f, 710f, 964f), decision.navigationBounds)
        assertEquals(MjLayoutBounds(0f, 320f, 1000f, 814f), decision.contentBounds)
        assertTrue(decision.navigationBounds.topDp >= 320f)
        assertNavigationInsidePane(decision)
    }

    @Test
    fun `rtl safe drawing insets center compact strip and content`() {
        val decision = decision(
            width = 500f,
            height = 800f,
            direction = LayoutDirection.Rtl,
            startInset = 16f,
            topInset = 24f,
            endInset = 20f,
            bottomInset = 32f,
        )

        assertEquals(MjLayoutBounds(20f, 24f, 484f, 768f), decision.paneBounds)
        assertBounds(MjLayoutBounds(42f, 695f, 462f, 756f), decision.navigationBounds)
        assertEquals(MjLayoutBounds(20f, 24f, 484f, 683f), decision.contentBounds)
        assertNavigationInsidePane(decision)
    }

    @Test
    fun `horizontal hinge keeps full ready regions and exact overlay clearance`() {
        val decision = decision(
            width = 600f,
            height = 800f,
            bottomInset = 20f,
            hinge = MjSeparatingHinge(MjHingeOrientation.HORIZONTAL, 620f, 640f),
        )

        val bodies = resolveMjBodyRegions(
            layoutRegions = decision.contentRegions,
            headerHeightDp = 104f,
            ready = true,
        )

        assertEquals(
            listOf(
                MjRootLayoutRegion(MjLayoutBounds(0f, 104f, 600f, 620f), 0f),
                MjRootLayoutRegion(MjLayoutBounds(0f, 640f, 600f, 780f), 85f),
            ),
            bodies,
        )
        assertTrue(bodies.first().bounds.heightDp > 4 * MjSizes.minimumTouchTarget.value)
    }

    @Test
    fun `vertical hinge gives ready body both full safe regions with one overlay clearance`() {
        val decision = decision(
            width = 700f,
            hinge = MjSeparatingHinge(MjHingeOrientation.VERTICAL, 340f, 360f),
        )

        val bodies = resolveMjBodyRegions(
            layoutRegions = decision.contentRegions,
            headerHeightDp = 144f,
            ready = true,
        )

        assertEquals(
            listOf(
                MjRootLayoutRegion(MjLayoutBounds(0f, 144f, 340f, 800f), 136f),
                MjRootLayoutRegion(MjLayoutBounds(360f, 0f, 700f, 800f), 0f),
            ),
            bodies,
        )
        assertTrue(bodies.none { it.bounds.leftDp < 360f && it.bounds.rightDp > 340f })
    }

    @Test
    fun `zero-width vertical hinge gives ready body both touching safe regions with one overlay clearance`() {
        val decision = decision(
            width = 700f,
            hinge = MjSeparatingHinge(MjHingeOrientation.VERTICAL, 350f, 350f),
        )

        val bodies = resolveMjBodyRegions(
            layoutRegions = decision.contentRegions,
            headerHeightDp = 144f,
            ready = true,
        )

        assertEquals(
            listOf(
                MjRootLayoutRegion(MjLayoutBounds(0f, 144f, 350f, 800f), 136f),
                MjRootLayoutRegion(MjLayoutBounds(350f, 0f, 700f, 800f), 0f),
            ),
            bodies,
        )
        assertTrue(bodies.none { it.bounds.leftDp < 350f && it.bounds.rightDp > 350f })
    }

    @Test
    fun `vertical hinge body spans two regions across a separating hinge`() {
        val result = resolveMjVerticalHingeBody(
            layoutRegions = listOf(
                MjRootLayoutRegion(MjLayoutBounds(0f, 0f, 340f, 800f), 136f),
                MjRootLayoutRegion(MjLayoutBounds(360f, 0f, 700f, 800f), 0f),
            ),
            headerHeightDp = 144f,
        )

        assertEquals(
            MjRootLayoutRegion(MjLayoutBounds(0f, 144f, 700f, 800f), 136f) to MjVerticalHinge(340f, 360f),
            result,
        )
    }

    @Test
    fun `zero-width vertical hinge body spans touching regions`() {
        val result = resolveMjVerticalHingeBody(
            layoutRegions = listOf(
                MjRootLayoutRegion(MjLayoutBounds(0f, 0f, 350f, 800f), 136f),
                MjRootLayoutRegion(MjLayoutBounds(350f, 0f, 700f, 800f), 0f),
            ),
            headerHeightDp = 144f,
        )

        assertEquals(
            MjRootLayoutRegion(MjLayoutBounds(0f, 144f, 700f, 800f), 136f) to MjVerticalHinge(350f, 350f),
            result,
        )
    }

    @Test
    fun `vertical hinge body rejects overlapping regions`() {
        val result = resolveMjVerticalHingeBody(
            layoutRegions = listOf(
                MjRootLayoutRegion(MjLayoutBounds(0f, 0f, 360f, 800f), 0f),
                MjRootLayoutRegion(MjLayoutBounds(350f, 0f, 700f, 800f), 0f),
            ),
            headerHeightDp = 0f,
        )

        assertEquals(null, result)
    }

    @Test
    fun `vertical hinge rejects inverted bounds`() {
        assertThrows<IllegalArgumentException> { MjVerticalHinge(360f, 340f) }
    }

    @Test
    fun `body resolver filters regions shorter than the minimum height`() {
        val bodies = resolveMjBodyRegions(
            layoutRegions = listOf(
                MjRootLayoutRegion(MjLayoutBounds(0f, 0f, 340f, 184f), 0f),
                MjRootLayoutRegion(MjLayoutBounds(0f, 184f, 340f, 280f), 0f),
                MjRootLayoutRegion(MjLayoutBounds(0f, 280f, 700f, 800f), 0f),
            ),
            headerHeightDp = 104f,
            ready = true,
        )

        assertEquals(
            listOf(
                MjRootLayoutRegion(MjLayoutBounds(0f, 184f, 340f, 280f), 0f),
                MjRootLayoutRegion(MjLayoutBounds(0f, 280f, 700f, 800f), 0f),
            ),
            bodies,
        )
    }

    @Test
    fun `non-ready body selects one region that can retain a touch target`() {
        val bodies = resolveMjBodyRegions(
            layoutRegions = listOf(
                MjRootLayoutRegion(MjLayoutBounds(0f, 0f, 340f, 628f), 152f),
                MjRootLayoutRegion(MjLayoutBounds(360f, 0f, 700f, 800f), 0f),
            ),
            headerHeightDp = 144f,
            ready = false,
        )

        assertEquals(
            listOf(MjRootLayoutRegion(MjLayoutBounds(360f, 0f, 700f, 800f), 0f)),
            bodies,
        )
        assertTrue(bodies.single().bounds.heightDp >= MjSizes.minimumTouchTarget.value)
        assertTrue(bodies.single().bounds.widthDp >= MjSizes.minimumTouchTarget.value)
    }

    @Test
    fun `non-ready body picks one of two touching regions`() {
        val bodies = resolveMjBodyRegions(
            layoutRegions = listOf(
                MjRootLayoutRegion(MjLayoutBounds(0f, 0f, 350f, 628f), 152f),
                MjRootLayoutRegion(MjLayoutBounds(350f, 0f, 700f, 800f), 0f),
            ),
            headerHeightDp = 144f,
            ready = false,
        )

        assertEquals(
            listOf(MjRootLayoutRegion(MjLayoutBounds(350f, 0f, 700f, 800f), 0f)),
            bodies,
        )
    }

    private fun MjLayoutBounds.overlaps(other: MjLayoutBounds): Boolean =
        leftDp < other.rightDp &&
            rightDp > other.leftDp &&
            topDp < other.bottomDp &&
            bottomDp > other.topDp

    private fun assertNavigationInsidePane(decision: MjNavigationDecision) {
        assertTrue(decision.navigationBounds.leftDp >= decision.paneBounds.leftDp)
        assertTrue(decision.navigationBounds.topDp >= decision.paneBounds.topDp)
        assertTrue(decision.navigationBounds.rightDp <= decision.paneBounds.rightDp)
        assertTrue(decision.navigationBounds.bottomDp <= decision.paneBounds.bottomDp)
    }


    private fun assertBounds(expected: MjLayoutBounds, actual: MjLayoutBounds) {
        assertEquals(expected.leftDp, actual.leftDp, 0.001f)
        assertEquals(expected.topDp, actual.topDp, 0.001f)
        assertEquals(expected.rightDp, actual.rightDp, 0.001f)
        assertEquals(expected.bottomDp, actual.bottomDp, 0.001f)
    }

    private fun decision(
        width: Float,
        height: Float = 800f,
        fontScale: Float = 1f,
        direction: LayoutDirection = LayoutDirection.Ltr,
        startInset: Float = 0f,
        topInset: Float = 0f,
        endInset: Float = 0f,
        bottomInset: Float = 0f,
        hinge: MjSeparatingHinge? = null,
    ) = resolveMjNavigationLayout(
        widthDp = width,
        heightDp = height,
        fontScale = fontScale,
        layoutDirection = direction,
        safeInsets = MjSafeInsets(startInset, topInset, endInset, bottomInset),
        hinge = hinge,
    )
}
