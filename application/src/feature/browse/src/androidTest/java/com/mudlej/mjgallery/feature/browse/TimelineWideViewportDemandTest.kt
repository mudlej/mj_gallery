package com.mudlej.mjgallery.feature.browse

import android.os.SystemClock
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.test.ext.junit.runners.AndroidJUnit4
import arrow.core.right
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.library.DEEP_TIMELINE_PAGING_CONFIG
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.TimelineGeneration
import com.mudlej.mjgallery.library.TimelineReader
import com.mudlej.mjgallery.library.TimelineReaderCounters
import com.mudlej.mjgallery.library.TimelineReaderSnapshot
import com.mudlej.mjgallery.library.TimelineResolvedTarget
import com.mudlej.mjgallery.library.TimelineTarget
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineWideViewportDemandTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun viewportWiderThanOneWindowFillsEveryVisibleTileWithoutReopening() {
        val reader = WindowReader()
        val shown: MutableSet<Int> = ConcurrentHashMap.newKeySet()
        val store = ViewModelStore()
        lateinit var model: TimelineViewModel
        var attachment = 0L
        compose.runOnUiThread {
            model = TimelineViewModel(MutableStateFlow(LibraryState.Ready(FULL, COUNT, REVISION)), reader, SavedStateHandle())
            store.put("timeline", model)
            attachment = model.routeAttached().attachmentId
        }
        compose.setContent {
            val presentation by model.presentation.collectAsStateWithLifecycle()
            val paging = PagingCollection(
                identity = (presentation.state as? TimelineScreenState.Content)?.generationIdentity,
                pages = presentation.pages,
            ).collectAsPresentedPagingCollection()
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                MjGalleryTheme {
                    TimelineScreen(
                        state = presentation.state,
                        items = paging.items,
                        pagingGenerationIdentity = paging.identity,
                        gridConfiguration = TimelineGridConfiguration(TimelineGridProfile.EXPANDED, TimelineGridColumnChoice.TEN),
                        callbacks = TimelineCallbacks(
                            {}, {}, model::retry, {}, { _, _ -> TimelineGridPreferenceWriteResult.SAVED },
                            model::requestReflow, model::updateViewportAnchor,
                            { id, measured -> model.acknowledgePlacementFromRoute(null, id, measured) },
                            model::rejectPlacement, model::navigate,
                            onViewportDemand = { ordinal, identity, revision, loaded -> model.demandMedia(attachment, ordinal, identity, revision, loaded) },
                            onScrollStarted = { model.beginDirectScroll(attachment) },
                        ),
                        preview = TimelinePreview { tile, _, _, _, modifier ->
                            DisposableEffect(tile.key) {
                                val ordinal = tile.key.mediaStoreId.toInt() - 1
                                shown += ordinal
                                onDispose { shown -= ordinal }
                            }
                            Box(modifier)
                        },
                        previewPrefetchLifecycle = EMPTY_PREVIEW_PREFETCH,
                        modifier = Modifier.size(600.dp, 1_000.dp),
                    )
                }
            }
        }
        try {
            awaitEveryVisibleTile(shown, minimumVisible = TIMELINE_OPEN_WINDOW_ITEMS + 1)
            settle()
            awaitEveryVisibleTile(shown, minimumVisible = TIMELINE_OPEN_WINDOW_ITEMS + 1)
            assertEquals(listOf<Int?>(0), reader.targets.toList())

            compose.runOnUiThread {
                val content = model.presentation.value.state as TimelineScreenState.Content
                model.restoreMedia(TimelineViewportAnchor(reader.values[DEEP].position, REVISION, 0, content.generationIdentity, DEEP))
            }
            compose.waitUntil(5_000) { reader.targets.size == 2 }
            awaitEveryVisibleTile(shown, minimumVisible = TIMELINE_OPEN_WINDOW_ITEMS + 1, including = DEEP)
            settle()
            awaitEveryVisibleTile(shown, minimumVisible = TIMELINE_OPEN_WINDOW_ITEMS + 1, including = DEEP)
            assertEquals(listOf<Int?>(0, DEEP), reader.targets.toList())
        } finally {
            compose.runOnUiThread { store.clear() }
        }
    }

    private fun awaitEveryVisibleTile(shown: Set<Int>, minimumVisible: Int, including: Int? = null) {
        var last = emptyList<Int>()
        try {
            compose.waitUntil(5_000) {
                last = visibleOrdinals()
                last.size >= minimumVisible && (including == null || including in last) && last.all { it in shown }
            }
        } catch (failure: Throwable) {
            throw AssertionError("Visible tiles stayed blank: ${last.filterNot { it in shown }} of ${last.size}", failure)
        }
    }

    private fun visibleOrdinals(): List<Int> {
        val grid = compose.onAllNodesWithTag("timeline-grid", useUnmergedTree = true).fetchSemanticsNodes()
            .firstOrNull()?.boundsInRoot ?: return emptyList()
        val rowMatcher = SemanticsMatcher("timeline row") {
            it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("timeline-row:") == true
        }
        return compose.onAllNodes(rowMatcher, useUnmergedTree = true).fetchSemanticsNodes()
            .filter { it.boundsInRoot.overlapsVertically(grid) }
            .flatMap { row ->
                val first = requireNotNull(row.config.getOrNull(SemanticsProperties.TestTag)).removePrefix("timeline-row:").toInt()
                first until minOf(first + COLUMNS, (first / PER_DAY + 1) * PER_DAY)
            }
    }

    private fun Rect.overlapsVertically(other: Rect) = height > 0f && bottom > other.top && top < other.bottom

    private fun settle() {
        compose.waitForIdle()
        SystemClock.sleep(500)
        compose.waitForIdle()
    }

    private class WindowReader : TimelineReader {
        val targets = CopyOnWriteArrayList<Int?>()
        val values = List(COUNT) { ordinal ->
            val day = LocalDate.of(2026, 8, 31).minusDays((ordinal / PER_DAY).toLong())
            val instant = day.toEpochDay() * 86_400_000L + 43_200_000L - ordinal % PER_DAY
            val key = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, ordinal + 1L).getOrNull())
            val media = MediaTile(key, "wide-$ordinal", "image/jpeg", 10, 10, 0, instant, 1, 1, 1)
            TimelinePageItem(media, TimelinePosition(instant, 1, key), ordinal, REVISION, day.toEpochDay(), ordinal % PER_DAY == 0)
        }

        override suspend fun prepareNavigation(query: TimelineQuery) = TimelineDayIndex.Builder(REVISION, query.dayZoneId).apply {
            values.map { it.epochDay }.distinct().sorted().forEach { append(it, PER_DAY) }
        }.build().right()

        override suspend fun open(query: TimelineQuery, target: TimelineTarget) = run {
            val ordinal = when (target) {
                is TimelineTarget.Ordinal -> target.value
                is TimelineTarget.Media -> target.key.mediaStoreId.toInt() - 1
                else -> 0
            }
            targets += ordinal
            val start = (ordinal - TIMELINE_OPEN_WINDOW_ITEMS / 2).coerceIn(0, COUNT - TIMELINE_OPEN_WINDOW_ITEMS)
            val config = PagingConfig(
                pageSize = TIMELINE_OPEN_WINDOW_ITEMS,
                prefetchDistance = TIMELINE_OPEN_WINDOW_ITEMS,
                enablePlaceholders = false,
                initialLoadSize = TIMELINE_OPEN_WINDOW_ITEMS,
                maxSize = DEEP_TIMELINE_PAGING_CONFIG.maxSize,
            )
            val pages = Pager(config, initialKey = start) {
                object : PagingSource<Int, TimelinePageItem>() {
                    override fun getRefreshKey(state: PagingState<Int, TimelinePageItem>): Int? = null
                    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, TimelinePageItem> {
                        val key = params.key ?: 0
                        val range = if (params is LoadParams.Prepend) maxOf(0, key - params.loadSize) until key
                        else key until minOf(COUNT, key + params.loadSize)
                        return LoadResult.Page(
                            values.subList(range.first, range.last + 1),
                            range.first.takeIf { it > 0 },
                            (range.last + 1).takeIf { it < COUNT },
                        )
                    }
                }
            }.flow
            val snapshot = TimelineReaderSnapshot(query, REVISION, COUNT)
            TimelineGeneration(
                snapshot,
                TimelineResolvedTarget(values[ordinal].position, ordinal, snapshot),
                pages,
                values.subList(start, start + TIMELINE_OPEN_WINDOW_ITEMS),
            ).right()
        }

        override fun counters() = TimelineReaderCounters(0, 0, 0, 0, 0, 0, 0, 0, 0)
    }

    private companion object {
        const val COUNT = 2_400
        const val PER_DAY = 40
        const val COLUMNS = 10
        const val DEEP = 1_200
    }
}
