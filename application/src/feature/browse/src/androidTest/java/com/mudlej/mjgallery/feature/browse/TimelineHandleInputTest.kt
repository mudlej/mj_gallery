package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelineDirection
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineHandleInputTest {
    @get:Rule val compose = createComposeRule()
    private val fixture by lazy { TimelineScreenFixture(compose) }

    @Test
    fun newestFirstKeyboardDownSelectsAnEarlierDate() = with(fixture) {
        val selected = AtomicReference<TimelineDateTarget>()
        val epochDay = LocalDate.of(2026, 8, 30).toEpochDay()
        setTimeline(
            content(itemCount = 100_000).copy(
                navigationIndex = TimelineDayIndex.Builder(REVISION, "UTC").apply {
                    append(epochDay - 1, 50_000)
                    append(epochDay, 50_000)
                }.build(),
            ),
            listOf(item(1, 0, epochDay = epochDay, startsDay = true)),
            callbacks = callbacks(date = selected::set),
        )
        val handle = compose.onNodeWithTag("timeline-scroll-handle")
        handle.performSemanticsAction(SemanticsActions.RequestFocus)
        handle.performKeyInput {
            keyDown(Key.DirectionDown)
            keyUp(Key.DirectionDown)
        }

        assertEquals(TimelineDateTarget(epochDay - 1), selected.get())
    }

    @Test
    fun oldestFirstKeyboardDownSelectsALaterDate() = with(fixture) {
        val selected = AtomicReference<TimelineDateTarget>()
        val epochDay = LocalDate.of(2026, 8, 30).toEpochDay()
        setTimeline(
            content(itemCount = 100_000, direction = TimelineDirection.OLDEST_FIRST).copy(
                navigationIndex = TimelineDayIndex.Builder(REVISION, "UTC").apply {
                    append(epochDay, 50_000)
                    append(epochDay + 1, 50_000)
                }.build(),
            ),
            listOf(item(1, 0, epochDay = epochDay, startsDay = true)),
            callbacks = callbacks(date = selected::set),
        )
        val handle = compose.onNodeWithTag("timeline-scroll-handle")
        handle.performSemanticsAction(SemanticsActions.RequestFocus)
        handle.performKeyInput {
            keyDown(Key.DirectionDown)
            keyUp(Key.DirectionDown)
        }

        assertEquals(TimelineDateTarget(epochDay + 1), selected.get())
    }

    @Test
    fun explicitEarlierAccessibilityActionStaysChronologicalInOldestFirst() = with(fixture) {
        val selected = AtomicReference<TimelineDateTarget>()
        val epochDay = LocalDate.of(2026, 8, 30).toEpochDay()
        val earlierDay = androidx.test.platform.app.InstrumentationRegistry
            .getInstrumentation().targetContext
            .getString(R.string.browse_timeline_earlier_day)
        setTimeline(
            content(itemCount = 100_000, direction = TimelineDirection.OLDEST_FIRST).copy(
                navigationIndex = TimelineDayIndex.Builder(REVISION, "UTC").apply {
                    append(epochDay - 1, 50_000)
                    append(epochDay, 50_000)
                }.build(),
            ),
            listOf(item(1, 50_000, epochDay = epochDay, startsDay = true)),
            callbacks = callbacks(date = selected::set),
        )

        val earlierAction = compose.onNodeWithTag("timeline-scroll-handle")
            .fetchSemanticsNode().config[SemanticsActions.CustomActions]
            .single { action -> action.label == earlierDay }
        compose.runOnIdle { assertTrue(earlierAction.action()) }

        assertEquals(TimelineDateTarget(epochDay - 1), selected.get())
    }

    @Test
    fun singleActualDateKeepsSixDiscoverableActionsAndUnavailableMovementIsANoOp() = with(fixture) {
        val selected = AtomicReference<TimelineDateTarget>()
        setTimeline(
            content(itemCount = 1),
            listOf(item(1, 0, epochDay = DEFAULT_DAY, startsDay = true)),
            callbacks = callbacks(date = selected::set),
        )
        val handle = compose.onNodeWithTag("timeline-scroll-handle")
        val actions = handle.fetchSemanticsNode().config
            .getOrElse(SemanticsActions.CustomActions) { emptyList() }

        assertEquals(6, actions.size)
        assertEquals(
            0f,
            handle.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current,
        )
        compose.runOnIdle { actions.forEach { assertEquals(false, it.action()) } }
        handle.performSemanticsAction(SemanticsActions.RequestFocus)
        handle.performKeyInput {
            keyDown(Key.DirectionDown)
            keyUp(Key.DirectionDown)
        }
        assertEquals(null, selected.get())
    }

    @Test
    fun activeDayUpdateDoesNotCancelAnOngoingDateDrag() = with(fixture) {
        val initialDate = LocalDate.of(2026, 8, 30)
        val activeDay = mutableStateOf(initialDate.toEpochDay())
        compose.setContent {
            MjGalleryTheme {
                Box(Modifier.width(360.dp).height(360.dp)) {
                    TimelineScrollHandle(
                        activeFraction = TimelineFractionMillionths(500_000),
                        navigation = remember {
                            timelineTestNavigation(
                                listOf(initialDate.toEpochDay(), LocalDate.of(2000, 1, 1).toEpochDay()),
                            )
                        },
                        bottomOverlayClearanceDp = 0f,
                        onPositionSelected = { position, content, handle ->
                            timelineTestRequest(position, content, handle)
                        },
                        modifier = Modifier.align(Alignment.CenterEnd),
                    )
                }
            }
        }
        val handle = compose.onNodeWithTag("timeline-scroll-handle")
        val bounds = handle.fetchSemanticsNode().boundsInRoot
        val start = Offset(bounds.width / 2f, bounds.height / 2f)

        handle.performTouchInput { down(start) }
        compose.runOnIdle { activeDay.value = LocalDate.of(2000, 1, 1).toEpochDay() }
        compose.onNodeWithTag("timeline-date-labels").assertExists()
        handle.performTouchInput { up() }
        Unit
    }

    @Test
    fun grabbingThumbPreservesPointerOffsetAndStartsInteractionOnce() = with(fixture) {
        val interactionStarts = AtomicInteger()
        val fractionSelections = AtomicInteger()
        compose.setContent {
            MjGalleryTheme {
                Box(Modifier.width(360.dp).height(360.dp)) {
                    TimelineScrollHandle(
                        activeFraction = TimelineFractionMillionths(500_000),
                        navigation = remember { timelineTestNavigation(listOf(DEFAULT_DAY)) },
                        bottomOverlayClearanceDp = 0f,
                        onPositionSelected = { position, content, handle ->
                            timelineTestRequest(
                                position,
                                content,
                                handle,
                                fractionSelections.incrementAndGet().toLong(),
                            )
                        },
                        onInteractionStarted = { interactionStarts.incrementAndGet() },
                        modifier = Modifier.align(Alignment.CenterEnd),
                    )
                }
            }
        }
        val handle = compose.onNodeWithTag("timeline-scroll-handle")
        val handleBounds = handle.fetchSemanticsNode().boundsInRoot
        val thumbBefore = compose.onNodeWithTag("timeline-scroll-thumb").fetchSemanticsNode().boundsInRoot
        val down = Offset(
            x = handleBounds.width - 8f,
            y = thumbBefore.top - handleBounds.top + 5f,
        )

        handle.performTouchInput { down(down) }
        assertEquals(1, interactionStarts.get())
        assertEquals(0, fractionSelections.get())
        assertEquals(
            thumbBefore.top,
            compose.onNodeWithTag("timeline-scroll-thumb").fetchSemanticsNode().boundsInRoot.top,
            0.5f,
        )

        handle.performTouchInput { moveTo(down + Offset(0f, 16f)) }
        assertEquals(1, interactionStarts.get())
        assertTrue(fractionSelections.get() > 0)
        assertEquals(
            thumbBefore.top + 16f,
            compose.onNodeWithTag("timeline-scroll-thumb").fetchSemanticsNode().boundsInRoot.top,
            1f,
        )
        handle.performTouchInput { up() }
        Unit
    }

    @Test
    fun enteringEachVisibleWheelPinsPanelAndFinishesOriginalHandleGesture() {
        val starts = AtomicInteger()
        val finishes = AtomicInteger()
        compose.setContent {
            MjGalleryTheme {
                Box(Modifier.width(360.dp).height(360.dp)) {
                    TimelineScrollHandle(
                        activeFraction = TimelineFractionMillionths(500_000),
                        navigation = remember { timelineTestNavigation(DAY_STOPS) },
                        bottomOverlayClearanceDp = 0f,
                        onPositionSelected = { position, content, handle ->
                            timelineTestRequest(position, content, handle)
                        },
                        onInteractionStarted = { starts.incrementAndGet() },
                        onInteractionFinished = { finishes.incrementAndGet() },
                        modifier = Modifier.align(Alignment.CenterEnd),
                    )
                }
            }
        }
        val root = compose.onRoot()
        listOf("timeline-year-wheel", "timeline-month-wheel", "timeline-day-wheel").forEachIndexed { index, tag ->
            val thumb = compose.onNodeWithTag("timeline-scroll-thumb").fetchSemanticsNode().boundsInRoot
            root.performTouchInput { down(thumb.center) }
            val wheel = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
            root.performTouchInput { moveTo(wheel.center) }
            compose.holdOnWheel()

            compose.onNodeWithTag("timeline-scroll-handle").assertDoesNotExist()
            root.performTouchInput { up() }
            compose.onNodeWithTag("timeline-date-labels").assertExists()
            compose.onNodeWithTag("timeline-year-wheel").assertExists()
            compose.onNodeWithTag("timeline-month-wheel").assertExists()
            compose.onNodeWithTag("timeline-day-wheel").assertExists()
            assertEquals(index + 1, starts.get())
            assertEquals(index + 1, finishes.get())

            compose.onNodeWithTag("timeline-date-wheel-dismiss").performSemanticsAction(SemanticsActions.OnClick)
            compose.onNodeWithTag("timeline-scroll-handle").assertExists()
        }
    }

    @Test
    fun pinAfterVerticalScrubKeepsTheLivePanelPosition() {
        val navigation = timelineTestNavigation((0L..20L).map { DEFAULT_DAY - it })
        compose.setContent {
            MjGalleryTheme {
                Box(Modifier.width(360.dp).height(360.dp)) {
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
        val root = compose.onRoot()
        val thumb = compose.onNodeWithTag("timeline-scroll-thumb").fetchSemanticsNode().boundsInRoot
        root.performTouchInput { down(thumb.center) }
        root.performTouchInput { moveTo(Offset(thumb.center.x, 300f)) }
        val livePanel = compose.onNodeWithTag("timeline-date-labels").fetchSemanticsNode().boundsInRoot
        val day = compose.onNodeWithTag("timeline-day-wheel").fetchSemanticsNode().boundsInRoot

        root.performTouchInput { moveTo(day.center) }
        compose.holdOnWheel()

        assertEquals(
            "Pin acquisition must freeze the panel where the live scrub placed it",
            livePanel,
            compose.onNodeWithTag("timeline-date-labels").fetchSemanticsNode().boundsInRoot,
        )
        root.performTouchInput { up() }
    }

    @Test
    fun originalHeldPointerSwitchesWheelsAndContinuesOutwardUntilRelease() {
        val selected = mutableListOf<LocalDate>()
        val dates = listOf(
            LocalDate.of(2026, 12, 31),
            LocalDate.of(2026, 11, 30),
            LocalDate.of(2026, 11, 29),
            LocalDate.of(2025, 12, 30),
        )
        val navigation = timelineTestNavigation(dates.map(LocalDate::toEpochDay))
        compose.setContent {
            androidx.compose.runtime.CompositionLocalProvider(LocalDensity provides Density(1f)) {
                MjGalleryTheme {
                    Box(Modifier.width(360.dp).height(360.dp)) {
                        TimelineScrollHandle(
                            activeFraction = TimelineFractionMillionths(0),
                            navigation = navigation,
                            bottomOverlayClearanceDp = 0f,
                            onPositionSelected = { position, content, handle ->
                                selected += LocalDate.ofEpochDay(position.epochDay)
                                timelineTestRequest(position, content, handle, selected.size.toLong())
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
        val year = compose.onNodeWithTag("timeline-year-wheel").fetchSemanticsNode().boundsInRoot
        root.performTouchInput { moveTo(year.center) }
        compose.holdOnWheel()
        compose.holdOnWheel()
        val month = compose.onNodeWithTag("timeline-month-wheel").fetchSemanticsNode().boundsInRoot
        root.performTouchInput { moveTo(month.center) }
        val day = compose.onNodeWithTag("timeline-day-wheel").fetchSemanticsNode().boundsInRoot
        root.performTouchInput { moveTo(day.center) }
        root.performTouchInput { moveTo(month.center) }
        root.performTouchInput { moveTo(Offset(thumb.center.x, month.center.y - 24f)) }

        assertEquals(listOf(LocalDate.of(2026, 11, 30)), selected)
        compose.onNodeWithTag("timeline-scroll-handle").assertDoesNotExist()
        root.performTouchInput { up() }
        compose.onNodeWithTag("timeline-date-labels").assertExists()
    }

    @Test
    fun crossingWheelColumnOutsideItsVisibleHeightDoesNotPin() {
        compose.setContent {
            MjGalleryTheme {
                Box(Modifier.width(360.dp).height(360.dp).testTag("handle-bounds")) {
                    TimelineScrollHandle(
                        activeFraction = TimelineFractionMillionths(500_000),
                        navigation = remember { timelineTestNavigation(DAY_STOPS) },
                        bottomOverlayClearanceDp = 0f,
                        onPositionSelected = { position, content, handle ->
                            timelineTestRequest(position, content, handle)
                        },
                        modifier = Modifier.align(Alignment.CenterEnd),
                    )
                }
            }
        }
        val root = compose.onRoot()
        val thumb = compose.onNodeWithTag("timeline-scroll-thumb").fetchSemanticsNode().boundsInRoot
        val box = compose.onNodeWithTag("handle-bounds").fetchSemanticsNode().boundsInRoot
        root.performTouchInput { down(thumb.center); moveTo(Offset(thumb.center.x, box.bottom + thumb.height)) }
        val day = compose.onNodeWithTag("timeline-day-wheel").fetchSemanticsNode().boundsInRoot
        assertTrue(day.bottom <= box.bottom)
        root.performTouchInput { moveTo(Offset(day.center.x, day.bottom + 1f)) }
        compose.holdOnWheel()
        compose.onNodeWithTag("timeline-scroll-handle").assertExists()
        assertEquals(day, compose.onNodeWithTag("timeline-day-wheel").fetchSemanticsNode().boundsInRoot)
        root.performTouchInput { up() }
        compose.onNodeWithTag("timeline-date-labels").assertDoesNotExist()
        assertEquals(1, compose.onAllNodesWithTag("timeline-scroll-handle").fetchSemanticsNodes().size)
    }

    @Test
    fun pinnedColumnOwnsKeyboardAndAccessibilityActionsWithoutInvisibleHandle() = with(fixture) {
        val selected = AtomicReference<TimelineDateTarget>()
        val epochDay = LocalDate.of(2026, 8, 30).toEpochDay()
        setTimeline(
            content(itemCount = 100_000).copy(
                navigationIndex = TimelineDayIndex.Builder(REVISION, "UTC").apply {
                    append(epochDay - 1, 50_000)
                    append(epochDay, 50_000)
                }.build(),
            ),
            listOf(item(1, 0, epochDay = epochDay, startsDay = true)),
            callbacks = callbacks(date = selected::set),
        )
        val root = compose.onRoot()
        val thumb = compose.onNodeWithTag("timeline-scroll-thumb").fetchSemanticsNode().boundsInRoot
        root.performTouchInput { down(thumb.center) }
        val dayBounds = compose.onNodeWithTag("timeline-day-wheel").fetchSemanticsNode().boundsInRoot
        root.performTouchInput { moveTo(dayBounds.center) }
        compose.holdOnWheel()
        root.performTouchInput { up() }

        compose.onNodeWithTag("timeline-scroll-handle").assertDoesNotExist()
        val day = compose.onNodeWithTag("timeline-day-wheel")
        assertEquals(2, day.fetchSemanticsNode().config[SemanticsActions.CustomActions].size)
        day.performSemanticsAction(SemanticsActions.RequestFocus)
        day.performKeyInput {
            keyDown(Key.DirectionDown)
            keyUp(Key.DirectionDown)
        }

        assertEquals(TimelineDateTarget(epochDay - 1), selected.get())
    }

    @Test
    fun escapeDismissesPinnedWheelsAndFocusesTheRestoredHandle() = with(fixture) {
        setTimeline(
            content(itemCount = 3),
            listOf(
                item(1, 0, epochDay = DEFAULT_DAY + 1, startsDay = true),
                item(2, 1, epochDay = DEFAULT_DAY, startsDay = true),
                item(3, 2, epochDay = DEFAULT_DAY - 1, startsDay = true),
            ),
        )
        val root = compose.onRoot()
        val thumb = compose.onNodeWithTag("timeline-scroll-thumb").fetchSemanticsNode().boundsInRoot
        root.performTouchInput { down(thumb.center) }
        val day = compose.onNodeWithTag("timeline-day-wheel")
        root.performTouchInput { moveTo(day.fetchSemanticsNode().boundsInRoot.center) }
        compose.holdOnWheel()
        root.performTouchInput { up() }
        day.performSemanticsAction(SemanticsActions.RequestFocus)

        day.performKeyInput {
            keyDown(Key.Escape)
            keyUp(Key.Escape)
        }

        compose.onNodeWithTag("timeline-date-labels").assertDoesNotExist()
        compose.onNodeWithTag("timeline-scroll-handle").assertIsFocused()
        Unit
    }

    @Test
    fun semanticAndKeyTargetsEachStartOneInteraction() = with(fixture) {
        val interactionStarts = AtomicInteger()
        val fractionSelections = AtomicInteger()
        val dateSelections = AtomicInteger()
        compose.setContent {
            MjGalleryTheme {
                Box(Modifier.width(360.dp).height(360.dp)) {
                    TimelineScrollHandle(
                        activeFraction = TimelineFractionMillionths(500_000),
                        navigation = remember { timelineTestNavigation(DAY_STOPS) },
                        bottomOverlayClearanceDp = 0f,
                        onPositionSelected = { position, content, handle ->
                            val id = if (position.header && position.scrollOffset == 0) {
                                dateSelections.incrementAndGet().toLong()
                            } else {
                                fractionSelections.incrementAndGet().toLong()
                            }
                            timelineTestRequest(position, content, handle, id)
                        },
                        onInteractionStarted = { interactionStarts.incrementAndGet() },
                        modifier = Modifier.align(Alignment.CenterEnd),
                    )
                }
            }
        }
        val handle = compose.onNodeWithTag("timeline-scroll-handle")

        handle.performSemanticsAction(SemanticsActions.SetProgress) { action -> action(0.75f) }
        assertEquals(1, interactionStarts.get())
        assertEquals(1, fractionSelections.get())
        handle.performSemanticsAction(SemanticsActions.RequestFocus)
        handle.performKeyInput {
            keyDown(Key.DirectionDown)
            keyUp(Key.DirectionDown)
        }
        assertEquals(2, interactionStarts.get())
        assertEquals(1, dateSelections.get())
    }

    @Test
    fun physicalHandleAdmissionReplacesDismissedDateThroughOwnerFailure() =
        dismissedDateYieldsToNewAdmission(NewAdmission.PHYSICAL)

    @Test
    fun keyboardAdmissionReplacesDismissedDateThroughOwnerFailure() =
        dismissedDateYieldsToNewAdmission(NewAdmission.KEYBOARD)

    @Test
    fun semanticProgressAdmissionReplacesDismissedDateThroughOwnerFailure() =
        dismissedDateYieldsToNewAdmission(NewAdmission.SEMANTIC)

    private fun dismissedDateYieldsToNewAdmission(admission: NewAdmission) {
        val dates = listOf(
            LocalDate.of(2026, 8, 31),
            LocalDate.of(2026, 8, 30),
            LocalDate.of(2026, 8, 29),
        )
        val navigation = timelineTestNavigation(dates.map(LocalDate::toEpochDay))
        val ownerRequest = mutableStateOf<TimelineNavigationRequest?>(null)
        var accepted: TimelineNavigationRequest? = null
        var requestId = 0L
        compose.setContent {
            androidx.compose.runtime.CompositionLocalProvider(LocalDensity provides Density(1f)) {
                MjGalleryTheme {
                    Box(Modifier.width(360.dp).height(360.dp)) {
                        TimelineScrollHandle(
                            activeFraction = TimelineFractionMillionths(0),
                            navigation = navigation,
                            navigationRequest = ownerRequest.value,
                            bottomOverlayClearanceDp = 0f,
                            onPositionSelected = { position, content, handle ->
                                timelineTestRequest(position, content, handle, ++requestId).also { accepted = it }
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
        val day = compose.onNodeWithTag("timeline-day-wheel").fetchSemanticsNode().boundsInRoot
        root.performTouchInput { moveTo(day.center) }
        compose.holdOnWheel()
        root.performTouchInput { moveTo(day.center + Offset(0f, -24f)) }
        root.performTouchInput { up() }
        compose.onNodeWithTag("timeline-date-wheel-dismiss")
            .performSemanticsAction(SemanticsActions.OnClick)
        accepted = null

        val handle = compose.onNodeWithTag("timeline-scroll-handle")
        when (admission) {
            NewAdmission.PHYSICAL -> {
                val bounds = handle.fetchSemanticsNode().boundsInRoot
                val grip = compose.onNodeWithTag("timeline-scroll-thumb").fetchSemanticsNode().boundsInRoot.center
                root.performTouchInput { down(grip); moveTo(Offset(grip.x, bounds.bottom + 40f)); up() }
            }
            NewAdmission.KEYBOARD -> {
                handle.performSemanticsAction(SemanticsActions.RequestFocus)
                handle.performKeyInput { keyDown(Key.DirectionDown); keyUp(Key.DirectionDown) }
            }
            NewAdmission.SEMANTIC -> handle.performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
        }
        val latest = requireNotNull(accepted)
        assertEquals(dates[2].toEpochDay(), latest.position.epochDay)
        assertEquals("Aug 29, 2026", handleState())
        compose.runOnIdle { ownerRequest.value = latest }
        assertEquals("Aug 29, 2026", handleState())
        compose.runOnIdle { ownerRequest.value = latest.copy(status = TimelineNavigationStatus.FAILED) }
        assertEquals("Aug 29, 2026", handleState())
    }

    private fun handleState(): String = compose.onNodeWithTag("timeline-scroll-handle")
        .fetchSemanticsNode().config[SemanticsProperties.StateDescription]

    private enum class NewAdmission { PHYSICAL, KEYBOARD, SEMANTIC }

    @Test
    fun rtlHandleMovesInwardToFiniteYearLane() = with(fixture) {
        setTimeline(
            content(itemCount = 1),
            listOf(item(1, 0, startsDay = true)),
            modifier = Modifier.width(360.dp).height(360.dp),
            density = Density(1f),
            layoutDirection = LayoutDirection.Rtl,
        )
        val root = compose.onRoot()
        val thumb = compose.onNodeWithTag("timeline-scroll-thumb").fetchSemanticsNode().boundsInRoot
        root.performTouchInput { down(thumb.center) }
        val year = compose.onNodeWithTag("timeline-year-wheel").fetchSemanticsNode().boundsInRoot
        root.performTouchInput { moveTo(year.center) }
        compose.holdOnWheel()

        assertEquals(
            "Year",
            compose.onNodeWithTag("timeline-date-labels")
                .fetchSemanticsNode().config[SemanticsProperties.StateDescription],
        )
        compose.onNodeWithTag("timeline-scroll-handle").assertDoesNotExist()
        root.performTouchInput { up() }
        compose.onNodeWithTag("timeline-date-labels").assertExists()
        Unit
    }
}
