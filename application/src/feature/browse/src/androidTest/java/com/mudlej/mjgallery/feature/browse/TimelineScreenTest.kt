package com.mudlej.mjgallery.feature.browse

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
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
    ) {
        compose.setContent {
            val items = remember(tiles) { flowOf(PagingData.from(tiles)) }.collectAsLazyPagingItems()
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

    private fun callbacks(
        change: () -> Unit = {},
        retry: () -> Unit = {},
        grid: (TimelineGridProfile, TimelineGridColumnChoice) -> Unit = { _, _ -> },
    ) = TimelineCallbacks({}, change, retry, {}, grid)

    private fun tile(kind: MediaKind, id: Long): MediaTile {
        val key = MediaKey.create("external_primary", kind, id).getOrNull()!!
        return MediaTile(key, "$id", if (kind == MediaKind.IMAGE) "image/jpeg" else "video/mp4", 10, 10, 0, System.currentTimeMillis(), 1, 1, 1)
    }

    private companion object {
        val GRID = TimelineGridConfiguration(
            TimelineGridProfile.COMPACT,
            TimelineGridColumnChoice.AUTOMATIC,
        )
        val EMPTY_PREVIEW = TimelinePreview { _, _, _, modifier -> Box(modifier) }
    }
}
