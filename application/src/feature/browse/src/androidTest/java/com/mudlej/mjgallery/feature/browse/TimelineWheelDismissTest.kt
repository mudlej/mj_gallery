package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.design.MjGalleryTheme
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineWheelDismissTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun closeButtonFitsBesideDayAndDismissesAtSmallWidthInLtrAndRtlWithLargeText() {
        val configuration = mutableStateOf(LayoutDirection.Ltr to 1f)
        val navigation = timelineTestNavigation(
            listOf("2026-08-31", "2026-08-30", "2026-08-29").map { LocalDate.parse(it).toEpochDay() },
        )
        compose.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(1f, configuration.value.second),
                LocalLayoutDirection provides configuration.value.first,
            ) {
                MjGalleryTheme {
                    Box(Modifier.width(320.dp).height(400.dp)) {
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
        for (direction in listOf(LayoutDirection.Ltr, LayoutDirection.Rtl)) {
            for (fontScale in listOf(1f, 2f)) {
                compose.runOnIdle { configuration.value = direction to fontScale }
                val root = compose.onRoot()
                val thumb = compose.onNodeWithTag("timeline-scroll-thumb").fetchSemanticsNode().boundsInRoot
                root.performTouchInput { down(thumb.center) }
                val day = compose.onNodeWithTag("timeline-day-wheel").fetchSemanticsNode().boundsInRoot
                root.performTouchInput { moveTo(day.center) }
                compose.holdOnWheel()
                root.performTouchInput { up() }
                val close = compose.onNodeWithTag("timeline-date-wheel-dismiss")
                    .assertIsDisplayed().assertHasClickAction()
                val bounds = close.fetchSemanticsNode().boundsInRoot
                assertEquals(48f, bounds.width, 0.5f)
                assertEquals(48f, bounds.height, 0.5f)
                assertEquals(day.center.y, bounds.center.y, 0.5f)
                assertTrue(
                    "Close must sit outside the day wheel with a gap in $direction at $fontScale",
                    if (direction == LayoutDirection.Ltr) bounds.right <= day.left - 3.5f
                    else bounds.left >= day.right + 3.5f,
                )
                root.performTouchInput { click(bounds.center) }
                compose.onNodeWithTag("timeline-date-labels").assertDoesNotExist()
                compose.onNodeWithTag("timeline-scroll-thumb").assertIsDisplayed()
            }
        }
    }
}
