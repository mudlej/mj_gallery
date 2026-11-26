package com.mudlej.mjgallery.feature.browse

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineWheelRegressionTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun heldHandleDragUpdatesWheelWhenFractionSettlesToNonadjacentActiveDate() {
        val activeDay = mutableStateOf(AUGUST_30.toEpochDay())
        val fractionSelections = AtomicInteger()
        setHandle(
            activeDay = activeDay,
            actualDates = listOf(AUGUST_12, AUGUST_30),
            onFractionSelected = {
                fractionSelections.incrementAndGet()
                activeDay.value = AUGUST_12.toEpochDay()
            },
        )
        val handle = compose.onNodeWithTag(HANDLE_TAG)
        val handleBounds = handle.fetchSemanticsNode().boundsInRoot
        val thumbBounds = compose.onNodeWithTag("timeline-scroll-thumb")
            .fetchSemanticsNode().boundsInRoot
        val fingerDown = Offset(
            x = handleBounds.width - 8f,
            y = thumbBounds.top - handleBounds.top + 5f,
        )

        handle.performTouchInput { down(fingerDown) }
        try {
            handle.performTouchInput { moveTo(fingerDown + Offset(0f, 24f)) }
            compose.runOnIdle {
                assertTrue(fractionSelections.get() > 0)
                assertEquals(AUGUST_12.toEpochDay(), activeDay.value)
            }

            assertEquals(
                RenderedWheelDate("Aug 12, 2026", "12", "Aug", "2026"),
                renderedSelectedWheelDate(),
            )
        } finally {
            handle.performTouchInput { up() }
        }
    }

    @Test
    fun heldHandleDragUsesAdjacentSettledActiveDateBeforePointerUp() {
        val activeDay = mutableStateOf(AUGUST_30.toEpochDay())
        val fractionSelections = AtomicInteger()
        setHandle(
            activeDay = activeDay,
            actualDates = listOf(AUGUST_29, AUGUST_30),
            onFractionSelected = {
                fractionSelections.incrementAndGet()
                activeDay.value = AUGUST_29.toEpochDay()
            },
        )
        val handle = compose.onNodeWithTag(HANDLE_TAG)
        val handleBounds = handle.fetchSemanticsNode().boundsInRoot
        val thumbBounds = compose.onNodeWithTag("timeline-scroll-thumb")
            .fetchSemanticsNode().boundsInRoot
        val fingerDown = Offset(
            x = handleBounds.width - 8f,
            y = thumbBounds.top - handleBounds.top + 5f,
        )

        handle.performTouchInput { down(fingerDown) }
        try {
            handle.performTouchInput { moveTo(fingerDown + Offset(0f, 24f)) }
            compose.runOnIdle {
                assertTrue(fractionSelections.get() > 0)
                assertEquals(AUGUST_29.toEpochDay(), activeDay.value)
            }

            assertEquals(
                RenderedWheelDate("Aug 29, 2026", "29", "Aug", "2026"),
                renderedSelectedWheelDate(),
            )
        } finally {
            handle.performTouchInput { up() }
        }
    }

    @Test
    fun sparseTimelineWheelRendersOnlyDataBackedPeriods() {
        setSparseTimeline()
        val handle = compose.onNodeWithTag(HANDLE_TAG)
        val handleWidth = handle.fetchSemanticsNode().boundsInRoot.width

        handle.performTouchInput { down(Offset(handleWidth - 8f, 2f)) }
        try {
            val invalidLabels = linkedMapOf(
                "day" to renderedWheelLabels("timeline-day-wheel") - setOf("30", "12"),
                "month" to renderedWheelLabels("timeline-month-wheel") -
                    setOf("Aug", "Jul", "Jan"),
                "year" to renderedWheelLabels("timeline-year-wheel") - setOf("2026"),
            ).filterValues(Set<String>::isNotEmpty)

            assertEquals(
                "Every rendered wheel label must map to a supplied actual-date period",
                emptyMap<String, Set<String>>(),
                invalidLabels,
            )
        } finally {
            handle.performTouchInput { up() }
        }
    }

    @Test
    fun oneDayWheelStopSelectsAdjacentActualDate() {
        setSparseTimeline()
        val root = compose.onRoot()
        val handle = compose.onNodeWithTag(HANDLE_TAG).fetchSemanticsNode().boundsInRoot
        val fingerDown = Offset(handle.right - 8f, handle.top + 2f)

        root.performTouchInput { down(fingerDown) }
        try {
            val day = compose.onNodeWithTag("timeline-day-wheel").fetchSemanticsNode().boundsInRoot.center
            root.performTouchInput { moveTo(day) }
            compose.holdOnWheel()
            root.performTouchInput { moveTo(day + Offset(0f, -24f)) }

            assertEquals(
                "One stop from Aug 30 must select adjacent actual stop Aug 12, not Aug 29 or 31",
                "12",
                stateDescription("timeline-day-wheel"),
            )
            val header = compose.onNodeWithTag("timeline-day:${AUGUST_12.toEpochDay()}").fetchSemanticsNode().boundsInRoot
            val grid = compose.onNodeWithTag("timeline-grid").fetchSemanticsNode().boundsInRoot
            assertEquals("Selected date header is actually placed at the top", grid.top + 2, header.top, 1f)
        } finally {
            root.performTouchInput { up() }
        }
    }

    @Test
    fun pinnedColumnsAcceptIndependentGesturesAndDismissAtCurrentDate() {
        val selectedDates = mutableListOf<LocalDate>()
        val navigation = timelineTestNavigation(L_DATES.map(LocalDate::toEpochDay))
        val request = mutableStateOf(
            timelineTestRequest(navigation.dateTarget(0), navigation.fraction(0), 0f),
        )
        val configuration = usConfiguration()
        compose.setContent {
            CompositionLocalProvider(
                LocalConfiguration provides configuration,
                LocalDensity provides Density(1f),
                LocalLayoutDirection provides LayoutDirection.Ltr,
            ) {
                MjGalleryTheme {
                    Box(Modifier.width(360.dp).height(360.dp)) {
                        TimelineScrollHandle(
                            activeFraction = TimelineFractionMillionths(0),
                            navigation = navigation,
                            navigationRequest = request.value,
                            bottomOverlayClearanceDp = 0f,
                            onPositionSelected = { position, content, handle ->
                                selectedDates += LocalDate.ofEpochDay(position.epochDay)
                                timelineTestRequest(
                                    position,
                                    content,
                                    handle,
                                    selectedDates.size.toLong() + 1L,
                                ).also { request.value = it }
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
        val initialDay = compose.onNodeWithTag("timeline-day-wheel").fetchSemanticsNode().boundsInRoot
        root.performTouchInput { moveTo(initialDay.center) }
        compose.holdOnWheel()
        val pinnedBounds = compose.onNodeWithTag("timeline-date-labels").fetchSemanticsNode().boundsInRoot
        assertEquals("Pin acquisition must not select or jump", emptyList<LocalDate>(), selectedDates)
        root.performTouchInput { up() }

        fun drag(tag: String) {
            val center = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.center
            root.performTouchInput {
                down(center)
                moveTo(center + Offset(0f, -24f))
                up()
            }
            assertEquals(
                "Pinned panel must not follow selection or a released pointer",
                pinnedBounds,
                compose.onNodeWithTag("timeline-date-labels").fetchSemanticsNode().boundsInRoot,
            )
        }

        drag("timeline-year-wheel")
        drag("timeline-month-wheel")
        drag("timeline-day-wheel")

        assertEquals(
            listOf(
                LocalDate.of(2025, 12, 30),
                LocalDate.of(2025, 2, 28),
                LocalDate.of(2025, 2, 27),
            ),
            selectedDates,
        )
        assertEquals("27", stateDescription("timeline-day-wheel"))
        compose.onNodeWithTag("timeline-date-wheel-dismiss").performClick()
        compose.onNodeWithTag(HANDLE_TAG).fetchSemanticsNode()
        assertEquals("Feb 27, 2025", stateDescription(HANDLE_TAG))
        assertEquals(3, selectedDates.size)
    }

    @Test
    fun restoredPinnedSelectionAndModeDismissBackToAFocusedCurrentHandle() {
        val selectedDates = mutableListOf<LocalDate>()
        lateinit var inputModeManager: InputModeManager
        val dates = listOf(
            LocalDate.of(2026, 8, 31),
            LocalDate.of(2026, 8, 30),
            LocalDate.of(2026, 8, 29),
            LocalDate.of(2026, 8, 28),
        )
        val index = TimelineDayIndex.Builder(7, "UTC").apply {
            dates.asReversed().forEach { append(it.toEpochDay(), 1) }
        }.build()
        val navigation = TimelineNavigation(index, TimelineDirection.NEWEST_FIRST, 3, 116f, 360f, 2f, 2f, 44f, 2f)
        assertEquals(1f, navigation.fraction(3))
        assertTrue(navigation.target(1f).epochDay != dates[3].toEpochDay())
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            inputModeManager = LocalInputModeManager.current
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                MjGalleryTheme {
                    Box(Modifier.width(360.dp).height(360.dp)) {
                        TimelineScrollHandle(
                            activeFraction = TimelineFractionMillionths(0),
                            navigation = navigation,
                            bottomOverlayClearanceDp = 0f,
                            onPositionSelected = { position, content, handle ->
                                selectedDates += LocalDate.ofEpochDay(position.epochDay)
                                timelineTestRequest(position, content, handle, selectedDates.size.toLong())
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
        val day = compose.onNodeWithTag("timeline-day-wheel").fetchSemanticsNode().boundsInRoot.center
        root.performTouchInput { moveTo(day) }
        compose.holdOnWheel()
        root.performTouchInput { moveTo(day + Offset(0f, -72f)) }
        root.performTouchInput { up() }
        assertEquals(listOf(LocalDate.of(2026, 8, 28)), selectedDates)
        assertEquals("28", stateDescription("timeline-day-wheel"))

        restoration.emulateSavedInstanceStateRestore()

        compose.onNodeWithTag(HANDLE_TAG).assertDoesNotExist()
        assertEquals("Day", stateDescription("timeline-date-labels"))
        assertEquals("28", stateDescription("timeline-day-wheel"))
        val dismiss = compose.onNodeWithTag("timeline-date-wheel-dismiss")
        compose.runOnIdle { assertTrue(inputModeManager.requestInputMode(InputMode.Keyboard)) }
        dismiss.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus)
        compose.waitForIdle()
        dismiss.assertIsFocused()
        dismiss.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        compose.onNodeWithTag(HANDLE_TAG).assertIsFocused()
        assertEquals("Aug 28, 2026", stateDescription(HANDLE_TAG))
        compose.onNodeWithTag(HANDLE_TAG).performKeyInput {
            keyDown(Key.DirectionUp)
            keyUp(Key.DirectionUp)
        }
        assertEquals(LocalDate.of(2026, 8, 29), selectedDates.last())
    }

    private fun setHandle(
        activeDay: MutableState<Long>,
        actualDates: List<LocalDate>? = null,
        onFractionSelected: (TimelineFractionMillionths) -> Unit,
    ) {
        val configuration = usConfiguration()
        val navigation = timelineTestNavigation(actualDates?.map(LocalDate::toEpochDay) ?: listOf(activeDay.value))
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
                            bottomOverlayClearanceDp = 0f,
                            onPositionSelected = { position, content, handle ->
                                onFractionSelected(TimelineFractionMillionths((content * 1_000_000).toInt()))
                                val accepted = navigation.dateTarget(
                                    navigation.indexOf(activeDay.value),
                                )
                                timelineTestRequest(accepted, content, handle)
                            },
                            modifier = Modifier.align(Alignment.CenterEnd),
                        )
                    }
                }
            }
        }
    }

    private fun setSparseTimeline(
        onDateSelected: (TimelineDateTarget) -> Unit = {},
    ) {
        val configuration = usConfiguration()
        val values = ACTUAL_DATES.mapIndexed(::timelineItem)
        val callbacks = callbacks(onDateSelected)
        compose.setContent {
            val items = remember(values) {
                flowOf(
                    PagingData.from(
                        values.map { item -> TimelinePagingItem(GENERATION, item) },
                    ),
                )
            }.collectAsLazyPagingItems()
            CompositionLocalProvider(
                LocalConfiguration provides configuration,
                LocalDensity provides Density(1f),
                LocalLayoutDirection provides LayoutDirection.Ltr,
            ) {
                MjGalleryTheme {
                    TimelineScreen(
                        state = TimelineScreenState.Content(
                            scope = FULL_ACCESS,
                            itemCount = values.size,
                            presentationRevision = REVISION,
                            generationIdentity = GENERATION,
                            navigationIndex = SPARSE_INDEX,
                            settledPlacement = null,
                        ),
                        items = items,
                        pagingGenerationIdentity = GENERATION,
                        gridConfiguration = GRID,
                        callbacks = callbacks,
                        preview = EMPTY_PREVIEW,
                        previewPrefetchLifecycle = EMPTY_PREVIEW_PREFETCH,
                        modifier = Modifier.width(360.dp).height(500.dp),
                    )
                }
            }
        }
    }

    private fun renderedSelectedWheelDate(): RenderedWheelDate {
        val day = stateDescription("timeline-day-wheel")
        val month = stateDescription("timeline-month-wheel")
        val year = stateDescription("timeline-year-wheel")
        assertTrue(day in renderedWheelLabels("timeline-day-wheel"))
        assertTrue(month in renderedWheelLabels("timeline-month-wheel"))
        assertTrue(year in renderedWheelLabels("timeline-year-wheel"))
        return RenderedWheelDate(
            fullDate = stateDescription(HANDLE_TAG),
            day = day,
            month = month,
            year = year,
        )
    }

    private fun stateDescription(tag: String): String = compose.onNodeWithTag(tag)
        .fetchSemanticsNode().config[SemanticsProperties.StateDescription]

    private fun renderedWheelLabels(wheelTag: String): Set<String> = compose.onAllNodes(
        SemanticsMatcher("rendered $wheelTag labels") { node ->
            node.config.getOrElse(SemanticsProperties.TestTag) { "" }
                .startsWith("$wheelTag-step-") &&
                node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.size == 1
        },
        useUnmergedTree = true,
    ).fetchSemanticsNodes().mapTo(linkedSetOf()) { node ->
        node.config[SemanticsProperties.Text].single().text
    }

    private fun callbacks(
        onDateSelected: (TimelineDateTarget) -> Unit,
    ) = TimelineCallbacks(
        onRequestAccess = {},
        onChangeAccess = {},
        onRetry = {},
        onOpenSettings = {},
        onGridColumnsChanged = { _, _ -> TimelineGridPreferenceWriteResult.SAVED },
        onNavigationRequested = {
            onDateSelected(TimelineDateTarget(it.position.epochDay))
            it
        },
        onReflowRequested = { false },
        onViewportAnchorChanged = {},
        onPlacementAcknowledged = { _, _ -> },
        onPlacementRejected = {},
    )

    private fun timelineItem(index: Int, date: LocalDate): TimelinePageItem {
        val id = index.toLong() + 1L
        val key = requireNotNull(
            MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull(),
        )
        val instant = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val tile = MediaTile(
            key = key,
            displayName = date.toString(),
            mimeType = "image/jpeg",
            width = 10,
            height = 10,
            durationMillis = 0,
            timelineInstant = instant,
            dateAdded = id,
            generationModified = 1,
            size = 1,
        )
        return TimelinePageItem(
            media = tile,
            position = TimelinePosition(instant, id, key),
            globalOrdinal = index,
            presentationRevision = REVISION,
            epochDay = date.toEpochDay(),
            startsEpochDay = true,
        )
    }

    private fun usConfiguration(): Configuration = Configuration(
        InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration,
    ).apply { setLocale(Locale.US) }

    private data class RenderedWheelDate(
        val fullDate: String,
        val day: String,
        val month: String,
        val year: String,
    )

    private companion object {
        const val HANDLE_TAG = "timeline-scroll-handle"
        const val REVISION = 7L
        val AUGUST_30: LocalDate = LocalDate.of(2026, 8, 30)
        val AUGUST_29: LocalDate = LocalDate.of(2026, 8, 29)
        val AUGUST_12: LocalDate = LocalDate.of(2026, 8, 12)
        val ACTUAL_DATES: List<LocalDate> = listOf(
            AUGUST_30,
            AUGUST_12,
            LocalDate.of(2026, 7, 4),
            LocalDate.of(2026, 1, 2),
        )
        val L_DATES: List<LocalDate> = listOf(
            LocalDate.of(2026, 12, 31),
            LocalDate.of(2026, 11, 30),
            LocalDate.of(2026, 11, 29),
            LocalDate.of(2026, 8, 12),
            LocalDate.of(2026, 4, 8),
            LocalDate.of(2026, 2, 2),
            LocalDate.of(2025, 12, 30),
            LocalDate.of(2025, 2, 28),
            LocalDate.of(2025, 2, 27),
            LocalDate.of(2025, 2, 12),
            LocalDate.of(2024, 7, 4),
        )
        val SPARSE_INDEX = TimelineDayIndex.Builder(REVISION, "UTC").apply {
            ACTUAL_DATES.asReversed().forEach { append(it.toEpochDay(), 1) }
        }.build()
        val FULL_ACCESS = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
        val GENERATION = TimelineGenerationIdentity(
            generationId = 1L,
            query = TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC"),
        )
        val GRID = TimelineGridConfiguration(
            TimelineGridProfile.COMPACT,
            TimelineGridColumnChoice.THREE,
        )
        val EMPTY_PREVIEW = TimelinePreview { _, _, _, _, modifier -> Box(modifier) }
    }
}
