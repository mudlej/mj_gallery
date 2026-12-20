package com.mudlej.mjgallery.feature.browse

import android.os.SystemClock
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.Pager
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelinePagingSettleTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun tallTenColumnGridStopsLoadingOnceEveryVisibleRowIsCovered() {
        val reader = SameDayReader()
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
                        preview = TimelinePreview { _, _, _, _, modifier -> Box(modifier) },
                        previewPrefetchLifecycle = EMPTY_PREVIEW_PREFETCH,
                        modifier = Modifier.size(600.dp, 1_400.dp),
                    )
                }
            }
        }
        try {
            assertLoadingStops(reader, "after opening at the top")
            compose.runOnUiThread {
                val content = model.presentation.value.state as TimelineScreenState.Content
                model.restoreMedia(TimelineViewportAnchor(reader.values[DEEP].position, REVISION, 0, content.generationIdentity, DEEP))
            }
            compose.waitUntil(5_000) { reader.targets.size == 2 }
            assertLoadingStops(reader, "after reopening deep in the day")
        } finally {
            compose.runOnUiThread { store.clear() }
        }
    }

    private fun assertLoadingStops(reader: SameDayReader, moment: String) {
        runFrames(1_500)
        val settled = reader.loads.get()
        runFrames(2_000)
        assertEquals("Pages kept loading $moment", settled, reader.loads.get())
    }

    private fun runFrames(millis: Long) {
        val end = SystemClock.uptimeMillis() + millis
        while (SystemClock.uptimeMillis() < end) {
            compose.mainClock.advanceTimeByFrame()
            SystemClock.sleep(8)
        }
    }

    private class SameDayReader : TimelineReader {
        val targets = CopyOnWriteArrayList<Int?>()
        val loads = AtomicInteger()
        val values = List(COUNT) { ordinal ->
            val day = LocalDate.of(2026, 8, 31)
            val instant = day.toEpochDay() * 86_400_000L + 43_200_000L - ordinal
            val key = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, ordinal + 1L).getOrNull())
            val media = MediaTile(key, "settle-$ordinal", "image/jpeg", 10, 10, 0, instant, 1, 1, 1)
            TimelinePageItem(media, TimelinePosition(instant, 1, key), ordinal, REVISION, day.toEpochDay(), ordinal == 0)
        }

        override suspend fun prepareNavigation(query: TimelineQuery) = TimelineDayIndex.Builder(REVISION, query.dayZoneId)
            .apply { append(values.first().epochDay, COUNT) }.build().right()

        override suspend fun open(query: TimelineQuery, target: TimelineTarget) = run {
            val ordinal = when (target) {
                is TimelineTarget.Ordinal -> target.value
                is TimelineTarget.Media -> target.key.mediaStoreId.toInt() - 1
                else -> 0
            }
            targets += ordinal
            val start = (ordinal - TIMELINE_OPEN_WINDOW_ITEMS / 2).coerceIn(0, COUNT - TIMELINE_OPEN_WINDOW_ITEMS)
            val pages = Pager(DEEP_TIMELINE_PAGING_CONFIG, initialKey = start) {
                object : PagingSource<Int, TimelinePageItem>() {
                    override fun getRefreshKey(state: PagingState<Int, TimelinePageItem>): Int? = null
                    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, TimelinePageItem> {
                        loads.incrementAndGet()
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
        const val COUNT = 3_600
        const val DEEP = 1_290
    }
}
