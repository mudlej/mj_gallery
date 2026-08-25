package com.mudlej.mjgallery.feature.browse

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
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
                TimelineScreen(state.value, items, callbacks(retry = { retries.incrementAndGet() }), EMPTY_PREVIEW)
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
    ) {
        compose.setContent {
            val items = remember(tiles) { flowOf(PagingData.from(tiles)) }.collectAsLazyPagingItems()
            MjGalleryTheme { TimelineScreen(state, items, callbacks, EMPTY_PREVIEW) }
        }
    }

    private fun callbacks(
        change: () -> Unit = {},
        retry: () -> Unit = {},
    ) = TimelineCallbacks({}, change, retry, {})

    private fun tile(kind: MediaKind, id: Long): MediaTile {
        val key = MediaKey.create("external_primary", kind, id).getOrNull()!!
        return MediaTile(key, "$id", if (kind == MediaKind.IMAGE) "image/jpeg" else "video/mp4", 10, 10, 0, System.currentTimeMillis(), 1, 1, 1)
    }

    private companion object {
        val EMPTY_PREVIEW = TimelinePreview { _, _, _, modifier -> Box(modifier) }
    }
}
