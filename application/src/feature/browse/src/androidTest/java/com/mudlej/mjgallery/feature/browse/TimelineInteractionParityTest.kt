package com.mudlej.mjgallery.feature.browse

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineInteractionParityTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun newestFirstUpwardOlderDayRollsUpWithNewestLabelAboveOlderLabels() {
        val library = showTimeline(DAYS)
        val panel = pinWheels()
        val root = compose.onRoot()
        val day = compose.onNodeWithTag("timeline-day-wheel").fetchSemanticsNode().boundsInRoot.center
        root.performTouchInput { down(day) }
        try {
            val before = dayRows()
            compose.mainClock.autoAdvance = false
            root.performTouchInput { moveTo(day + Offset(0f, -24f)) }
            compose.mainClock.advanceTimeBy(70)
            val moving = dayRows()
            val selected = description("timeline-day-wheel")
            compose.mainClock.advanceTimeBy(200)
            val settled = dayRows()

            assertEquals("28", selected)
            assertEquals(listOf(LocalDate.parse("2026-08-28")), library.dateTargets)
            assertEquals("Wheel selection must not move the panel", panel, panelBounds())
            assertTrue(
                "NEWEST_FIRST upward 24dp must roll UP, with 31 above 28 above 23. " +
                    "Before=$before; moving=$moving; settled=$settled",
                before.keys.toList() == listOf("31", "28", "23") &&
                    moving.getValue("31") < before.getValue("31") - 1f &&
                    moving.getValue("28") > settled.getValue("28") + 1f,
            )
        } finally {
            compose.mainClock.autoAdvance = true
            root.performTouchInput { up() }
            library.releasePages()
        }
    }

    @Test
    fun yearSelectionUsesAbsoluteNearestDateToTheRetainedMonthAndDay() {
        val library = showTimeline(PERIODS)
        pinWheels("timeline-year-wheel")
        try {
            dragWheel("timeline-year-wheel", 1)
        } finally {
            library.releasePages()
        }
        library.awaitPlacement()

        assertLeadingDate("2025-07-31")
        assertEquals(listOf(LocalDate.parse("2025-07-31")), library.dateTargets)
    }

    @Test
    fun monthSelectionUsesAbsoluteNearestDayToTheRetainedDayOfMonth() {
        val library = showTimeline(PERIODS)
        pinWheels("timeline-month-wheel")
        try {
            dragWheel("timeline-month-wheel", 1)
        } finally {
            library.releasePages()
        }
        library.awaitPlacement()

        assertLeadingDate("2026-06-14")
        assertEquals(listOf(LocalDate.parse("2026-06-14")), library.dateTargets)
    }

    @Test
    fun pinnedPanelAcceptsIndependentYearMonthDayGesturesUntilDismissed() {
        val library = showTimeline(L_DATES)
        val originalThumb = thumbTop()
        val panel = pinWheels("timeline-year-wheel")
        val modes = mutableListOf(description("timeline-date-labels"))
        val dates = mutableListOf<String>()
        try {
            dragWheel("timeline-year-wheel", 1)
            library.awaitDelayedLoad()
            dates += panelDate()
            dragWheel("timeline-month-wheel", 1)
            modes += description("timeline-date-labels")
            dates += panelDate()
            dragWheel("timeline-day-wheel", 1)
            modes += description("timeline-date-labels")
            dates += panelDate()
            assertEquals("Selections must not move the pinned panel", panel, panelBounds())
            assertEquals(
                "Independent gestures must supersede through the current navigation callback",
                listOf("Dec 30, 2025", "Feb 28, 2025", "Feb 27, 2025"),
                dates,
            )
            assertEquals(
                LocalDate.of(2025, 2, 27).toEpochDay(),
                library.state.value.navigationRequest?.position?.epochDay,
            )

            library.releasePages()
            compose.waitUntil(5_000) {
                runCatching { leadingDate() == "2025-02-27" }.getOrDefault(false)
            }
            compose.onNodeWithTag("timeline-date-labels").assertIsDisplayed()
            val leadingDate = leadingDate()
            val requestsBeforeDismiss = library.dateTargets.size
            dismissWheels()
            assertEquals("Feb 27, 2025", description(HANDLE))
            assertEquals(requestsBeforeDismiss, library.dateTargets.size)
            assertTrue("Dismiss must restore the handle at the selected date", thumbTop() > originalThumb)
            assertEquals(listOf("Year", "Month", "Day"), modes)
            assertEquals("2025-02-27", leadingDate)
        } finally {
            library.releasePages()
        }
        compose.onNodeWithTag("timeline-date-labels").assertDoesNotExist()
    }

    @Test
    fun rapidFourStopManualDragDoesNotTreatTheDateWindowEdgeAsLibraryEnd() {
        val library = showTimeline(DAYS)
        pinWheels()
        val root = compose.onRoot()
        val day = compose.onNodeWithTag("timeline-day-wheel").fetchSemanticsNode().boundsInRoot.center
        root.performTouchInput { down(day) }
        try {
            root.performTouchInput {
                repeat(4) { step ->
                    moveTo(day + Offset(0f, -(step + 1) * 24f), delayMillis = 16)
                }
            }
            library.awaitDelayedLoad()
        } finally {
            root.performTouchInput { up() }
            library.releasePages()
        }
        library.awaitPlacement()

        assertLeadingDate("2026-08-12")
        assertEquals(LocalDate.parse("2026-08-12"), library.dateTargets.last())
    }

    @Test
    fun finalReleaseKeepsThumbAtRequestedPositionUntilDelayedTargetIsVisible() {
        val library = showTimeline(DAYS)
        val handle = compose.onNodeWithTag(HANDLE)
        val bounds = handle.fetchSemanticsNode().boundsInRoot
        val grab = thumbGrab()
        val thumbHeight = compose.onNodeWithTag(THUMB).fetchSemanticsNode().boundsInRoot.height
        val destination = Offset(grab.x, thumbHeight / 2f + (bounds.height - thumbHeight) * 0.75f)
        handle.performTouchInput { down(grab) }
        try {
            handle.performTouchInput { moveTo(destination) }
            library.awaitDelayedLoad()
        } finally {
            handle.performTouchInput { up() }
        }
        val pendingThumb = thumbTop()
        try {
            assertEquals("The grid follows the handle to placeholders while the target page is blocked", null, leadingDate())
            compose.onNodeWithContentDescription("parity-2026-08-06-02", substring = true)
                .assertDoesNotExist()
            compose.mainClock.advanceTimeBy(500)
            val stillPendingThumb = thumbTop()
            library.releasePages()
            library.awaitPlacement()
        assertLeadingDate("2026-08-12")
            val requestedTop = bounds.top + (bounds.height - thumbHeight) * 0.75f
            assertEquals("Release snapped the thumb back while the target page was blocked", requestedTop, pendingThumb, 1f)
            assertEquals("Waiting for the page must not rewind the thumb", requestedTop, stillPendingThumb, 1f)
            assertEquals("Target placement must not return to the old thumb position", requestedTop, thumbTop(), 6f)
        } finally {
            library.releasePages()
        }
    }

    private fun showTimeline(dates: List<String>): ScreenLibrary {
        val library = ScreenLibrary(dates)
        val configuration = Configuration(
            InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration,
        ).apply { setLocale(Locale.US) }
        compose.setContent {
            val paging = PagingCollection(
                identity = library.state.value.generationIdentity,
                pages = library.pages,
            ).collectAsPresentedPagingCollection()
            CompositionLocalProvider(
                LocalConfiguration provides configuration,
                LocalDensity provides Density(1f),
                LocalLayoutDirection provides LayoutDirection.Ltr,
            ) {
                MjGalleryTheme {
                    TimelineScreen(
                        state = library.state.value,
                        items = paging.items,
                        pagingGenerationIdentity = paging.identity,
                        gridConfiguration = TimelineGridConfiguration(
                            TimelineGridProfile.COMPACT,
                            TimelineGridColumnChoice.THREE,
                        ),
                        callbacks = library.callbacks,
                        preview = TimelinePreview { _, _, _, _, modifier -> Box(modifier) },
                        previewPrefetchLifecycle = EMPTY_PREVIEW_PREFETCH,
                        modifier = Modifier.width(360.dp).height(500.dp),
                    )
                }
            }
        }
        compose.waitUntil(5_000) { library.initialLoad.isCompleted }
        assertLeadingDate(dates.first())
        return library
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private inner class ScreenLibrary(dates: List<String>) {
        val values = dates.flatMapIndexed { dayIndex, date ->
            (0 until 12).map { withinDay ->
                val ordinal = dayIndex * 12 + withinDay
                val key = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, ordinal + 1L).getOrNull())
                val instant = LocalDate.parse(date).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() + 12 - withinDay
                val media = MediaTile(key, "parity-$date-${withinDay.toString().padStart(2, '0')}", "image/jpeg", 10, 10, 0, instant, 1, 1, 1)
                TimelinePageItem(media, TimelinePosition(instant, 1, key), ordinal, 7, LocalDate.parse(date).toEpochDay(), withinDay == 0)
            }
        }
        val dateTargets = mutableListOf<LocalDate>()
        val navigationIndex = TimelineDayIndex.Builder(7, "UTC").apply {
            dates.asReversed().forEach { append(LocalDate.parse(it).toEpochDay(), 12) }
        }.build()
        val initialLoad = CompletableDeferred<Unit>()
        private val targetLoad = CompletableDeferred<Unit>()
        private val allowTargetPages = CompletableDeferred<Unit>()
        private val request = MutableStateFlow(1L to 0)
        private var placementSequence = 0L
        val state = mutableStateOf(content(1, 0, placement = false))
        val pages = request.flatMapLatest { (generation, ordinal) ->
            Pager(PagingConfig(pageSize = values.size, enablePlaceholders = false)) {
                object : PagingSource<Int, TimelinePagingItem>() {
                    override fun getRefreshKey(state: PagingState<Int, TimelinePagingItem>): Int? = null
                    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, TimelinePagingItem> {
                        if (generation > 1) {
                            targetLoad.complete(Unit)
                            allowTargetPages.await()
                        } else {
                            initialLoad.complete(Unit)
                        }
                        val identity = TimelineGenerationIdentity(generation, QUERY)
                        val page = if (generation == 1L) values.take(12) else values.drop(ordinal).take(60)
                        return LoadResult.Page(page.map { TimelinePagingItem(identity, it) }, null, null)
                    }
                }
            }.flow
        }
        val callbacks = TimelineCallbacks(
            onRequestAccess = {}, onChangeAccess = {}, onRetry = {}, onOpenSettings = {},
            onGridColumnsChanged = { _, _ -> TimelineGridPreferenceWriteResult.SAVED },
            onReflowRequested = { false }, onViewportAnchorChanged = {},
            onPlacementAcknowledged = { id, _ ->
                if (state.value.settledPlacement?.placementId == id) {
                    state.value = state.value.copy(settledPlacement = null, navigationRequest = state.value.navigationRequest?.copy(status = TimelineNavigationStatus.PLACED))
                }
            },
            onPlacementRejected = { error("Fixture target must exist in its page: $it") },
            onNavigationRequested = { navigation ->
                dateTargets += LocalDate.ofEpochDay(navigation.position.epochDay)
                if (navigation.localAnchor == null) select(navigation.position.globalOrdinal, navigation)
                else {
                    val position = navigation.position
                    state.value = state.value.copy(navigationRequest = navigation, refreshFailed = false,
                        settledPlacement = TimelineSettledPlacement(++placementSequence,
                            TimelinePlacementTarget(values[position.globalOrdinal].position, position.globalOrdinal, 7),
                            -position.scrollOffset, navigation.requestId, position.header))
                }
                navigation
            },
        )

        private fun select(ordinal: Int, navigation: TimelineNavigationRequest? = null) {
            val generation = request.value.first + 1
            val content = content(generation, ordinal, placement = true)
            state.value = content.copy(navigationRequest = navigation, settledPlacement = content.settledPlacement?.copy(
                navigationRequestId = navigation?.requestId,
                header = navigation?.position?.header == true,
                pixelOffset = -(navigation?.position?.scrollOffset ?: 0),
            ))
            request.value = generation to ordinal
        }

        private fun content(generation: Long, ordinal: Int, placement: Boolean): TimelineScreenState.Content {
            val selected = values[ordinal]
            return TimelineScreenState.Content(
                scope = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL),
                itemCount = values.size,
                presentationRevision = 7,
                generationIdentity = TimelineGenerationIdentity(generation, QUERY),
                navigationIndex = navigationIndex,
                settledPlacement = if (placement) TimelineSettledPlacement(
                    ++placementSequence, TimelinePlacementTarget(selected.position, ordinal, 7), 0,
                ) else null,
            )
        }

        fun awaitDelayedLoad() = compose.waitUntil(5_000) { targetLoad.isCompleted }
        fun releasePages() { allowTargetPages.complete(Unit) }
        fun awaitPlacement() = compose.waitUntil(5_000) {
            request.value.first > 1 && state.value.settledPlacement == null
        }
    }

    private fun thumbGrab(): Offset = compose.onNodeWithTag(THUMB).fetchSemanticsNode().boundsInRoot.center -
        compose.onNodeWithTag(HANDLE).fetchSemanticsNode().boundsInRoot.topLeft

    private fun thumbTop(): Float = compose.onNodeWithTag(THUMB).fetchSemanticsNode().boundsInRoot.top

    private fun pinWheels(wheelTag: String = "timeline-day-wheel") = compose.onRoot().let { root ->
        val thumb = compose.onNodeWithTag(THUMB).fetchSemanticsNode().boundsInRoot.center
        root.performTouchInput { down(thumb) }
        val wheel = compose.onNodeWithTag(wheelTag).fetchSemanticsNode().boundsInRoot.center
        root.performTouchInput { moveTo(wheel) }
        compose.holdOnWheel()
        val panel = panelBounds()
        root.performTouchInput { up() }
        panel
    }

    private fun dragWheel(wheelTag: String, stops: Int) {
        val root = compose.onRoot()
        val center = compose.onNodeWithTag(wheelTag).fetchSemanticsNode().boundsInRoot.center
        root.performTouchInput { down(center) }
        root.performTouchInput { moveTo(center + Offset(0f, -stops * 24f)) }
        root.performTouchInput { up() }
        compose.waitForIdle()
    }

    private fun dismissWheels() {
        val root = compose.onRoot()
        val center = compose.onNodeWithTag("timeline-date-wheel-dismiss").fetchSemanticsNode().boundsInRoot.center
        root.performTouchInput {
            down(center)
            up()
        }
    }

    private fun panelBounds() = compose.onNodeWithTag("timeline-date-labels").fetchSemanticsNode().boundsInRoot

    private fun panelDate(): String = compose.onNodeWithTag("timeline-date-labels")
        .fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single()

    private fun description(tag: String): String = compose.onNodeWithTag(tag)
        .fetchSemanticsNode().config[SemanticsProperties.StateDescription]

    private fun leadingDate(): String? {
        val grid = compose.onNodeWithTag("timeline-grid").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        return compose.onAllNodes(SemanticsMatcher("fixture media") { node ->
            node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }
                .any { it.startsWith("parity-") }
        }).fetchSemanticsNodes()
            .filter { it.boundsInRoot.bottom > grid.top && it.boundsInRoot.top < grid.bottom }
            .minWithOrNull(compareBy({ it.boundsInRoot.top }, { it.boundsInRoot.left }))
            ?.config?.get(SemanticsProperties.ContentDescription)?.first()?.removePrefix("parity-")?.take(10)
    }

    private fun assertLeadingDate(expected: String) = assertEquals("First visible Timeline media date", expected, leadingDate())

    private fun dayRows(): Map<String, Float> {
        val wheel = compose.onNodeWithTag("timeline-day-wheel").fetchSemanticsNode().boundsInRoot
        val rows = compose.onAllNodes(SemanticsMatcher("rendered day label") { node ->
            node.config.getOrElse(SemanticsProperties.TestTag) { "" }.startsWith("timeline-day-wheel-step-")
        }, useUnmergedTree = true).fetchSemanticsNodes()
        val labels = rows.map { it.config[SemanticsProperties.Text].single().text }
        assertEquals("Each date must have one moving representation, not crossfades", labels.size, labels.distinct().size)
        return rows.sortedBy { it.boundsInRoot.center.y }.associate { node ->
            node.config[SemanticsProperties.Text].single().text to node.boundsInRoot.center.y - wheel.top
        }
    }

    private companion object {
        const val HANDLE = "timeline-scroll-handle"
        const val THUMB = "timeline-scroll-thumb"
        val QUERY = TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")
        val DAYS = listOf("2026-08-31", "2026-08-28", "2026-08-23", "2026-08-17", "2026-08-12", "2026-08-06", "2026-08-02")
        val PERIODS = listOf(
            "2026-08-20", "2026-08-12", "2026-06-29", "2026-06-14", "2026-04-08", "2026-02-02",
            "2025-12-31", "2025-07-31", "2025-07-28", "2025-07-11", "2025-04-29", "2025-04-25", "2024-11-05",
        )
        val L_DATES = listOf(
            "2026-12-31", "2026-11-30", "2026-11-29", "2026-08-12", "2026-04-08", "2026-02-02",
            "2025-12-30", "2025-02-28", "2025-02-27", "2025-02-12", "2024-07-04",
        )
    }
}
