package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

@RunWith(AndroidJUnit4::class)
class TimelineContinuousScrollTest {
    @get:Rule val compose = createComposeRule()

    @Test fun blockedPageCannotHoldTheGridBehindTheHandle() = checkBlocked(LayoutDirection.Ltr, 1f)
    @Test fun blockedPageTracksEveryFrameInRtl() = checkBlocked(LayoutDirection.Rtl, 1f)
    @Test fun largeTextUsesTheActualHeaderGeometry() = checkBlocked(LayoutDirection.Rtl, 2f)

    private fun checkBlocked(direction: LayoutDirection, fontScale: Float) {
        val fixture = TimelineScreenFixture(compose)
        val initial = (0 until 60).map { fixture.item(it + 1L, it, startsDay = it == 0) }
        fixture.setTimeline(fixture.content(itemCount = 1_200), initial,
            modifier = Modifier.width(359.dp).height(500.dp), density = Density(1f, fontScale), layoutDirection = direction)
        val handle = compose.onNodeWithTag("timeline-scroll-handle")
        val bounds = handle.fetchSemanticsNode().boundsInRoot
        val thumb = compose.onNodeWithTag("timeline-scroll-thumb").fetchSemanticsNode().boundsInRoot
        val travel = bounds.height - thumb.height
        val grid = compose.onNodeWithTag("timeline-grid").fetchSemanticsNode().boundsInRoot
        val firstRow = compose.onNodeWithTag("timeline-row:0").fetchSemanticsNode().boundsInRoot
        val nextRow = compose.onNodeWithTag("timeline-row:3").fetchSemanticsNode().boundsInRoot
        val pitch = nextRow.top - firstRow.top
        val headerPitch = firstRow.top - grid.top - 2f
        val maximum = headerPitch + 400 * pitch + 2f - compose.onNodeWithTag("timeline-grid").fetchSemanticsNode().size.height
        val rows = SemanticsMatcher("photo row") {
            it.config.getOrElse(SemanticsProperties.TestTag) { "" }.startsWith("timeline-row:")
        }
        compose.mainClock.autoAdvance = false
        handle.performTouchInput { down(thumb.center - bounds.topLeft) }
        try {
            for (step in (1..20) + (19 downTo 0)) {
                val fraction = step / 20f
                handle.performTouchInput {
                    moveTo(Offset(thumb.center.x - bounds.left, thumb.height / 2 + travel * step / 20f))
                }
                compose.mainClock.advanceTimeByFrame()
                if (step > 0) compose.onNodeWithContentDescription("1, item 1 of 1200", substring = true).assertIsNotDisplayed()
                val placed = compose.onNodeWithTag("timeline-grid").fetchSemanticsNode().boundsInRoot
                val visible = compose.onAllNodes(rows).fetchSemanticsNodes().filter {
                    it.boundsInRoot.height >= firstRow.height - 1 &&
                        it.boundsInRoot.top >= placed.top && it.boundsInRoot.bottom <= placed.bottom
                }
                assertTrue("A real row must be laid out even with blocked media", visible.isNotEmpty())
                for (row in visible) {
                    val ordinal = row.config[SemanticsProperties.TestTag].substringAfter(':').toInt()
                    val offset = placed.top + 2 + headerPitch + (ordinal / 3) * pitch - row.boundsInRoot.top
                    assertEquals("Row placement on the frame after input $fraction", maximum * fraction, offset, 1.1f)
                }
                val actualThumb = compose.onNodeWithTag("timeline-scroll-thumb").fetchSemanticsNode().boundsInRoot
                assertEquals("Thumb and rows must share the same frame $fraction", travel * fraction,
                    actualThumb.top - bounds.top, 1f)
                compose.onNodeWithTag("timeline-target-loading").assertDoesNotExist()
            }
        } finally {
            handle.performTouchInput { up() }
            compose.mainClock.autoAdvance = true
        }
    }
}
