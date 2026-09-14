package com.mudlej.mjgallery.feature.browse

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.ext.junit.runners.AndroidJUnit4
import arrow.core.right
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.LibraryVisibility
import com.mudlej.mjgallery.library.TimelineReader
import com.mudlej.mjgallery.library.TimelineGeneration
import com.mudlej.mjgallery.library.TimelineResolvedTarget
import com.mudlej.mjgallery.library.TimelineReaderSnapshot
import com.mudlej.mjgallery.library.TimelineReaderCounters
import com.mudlej.mjgallery.library.TimelineTarget
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineCachedPresentationTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun actualCachedMediaRendersAndPlacesBeforePagingWithoutAnEmptyHandoff() {
        val identity = TimelineGenerationIdentity(1, TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC"))
        val key = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull())
        val tile = MediaTile(key, "cached-photo.jpg", "image/jpeg", 100, 100, 0, 1_000, 1, 1, 1)
        val position = TimelinePosition(1_000, 1, key)
        val values = listOf(TimelinePagingItem(identity, TimelinePageItem(tile, position, 0, 1, 0, true)))
        var content by mutableStateOf(TimelineScreenState.Content(
            MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL), 1, 1, identity,
            TimelineSettledPlacement(1, TimelinePlacementTarget(position, 0, 1), 0, header = true),
            initialItems = values,
        ))
        val release = CompletableDeferred<Unit>()
        val pages = flow { release.await(); emit(PagingData.from(values)) }
        val loaded = AtomicInteger()
        val placed = AtomicInteger()
        compose.setContent {
            val items = pages.collectAsLazyPagingItems()
            val count = items.itemCount
            SideEffect { loaded.set(count) }
            MjGalleryTheme {
                TimelineScreen(content, items, identity,
                    TimelineGridConfiguration(TimelineGridProfile.COMPACT, TimelineGridColumnChoice.THREE),
                    TimelineCallbacks({}, {}, {}, {}, { _, _ -> TimelineGridPreferenceWriteResult.SAVED }, { true }, {},
                        { _, anchor ->
                            assertEquals(key, anchor.position.key)
                            placed.incrementAndGet()
                            content = content.copy(settledPlacement = null)
                        }, { error("Seeded target rejected") }, { it }),
                    TimelinePreview { _, _, _, _, _ -> }, EMPTY_PREVIEW_PREFETCH)
            }
        }
        compose.onNodeWithContentDescription("cached-photo.jpg", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("timeline-skeleton-grid").assertDoesNotExist()
        compose.waitUntil(5_000) { placed.get() == 1 }
        val before = compose.onNodeWithTag("timeline-grid").fetchSemanticsNode().boundsInRoot
        compose.runOnIdle { assertEquals(0, loaded.get()); release.complete(Unit) }
        compose.waitUntil(5_000) { loaded.get() == 1 }
        compose.onNodeWithContentDescription("cached-photo.jpg", substring = true).assertIsDisplayed()
        assertEquals(before, compose.onNodeWithTag("timeline-grid").fetchSemanticsNode().boundsInRoot)
    }

    @Test
    fun returningToADeepViewportImmediatelyReplaysTheLoadedWindowWithoutReadingAgain() {
        val full = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
        val library = MutableStateFlow<LibraryState>(LibraryState.Ready(full, 120, 1,
            visibility = LibraryVisibility(1, mapOf("external_primary" to "v1"))))
        val opens = AtomicInteger()
        val pageStarts = AtomicInteger()
        val reader = object : TimelineReader {
            override suspend fun open(query: TimelineQuery, target: TimelineTarget): arrow.core.Either<com.mudlej.mjgallery.library.TimelineReaderFailure, TimelineGeneration> {
                opens.incrementAndGet()
                val rows = (0 until 120).map { ordinal ->
                    val key = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, 120L - ordinal).getOrNull())
                    val tile = MediaTile(key, "cached-$ordinal.jpg", "image/jpeg", 100, 100, 0, 1_000, 1, 1, 1)
                    TimelinePageItem(tile, TimelinePosition(1_000, 1, key), ordinal, 1, 0, ordinal == 0)
                }
                val snapshot = TimelineReaderSnapshot(query, 1, 120)
                return TimelineGeneration(snapshot, TimelineResolvedTarget(rows.first().position, 0, snapshot), flow {
                    pageStarts.incrementAndGet()
                    emit(PagingData.from(rows))
                    awaitCancellation()
                }, initialItems = rows.take(60)).right()
            }
            override suspend fun prepareNavigation(query: TimelineQuery) = TimelineDayIndex.Builder(1, query.timeZoneId)
                .apply { append(0, 120) }.build().right()
            override fun counters() = TimelineReaderCounters(0, 0, 0, 0, 0, 0, 0, 0, 0)
        }
        val store = ViewModelStore()
        lateinit var model: TimelineViewModel
        compose.runOnUiThread { model = TimelineViewModel(library, reader, SavedStateHandle()); store.put("timeline", model) }
        var shown by mutableStateOf(true)
        var returning = false
        val returnedCounts = mutableListOf<Int>()
        try {
            compose.setContent {
                if (shown) {
                    DisposableEffect(model) {
                        val attachment = model.routeAttached()
                        onDispose { model.routeDetached(attachment.attachmentId) }
                    }
                    val presentation by model.presentation.collectAsState()
                    val identity = (presentation.state as? TimelineScreenState.Content)?.generationIdentity
                    val paging = PagingCollection(identity, presentation.pages).collectAsPresentedPagingCollection()
                    val count = paging.items.itemCount
                    SideEffect { if (returning) returnedCounts += count }
                    MjGalleryTheme {
                        TimelineScreen(presentation.state, paging.items, identity,
                            TimelineGridConfiguration(TimelineGridProfile.COMPACT, TimelineGridColumnChoice.THREE),
                            TimelineCallbacks({}, {}, model::retry, {}, { _, _ -> TimelineGridPreferenceWriteResult.SAVED },
                                model::requestReflow, model::updateViewportAnchor,
                                { id, anchor -> model.updateViewportAnchor(anchor); model.acknowledgePlacement(id) },
                                model::rejectPlacement, model::navigate),
                            TimelinePreview { _, _, _, _, _ -> }, EMPTY_PREVIEW_PREFETCH)
                    }
                }
            }
            compose.waitUntil(5_000) { (model.presentation.value.state as? TimelineScreenState.Content)?.settledPlacement == null && pageStarts.get() == 1 }
            compose.onNodeWithTag("timeline-grid").performScrollToIndex(91)
            val before = compose.onNodeWithContentDescription("cached-90.jpg", substring = true).fetchSemanticsNode().boundsInRoot
            compose.runOnIdle { shown = false }
            compose.runOnIdle { returning = true; shown = true }
            compose.onNodeWithContentDescription("cached-90.jpg", substring = true).assertIsDisplayed()
            compose.onNodeWithTag("timeline-skeleton-grid").assertDoesNotExist()
            compose.runOnIdle {
                assertEquals(1, opens.get())
                assertEquals(1, pageStarts.get())
                assertEquals(120, returnedCounts.first())
            }
            assertEquals(before, compose.onNodeWithContentDescription("cached-90.jpg", substring = true).fetchSemanticsNode().boundsInRoot)
        } finally { compose.runOnUiThread { store.clear() } }
    }
}
