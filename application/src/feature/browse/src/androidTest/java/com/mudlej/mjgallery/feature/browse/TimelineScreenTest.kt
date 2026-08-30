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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
import com.mudlej.mjgallery.domain.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.domain.preferences.TimelineGridProfile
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
            TimelineScreenState.Content(MediaAccessScope(MediaGrant.SELECTED, MediaGrant.SELECTED)),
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
                    TimelineScreenState.Content(MediaAccessScope(MediaGrant.SELECTED, MediaGrant.SELECTED)),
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
            TimelineScreenState.Content(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)),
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
            TimelineScreenState.Content(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)),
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
            state = TimelineScreenState.Content(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)),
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
            state = TimelineScreenState.Content(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)),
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
            state = TimelineScreenState.Content(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)),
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
            state = TimelineScreenState.Content(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)),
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
            state = TimelineScreenState.Content(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)),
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
            state = TimelineScreenState.Content(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)),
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
            )
        }
        assertEquals(4, renderedContentColumns())
    }

    @Test
    fun inwardPinchStopsAtCompactMaximumOfFive() {
        val reported = AtomicReference<Pair<TimelineGridProfile, TimelineGridColumnChoice>?>(null)
        setTimeline(
            state = TimelineScreenState.Content(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)),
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
            state = TimelineScreenState.Content(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)),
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
            state = TimelineScreenState.Content(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)),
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
            state = TimelineScreenState.Content(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)),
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
        assertEquals(2, renderedContentColumns())
    }

    @Test
    fun failedCompletionRollsBackWithoutMovingFocalTile() {
        setTimeline(
            state = TimelineScreenState.Content(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)),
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
            state = TimelineScreenState.Content(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)),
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
        compose.setContent {
            val items = pages.collectAsLazyPagingItems()
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                MjGalleryTheme {
                    TimelineScreen(
                        state = TimelineScreenState.Content(
                            MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL),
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
        compose.setContent {
            val items = pages.collectAsLazyPagingItems()
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                MjGalleryTheme {
                    TimelineScreen(
                        state = TimelineScreenState.Content(
                            MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL),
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
                        state = TimelineScreenState.Content(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)),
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
    ) {
        compose.setContent {
            val items = remember(tiles) { flowOf(PagingData.from(tiles)) }.collectAsLazyPagingItems()
            val resolvedDensity = density ?: LocalDensity.current
            CompositionLocalProvider(LocalDensity provides resolvedDensity) {
                MjGalleryTheme {
                    TimelineScreen(
                        state = state,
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
