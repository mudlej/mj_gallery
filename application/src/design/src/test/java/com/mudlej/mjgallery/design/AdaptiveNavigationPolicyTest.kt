package com.mudlej.mjgallery.design

import androidx.compose.ui.unit.LayoutDirection
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AdaptiveNavigationPolicyTest {
    @Test
    fun `compact default-font strip uses exact bottom bounds when one-line labels fit`() {
        val decision = decision(width = 376f)

        assertEquals(MjNavigationLayout.BOTTOM_ROW, decision.layout)
        assertEquals(MjLayoutBounds(0f, 0f, 376f, 800f), decision.paneBounds)
        assertEquals(MjLayoutBounds(12f, 708f, 364f, 788f), decision.navigationBounds)
        assertEquals(MjLayoutBounds(0f, 0f, 376f, 696f), decision.contentBounds)
        assertEquals(MjLayoutBounds(12f, 616f, 364f, 696f), decision.backdropSampleBounds)
        assertNavigationInsidePane(decision)
        assertBackdropSamplesContentOnly(decision)
    }

    @Test
    fun `one-line label width pressure uses exact three-plus-two reflow bounds`() {
        val decision = decision(width = 375f)

        assertEquals(MjNavigationLayout.BOTTOM_REFLOW, decision.layout)
        assertEquals(MjLayoutBounds(12f, 640f, 363f, 788f), decision.navigationBounds)
        assertEquals(MjLayoutBounds(0f, 0f, 375f, 628f), decision.contentBounds)
        assertNavigationInsidePane(decision)
    }

    @Test
    fun `one-line label budget scales with the supported font scale`() {
        assertEquals(
            MjNavigationLayout.BOTTOM_REFLOW,
            decision(width = 471f, fontScale = 1.3f).layout,
        )
        assertEquals(
            MjNavigationLayout.BOTTOM_ROW,
            decision(width = 473f, fontScale = 1.3f).layout,
        )
    }

    @Test
    fun `one-point-three font keeps a single expanded bottom row`() {
        val decision = decision(width = 1200f, height = 900f, fontScale = 1.3f)

        assertEquals(MjNavigationLayout.BOTTOM_ROW, decision.layout)
        assertEquals(73.6f, decision.navigationItemHeightDp, 0.001f)
        assertBounds(MjLayoutBounds(12f, 798.4f, 1188f, 888f), decision.navigationBounds)
        assertBounds(MjLayoutBounds(0f, 0f, 1200f, 786.4f), decision.contentBounds)
        assertNavigationInsidePane(decision)
    }

    @Test
    fun `two-point-zero font uses exact expanded bottom reflow bounds`() {
        val decision = decision(width = 1000f, height = 900f, fontScale = 2f)

        assertEquals(MjNavigationLayout.BOTTOM_REFLOW, decision.layout)
        assertEquals(96f, decision.navigationItemHeightDp)
        assertEquals(MjLayoutBounds(12f, 676f, 988f, 888f), decision.navigationBounds)
        assertEquals(MjLayoutBounds(0f, 0f, 1000f, 664f), decision.contentBounds)
        assertNavigationInsidePane(decision)
    }

    @Test
    fun `expanded ltr retains detached bottom strip with start inset`() {
        val decision = decision(width = 840f, height = 900f, startInset = 16f)

        assertEquals(MjNavigationLayout.BOTTOM_ROW, decision.layout)
        assertEquals(MjLayoutBounds(16f, 0f, 840f, 900f), decision.paneBounds)
        assertEquals(MjLayoutBounds(28f, 808f, 828f, 888f), decision.navigationBounds)
        assertEquals(MjLayoutBounds(16f, 0f, 840f, 796f), decision.contentBounds)
        assertNavigationInsidePane(decision)
    }

    @Test
    fun `expanded rtl maps logical insets and retains bottom strip`() {
        val decision = decision(
            width = 1000f,
            height = 900f,
            direction = LayoutDirection.Rtl,
            startInset = 20f,
            endInset = 8f,
        )

        assertEquals(MjNavigationLayout.BOTTOM_ROW, decision.layout)
        assertEquals(MjLayoutBounds(8f, 0f, 980f, 900f), decision.paneBounds)
        assertEquals(MjLayoutBounds(20f, 808f, 968f, 888f), decision.navigationBounds)
        assertEquals(MjLayoutBounds(8f, 0f, 980f, 796f), decision.contentBounds)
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
        assertEquals(MjLayoutBounds(12f, 640f, 328f, 788f), decision.navigationBounds)
        assertEquals(MjLayoutBounds(0f, 0f, 340f, 628f), decision.contentBounds)
        assertEquals(
            listOf(
                MjLayoutBounds(0f, 0f, 340f, 628f),
                MjLayoutBounds(360f, 0f, 700f, 800f),
            ),
            decision.contentRegions,
        )
        assertEquals(MjLayoutBounds(12f, 480f, 328f, 628f), decision.backdropSampleBounds)
        assertNavigationInsidePane(decision)
        assertBackdropSamplesContentOnly(decision)
    }

    @Test
    fun `vertical hinge tie selects logical-start rtl pane for strip`() {
        val decision = decision(
            width = 700f,
            direction = LayoutDirection.Rtl,
            hinge = MjSeparatingHinge(MjHingeOrientation.VERTICAL, 340f, 360f),
        )

        assertEquals(MjNavigationLayout.BOTTOM_REFLOW, decision.layout)
        assertEquals(MjLayoutBounds(360f, 0f, 700f, 800f), decision.paneBounds)
        assertEquals(MjLayoutBounds(372f, 640f, 688f, 788f), decision.navigationBounds)
        assertEquals(
            listOf(
                MjLayoutBounds(360f, 0f, 700f, 628f),
                MjLayoutBounds(0f, 0f, 340f, 800f),
            ),
            decision.contentRegions,
        )
        assertEquals(MjLayoutBounds(372f, 480f, 688f, 628f), decision.backdropSampleBounds)
        assertNavigationInsidePane(decision)
        assertBackdropSamplesContentOnly(decision)
    }

    @Test
    fun `vertical hinge keeps expanded strip in one logical pane`() {
        val decision = decision(
            width = 1800f,
            height = 1000f,
            hinge = MjSeparatingHinge(MjHingeOrientation.VERTICAL, 880f, 920f),
        )

        assertEquals(MjNavigationLayout.BOTTOM_ROW, decision.layout)
        assertEquals(MjLayoutBounds(0f, 0f, 880f, 1000f), decision.paneBounds)
        assertEquals(MjLayoutBounds(12f, 908f, 868f, 988f), decision.navigationBounds)
        assertEquals(MjLayoutBounds(0f, 0f, 880f, 896f), decision.contentBounds)
        assertNavigationInsidePane(decision)
    }

    @Test
    fun `horizontal hinge always chooses exact safe lower band`() {
        val decision = decision(
            width = 600f,
            height = 800f,
            bottomInset = 20f,
            hinge = MjSeparatingHinge(MjHingeOrientation.HORIZONTAL, 620f, 640f),
        )

        assertEquals(MjNavigationLayout.BOTTOM_ROW, decision.layout)
        assertEquals(MjLayoutBounds(0f, 640f, 600f, 780f), decision.paneBounds)
        assertEquals(MjLayoutBounds(12f, 688f, 588f, 768f), decision.navigationBounds)
        assertEquals(MjLayoutBounds(0f, 640f, 600f, 676f), decision.contentBounds)
        assertEquals(
            listOf(
                MjLayoutBounds(0f, 0f, 600f, 620f),
                MjLayoutBounds(0f, 640f, 600f, 676f),
            ),
            decision.contentRegions,
        )
        assertTrue(decision.contentRegions.none { it.topDp < 640f && it.bottomDp > 620f })
        assertEquals(MjLayoutBounds(12f, 540f, 588f, 620f), decision.backdropSampleBounds)
        assertTrue(decision.navigationBounds.topDp >= 640f)
        assertBackdropSamplesContentOnly(decision)
        assertNavigationInsidePane(decision)
    }

    @Test
    fun `horizontal hinge keeps expanded high-font reflow below hinge and bottom inset`() {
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
        assertEquals(MjLayoutBounds(12f, 752f, 988f, 964f), decision.navigationBounds)
        assertEquals(MjLayoutBounds(0f, 320f, 1000f, 740f), decision.contentBounds)
        assertTrue(decision.navigationBounds.topDp >= 320f)
        assertNavigationInsidePane(decision)
    }

    @Test
    fun `rtl safe drawing insets exactly bound bottom strip and content`() {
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
        assertEquals(MjLayoutBounds(32f, 676f, 472f, 756f), decision.navigationBounds)
        assertEquals(MjLayoutBounds(20f, 24f, 484f, 664f), decision.contentBounds)
        assertNavigationInsidePane(decision)
    }

    @Test
    fun `horizontal hinge keeps compact header and ready body in the viable upper region`() {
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

        assertEquals(listOf(MjLayoutBounds(0f, 104f, 600f, 620f)), bodies)
        assertTrue(bodies.single().heightDp > 4 * MjSizes.minimumTouchTarget.value)
        assertEquals(
            MjLayoutBounds(12f, 540f, 588f, 620f),
            resolveMjBackdropSampleBounds(decision.navigationBounds, bodies),
        )
    }

    @Test
    fun `vertical hinge gives ready body both safe regions without navigation overlap`() {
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
                MjLayoutBounds(0f, 144f, 340f, 628f),
                MjLayoutBounds(360f, 0f, 700f, 800f),
            ),
            bodies,
        )
        assertTrue(bodies.none { it.overlaps(decision.navigationBounds) })
        assertTrue(bodies.none { it.leftDp < 360f && it.rightDp > 340f })
    }

    @Test
    fun `non-ready body selects one region that can retain a touch target`() {
        val bodies = resolveMjBodyRegions(
            layoutRegions = listOf(
                MjLayoutBounds(0f, 0f, 340f, 628f),
                MjLayoutBounds(360f, 0f, 700f, 800f),
            ),
            headerHeightDp = 144f,
            ready = false,
        )

        assertEquals(listOf(MjLayoutBounds(360f, 0f, 700f, 800f)), bodies)
        assertTrue(bodies.single().heightDp >= MjSizes.minimumTouchTarget.value)
        assertTrue(bodies.single().widthDp >= MjSizes.minimumTouchTarget.value)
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

    private fun assertBackdropSamplesContentOnly(decision: MjNavigationDecision) {
        val source = requireNotNull(decision.backdropSampleBounds)
        assertTrue(
            decision.contentRegions.any { region ->
                source.leftDp >= region.leftDp &&
                    source.topDp >= region.topDp &&
                    source.rightDp <= region.rightDp &&
                    source.bottomDp <= region.bottomDp
            },
        )
        assertTrue(
            source.rightDp <= decision.navigationBounds.leftDp ||
                source.leftDp >= decision.navigationBounds.rightDp ||
                source.bottomDp <= decision.navigationBounds.topDp ||
                source.topDp >= decision.navigationBounds.bottomDp,
        )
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
