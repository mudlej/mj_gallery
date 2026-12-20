package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelineDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineProportionalScrollTest {
    @get:Rule val compose = createComposeRule()

    @Test fun heldHandleIsProportionalAcrossDateBoundariesInBothLayoutDirections() {
        val direction = mutableStateOf(LayoutDirection.Ltr)
        val request = mutableStateOf<TimelineNavigationRequest?>(null)
        val index = TimelineDayIndex.Builder(REVISION, "UTC").apply {
            repeat(8) { append(DEFAULT_DAY - 7 + it, 31) }
        }.build()
        val navigation = TimelineNavigation(index, TimelineDirection.NEWEST_FIRST, 3, 116f, 500f, 2f, 2f, 44f, 2f)
        var sequence = 0L
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f), LocalLayoutDirection provides direction.value) {
                MjGalleryTheme {
                    Box(Modifier.width(360.dp).height(500.dp)) {
                        TimelineScrollHandle(
                            activeFraction = TimelineFractionMillionths(0), navigation = navigation,
                            navigationRequest = request.value, bottomOverlayClearanceDp = 0f,
                            onPositionSelected = { position, content, handle ->
                                TimelineNavigationRequest(++sequence, GENERATION, REVISION, position,
                                    contentFraction = content, handleFraction = handle).also { request.value = it }
                            }, modifier = Modifier.align(Alignment.CenterEnd),
                        )
                    }
                }
            }
        }
        for (layout in LayoutDirection.entries) {
            compose.runOnIdle { direction.value = layout }
            val handle = compose.onNodeWithTag("timeline-scroll-handle")
            val bounds = handle.fetchSemanticsNode().boundsInRoot
            val thumb = compose.onNodeWithTag("timeline-scroll-thumb").fetchSemanticsNode().boundsInRoot
            val travel = bounds.height - thumb.height
            val x = thumb.center.x - bounds.left
            handle.performTouchInput { down(thumb.center - bounds.topLeft) }
            try {
                for (step in (1..40) + (39 downTo 0)) {
                    val fraction = step / 40f
                    handle.performTouchInput { moveTo(Offset(x, thumb.height / 2 + travel * fraction)) }
                    compose.runOnIdle {
                        assertEquals("Held handle $layout at $fraction", fraction, request.value!!.contentFraction!!, 0.00001f)
                        val target = request.value!!.position
                        assertEquals(fraction, navigation.viewportFraction(target.globalOrdinal, target.header,
                            target.scrollOffset.toFloat()), 1f / navigation.maxScrollOffset)
                    }
                }
            } finally { handle.performTouchInput { up() } }
        }
    }

    @Test fun loadedGridTracksPhysicalDragAndReachesBothEndsBeforeRelease() = checkGrid(physical = true)
    @Test fun semanticProgressPlacesTheGridAtItsActualProportionalOffset() = checkGrid(physical = false)

    private fun checkGrid(physical: Boolean) {
        val fixture = TimelineScreenFixture(compose)
        val counts = listOf(31, 7, 46, 22, 16, 37, 28)
        val days = counts.indices.map { DEFAULT_DAY - it }
        val index = TimelineDayIndex.Builder(REVISION, "UTC").apply {
            days.indices.reversed().forEach { append(days[it], counts[it]) }
        }.build()
        val values = days.indices.flatMap { day ->
            val start = counts.take(day).sum()
            (0 until counts[day]).map { inDay -> fixture.item((start + inDay + 1).toLong(), start + inDay,
                epochDay = days[day], startsDay = inDay == 0) }
        }
        val state = mutableStateOf(fixture.content(itemCount = values.size).copy(navigationIndex = index))
        val callbacks = fixture.callbacks()
        fixture.setTimeline(state.value, values, callbacks, modifier = Modifier.width(359.dp).height(500.dp),
            density = Density(1f), observableState = state)
        val handle = compose.onNodeWithTag("timeline-scroll-handle")
        val handleBounds = handle.fetchSemanticsNode().boundsInRoot
        val thumb = compose.onNodeWithTag("timeline-scroll-thumb").fetchSemanticsNode().boundsInRoot
        val grid = compose.onNodeWithTag("timeline-grid").fetchSemanticsNode().boundsInRoot
        val first = compose.onNodeWithContentDescription("1, item 1 of ${values.size}", substring = true).fetchSemanticsNode().boundsInRoot
        val secondRow = compose.onNodeWithContentDescription("4, item 4 of ${values.size}", substring = true).fetchSemanticsNode().boundsInRoot
        val rowPitch = secondRow.top - first.top
        val headerPitch = first.top - grid.top - 2f
        val dayOffsets = counts.runningFold(0f) { offset, count -> offset + headerPitch + ((count + 2) / 3) * rowPitch }
        val maxScroll = dayOffsets.last() + 2f - compose.onNodeWithTag("timeline-grid").fetchSemanticsNode().size.height
        val travel = handleBounds.height - thumb.height
        val x = thumb.center.x - handleBounds.left
        val rows = SemanticsMatcher("photo row") {
            it.config.getOrElse(SemanticsProperties.TestTag) { "" }.startsWith("timeline-row:")
        }
        compose.mainClock.autoAdvance = false
        if (physical) handle.performTouchInput { down(thumb.center - handleBounds.topLeft) }
        try {
            for (step in (1..20) + (19 downTo 0)) {
                val fraction = step / 20f
                if (physical) handle.performTouchInput { moveTo(Offset(x, thumb.height / 2 + travel * fraction)) }
                else handle.performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(fraction)) }
                compose.mainClock.advanceTimeByFrame()
                val placed = compose.onNodeWithTag("timeline-grid").fetchSemanticsNode().boundsInRoot
                val visible = compose.onAllNodes(rows).fetchSemanticsNodes().first {
                    it.boundsInRoot.top >= placed.top && it.boundsInRoot.bottom <= placed.bottom &&
                        it.boundsInRoot.height >= first.height - 1
                }
                val ordinal = visible.config[SemanticsProperties.TestTag].substringAfter(':').toInt()
                val day = days.indexOf(values[ordinal].epochDay)
                val row = (ordinal - counts.take(day).sum()) / 3
                val actualOffset = placed.top + 2 + dayOffsets[day] + headerPitch + row * rowPitch - visible.boundsInRoot.top
                assertEquals("Grid at $fraction while physical=$physical", fraction * maxScroll, actualOffset, 1.1f)
                if (fraction == 1f) compose.onNodeWithContentDescription("${values.size}, item ${values.size} of ${values.size}", substring = true).assertIsDisplayed()
                if (fraction == 0f) compose.onNodeWithContentDescription("1, item 1 of ${values.size}", substring = true).assertIsDisplayed()
                val currentThumb = compose.onNodeWithTag("timeline-scroll-thumb").fetchSemanticsNode().boundsInRoot
                assertEquals("Thumb at $fraction", fraction * travel, currentThumb.top - handleBounds.top, 1f)
            }
        } finally {
            if (physical) handle.performTouchInput { up() }
            compose.mainClock.autoAdvance = true
        }
    }
}
