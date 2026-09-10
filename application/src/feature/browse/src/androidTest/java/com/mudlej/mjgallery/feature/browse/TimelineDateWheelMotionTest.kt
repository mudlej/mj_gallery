package com.mudlej.mjgallery.feature.browse

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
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
    fun heldDayDragRendersDisplacementAcrossConsecutiveSelections() {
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
        val handle = compose.onNodeWithTag("timeline-scroll-handle")
        val handleBounds = handle.fetchSemanticsNode().boundsInRoot
        val pointerY = handleBounds.height / 2f

        handle.performTouchInput { down(Offset(center.x, pointerY)) }
        val movingFrames = mutableListOf<RenderedWheelFrame>()
        val settledFrames = mutableListOf<RenderedWheelFrame>()
        val acceptedFrames = mutableListOf<List<String>>()
        compose.mainClock.autoAdvance = false
        try {
            handle.performTouchInput { moveTo(Offset(-194f, pointerY)) }
            repeat(2) { selection ->
                handle.performTouchInput {
                    moveTo(Offset(-194f, pointerY + (selection + 1) * 24f))
                }
                acceptedFrames += selectedDays.toList()
                compose.mainClock.advanceTimeBy(70)
                movingFrames += renderedSelectedDay()
                compose.mainClock.advanceTimeBy(130)
                settledFrames += renderedSelectedDay()
            }
        } finally {
            compose.mainClock.autoAdvance = true
            handle.performTouchInput { up() }
        }

        assertEquals(listOf("30", "31"), selectedDays)
        assertEquals("accepted frames=$acceptedFrames", listOf("30", "31"), movingFrames.map { it.label })
        val renderedSelections = movingFrames.zip(settledFrames)
        renderedSelections.forEach { (moving, settled) ->
            assertEquals(moving.label, settled.label)
        }
        assertTrue(
            "Held selections stayed fixed instead of rolling toward center: " +
                renderedSelections.joinToString { (moving, settled) ->
                    "${moving.label}[moving=${moving.centerYInWheel}, " +
                        "settled=${settled.centerYInWheel}]"
                },
            renderedSelections.all { (moving, settled) ->
                moving.centerYInWheel > settled.centerYInWheel + 4f
            },
        )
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
        val handle = compose.onNodeWithTag("timeline-scroll-handle")
        val pointerY = handle.fetchSemanticsNode().boundsInRoot.height / 2f
        compose.mainClock.autoAdvance = false
        handle.performTouchInput { down(Offset(center.x, pointerY)) }
        try {
            handle.performTouchInput {
                moveTo(Offset(-194f, pointerY))
                moveTo(Offset(-194f, pointerY + 24f))
                moveTo(Offset(-194f, pointerY + 48f))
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
            handle.performTouchInput { up() }
        }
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
