package com.mudlej.mjgallery.feature.browse

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.domain.media.TimelineDirection
import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineDateWheelMotionTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun heldDayDragMovesLabelsWithFingerInBothDirections() {
        val configuration = Configuration(
            InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration,
        ).apply { setLocale(Locale.US) }
        val selectedDays = mutableListOf<String>()
        val navigation = timelineTestNavigation(
            epochDays = listOf(
                LocalDate.of(2026, 8, 29).toEpochDay(),
                LocalDate.of(2026, 8, 30).toEpochDay(),
                LocalDate.of(2026, 8, 31).toEpochDay(),
            ),
            direction = TimelineDirection.OLDEST_FIRST,
        )
        compose.setContent {
            CompositionLocalProvider(
                LocalConfiguration provides configuration,
                LocalDensity provides Density(1f),
                LocalLayoutDirection provides LayoutDirection.Ltr,
            ) {
                MjGalleryTheme {
                    Box(Modifier.width(360.dp).height(360.dp)) {
                        TimelineScrollHandle(
                            activeFraction = TimelineFractionMillionths(500_000),
                            navigation = navigation,
                            navigationRequest = timelineTestRequest(
                                navigation.dateTarget(0),
                                navigation.fraction(0),
                                0.5f,
                            ),
                            bottomOverlayClearanceDp = 0f,
                            onPositionSelected = { position, content, handle ->
                                selectedDays += LocalDate.ofEpochDay(position.epochDay).dayOfMonth.toString()
                                timelineTestRequest(position, content, handle)
                            },
                            modifier = Modifier.align(Alignment.CenterEnd),
                        )
                    }
                }
            }
        }
        val root = compose.onRoot()
        val thumb = compose.onNodeWithTag("timeline-scroll-thumb").fetchSemanticsNode().boundsInRoot
        root.performTouchInput { down(thumb.center) }
        val transientDay = compose.onNodeWithTag("timeline-day-wheel").fetchSemanticsNode().boundsInRoot
        root.performTouchInput { moveTo(transientDay.center) }
        compose.holdOnWheel()
        root.performTouchInput { up() }
        val dayCenter = compose.onNodeWithTag("timeline-day-wheel").fetchSemanticsNode().boundsInRoot.center
        root.performTouchInput { down(dayCenter) }
        val movingFrames = mutableListOf<RenderedWheelFrame>()
        val settledFrames = mutableListOf<RenderedWheelFrame>()
        val acceptedFrames = mutableListOf<List<String>>()
        compose.mainClock.autoAdvance = false
        try {
            listOf(-24f, -48f, -24f, 0f).forEach { displacement ->
                root.performTouchInput {
                    moveTo(dayCenter + Offset(0f, displacement))
                }
                acceptedFrames += selectedDays.toList()
                compose.mainClock.advanceTimeBy(70)
                movingFrames += renderedSelectedDay()
                compose.mainClock.advanceTimeBy(130)
                settledFrames += renderedSelectedDay()
            }
        } finally {
            compose.mainClock.autoAdvance = true
            root.performTouchInput { up() }
        }

        val expectedDays = listOf("30", "31", "30", "29")
        assertEquals(expectedDays, selectedDays)
        assertEquals("accepted frames=$acceptedFrames", expectedDays, movingFrames.map { it.label })
        val renderedSelections = movingFrames.zip(settledFrames)
        renderedSelections.forEachIndexed { index, (moving, settled) ->
            assertEquals(moving.label, settled.label)
            val fingerDirection = if (index < 2) -1f else 1f
            assertTrue(
                "Day ${moving.label} must move with the finger ($fingerDirection): " +
                    "moving=${moving.centerYInWheel}, settled=${settled.centerYInWheel}",
                (settled.centerYInWheel - moving.centerYInWheel) * fingerDirection > 4f,
            )
        }
    }

    @Test
    fun heldDayBurstAcceptsLatestInputBeforeRecomposition() {
        val configuration = Configuration(
            InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration,
        ).apply { setLocale(Locale.US) }
        val selectedDays = mutableListOf<String>()
        val navigation = timelineTestNavigation(
            epochDays = listOf(
                LocalDate.of(2026, 8, 29).toEpochDay(),
                LocalDate.of(2026, 8, 30).toEpochDay(),
                LocalDate.of(2026, 8, 31).toEpochDay(),
            ),
            direction = TimelineDirection.OLDEST_FIRST,
        )
        compose.setContent {
            CompositionLocalProvider(
                LocalConfiguration provides configuration,
                LocalDensity provides Density(1f),
                LocalLayoutDirection provides LayoutDirection.Ltr,
            ) {
                MjGalleryTheme {
                    Box(Modifier.width(360.dp).height(360.dp)) {
                        TimelineScrollHandle(
                            activeFraction = TimelineFractionMillionths(500_000),
                            navigation = navigation,
                            navigationRequest = timelineTestRequest(
                                navigation.dateTarget(0),
                                navigation.fraction(0),
                                0.5f,
                            ),
                            bottomOverlayClearanceDp = 0f,
                            onPositionSelected = { position, content, handle ->
                                selectedDays += LocalDate.ofEpochDay(position.epochDay)
                                    .dayOfMonth.toString()
                                timelineTestRequest(
                                    position,
                                    content,
                                    handle,
                                    selectedDays.size.toLong(),
                                )
                            },
                            modifier = Modifier.align(Alignment.CenterEnd),
                        )
                    }
                }
            }
        }
        val root = compose.onRoot()
        val thumb = compose.onNodeWithTag("timeline-scroll-thumb").fetchSemanticsNode().boundsInRoot
        root.performTouchInput { down(thumb.center) }
        val transientDay = compose.onNodeWithTag("timeline-day-wheel").fetchSemanticsNode().boundsInRoot
        root.performTouchInput { moveTo(transientDay.center) }
        compose.holdOnWheel()
        root.performTouchInput { up() }
        val dayCenter = compose.onNodeWithTag("timeline-day-wheel").fetchSemanticsNode().boundsInRoot.center
        compose.mainClock.autoAdvance = false
        root.performTouchInput { down(dayCenter) }
        try {
            root.performTouchInput {
                moveTo(dayCenter + Offset(0f, -24f))
                moveTo(dayCenter + Offset(0f, -48f))
            }
            assertEquals(
                "Both callbacks must be accepted before a frame can publish owner state",
                listOf("30", "31"),
                selectedDays,
            )

            compose.mainClock.advanceTimeBy(200)
            assertEquals("31", renderedSelectedDay().label)
        } finally {
            compose.mainClock.autoAdvance = true
            root.performTouchInput { up() }
        }
    }

    @Test
    fun heldDayDragSurvivesADataBackedColumnIdentityChange() {
        val selectedDays = mutableListOf<Int>()
        val august29 = LocalDate.of(2026, 8, 29)
        val navigation = mutableStateOf(
            timelineTestNavigation(
                listOf(august29.minusDays(1), august29, august29.plusDays(1)).map(LocalDate::toEpochDay),
                TimelineDirection.OLDEST_FIRST,
            ),
        )
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                MjGalleryTheme {
                    Box(Modifier.width(360.dp).height(360.dp)) {
                        TimelineScrollHandle(
                            activeFraction = TimelineFractionMillionths(500_000),
                            navigation = navigation.value,
                            navigationRequest = timelineTestRequest(
                                navigation.value.dateTarget(1),
                                navigation.value.fraction(1),
                                0.5f,
                            ),
                            bottomOverlayClearanceDp = 0f,
                            onPositionSelected = { position, content, handle ->
                                selectedDays += LocalDate.ofEpochDay(position.epochDay).dayOfMonth
                                timelineTestRequest(position, content, handle, selectedDays.size.toLong())
                            },
                            modifier = Modifier.align(Alignment.CenterEnd),
                        )
                    }
                }
            }
        }
        val root = compose.onRoot()
        val thumb = compose.onNodeWithTag("timeline-scroll-thumb").fetchSemanticsNode().boundsInRoot
        root.performTouchInput { down(thumb.center) }
        val transientDay = compose.onNodeWithTag("timeline-day-wheel").fetchSemanticsNode().boundsInRoot
        root.performTouchInput { moveTo(transientDay.center) }
        compose.holdOnWheel()
        root.performTouchInput { up() }
        val day = compose.onNodeWithTag("timeline-day-wheel").fetchSemanticsNode().boundsInRoot.center
        root.performTouchInput { down(day) }
        root.performTouchInput { moveTo(day + Offset(0f, -24f)) }
        compose.runOnIdle {
            navigation.value = timelineTestNavigation(
                listOf(august29, august29.plusDays(1), august29.plusDays(2)).map(LocalDate::toEpochDay),
                TimelineDirection.OLDEST_FIRST,
            )
        }
        root.performTouchInput { moveTo(day + Offset(0f, -48f)) }
        root.performTouchInput { up() }

        assertEquals(listOf(30, 31), selectedDays)
    }

    private fun renderedSelectedDay(): RenderedWheelFrame {
        val wheel = compose.onNodeWithTag("timeline-day-wheel").fetchSemanticsNode()
        val selectedLabel = wheel.config[SemanticsProperties.StateDescription]
        val selectedNodes = compose.onAllNodes(
            SemanticsMatcher("rendered selected day $selectedLabel") { node ->
                node.config.getOrElse(SemanticsProperties.TestTag) { "" }
                    .startsWith("timeline-day-wheel-step-") &&
                    node.config.getOrElse(SemanticsProperties.Text) { emptyList() }
                        .singleOrNull()?.text == selectedLabel
            },
            useUnmergedTree = true,
        ).fetchSemanticsNodes()
        assertEquals("Selected day must have one rendered representation", 1, selectedNodes.size)
        return RenderedWheelFrame(
            label = selectedLabel,
            centerYInWheel = selectedNodes.single().boundsInRoot.center.y - wheel.boundsInRoot.top,
        )
    }

    private data class RenderedWheelFrame(
        val label: String,
        val centerYInWheel: Float,
    )
}
