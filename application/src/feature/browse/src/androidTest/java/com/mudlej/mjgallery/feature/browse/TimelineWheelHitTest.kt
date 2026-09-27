package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.design.MjGalleryTheme
import java.time.LocalDate
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineWheelHitTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun emptySpaceInsideWheelColumnsDoesNotPinButVisibleSelectionDoesInLtrAndRtl() {
        val direction = mutableStateOf(LayoutDirection.Ltr)
        showHandle(direction)
        for (layout in listOf(LayoutDirection.Ltr, LayoutDirection.Rtl)) {
            compose.runOnIdle { direction.value = layout }
            val root = compose.onRoot()
            val thumb = compose.onNodeWithTag("timeline-scroll-thumb").fetchSemanticsNode().boundsInRoot
            root.performTouchInput { down(thumb.center) }
            for (column in listOf("year", "month", "day")) {
                val bounds = compose.onNodeWithTag("timeline-$column-wheel").fetchSemanticsNode().boundsInRoot
                root.performTouchInput { moveTo(Offset(bounds.center.x, thumb.center.y)) }
                compose.onNodeWithTag("timeline-scroll-handle").assertExists()
                compose.onNodeWithTag("timeline-date-wheel-dismiss").assertDoesNotExist()
            }
            root.performTouchInput { up() }
            compose.onNodeWithTag("timeline-date-labels").assertDoesNotExist()

            root.performTouchInput { down(thumb.center) }
            val day = compose.onNodeWithTag("timeline-day-wheel").fetchSemanticsNode().boundsInRoot
            root.performTouchInput { moveTo(day.center) }
            compose.holdOnWheel()
            root.performTouchInput { up() }
            compose.onNodeWithTag("timeline-scroll-handle").assertDoesNotExist()
            compose.onNodeWithTag("timeline-date-wheel-dismiss").performClick()
        }
    }

    @Test
    fun visibleNeighborPinsButEmptySpaceBesideItDoesNot() {
        showHandle(mutableStateOf(LayoutDirection.Ltr))
        val root = compose.onRoot()
        val thumb = compose.onNodeWithTag("timeline-scroll-thumb").fetchSemanticsNode().boundsInRoot
        root.performTouchInput { down(thumb.center) }
        val year = compose.onNodeWithTag("timeline-year-wheel").fetchSemanticsNode().boundsInRoot
        val neighbor = compose.onNodeWithTag("timeline-year-wheel-step-1", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        root.performTouchInput { moveTo(Offset(year.right - 1f, neighbor.center.y)) }
        compose.onNodeWithTag("timeline-scroll-handle").assertExists()
        val liveNeighbor = compose.onNodeWithTag("timeline-year-wheel-step-1", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        root.performTouchInput { moveTo(liveNeighbor.center) }
        compose.holdOnWheel()
        root.performTouchInput { up() }
        compose.onNodeWithTag("timeline-scroll-handle").assertDoesNotExist()
        compose.onNodeWithTag("timeline-date-wheel-dismiss").assertExists()
    }

    private fun showHandle(direction: MutableState<LayoutDirection>) {
        val navigation = timelineTestNavigation(
            listOf("2026-08-31", "2025-08-31", "2024-08-31").map { LocalDate.parse(it).toEpochDay() },
        )
        compose.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(1f),
                LocalLayoutDirection provides direction.value,
            ) {
                MjGalleryTheme {
                    Box(Modifier.width(360.dp).height(400.dp)) {
                        TimelineScrollHandle(
                            activeFraction = TimelineFractionMillionths(0),
                            navigation = navigation,
                            bottomOverlayClearanceDp = 0f,
                            onPositionSelected = { position, content, handle ->
                                timelineTestRequest(position, content, handle)
                            },
                            modifier = Modifier.align(Alignment.CenterEnd),
                        )
                    }
                }
            }
        }
    }
}
