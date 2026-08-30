package com.mudlej.mjgallery.feature.browse

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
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
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelineDay
import com.mudlej.mjgallery.domain.media.TimelineIndex
import com.mudlej.mjgallery.domain.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.domain.preferences.TimelineGridProfile
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun bootstrapUsesInlineSkeletonWithoutDiagnosticCopy() {
        setTimeline(TimelineScreenState.Bootstrapping)
        compose.onNodeWithText("Building your library").assertDoesNotExist()
        compose.onNodeWithText("No accessible photos or videos.").assertDoesNotExist()
    }

    @Test
    fun selectedContentHasOnlyCompactReachableManageAction() {
        val changes = AtomicInteger()
        setTimeline(
            TimelineScreenState.Content(MediaAccessScope(MediaGrant.SELECTED, MediaGrant.SELECTED), TimelineIndex.Empty),
            callbacks = callbacks(change = { changes.incrementAndGet() }),
            tiles = listOf(tile(MediaKind.IMAGE, 1)),
        )
        compose.onNodeWithText("Selected access").assertDoesNotExist()
        compose.onNodeWithText("Refreshes on launch, resume, access changes, and Retry.").assertDoesNotExist()
        compose.onNodeWithContentDescription("Selected or limited access. Manage access.")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, changes.get())
    }

    @Test
    fun contentPagingGenerationCanShrinkToEmptyWithoutStaleIndexAccess() {
        val pages = MutableStateFlow(PagingData.from(listOf(tile(MediaKind.IMAGE, 1))))
        compose.setContent {
            val items = pages.collectAsLazyPagingItems()
            MjGalleryTheme {
                TimelineScreen(
                    TimelineScreenState.Content(MediaAccessScope(MediaGrant.SELECTED, MediaGrant.SELECTED), timelineIndexForCount(1)),
                    items,
                    GRID,
                    callbacks(),
                    EMPTY_PREVIEW,
                )
            }
        }
        compose.onNodeWithContentDescription("1").assertIsDisplayed()
        compose.runOnIdle { pages.value = PagingData.empty() }
        compose.onNodeWithContentDescription("1").assertDoesNotExist()
    }

    @Test
    fun selectedEmptyFullEmptyMixedAndUnavailableHaveDistinctTruthfulCopy() {
        val state = androidx.compose.runtime.mutableStateOf<TimelineScreenState>(
            TimelineScreenState.Empty(
                TimelineEmptyReason.SELECTED_SET_EMPTY,
                MediaAccessScope(MediaGrant.SELECTED, MediaGrant.SELECTED),
            ),
        )
        val retries = AtomicInteger()
        compose.setContent {
            val items = remember { flowOf(PagingData.empty<MediaTile>()) }.collectAsLazyPagingItems()
            MjGalleryTheme {
                TimelineScreen(
                    state.value,
                    items,
                    GRID,
                    callbacks(retry = { retries.incrementAndGet() }),
                    EMPTY_PREVIEW,
                )
            }
        }
        compose.onNodeWithText("Your selected set is empty.").assertIsDisplayed()
        compose.runOnIdle {
            state.value = TimelineScreenState.Empty(
                TimelineEmptyReason.NO_ACCESSIBLE_MEDIA,
                MediaAccessScope(MediaGrant.FULL, MediaGrant.DENIED),
            )
        }
        compose.onNodeWithText("No accessible photos or videos.").assertIsDisplayed()
        compose.onNodeWithContentDescription("Selected or limited access. Manage access.").assertIsDisplayed()
        compose.runOnIdle { state.value = TimelineScreenState.Unavailable }
        compose.onNodeWithText("Library unavailable").assertIsDisplayed()
        compose.onNodeWithText("Try again").performClick()
        assertEquals(1, retries.get())
    }

    @Test
    fun fullAccessContentHasNoPersistentAccessOrRefreshPolicyCopy() {
        setTimeline(
            TimelineScreenState.Content(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL), TimelineIndex.Empty),
            tiles = listOf(tile(MediaKind.IMAGE, 8)),
        )

        compose.onNodeWithText("Full access").assertDoesNotExist()
        compose.onNodeWithText("Refreshes on launch, resume, access changes, and Retry.")
            .assertDoesNotExist()
        compose.onNodeWithContentDescription("8").assertIsDisplayed()
    }

    @Test
    fun gifUsesFormatBadgeWithoutVisibleFilenameLabel() {
        setTimeline(
            TimelineScreenState.Content(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL), TimelineIndex.Empty),
            tiles = listOf(tile(MediaKind.IMAGE, 9).copy(mimeType = "image/gif")),
        )

        compose.onNodeWithText("GIF").assertIsDisplayed()
        compose.onNodeWithText("9").assertDoesNotExist()
        compose.onNodeWithContentDescription("9").assertIsDisplayed()
    }

    @Test
    fun outwardPinchChangesAutomaticCompactGridFromThreeToTwo() {
        val reported = AtomicReference<Pair<TimelineGridProfile, TimelineGridColumnChoice>?>(null)
        setTimeline(
            state = TimelineScreenState.Content(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL), TimelineIndex.Empty),
            callbacks = callbacks(grid = { profile, choice -> reported.set(profile to choice) }),
            tiles = (1L..24L).map { tile(MediaKind.IMAGE, it) },
            modifier = Modifier.width(360.dp).height(700.dp),
        )

        compose.onNodeWithTag("timeline-grid").performTouchInput {
            val focal = center
            down(0, focal + Offset(-24f, 0f))
            down(1, focal + Offset(24f, 0f))
            moveTo(0, focal + Offset(-34f, 0f))
            moveTo(1, focal + Offset(34f, 0f))
            up(0)
            up(1)
        }

        assertEquals(
            TimelineGridProfile.COMPACT to TimelineGridColumnChoice.TWO,
            reported.get(),
        )
    }

    @Test
    fun subThresholdPinchDoesNotPersistGridChoice() {
        val reports = AtomicInteger()
        setTimeline(
            state = TimelineScreenState.Content(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL), TimelineIndex.Empty),
            callbacks = callbacks(grid = { _, _ -> reports.incrementAndGet() }),
            tiles = (1L..24L).map { tile(MediaKind.IMAGE, it) },
            modifier = Modifier.width(360.dp).height(700.dp),
        )

        compose.onNodeWithTag("timeline-grid").performTouchInput {
            val focal = center
            down(0, focal + Offset(-30f, 0f))
            down(1, focal + Offset(30f, 0f))
            moveTo(0, focal + Offset(-32f, 0f))
            moveTo(1, focal + Offset(32f, 0f))
            up(0)
            up(1)
        }

        assertEquals(0, reports.get())
    }

    @Test
    fun inwardPinchStopsAtExpandedMaximumOfTen() {
        val reported = AtomicReference<Pair<TimelineGridProfile, TimelineGridColumnChoice>?>(null)
        setTimeline(
            state = TimelineScreenState.Content(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL), TimelineIndex.Empty),
            gridConfiguration = TimelineGridConfiguration(
                TimelineGridProfile.EXPANDED,
                TimelineGridColumnChoice.TWO,
            ),
            callbacks = callbacks(grid = { profile, choice -> reported.set(profile to choice) }),
            tiles = (1L..60L).map { tile(MediaKind.IMAGE, it) },
            modifier = Modifier.width(600.dp).height(700.dp),
            density = Density(1f),
        )

        compose.onNodeWithTag("timeline-grid").performTouchInput {
            val focal = center
            down(0, focal + Offset(-200f, 0f))
            down(1, focal + Offset(200f, 0f))
            moveTo(0, focal + Offset(-10f, 0f))
            moveTo(1, focal + Offset(10f, 0f))
            up(0)
            up(1)
        }

        assertEquals(
            TimelineGridProfile.EXPANDED to TimelineGridColumnChoice.TEN,
            reported.get(),
        )
    }

    @Test
    fun oneFingerSwipeStillScrollsLoadedTimeline() {
        setTimeline(
            state = TimelineScreenState.Content(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL), TimelineIndex.Empty),
            gridConfiguration = TimelineGridConfiguration(
                TimelineGridProfile.COMPACT,
                TimelineGridColumnChoice.THREE,
            ),
            tiles = (1L..60L).map { tile(MediaKind.IMAGE, it) },
            modifier = Modifier.width(360.dp).height(700.dp),
        )

        compose.onNodeWithContentDescription("4").assertIsDisplayed()
        compose.onNodeWithTag("timeline-grid").performTouchInput {
            down(0, center + Offset(0f, 100f))
            moveTo(0, center + Offset(0f, 50f))
            moveTo(0, center)
            up(0)
        }
        compose.onNodeWithContentDescription("4").assertDoesNotExist()
    }

    @Test
    fun densityChangeKeepsFocalMediaTileAtSameVerticalOffset() {
        setTimeline(
            state = TimelineScreenState.Content(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL), TimelineIndex.Empty),
            gridConfiguration = TimelineGridConfiguration(
                TimelineGridProfile.COMPACT,
                TimelineGridColumnChoice.THREE,
            ),
            tiles = (1L..30L).map { tile(MediaKind.IMAGE, it) },
            modifier = Modifier.width(360.dp).height(700.dp),
        )

        val grid = compose.onNodeWithTag("timeline-grid")
        val tile = compose.onNodeWithContentDescription("7")
        val gridBounds = grid.fetchSemanticsNode().boundsInRoot
        val before = tile.fetchSemanticsNode().boundsInRoot.top
        val focal = tile.fetchSemanticsNode().boundsInRoot.center - gridBounds.topLeft
        grid.performTouchInput {
            down(0, focal + Offset(-20f, 0f))
            down(1, focal + Offset(20f, 0f))
            moveTo(0, focal + Offset(-30f, 0f))
            moveTo(1, focal + Offset(30f, 0f))
            up(0)
            up(1)
        }
        val after = tile.fetchSemanticsNode().boundsInRoot.top

        assertTrue(
            "Expected focal tile to remain within one pixel: $before vs $after",
            kotlin.math.abs(before - after) <= 1f,
        )
    }
    @Test
    fun fixedFiveUsesFourDpPaddingGapsAndSafeSquareEdges() {
        setTimeline(
            state = TimelineScreenState.Content(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL), TimelineIndex.Empty),
            gridConfiguration = TimelineGridConfiguration(
                TimelineGridProfile.COMPACT,
                TimelineGridColumnChoice.FIVE,
            ),
            tiles = (1L..20L).map { tile(MediaKind.IMAGE, it) },
            modifier = Modifier.width(264.dp).height(700.dp),
            density = Density(1f),
        )

        val gridBounds = compose.onNodeWithTag("timeline-grid").fetchSemanticsNode().boundsInRoot
        val first = compose.onNodeWithContentDescription("1").fetchSemanticsNode().boundsInRoot
        val second = compose.onNodeWithContentDescription("2").fetchSemanticsNode().boundsInRoot

        assertEquals(5, renderedContentColumns())
        assertEquals(gridBounds.left + 4f, first.left, 1f)
        assertTrue("Expected a padded 48 dp edge, got ${first.width}", first.width >= 48f)
        assertEquals(first.width, first.height, 1f)
        assertEquals(4f, second.left - first.right, 1f)
    }

    @Test
    fun skeletonAndContentUseIdenticalColumnGeometry() {
        val screenState = mutableStateOf<TimelineScreenState>(TimelineScreenState.Bootstrapping)
        compose.setContent {
            val items = remember {
                flowOf(PagingData.from((1L..20L).map { tile(MediaKind.IMAGE, it) }))
            }.collectAsLazyPagingItems()
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                MjGalleryTheme {
                    TimelineScreen(
                        state = screenState.value,
                        items = items,
                        gridConfiguration = TimelineGridConfiguration(
                            TimelineGridProfile.COMPACT,
                            TimelineGridColumnChoice.FOUR,
                        ),
                        callbacks = callbacks(),
                        preview = EMPTY_PREVIEW,
                        modifier = Modifier.width(212.dp).height(700.dp),
                    )
                }
            }
        }

        assertEquals(4, renderedSkeletonColumns())
        compose.runOnIdle {
            screenState.value = TimelineScreenState.Content(
                MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL),
                timelineIndexForCount(20),
            )
        }
        assertEquals(4, renderedContentColumns())
    }

    @Test
    fun inwardPinchStopsAtCompactMaximumOfFive() {
        val reported = AtomicReference<Pair<TimelineGridProfile, TimelineGridColumnChoice>?>(null)
        setTimeline(
            state = TimelineScreenState.Content(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL), TimelineIndex.Empty),
            gridConfiguration = TimelineGridConfiguration(
                TimelineGridProfile.COMPACT,
                TimelineGridColumnChoice.TWO,
            ),
            callbacks = callbacks(grid = { profile, choice -> reported.set(profile to choice) }),
            tiles = (1L..40L).map { tile(MediaKind.IMAGE, it) },
            modifier = Modifier.width(360.dp).height(700.dp),
            density = Density(1f),
        )

        compose.onNodeWithTag("timeline-grid").performTouchInput {
            val focal = center
            down(0, focal + Offset(-120f, 0f))
            down(1, focal + Offset(120f, 0f))
            moveTo(0, focal + Offset(-10f, 0f))
            moveTo(1, focal + Offset(10f, 0f))
            up(0)
            up(1)
        }

        assertEquals(
            TimelineGridProfile.COMPACT to TimelineGridColumnChoice.FIVE,
            reported.get(),
        )
        assertEquals(5, renderedContentColumns())
    }

    @Test
    fun thirdPointerCannotChangeCapturedPairScale() {
        val reported = AtomicReference<Pair<TimelineGridProfile, TimelineGridColumnChoice>?>(null)
        setTimeline(
            state = TimelineScreenState.Content(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL), TimelineIndex.Empty),
            gridConfiguration = TimelineGridConfiguration(
                TimelineGridProfile.COMPACT,
                TimelineGridColumnChoice.THREE,
            ),
            callbacks = callbacks(grid = { profile, choice -> reported.set(profile to choice) }),
            tiles = (1L..30L).map { tile(MediaKind.IMAGE, it) },
            modifier = Modifier.width(360.dp).height(700.dp),
            density = Density(1f),
        )

        compose.onNodeWithTag("timeline-grid").performTouchInput {
            val focal = center
            down(0, focal + Offset(-30f, 0f))
            down(1, focal + Offset(30f, 0f))
            down(2, focal + Offset(120f, 0f))
            moveTo(2, focal + Offset(260f, 0f))
            moveTo(0, focal + Offset(-40f, 0f))
            moveTo(1, focal + Offset(40f, 0f))
            up(0)
            up(1)
            up(2)
        }

        assertEquals(
            TimelineGridProfile.COMPACT to TimelineGridColumnChoice.TWO,
            reported.get(),
        )
    }

    @Test
    fun liftedCapturedPointerIsNeverReplacedByThirdPointer() {
        val reports = AtomicInteger()
        setTimeline(
            state = TimelineScreenState.Content(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL), TimelineIndex.Empty),
            gridConfiguration = TimelineGridConfiguration(
                TimelineGridProfile.COMPACT,
                TimelineGridColumnChoice.THREE,
            ),
            callbacks = callbacks(grid = { _, _ -> reports.incrementAndGet() }),
            tiles = (1L..30L).map { tile(MediaKind.IMAGE, it) },
            modifier = Modifier.width(360.dp).height(700.dp),
            density = Density(1f),
        )

        compose.onNodeWithTag("timeline-grid").performTouchInput {
            val focal = center
            down(0, focal + Offset(-30f, 0f))
            down(1, focal + Offset(30f, 0f))
            down(2, focal + Offset(60f, 0f))
            up(1)
            moveTo(0, focal + Offset(-100f, 0f))
            moveTo(2, focal + Offset(100f, 0f))
            up(0)
            up(2)
        }

        assertEquals(0, reports.get())
        assertEquals(3, renderedContentColumns())
    }

    @Test
    fun multiThresholdGestureSettlesExactlyOnce() {
        val reports = AtomicInteger()
        val choice = AtomicReference<TimelineGridColumnChoice>()
        setTimeline(
            state = TimelineScreenState.Content(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL), TimelineIndex.Empty),
            gridConfiguration = TimelineGridConfiguration(
                TimelineGridProfile.COMPACT,
                TimelineGridColumnChoice.FIVE,
            ),
            callbacks = callbacks(
                grid = { _, reported ->
                    reports.incrementAndGet()
                    choice.set(reported)
                },
            ),
            tiles = (1L..40L).map { tile(MediaKind.IMAGE, it) },
            modifier = Modifier.width(360.dp).height(700.dp),
            density = Density(1f),
        )

        compose.onNodeWithTag("timeline-grid").performTouchInput {
            val focal = center
            down(0, focal + Offset(-20f, 0f))
            down(1, focal + Offset(20f, 0f))
            moveTo(0, focal + Offset(-100f, 0f))
            moveTo(1, focal + Offset(100f, 0f))
            up(0)
            up(1)
        }

        assertEquals(1, reports.get())
        assertEquals(TimelineGridColumnChoice.TWO, choice.get())
    }


    @Test
    fun gestureKeepsActivationProfileAcrossConfigurationChange() {
        val configuration = mutableStateOf(
            TimelineGridConfiguration(
                TimelineGridProfile.COMPACT,
                TimelineGridColumnChoice.THREE,
            ),
        )
        val reported = AtomicReference<Pair<TimelineGridProfile, TimelineGridColumnChoice>?>(null)
        compose.setContent {
            val items = remember {
                flowOf(PagingData.from((1L..30L).map { tile(MediaKind.IMAGE, it) }))
            }.collectAsLazyPagingItems()
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                MjGalleryTheme {
                    TimelineScreen(
                        state = TimelineScreenState.Content(
                            MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL),
                            timelineIndexForCount(30),
                        ),
                        items = items,
                        gridConfiguration = configuration.value,
                        callbacks = callbacks(
                            grid = { profile, choice -> reported.set(profile to choice) },
                        ),
                        preview = EMPTY_PREVIEW,
                        modifier = Modifier.width(600.dp).height(700.dp),
                    )
                }
            }
        }
        val focal = compose.onNodeWithTag("timeline-grid").fetchSemanticsNode().boundsInRoot
            .let { Offset(it.width / 2f, it.height / 2f) }
        compose.onNodeWithTag("timeline-grid").performTouchInput {
            down(0, focal + Offset(-30f, 0f))
            down(1, focal + Offset(30f, 0f))
        }
        compose.runOnIdle {
            configuration.value = TimelineGridConfiguration(
                TimelineGridProfile.EXPANDED,
                TimelineGridColumnChoice.EIGHT,
            )
        }
        compose.onNodeWithTag("timeline-grid").performTouchInput {
            moveTo(0, focal + Offset(-40f, 0f))
            moveTo(1, focal + Offset(40f, 0f))
            up(0)
            up(1)
        }

        assertEquals(
            TimelineGridProfile.COMPACT to TimelineGridColumnChoice.TWO,
            reported.get(),
        )
    }

    @Test
    fun narrowedRegionRebasesRenderedAndPersistedChoice() {
        val width = mutableStateOf(600.dp)
        val reported = AtomicReference<Pair<TimelineGridProfile, TimelineGridColumnChoice>?>(null)
        compose.setContent {
            val items = remember {
                flowOf(PagingData.from((1L..60L).map { tile(MediaKind.IMAGE, it) }))
            }.collectAsLazyPagingItems()
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                MjGalleryTheme {
                    TimelineScreen(
                        state = TimelineScreenState.Content(
                            MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL),
                            timelineIndexForCount(60),
                        ),
                        items = items,
                        gridConfiguration = TimelineGridConfiguration(
                            TimelineGridProfile.EXPANDED,
                            TimelineGridColumnChoice.EIGHT,
                        ),
                        callbacks = callbacks(
                            grid = { profile, choice -> reported.set(profile to choice) },
                        ),
                        preview = EMPTY_PREVIEW,
                        modifier = Modifier.width(width.value).height(700.dp),
                    )
                }
            }
        }
        val focal = compose.onNodeWithTag("timeline-grid").fetchSemanticsNode().boundsInRoot
            .let { Offset(it.width / 2f, it.height / 2f) }
        compose.onNodeWithTag("timeline-grid").performTouchInput {
            down(0, focal + Offset(-40f, 0f))
            down(1, focal + Offset(40f, 0f))
            moveTo(0, focal + Offset(-50f, 0f))
            moveTo(1, focal + Offset(50f, 0f))
        }
        compose.runOnIdle { width.value = 220.dp }
        assertEquals(4, renderedContentColumns())
        compose.onNodeWithTag("timeline-grid").performTouchInput {
            up(0)
            up(1)
        }

        assertEquals(
            TimelineGridProfile.EXPANDED to TimelineGridColumnChoice.FOUR,
            reported.get(),
        )
    }

    @Test
    fun savedCompletionKeepsOptimisticColumnsUntilConfigurationCollects() {
        val completion = CompletableDeferred<TimelineGridPreferenceWriteResult>()
        val configuration = mutableStateOf(
            TimelineGridConfiguration(
                TimelineGridProfile.COMPACT,
                TimelineGridColumnChoice.THREE,
            ),
        )
        compose.setContent {
            val items = remember {
                flowOf(PagingData.from((1L..30L).map { tile(MediaKind.IMAGE, it) }))
            }.collectAsLazyPagingItems()
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                MjGalleryTheme {
                    TimelineScreen(
                        state = TimelineScreenState.Content(
                            MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL),
                            timelineIndexForCount(30),
                        ),
                        items = items,
                        gridConfiguration = configuration.value,
                        callbacks = callbacks(
                            gridResult = { _, _ -> completion.await() },
                        ),
                        preview = EMPTY_PREVIEW,
                        modifier = Modifier.width(360.dp).height(700.dp),
                    )
                }
            }
        }

        outwardThresholdGesture()
        assertEquals(2, renderedContentColumns())
        compose.runOnIdle {
            completion.complete(TimelineGridPreferenceWriteResult.SAVED)
        }
        assertEquals(2, renderedContentColumns())
        compose.runOnIdle {
            configuration.value = TimelineGridConfiguration(
                TimelineGridProfile.COMPACT,
                TimelineGridColumnChoice.TWO,
            )
        }
        compose.waitUntil(timeoutMillis = 5_000) { renderedContentColumns() == 2 }
        assertEquals(2, renderedContentColumns())
    }

    @Test
    fun failedCompletionRollsBackWithoutMovingFocalTile() {
        setTimeline(
            state = TimelineScreenState.Content(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL), TimelineIndex.Empty),
            gridConfiguration = TimelineGridConfiguration(
                TimelineGridProfile.COMPACT,
                TimelineGridColumnChoice.THREE,
            ),
            callbacks = callbacks(
                gridResult = { _, _ -> TimelineGridPreferenceWriteResult.FAILED },
            ),
            tiles = (1L..30L).map { tile(MediaKind.IMAGE, it) },
            modifier = Modifier.width(360.dp).height(700.dp),
            density = Density(1f),
        )

        val grid = compose.onNodeWithTag("timeline-grid")
        val focalTile = compose.onNodeWithContentDescription("7")
        val gridBounds = grid.fetchSemanticsNode().boundsInRoot
        val before = focalTile.fetchSemanticsNode().boundsInRoot.top
        val focal = focalTile.fetchSemanticsNode().boundsInRoot.center - gridBounds.topLeft
        grid.performTouchInput {
            down(0, focal + Offset(-20f, 0f))
            down(1, focal + Offset(20f, 0f))
            moveTo(0, focal + Offset(-30f, 0f))
            moveTo(1, focal + Offset(30f, 0f))
            up(0)
            up(1)
        }

        val after = focalTile.fetchSemanticsNode().boundsInRoot.top
        assertEquals(3, renderedContentColumns())
        assertTrue(
            "Expected failed rollback to retain focal offset: $before vs $after",
            kotlin.math.abs(before - after) <= 1f,
        )
    }

    @Test
    fun staleFailedCompletionCannotClearNewerGesture() {
        val first = CompletableDeferred<TimelineGridPreferenceWriteResult>()
        val second = CompletableDeferred<TimelineGridPreferenceWriteResult>()
        val writeIndex = AtomicInteger()
        setTimeline(
            state = TimelineScreenState.Content(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL), TimelineIndex.Empty),
            gridConfiguration = TimelineGridConfiguration(
                TimelineGridProfile.COMPACT,
                TimelineGridColumnChoice.THREE,
            ),
            callbacks = callbacks(
                gridResult = { _, _ ->
                    if (writeIndex.getAndIncrement() == 0) first.await() else second.await()
                },
            ),
            tiles = (1L..40L).map { tile(MediaKind.IMAGE, it) },
            modifier = Modifier.width(360.dp).height(700.dp),
            density = Density(1f),
        )

        outwardThresholdGesture()
        compose.onNodeWithTag("timeline-grid").performTouchInput {
            val focal = center
            down(0, focal + Offset(-100f, 0f))
            down(1, focal + Offset(100f, 0f))
            moveTo(0, focal + Offset(-60f, 0f))
            moveTo(1, focal + Offset(60f, 0f))
            up(0)
            up(1)
        }
        assertEquals(5, renderedContentColumns())
        compose.runOnIdle {
            first.complete(TimelineGridPreferenceWriteResult.FAILED)
        }
        assertEquals(5, renderedContentColumns())
        compose.runOnIdle {
            second.complete(TimelineGridPreferenceWriteResult.SAVED)
        }
        assertEquals(5, renderedContentColumns())
    }

    @Test
    fun replacementSnapshotRestoresStableFocalKey() {
        val pages = MutableStateFlow(
            PagingData.from((1L..30L).map { tile(MediaKind.IMAGE, it) }),
        )
        val timelineIndex = mutableStateOf(timelineIndexForCount(30))
        compose.setContent {
            val items = pages.collectAsLazyPagingItems()
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                MjGalleryTheme {
                    TimelineScreen(
                        state = TimelineScreenState.Content(
                            MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL),
                            timelineIndex.value,
                        ),
                        items = items,
                        gridConfiguration = TimelineGridConfiguration(
                            TimelineGridProfile.COMPACT,
                            TimelineGridColumnChoice.THREE,
                        ),
                        callbacks = callbacks(),
                        preview = EMPTY_PREVIEW,
                        modifier = Modifier.width(360.dp).height(700.dp),
                    )
                }
            }
        }
        val gridBounds = compose.onNodeWithTag("timeline-grid").fetchSemanticsNode().boundsInRoot
        val focal = compose.onNodeWithContentDescription("7")
            .fetchSemanticsNode().boundsInRoot.center - gridBounds.topLeft
        compose.onNodeWithTag("timeline-grid").performTouchInput {
            down(0, focal + Offset(-20f, 0f))
            down(1, focal + Offset(20f, 0f))
        }
        compose.runOnIdle {
            timelineIndex.value = timelineIndexForCount(31)
            pages.value = PagingData.from(
                listOf(tile(MediaKind.IMAGE, 99)) +
                    (1L..30L).map { tile(MediaKind.IMAGE, it) },
            )
        }
        val before = compose.onNodeWithContentDescription("7").fetchSemanticsNode().boundsInRoot.top
        compose.onNodeWithTag("timeline-grid").performTouchInput {
            moveTo(0, focal + Offset(-30f, 0f))
            moveTo(1, focal + Offset(30f, 0f))
            up(0)
            up(1)
        }
        val after = compose.onNodeWithContentDescription("7").fetchSemanticsNode().boundsInRoot.top

        assertTrue(
            "Expected replacement lookup to retain focal key offset: $before vs $after",
            kotlin.math.abs(before - after) <= 1f,
        )
    }

    @Test
    fun removedFocalKeyUsesClampedFallbackIndex() {
        val pages = MutableStateFlow(
            PagingData.from((1L..30L).map { tile(MediaKind.IMAGE, it) }),
        )
        val timelineIndex = mutableStateOf(timelineIndexForCount(30))
        compose.setContent {
            val items = pages.collectAsLazyPagingItems()
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                MjGalleryTheme {
                    TimelineScreen(
                        state = TimelineScreenState.Content(
                            MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL),
                            timelineIndex.value,
                        ),
                        items = items,
                        gridConfiguration = TimelineGridConfiguration(
                            TimelineGridProfile.COMPACT,
                            TimelineGridColumnChoice.THREE,
                        ),
                        callbacks = callbacks(),
                        preview = EMPTY_PREVIEW,
                        modifier = Modifier.width(360.dp).height(700.dp),
                    )
                }
            }
        }
        val gridBounds = compose.onNodeWithTag("timeline-grid").fetchSemanticsNode().boundsInRoot
        val focal = compose.onNodeWithContentDescription("7")
            .fetchSemanticsNode().boundsInRoot.center - gridBounds.topLeft
        compose.onNodeWithTag("timeline-grid").performTouchInput {
            down(0, focal + Offset(-20f, 0f))
            down(1, focal + Offset(20f, 0f))
        }
        compose.runOnIdle {
            timelineIndex.value = timelineIndexForCount(29)
            pages.value = PagingData.from(
                (1L..30L)
                    .filterNot { it == 7L }
                    .map { tile(MediaKind.IMAGE, it) },
            )
        }
        val before = compose.onNodeWithContentDescription("8").fetchSemanticsNode().boundsInRoot.top
        compose.onNodeWithTag("timeline-grid").performTouchInput {
            moveTo(0, focal + Offset(-30f, 0f))
            moveTo(1, focal + Offset(30f, 0f))
            up(0)
            up(1)
        }
        val after = compose.onNodeWithContentDescription("8").fetchSemanticsNode().boundsInRoot.top

        assertTrue(
            "Expected removed-key fallback to retain nearest ordinal offset: $before vs $after",
            kotlin.math.abs(before - after) <= 1f,
        )
    }
    @Test
    fun precisionLanesSeparateYearMonthAndDayFromHandleMovement() {
        val zoneId = ZoneId.systemDefault()
        val tiles = listOf(
            LocalDate.of(2026, 12, 31),
            LocalDate.of(2026, 11, 30),
            LocalDate.of(2026, 11, 29),
            LocalDate.of(2025, 12, 30),
            LocalDate.of(2025, 2, 28),
            LocalDate.of(2025, 2, 27),
        ).mapIndexed { index, date ->
            tile(MediaKind.IMAGE, index.toLong() + 1).copy(
                timelineInstant = date.atStartOfDay(zoneId).toInstant().toEpochMilli(),
            )
        }
        setTimeline(
            state = TimelineScreenState.Content(
                MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL),
                TimelineIndex.Empty,
            ),
            tiles = tiles,
            modifier = Modifier.width(360.dp).height(360.dp),
            density = Density(1f),
        )
        val handle = compose.onNodeWithTag("timeline-scroll-handle")
        val handleBounds = handle.fetchSemanticsNode().boundsInRoot
        val handleX = handleBounds.width / 2f
        val yearX = -50f
        val monthX = -126f
        val dayX = -194f
        val startY = 2f

        handle.performTouchInput { down(Offset(handleX, startY)) }
        assertEquals(
            "Handle",
            compose.onNodeWithTag("timeline-date-labels")
                .fetchSemanticsNode()
                .config[SemanticsProperties.StateDescription],
        )
        assertEquals(
            "2026",
            compose.onNodeWithTag("timeline-year-wheel")
                .fetchSemanticsNode()
                .config[SemanticsProperties.StateDescription],
        )
        handle.performTouchInput { moveTo(Offset(yearX, startY)) }
        assertEquals(
            "Year",
            compose.onNodeWithTag("timeline-date-labels")
                .fetchSemanticsNode()
                .config[SemanticsProperties.StateDescription],
        )
        val frozenThumbTop = compose.onNodeWithTag("timeline-scroll-thumb")
            .fetchSemanticsNode()
            .boundsInRoot
            .top

        handle.performTouchInput { moveTo(Offset(yearX, startY + 23f)) }
        assertEquals(
            "A sub-threshold wheel movement changed the selected year",
            "2026",
            compose.onNodeWithTag("timeline-year-wheel")
                .fetchSemanticsNode()
                .config[SemanticsProperties.StateDescription],
        )
        handle.performTouchInput { moveTo(Offset(yearX, startY + 24f)) }
        assertEquals(
            "2025",
            compose.onNodeWithTag("timeline-year-wheel")
                .fetchSemanticsNode()
                .config[SemanticsProperties.StateDescription],
        )

        handle.performTouchInput { moveTo(Offset(monthX, startY + 24f)) }
        assertEquals(
            "Month",
            compose.onNodeWithTag("timeline-date-labels")
                .fetchSemanticsNode()
                .config[SemanticsProperties.StateDescription],
        )
        assertEquals(
            "Dec",
            compose.onNodeWithTag("timeline-month-wheel")
                .fetchSemanticsNode()
                .config[SemanticsProperties.StateDescription],
        )
        handle.performTouchInput { moveTo(Offset(monthX, startY + 48f)) }
        assertEquals(
            "Feb",
            compose.onNodeWithTag("timeline-month-wheel")
                .fetchSemanticsNode()
                .config[SemanticsProperties.StateDescription],
        )

        handle.performTouchInput { moveTo(Offset(dayX, startY + 48f)) }
        assertEquals(
            "Day",
            compose.onNodeWithTag("timeline-date-labels")
                .fetchSemanticsNode()
                .config[SemanticsProperties.StateDescription],
        )
        assertEquals(
            "28",
            compose.onNodeWithTag("timeline-day-wheel")
                .fetchSemanticsNode()
                .config[SemanticsProperties.StateDescription],
        )
        handle.performTouchInput { moveTo(Offset(dayX, startY + 72f)) }
        assertEquals(
            "27",
            compose.onNodeWithTag("timeline-day-wheel")
                .fetchSemanticsNode()
                .config[SemanticsProperties.StateDescription],
        )
        assertEquals(
            frozenThumbTop,
            compose.onNodeWithTag("timeline-scroll-thumb")
                .fetchSemanticsNode()
                .boundsInRoot
                .top,
            0f,
        )

        handle.performTouchInput { moveTo(Offset(handleX, startY + 120f)) }
        assertEquals(
            "Handle",
            compose.onNodeWithTag("timeline-date-labels")
                .fetchSemanticsNode()
                .config[SemanticsProperties.StateDescription],
        )
        val resumedThumbTop = compose.onNodeWithTag("timeline-scroll-thumb")
            .fetchSemanticsNode()
            .boundsInRoot
            .top
        assertTrue("Returning to handle mode did not resume thumb movement", resumedThumbTop != frozenThumbTop)
        handle.performTouchInput { up() }
    }

    @Test
    fun scrollHandleContinuouslyScrubsAcrossLoadedDaySteps() {
        val firstDay = TIMELINE_INSTANT
        val secondDay = firstDay - 86_400_000L
        val thirdDay = secondDay - 86_400_000L
        val tiles = (1L..12L).map { tile(MediaKind.IMAGE, it).copy(timelineInstant = firstDay) } +
            (101L..112L).map { tile(MediaKind.IMAGE, it).copy(timelineInstant = secondDay) } +
            (201L..212L).map { tile(MediaKind.IMAGE, it).copy(timelineInstant = thirdDay) }
        setTimeline(
            state = TimelineScreenState.Content(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL), TimelineIndex.Empty),
            tiles = tiles,
            modifier = Modifier.width(360.dp).height(360.dp),
        )

        val grid = compose.onNodeWithTag("timeline-grid")
        val gridBounds = grid.fetchSemanticsNode().boundsInRoot
        val handleBounds = compose.onNodeWithTag("timeline-scroll-handle")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
        grid.performTouchInput {
            val handleX = handleBounds.center.x - gridBounds.left
            down(Offset(handleX, handleBounds.top - gridBounds.top + 2f))
            advanceEventTime(2_000)
            moveTo(Offset(handleX, handleBounds.bottom - gridBounds.top - 2f))
            up()
        }

        compose.onNodeWithContentDescription("212").assertIsDisplayed()
    }

    @Test
    fun pressedScrollHandleShowsFloatingDateLabelsUntilRelease() {
        val firstDay = TIMELINE_INSTANT
        val secondDay = firstDay - 86_400_000L
        val thirdDay = secondDay - 86_400_000L
        val fourthDay = thirdDay - 86_400_000L
        val fifthDay = fourthDay - 86_400_000L
        val tiles = listOf(
            tile(MediaKind.IMAGE, 1).copy(timelineInstant = firstDay),
            tile(MediaKind.IMAGE, 2).copy(timelineInstant = secondDay),
            tile(MediaKind.IMAGE, 3).copy(timelineInstant = thirdDay),
            tile(MediaKind.IMAGE, 4).copy(timelineInstant = fourthDay),
            tile(MediaKind.IMAGE, 5).copy(timelineInstant = fifthDay),
        )
        setTimeline(
            state = TimelineScreenState.Content(
                MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL),
                TimelineIndex.Empty,
            ),
            tiles = tiles,
            modifier = Modifier.width(360.dp).height(360.dp),
            density = Density(1f),
        )
        val handle = compose.onNodeWithTag("timeline-scroll-handle")

        handle.performTouchInput { down(center) }
        compose.onNodeWithTag("timeline-date-labels").assertIsDisplayed()
        compose.onNodeWithTag("timeline-year-wheel").assertIsDisplayed()
        compose.onNodeWithTag("timeline-month-wheel").assertIsDisplayed()
        compose.onNodeWithTag("timeline-day-wheel").assertIsDisplayed()
        val yearRight = compose.onNodeWithTag("timeline-year-wheel")
            .fetchSemanticsNode()
            .boundsInRoot
            .right
        val yearLeft = compose.onNodeWithTag("timeline-year-wheel")
            .fetchSemanticsNode()
            .boundsInRoot
            .left
        val monthRight = compose.onNodeWithTag("timeline-month-wheel")
            .fetchSemanticsNode()
            .boundsInRoot
            .right
        val monthLeft = compose.onNodeWithTag("timeline-month-wheel")
            .fetchSemanticsNode()
            .boundsInRoot
            .left
        val dayRight = compose.onNodeWithTag("timeline-day-wheel")
            .fetchSemanticsNode()
            .boundsInRoot
            .right
        val thumbLeft = compose.onNodeWithTag("timeline-scroll-thumb")
            .fetchSemanticsNode()
            .boundsInRoot
            .left
        assertTrue(
            "The year wheel is less than 16 dp from the receiver: $yearRight vs $thumbLeft",
            thumbLeft - yearRight >= 16f,
        )
        assertTrue("Month is not outside Year", monthRight <= yearLeft)
        assertTrue("Day is not outside Month", dayRight <= monthLeft)
        handle.performTouchInput { up() }
        compose.onNodeWithTag("timeline-date-labels").assertDoesNotExist()
    }

    @Test
    fun activeDateLevelRollsVerticallyWithScrollDirection() {
        val tiles = (0L..4L).map { dayOffset ->
            tile(MediaKind.IMAGE, dayOffset + 1).copy(
                timelineInstant = TIMELINE_INSTANT - dayOffset * 86_400_000L,
            )
        }
        setTimeline(
            state = TimelineScreenState.Content(
                MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL),
                TimelineIndex.Empty,
            ),
            tiles = tiles,
            modifier = Modifier.width(360.dp).height(360.dp),
            density = Density(1f),
        )
        val handle = compose.onNodeWithTag("timeline-scroll-handle")

        handle.performTouchInput { down(Offset(center.x, 2f)) }
        handle.performTouchInput { moveTo(Offset(-194f, 2f)) }
        val frozenThumbTop = compose.onNodeWithTag("timeline-scroll-thumb")
            .fetchSemanticsNode()
            .boundsInRoot
            .top
        compose.onNodeWithTag("timeline-day-wheel-step-0", useUnmergedTree = true)
            .assertIsDisplayed()
        val initialWheelTop = compose.onNodeWithTag("timeline-day-wheel")
            .fetchSemanticsNode()
            .boundsInRoot
            .top
        val initialMiddleDateTop = compose
            .onNodeWithTag("timeline-day-wheel-step-2", useUnmergedTree = true)
            .fetchSemanticsNode()
            .boundsInRoot
            .top - initialWheelTop

        compose.mainClock.autoAdvance = false
        try {
            handle.performTouchInput {
                moveTo(Offset(-194f, 98f))
            }
            compose.mainClock.advanceTimeBy(70)

            val middleDateNodes = compose
                .onAllNodesWithTag("timeline-day-wheel-step-2", useUnmergedTree = true)
                .fetchSemanticsNodes()
            assertEquals(
                "A wheel date must have one moving representation, not duplicate crossfading rows",
                1,
                middleDateNodes.size,
            )
            val movingWheelTop = compose.onNodeWithTag("timeline-day-wheel")
                .fetchSemanticsNode()
                .boundsInRoot
                .top
            val movingMiddleDateTop =
                middleDateNodes.single().boundsInRoot.top - movingWheelTop
            assertTrue(
                "The date strip did not move upward through the wheel: " +
                    "$movingMiddleDateTop vs $initialMiddleDateTop",
                movingMiddleDateTop < initialMiddleDateTop,
            )
            val movingThumbTop = compose.onNodeWithTag("timeline-scroll-thumb")
                .fetchSemanticsNode()
                .boundsInRoot
                .top
            assertEquals(
                "Wheel rotation moved the thumb",
                frozenThumbTop,
                movingThumbTop,
                0f,
            )
        } finally {
            compose.mainClock.autoAdvance = true
            handle.performTouchInput { up() }
        }
    }

    @Test
    fun keyboardMovesByDayWithoutRequiringTheDragGesture() {
        val tiles = (0L..1L).map { dayOffset ->
            tile(MediaKind.IMAGE, dayOffset + 1).copy(
                timelineInstant = TIMELINE_INSTANT - dayOffset * 86_400_000L,
            )
        }
        setTimeline(
            state = TimelineScreenState.Content(
                MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL),
                TimelineIndex.Empty,
            ),
            tiles = tiles,
            modifier = Modifier.width(360.dp).height(700.dp),
            density = Density(1f),
        )
        val handle = compose.onNodeWithTag("timeline-scroll-handle")
        val initialDate = handle.fetchSemanticsNode()
            .config[SemanticsProperties.StateDescription]

        handle.performSemanticsAction(SemanticsActions.RequestFocus)
        handle.performKeyInput {
            keyDown(Key.DirectionDown)
            keyUp(Key.DirectionDown)
        }

        val movedDate = handle.fetchSemanticsNode()
            .config[SemanticsProperties.StateDescription]
        assertTrue("Down did not move to another available day", movedDate != initialDate)
    }

    @Test
    fun largeFontWheelRowsRemainSeparated() {
        val tiles = (0L..4L).map { dayOffset ->
            tile(MediaKind.IMAGE, dayOffset + 1).copy(
                timelineInstant = TIMELINE_INSTANT - dayOffset * 86_400_000L,
            )
        }
        setTimeline(
            state = TimelineScreenState.Content(
                MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL),
                TimelineIndex.Empty,
            ),
            tiles = tiles,
            modifier = Modifier.width(360.dp).height(360.dp),
            density = Density(density = 1f, fontScale = 2f),
        )
        val handle = compose.onNodeWithTag("timeline-scroll-handle")

        handle.performTouchInput { down(Offset(center.x, 2f)) }
        val selectedBounds = compose
            .onNodeWithTag("timeline-day-wheel-step-0", useUnmergedTree = true)
            .fetchSemanticsNode()
            .boundsInRoot
        val neighboringBounds = compose
            .onNodeWithTag("timeline-day-wheel-step-1", useUnmergedTree = true)
            .fetchSemanticsNode()
            .boundsInRoot
        val wheelBounds = compose.onNodeWithTag("timeline-day-wheel")
            .fetchSemanticsNode()
            .boundsInRoot
        assertTrue(
            "Large-font day labels overlap: $selectedBounds and $neighboringBounds",
            selectedBounds.bottom <= neighboringBounds.top,
        )
        assertTrue(
            "Large-font day labels are clipped by $wheelBounds",
            selectedBounds.top >= wheelBounds.top &&
                neighboringBounds.bottom <= wheelBounds.bottom,
        )
        handle.performTouchInput { up() }
    }

    @Test
    fun rtlMovesInwardFromTrailingHandleToYearLane() {
        val zoneId = ZoneId.systemDefault()
        val tiles = listOf(
            LocalDate.of(2026, 8, 30),
            LocalDate.of(2025, 8, 30),
        ).mapIndexed { index, date ->
            tile(MediaKind.IMAGE, index.toLong() + 1).copy(
                timelineInstant = date.atStartOfDay(zoneId).toInstant().toEpochMilli(),
            )
        }
        setTimeline(
            state = TimelineScreenState.Content(
                MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL),
                TimelineIndex.Empty,
            ),
            tiles = tiles,
            modifier = Modifier.width(360.dp).height(360.dp),
            density = Density(1f),
            layoutDirection = LayoutDirection.Rtl,
        )
        val handle = compose.onNodeWithTag("timeline-scroll-handle")
        val handleWidth = handle.fetchSemanticsNode().boundsInRoot.width

        handle.performTouchInput { down(Offset(handleWidth / 2f, 2f)) }
        handle.performTouchInput { moveTo(Offset(handleWidth + 50f, 2f)) }

        assertEquals(
            "Year",
            compose.onNodeWithTag("timeline-date-labels")
                .fetchSemanticsNode()
                .config[SemanticsProperties.StateDescription],
        )
        val thumbRight = compose.onNodeWithTag("timeline-scroll-thumb")
            .fetchSemanticsNode()
            .boundsInRoot
            .right
        val yearLeft = compose.onNodeWithTag("timeline-year-wheel")
            .fetchSemanticsNode()
            .boundsInRoot
            .left
        assertTrue("RTL Year wheel is not inward from the handle", yearLeft - thumbRight >= 16f)
        handle.performTouchInput { up() }
    }

    @Test
    fun scrollHandleDrawsNoFullHeightRailOverTimelineContent() {
        setTimeline(
            state = TimelineScreenState.Content(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL), TimelineIndex.Empty),
            tiles = listOf(tile(MediaKind.IMAGE, 1)),
            modifier = Modifier.width(360.dp).height(360.dp),
            density = Density(1f),
        )

        compose.onNodeWithTag("timeline-scroll-track").assertDoesNotExist()
    }

    @Test
    fun scrollThumbIsAttachedToTrailingTimelineEdge() {
        setTimeline(
            state = TimelineScreenState.Content(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL), TimelineIndex.Empty),
            tiles = listOf(tile(MediaKind.IMAGE, 1)),
            modifier = Modifier.width(360.dp).height(360.dp),
            density = Density(1f),
        )

        val timelineRight = compose.onNodeWithTag("timeline-grid")
            .fetchSemanticsNode()
            .boundsInRoot
            .right
        val thumbRight = compose.onNodeWithTag("timeline-scroll-thumb")
            .fetchSemanticsNode()
            .boundsInRoot
            .right
        assertTrue(
            "Scroll thumb right edge $thumbRight was inset from Timeline edge $timelineRight",
            kotlin.math.abs(timelineRight - thumbRight) <= 1f,
        )
    }

    @Test
    fun videoAndPreviewFailureKeepLocalizedSemanticsInArabicRtl() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val configuration = Configuration(context.resources.configuration).apply { setLocale(Locale("ar")) }
        val arabicContext = context.createConfigurationContext(configuration)
        compose.setContent {
            val items = remember {
                flowOf(PagingData.from(listOf(tile(MediaKind.VIDEO, 7).copy(durationMillis = 65_000))))
            }
                .collectAsLazyPagingItems()
            CompositionLocalProvider(
                LocalContext provides arabicContext,
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                MjGalleryTheme {
                    TimelineScreen(
                        state = TimelineScreenState.Content(
                            MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL),
                            timelineIndexForCount(1),
                        ),
                        items = items,
                        gridConfiguration = GRID,
                        callbacks = callbacks(),
                        preview = TimelinePreview { _, _, failure, modifier ->
                            Box(modifier) { Text(failure) }
                        },
                    )
                }
            }
        }
        compose.onNodeWithText("المعاينة غير متاحة").assertIsDisplayed()
        compose.onNodeWithTag("timeline-duration").assertIsDisplayed()
        compose.onNodeWithContentDescription("فيديو", substring = true).assertIsDisplayed()
    }

    private fun setTimeline(
        state: TimelineScreenState,
        callbacks: TimelineCallbacks = callbacks(),
        tiles: List<MediaTile> = emptyList(),
        gridConfiguration: TimelineGridConfiguration = GRID,
        modifier: Modifier = Modifier,
        density: Density? = null,
        layoutDirection: LayoutDirection? = null,
    ) {
        compose.setContent {
            val items = remember(tiles) { flowOf(PagingData.from(tiles)) }.collectAsLazyPagingItems()
            val resolvedState = remember(state, tiles) {
                if (state is TimelineScreenState.Content) {
                    state.copy(timelineIndex = timelineIndex(tiles))
                } else {
                    state
                }
            }
            val resolvedDensity = density ?: LocalDensity.current
            val resolvedLayoutDirection = layoutDirection ?: LocalLayoutDirection.current
            CompositionLocalProvider(
                LocalDensity provides resolvedDensity,
                LocalLayoutDirection provides resolvedLayoutDirection,
            ) {
                MjGalleryTheme {
                    TimelineScreen(
                        state = resolvedState,
                        items = items,
                        gridConfiguration = gridConfiguration,
                        callbacks = callbacks,
                        preview = EMPTY_PREVIEW,
                        modifier = modifier,
                    )
                }
            }
        }
    }

    private fun timelineIndexForCount(itemCount: Int): TimelineIndex =
        if (itemCount == 0) {
            TimelineIndex.Empty
        } else {
            TimelineIndex(
                itemCount = itemCount,
                days = listOf(
                    TimelineDay(
                        startIndex = 0,
                        itemCount = itemCount,
                        timelineInstant = TIMELINE_INSTANT,
                    ),
                ),
            )
        }
    private fun timelineIndex(tiles: List<MediaTile>): TimelineIndex {
        val zone = ZoneId.systemDefault()
        val days = buildList {

            var startIndex = 0
            while (startIndex < tiles.size) {
                val timelineInstant = tiles[startIndex].timelineInstant
                val epochDay = Instant.ofEpochMilli(timelineInstant).atZone(zone).toLocalDate()
                var endIndex = startIndex + 1
                while (
                    endIndex < tiles.size &&
                    Instant.ofEpochMilli(tiles[endIndex].timelineInstant)
                        .atZone(zone)
                        .toLocalDate() == epochDay
                ) {
                    endIndex += 1
                }
                add(
                    TimelineDay(
                        startIndex = startIndex,
                        itemCount = endIndex - startIndex,
                        timelineInstant = timelineInstant,
                    ),
                )
                startIndex = endIndex
            }
        }
        return TimelineIndex(itemCount = tiles.size, days = days)
    }

    private fun callbacks(
        change: () -> Unit = {},
        retry: () -> Unit = {},
        grid: (TimelineGridProfile, TimelineGridColumnChoice) -> Unit = { _, _ -> },
        gridResult:
            suspend (TimelineGridProfile, TimelineGridColumnChoice) ->
                TimelineGridPreferenceWriteResult = { profile, choice ->
                    grid(profile, choice)
                    TimelineGridPreferenceWriteResult.SAVED
                },
    ) = TimelineCallbacks({}, change, retry, {}, gridResult)

    private fun renderedContentColumns(ids: LongRange = 1L..60L): Int {
        val bounds = ids.mapNotNull { id ->
            try {
                compose.onNodeWithContentDescription(id.toString())
                    .fetchSemanticsNode()
                    .boundsInRoot
            } catch (_: AssertionError) {
                null
            }
        }
        val firstTop = bounds.minOf { it.top }
        return bounds.count { kotlin.math.abs(it.top - firstTop) <= 1f }
    }

    private fun renderedSkeletonColumns(): Int {
        val bounds = compose.onAllNodesWithTag("timeline-skeleton-tile")
            .fetchSemanticsNodes()
            .map { it.boundsInRoot }
        val firstTop = bounds.minOf { it.top }
        return bounds.count { kotlin.math.abs(it.top - firstTop) <= 1f }
    }
    private fun outwardThresholdGesture() {
        compose.onNodeWithTag("timeline-grid").performTouchInput {
            val focal = center
            down(0, focal + Offset(-30f, 0f))
            down(1, focal + Offset(30f, 0f))
            moveTo(0, focal + Offset(-40f, 0f))
            moveTo(1, focal + Offset(40f, 0f))
            up(0)
            up(1)
        }
    }


    private fun tile(kind: MediaKind, id: Long): MediaTile {
        val key = MediaKey.create("external_primary", kind, id).getOrNull()!!
        return MediaTile(
            key,
            "$id",
            if (kind == MediaKind.IMAGE) "image/jpeg" else "video/mp4",
            10,
            10,
            0,
            TIMELINE_INSTANT,
            1,
            1,
            1,
        )
    }

    private companion object {
        const val TIMELINE_INSTANT = 1_700_006_400_000L
        val GRID = TimelineGridConfiguration(
            TimelineGridProfile.COMPACT,
            TimelineGridColumnChoice.AUTOMATIC,
        )
        val EMPTY_PREVIEW = TimelinePreview { _, _, _, modifier -> Box(modifier) }
    }
}
