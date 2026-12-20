package com.mudlej.mjgallery.feature.browse

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import java.time.LocalDate
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineScreenTest {
    @get:Rule val compose = createComposeRule()
    private val fixture by lazy { TimelineScreenFixture(compose) }

    @Test
    fun bootstrapPermissionEmptyAndUnavailableRemainTruthful() = with(fixture) {
        val requests = AtomicInteger()
        val retries = AtomicInteger()
        setTimeline(
            state = TimelineScreenState.PermissionRequired(DENIED),
            callbacks = callbacks(
                request = { requests.incrementAndGet() },
                retry = { retries.incrementAndGet() },
            ),
        )
        compose.onNodeWithText(
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
                .getString(com.mudlej.mjgallery.design.R.string.design_permission_action),
        ).performClick()
        assertEquals(1, requests.get())

        setTimeline(TimelineScreenState.Empty(TimelineEmptyReason.SELECTED_SET_EMPTY, SELECTED))
        compose.onNodeWithText("Your selected set is empty.").assertIsDisplayed()

        setTimeline(
            TimelineScreenState.Unavailable,
            callbacks = callbacks(retry = { retries.incrementAndGet() }),
        )
        compose.onNodeWithText("Library unavailable").assertIsDisplayed()
        compose.onNodeWithText("Try again").performClick()
        assertEquals(1, retries.get())
    }

    @Test
    fun selectedContentExposesCompactManageAction() = with(fixture) {
        val changes = AtomicInteger()
        setTimeline(
            content(scope = SELECTED, itemCount = 1),
            listOf(item(id = 1, ordinal = 0, startsDay = true)),
            callbacks(change = { changes.incrementAndGet() }),
        )

        val manage = compose.onNodeWithContentDescription("Selected or limited access. Manage access.")
        val target = manage.fetchSemanticsNode().touchBoundsInRoot
        with(manage.fetchSemanticsNode().layoutInfo.density) {
            assertTrue(target.height >= 48.dp.toPx() - 0.5f && target.width >= 48.dp.toPx() - 0.5f)
        }
        manage.assertHeightIsAtLeast(40.dp).performClick()
        assertEquals(1, changes.get())
    }

    @Test
    fun retainedContentExposesTruthfulRefreshFailureRetry() = with(fixture) {
        val retries = AtomicInteger()
        setTimeline(
            content(itemCount = 1).copy(refreshFailed = true),
            listOf(item(id = 1, ordinal = 0, startsDay = true)),
            callbacks = callbacks(retry = { retries.incrementAndGet() }),
        )

        compose.onNodeWithContentDescription("Retry refreshing Timeline").performClick()
        assertEquals(1, retries.get())
    }

    @Test
    fun theFirstLibraryScanShowsTheLoadingIndicatorInsteadOfBlankTiles() = with(fixture) {
        compose.mainClock.autoAdvance = false
        setTimeline(TimelineScreenState.Loading)
        compose.mainClock.advanceTimeBy(1_000)

        compose.onNodeWithTag("timeline-skeleton-grid").assertDoesNotExist()
        compose.onNodeWithText("Loading photos.").assertIsDisplayed()
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo,
            androidx.compose.ui.semantics.ProgressBarRangeInfo.Indeterminate)).assertIsDisplayed()
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun revisionMismatchShowsLoadingInsteadOfStalePageValuesOrPlaceholders() = with(fixture) {
        val stale = listOf(item(id = 7, ordinal = 50_000, revision = 7, startsDay = true))
        setTimeline(content(itemCount = 100_000, revision = 8).copy(navigationIndex = null), stale)

        compose.onNodeWithTag("timeline-skeleton-grid").assertIsDisplayed()
        compose.onNodeWithContentDescription("7", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("timeline-content-placeholder").assertDoesNotExist()

        setTimeline(content(itemCount = 100_000, revision = 8), stale)
        compose.onNodeWithTag("timeline-grid").assertIsDisplayed()
        compose.onNodeWithContentDescription("7", substring = true).assertDoesNotExist()
        Unit
    }

    @Test
    fun pageEpochDaysCreateOnlyFiniteLocalHeaders() = with(fixture) {
        val firstDay = LocalDate.of(2026, 8, 30).toEpochDay()
        val secondDay = firstDay - 1
        setTimeline(
            content(itemCount = 25_000).copy(navigationIndex = null),
            listOf(
                item(1, 10_000, epochDay = firstDay, startsDay = true),
                item(2, 10_001, epochDay = firstDay),
                item(3, 10_002, epochDay = secondDay, startsDay = true),
            ),
        )

        assertEquals(
            2,
            compose.onAllNodes(
                SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading),
            ).fetchSemanticsNodes().size,
        )
        compose.onNodeWithContentDescription("1, item 10001 of 25000", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("3, item 10003 of 25000", substring = true).assertIsDisplayed()
        Unit
    }

    @Test
    fun fixedFiveKeepsTwoDpGapsSquareCropsAndSafeEdges() = with(fixture) {
        setTimeline(
            content(itemCount = 20),
            (1L..20L).mapIndexed { index, id -> item(id, index, startsDay = index == 0) },
            gridConfiguration = TimelineGridConfiguration(
                TimelineGridProfile.COMPACT,
                TimelineGridColumnChoice.FIVE,
            ),
            modifier = androidx.compose.ui.Modifier.width(264.dp).height(700.dp),
            density = Density(1f),
        )

        val first = compose.onNodeWithContentDescription("1, item 1 of 20", substring = true)
            .fetchSemanticsNode().boundsInRoot
        val second = compose.onNodeWithContentDescription("2, item 2 of 20", substring = true)
            .fetchSemanticsNode().boundsInRoot
        assertTrue(first.width >= 48f)
        assertEquals(first.width, first.height, 1f)
        assertEquals(2f, second.left - first.right, 0.5f)
    }

    @Test
    fun ArabicVideoAndPreviewFailureKeepLocalizedSemantics() = with(fixture) {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val configuration = Configuration(context.resources.configuration).apply { setLocale(Locale("ar")) }
        val arabicContext = context.createConfigurationContext(configuration)
        compose.setContent {
            val items = remember {
                flowOf(PagingData.from(listOf(TimelinePagingItem(GENERATION, item(7, 0, startsDay = true)))))
            }.collectAsLazyPagingItems()
            CompositionLocalProvider(
                LocalContext provides arabicContext,
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                MjGalleryTheme {
                    TimelineScreen(
                        state = content(itemCount = 1),
                        items = items,
                        pagingGenerationIdentity = GENERATION,
                        gridConfiguration = GRID,
                        callbacks = callbacks(),
                        preview = TimelinePreview { _, _, failure, _, modifier ->
                            Box(modifier) { androidx.compose.material3.Text(failure) }
                        },
                        previewPrefetchLifecycle = EMPTY_PREFETCH,
                    )
                }
            }
        }
        compose.onNodeWithText("المعاينة غير متاحة").assertIsDisplayed()
        compose.onNodeWithContentDescription("فيديو", substring = true).assertIsDisplayed()
        Unit
    }

    @Test
    fun benchmarkIdentityMarkerRemainsExplicitlyOptIn() = with(fixture) {
        val markerCenter = with(compose.density) { 12.dp.roundToPx() }
        setTimeline(
            content(itemCount = 1),
            listOf(item(1, 0, startsDay = true)),
            preview = WHITE_PREVIEW,
        )
        val withoutMarker = compose.onNodeWithContentDescription("1, item 1 of 1", substring = true)
            .captureToImage().toPixelMap()[markerCenter, markerCenter]

        setTimeline(
            content(itemCount = 1),
            listOf(item(1, 0, startsDay = true)),
            preview = WHITE_PREVIEW,
            renderIdentityMarkers = true,
        )
        val withMarker = compose.onNodeWithContentDescription("1, item 1 of 1", substring = true)
            .captureToImage().toPixelMap()[markerCenter, markerCenter]

        assertEquals(Color.White, withoutMarker)
        assertTrue(withMarker != withoutMarker)
    }
}
