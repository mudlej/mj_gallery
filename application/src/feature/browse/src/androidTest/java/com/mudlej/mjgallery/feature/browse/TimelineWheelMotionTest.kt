package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjGalleryTheme
import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class TimelineWheelMotionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun changingDateDuringARollKeepsTheLabelsMoving() {
        val selected = mutableIntStateOf(1)
        val navigation = timelineTestNavigation(
            (0L..20L).map { LocalDate.of(2026, 8, 31).toEpochDay() - it },
        )
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                MjGalleryTheme {
                    Box(Modifier.size(360.dp, 400.dp)) {
                        TimelineDateWheel(
                            date = navigation.date(selected.intValue), navigation = navigation,
                            dateFormatter = TimelineDateFormatter(Locale.US), interactionMode = TimelineScrollInteractionMode.DAY,
                            wheelHeight = 160.dp,
                            geometry = TimelineDateWheelGeometry(68.dp, 84.dp, 56.dp),
                            hitTargets = TimelineDateWheelHitTargets(),
                            onInteractionModeChanged = {}, onPhysicalStops = { _, _ -> 0 },
                            onMoveChronologically = { _, _ -> false }, onMovePhysically = { _, _ -> false },
                            onInteractionStarted = {}, onInteractionFinished = {}, modifier = Modifier,
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { selected.intValue = 2 }
        compose.mainClock.advanceTimeBy(64)
        val before = labelY()
        compose.mainClock.advanceTimeByFrame()
        val atRetarget = labelY()
        compose.runOnIdle { selected.intValue = 3 }
        compose.mainClock.advanceTimeByFrame()
        val next = labelY()
        compose.mainClock.advanceTimeByFrame()
        val after = labelY()
        val oldStep = before - atRetarget
        val newStep = next - after
        assertTrue("A rolling wheel must not stall on each new date: before=$oldStep after=$newStep " +
            "positions=$before,$atRetarget,$next,$after", oldStep > 0f && newStep >= oldStep * .5f)
    }

    private fun labelY() = compose.onNodeWithTag("timeline-day-wheel-step-2", useUnmergedTree = true)
        .fetchSemanticsNode().boundsInRoot.center.y
}
