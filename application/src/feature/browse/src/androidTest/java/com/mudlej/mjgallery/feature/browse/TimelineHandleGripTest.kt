package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.HorizontalNavigationGesture
import com.mudlej.mjgallery.design.LocalHorizontalNavigationGesture
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineHandleGripTest {
    @get:Rule val compose = createComposeRule()
    private val selections = AtomicInteger()
    private val contentTaps = AtomicInteger()
    private val navigationGesture = HorizontalNavigationGesture()

    @Test
    fun onlyTheThumbMovesTheTimelineAndOtherTouchesReachTheContent() {
        showHandle()
        val handle = compose.onNodeWithTag("timeline-scroll-handle").fetchSemanticsNode().boundsInRoot
        compose.onRoot().performTouchInput { click(Offset(handle.right - 8f, handle.bottom - 20f)) }
        compose.waitForIdle()
        assertEquals(0, selections.get())
        assertEquals(1, contentTaps.get())
    }

    @Test
    fun passingOverAWheelWithoutRestingDoesNotEnterWheelMode() {
        showHandle()
        val root = compose.onRoot()
        val thumb = compose.onNodeWithTag("timeline-scroll-thumb").fetchSemanticsNode().boundsInRoot
        root.performTouchInput { down(thumb.center) }
        compose.runOnIdle { assertTrue(navigationGesture.excluded) }
        val day = compose.onNodeWithTag("timeline-day-wheel").fetchSemanticsNode().boundsInRoot
        root.performTouchInput { moveTo(day.center) }
        compose.mainClock.advanceTimeBy(TimelineWheelHoldMillis / 2)
        root.performTouchInput { moveTo(thumb.center); up() }
        compose.onNodeWithTag("timeline-date-wheel-dismiss").assertDoesNotExist()
        compose.runOnIdle { assertEquals(false, navigationGesture.excluded) }
    }

    @Test
    fun theThumbStaysInWheelModeAndDraggingItReturnsToScrolling() {
        showHandle()
        val root = compose.onRoot()
        val thumb = compose.onNodeWithTag("timeline-scroll-thumb").fetchSemanticsNode().boundsInRoot
        root.performTouchInput { down(thumb.center) }
        val day = compose.onNodeWithTag("timeline-day-wheel").fetchSemanticsNode().boundsInRoot
        root.performTouchInput { moveTo(day.center) }
        compose.holdOnWheel()
        root.performTouchInput { up() }
        compose.onNodeWithTag("timeline-date-wheel-dismiss").assertExists()
        val pinnedThumb = compose.onNodeWithTag("timeline-scroll-thumb").fetchSemanticsNode().boundsInRoot

        val before = selections.get()
        root.performTouchInput {
            down(pinnedThumb.center)
            moveTo(pinnedThumb.center + Offset(0f, 120f))
        }
        compose.onNodeWithTag("timeline-date-wheel-dismiss").assertDoesNotExist()
        root.performTouchInput { up() }
        assertTrue(selections.get() > before)
        compose.onNodeWithTag("timeline-scroll-handle").assertExists()
    }

    @Test
    fun thumbAndWheelFollowSteadyDragWithoutJumping() {
        showHandle()
        val root = compose.onRoot()
        val start = compose.onNodeWithTag("timeline-scroll-thumb").fetchSemanticsNode().boundsInRoot.center
        root.performTouchInput { down(start) }
        for (step in 1..20) {
            root.performTouchInput { moveTo(start + Offset(0f, step * 8f), 16) }
            compose.waitForIdle()
            val thumb = compose.onNodeWithTag("timeline-scroll-thumb").fetchSemanticsNode().boundsInRoot.center
            assertEquals("Thumb tracks pointer at step $step", start.y + step * 8f, thumb.y, 1f)
        }
        root.performTouchInput { up() }
    }

    @Test
    fun enteringAWheelBeforeItsFirstLayoutStillActivatesWhileHeld() = quickWheelEntry(LayoutDirection.Ltr)

    @Test
    fun enteringAWheelBeforeItsFirstLayoutStillActivatesInRtl() = quickWheelEntry(LayoutDirection.Rtl)

    private fun quickWheelEntry(direction: LayoutDirection) {
        showHandle(direction)
        val root = compose.onRoot()
        for (column in listOf("day", "month", "year")) {
            val thumb = compose.onNodeWithTag("timeline-scroll-thumb").fetchSemanticsNode().boundsInRoot.center
            root.performTouchInput { down(thumb) }
            val wheel = compose.onNodeWithTag("timeline-$column-wheel").fetchSemanticsNode().boundsInRoot.center
            root.performTouchInput { up() }
            compose.onNodeWithTag("timeline-date-labels").assertDoesNotExist()

            compose.mainClock.autoAdvance = false
            root.performTouchInput {
                down(thumb)
                moveTo(wheel, 16)
            }
            compose.mainClock.advanceTimeBy(240)
            compose.onNodeWithTag("timeline-date-wheel-dismiss").assertDoesNotExist()
            compose.mainClock.advanceTimeBy(128)
            compose.onNodeWithTag("timeline-date-wheel-dismiss").assertExists()
            root.performTouchInput { up() }
            compose.mainClock.autoAdvance = true
            compose.onNodeWithTag("timeline-date-wheel-dismiss").performClick()
        }
    }

    private fun showHandle(direction: LayoutDirection = LayoutDirection.Ltr) {
        val navigation = timelineTestNavigation(
            (0L..40L).map { LocalDate.of(2026, 8, 31).toEpochDay() - it * 9 },
        )
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f),
                LocalLayoutDirection provides direction,
                LocalHorizontalNavigationGesture provides navigationGesture) {
                MjGalleryTheme {
                    Box(Modifier.width(360.dp).height(400.dp)) {
                        Box(Modifier.fillMaxSize().clickable { contentTaps.incrementAndGet() })
                        TimelineScrollHandle(
                            activeFraction = TimelineFractionMillionths(0),
                            navigation = navigation,
                            bottomOverlayClearanceDp = 0f,
                            onPositionSelected = { position, content, handle ->
                                selections.incrementAndGet()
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
