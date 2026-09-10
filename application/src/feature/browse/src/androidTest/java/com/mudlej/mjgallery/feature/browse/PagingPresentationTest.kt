package com.mudlej.mjgallery.feature.browse

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.paging.LoadState
import androidx.paging.LoadStates
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelineQuery
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PagingPresentationTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun identityTracksReplacementErrorEmptyEqualStateAndShrink() {
        val first = MutableStateFlow(PagingData.from(listOf("a", "b")))
        val second = MutableStateFlow(PagingData.empty<String>())
        val collection = mutableStateOf(PagingCollection("first", first))
        val observed = AtomicReference<PagingObservation>()
        val presenter = AtomicReference<Any>()
        compose.setContent {
            val presented = collection.value.collectAsPresentedPagingCollection()
            val snapshot = presented.items.itemSnapshotList.items
            val refresh = presented.items.loadState.refresh
            SideEffect {
                presenter.set(presented.items)
                observed.set(PagingObservation(presented.identity, snapshot, refresh))
            }
        }
        compose.waitUntil(5_000) { observed.get()?.items == listOf("a", "b") }
        val originalPresenter = presenter.get()
        first.value = PagingData.from(listOf("c", "d", "e"))
        compose.waitUntil(5_000) { observed.get()?.items == listOf("c", "d", "e") }
        compose.runOnIdle { collection.value = collection.value.copy() }
        assertSame(originalPresenter, presenter.get())

        second.value = PagingData.empty(
            LoadStates(LoadState.Error(IllegalStateException("controlled")), LoadState.NotLoading(false), LoadState.NotLoading(false)),
        )
        compose.runOnIdle { collection.value = PagingCollection("second", second) }
        compose.waitUntil(5_000) { observed.get()?.let { it.identity == "second" && it.items.isEmpty() && it.refresh is LoadState.Error } == true }
        assertNotSame(originalPresenter, presenter.get())
        second.value = PagingData.empty(IDLE_LOAD_STATES)
        compose.waitUntil(5_000) { observed.get()?.refresh is LoadState.NotLoading }
        second.value = PagingData.empty(IDLE_LOAD_STATES)
        second.value = PagingData.from(listOf("1", "2", "3", "4"))
        compose.waitUntil(5_000) { observed.get()?.items?.size == 4 }
        second.value = PagingData.from(listOf("1"))
        compose.waitUntil(5_000) { observed.get()?.items == listOf("1") }
        assertTrue(observed.get().refresh is LoadState.NotLoading)
    }

    @Test
    fun accessHintsPrependAndDropPagesWithoutSnapshotInspectionHints() {
        val source = WindowPagingSource()
        val pages = Pager(
            config = PagingConfig(
                pageSize = 2,
                initialLoadSize = 2,
                prefetchDistance = 1,
                maxSize = 4,
                enablePlaceholders = false,
            ),
            initialKey = 4,
        ) { source }.flow
        val items = AtomicReference<LazyPagingItems<String>>()
        val observed = AtomicReference<List<String>>(emptyList())
        compose.setContent {
            val presented = pages.collectAsLazyPagingItems()
            val snapshot = presented.itemSnapshotList.items
            SideEffect {
                items.set(presented)
                observed.set(snapshot)
            }
        }

        compose.waitUntil(5_000) { observed.get() == listOf("4", "5") }
        compose.waitForIdle()
        val refreshLoads = source.requests.size
        compose.runOnIdle { items.get().itemSnapshotList.items }
        compose.waitForIdle()
        assertEquals(refreshLoads, source.requests.size)

        compose.runOnIdle { items.get()[0] }
        compose.waitUntil(5_000) { observed.get().firstOrNull() == "2" }
        assertTrue(source.requests.any { it is PagingSource.LoadParams.Prepend })

        compose.runOnIdle { items.get()[items.get().itemCount - 1] }
        compose.waitUntil(5_000) { observed.get().lastOrNull() == "7" }
        compose.runOnIdle { items.get()[items.get().itemCount - 1] }
        compose.waitUntil(5_000) {
            observed.get().lastOrNull() == "9" && observed.get().firstOrNull() != "2"
        }
        assertTrue(source.requests.count { it is PagingSource.LoadParams.Append } >= 2)
        assertTrue(observed.get().size <= 4)
    }

    @Test
    fun identityReplacementKeepsHostMountedAndReleasesEachCollector() {
        val firstActive = AtomicInteger()
        val firstClosed = AtomicInteger()
        val secondActive = AtomicInteger()
        val secondClosed = AtomicInteger()
        val totalActive = AtomicInteger()
        val peakActive = AtomicInteger()
        val first = trackedPages(listOf("first"), firstActive, firstClosed, totalActive, peakActive)
        val second = trackedPages(listOf("second"), secondActive, secondClosed, totalActive, peakActive)
        val collection = mutableStateOf(PagingCollection("first", first))
        val include = mutableStateOf(true)
        val host = AtomicReference<Any>()
        val presenter = AtomicReference<Any>()
        val observed = AtomicReference<PagingObservation>()
        val observations = CopyOnWriteArrayList<PagingObservation>()
        val mounts = AtomicInteger()
        val disposals = AtomicInteger()
        compose.setContent {
            if (include.value) {
                val hostIdentity = remember { Any() }
                DisposableEffect(Unit) {
                    mounts.incrementAndGet()
                    onDispose { disposals.incrementAndGet() }
                }
                val presented = collection.value.collectAsPresentedPagingCollection()
                val snapshot = presented.items.itemSnapshotList.items
                val refresh = presented.items.loadState.refresh
                SideEffect {
                    host.set(hostIdentity)
                    presenter.set(presented.items)
                    val observation = PagingObservation(presented.identity, snapshot, refresh)
                    observations += observation
                    observed.set(observation)
                }
            }
        }

        compose.waitUntil(5_000) {
            observed.get()?.items == listOf("first") && firstActive.get() == 1
        }
        val originalHost = host.get()
        val originalPresenter = presenter.get()
        compose.runOnIdle { collection.value = PagingCollection("second", second) }
        compose.waitUntil(5_000) {
            observed.get()?.let { it.identity == "second" && it.items == listOf("second") } == true &&
                firstActive.get() == 0 && firstClosed.get() == 1 && secondActive.get() == 1
        }
        assertSame(originalHost, host.get())
        assertNotSame(originalPresenter, presenter.get())
        assertFalse(observations.any { it.identity == "second" && it.items == listOf("first") })
        assertEquals(1, peakActive.get())
        assertEquals(1, mounts.get())
        assertEquals(0, disposals.get())

        compose.runOnIdle { include.value = false }
        compose.waitUntil(5_000) { secondActive.get() == 0 && secondClosed.get() == 1 }
        assertEquals(1, disposals.get())
        assertFalse(include.value)
    }

    @Test
    fun sameGenerationReattachmentUsesANewCollectionReceiptAndReleasesOldHistory() {
        val firstActive = AtomicInteger()
        val firstClosed = AtomicInteger()
        val secondActive = AtomicInteger()
        val secondClosed = AtomicInteger()
        val totalActive = AtomicInteger()
        val peakActive = AtomicInteger()
        val generation = TimelineGenerationIdentity(
            7,
            TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC"),
        )
        val collection = mutableStateOf(
            PagingCollection(
                TimelineCollectionIdentity(1, generation),
                trackedPages(
                    listOf("old-position"),
                    firstActive,
                    firstClosed,
                    totalActive,
                    peakActive,
                ),
            ),
        )
        val observed = AtomicReference<Pair<TimelineCollectionIdentity, List<String>>>()
        compose.setContent {
            val presented = collection.value.collectAsPresentedPagingCollection()
            val snapshot = presented.items.itemSnapshotList.items
            SideEffect { observed.set(presented.identity to snapshot) }
        }
        compose.waitUntil(5_000) { observed.get()?.second == listOf("old-position") }

        val nextIdentity = TimelineCollectionIdentity(2, generation)
        compose.runOnIdle {
            collection.value = PagingCollection(
                nextIdentity,
                trackedPages(
                    listOf("confirmed-anchor"),
                    secondActive,
                    secondClosed,
                    totalActive,
                    peakActive,
                ),
            )
        }
        compose.waitUntil(5_000) {
            observed.get() == (nextIdentity to listOf("confirmed-anchor")) &&
                firstActive.get() == 0 && firstClosed.get() == 1 && secondActive.get() == 1
        }

        assertEquals(1, peakActive.get())
        assertFalse(observed.get() == (nextIdentity to listOf("old-position")))
        assertEquals(0, secondClosed.get())
    }

    @Test
    fun pagerInvalidationReplacesDataInSameFlowAndInitialFailureHasNoRows() {
        val sources = CopyOnWriteArrayList<GenerationPagingSource>()
        val pages = Pager(PagingConfig(pageSize = 1, initialLoadSize = 1)) {
            GenerationPagingSource(sources.size + 1).also(sources::add)
        }.flow
        val failedPages = Pager(PagingConfig(pageSize = 1, initialLoadSize = 1)) {
            InitialErrorPagingSource()
        }.flow
        val current = AtomicReference<PagingObservation>()
        val failed = AtomicReference<PagingObservation>()
        val presenter = AtomicReference<Any>()
        compose.setContent {
            val presented = PagingCollection("stable", pages).collectAsPresentedPagingCollection()
            val failedPresentation = PagingCollection("failed", failedPages).collectAsPresentedPagingCollection()
            val currentSnapshot = presented.items.itemSnapshotList.items
            val currentRefresh = presented.items.loadState.refresh
            val failedSnapshot = failedPresentation.items.itemSnapshotList.items
            val failedRefresh = failedPresentation.items.loadState.refresh
            SideEffect {
                presenter.set(presented.items)
                current.set(PagingObservation(presented.identity, currentSnapshot, currentRefresh))
                failed.set(PagingObservation(failedPresentation.identity, failedSnapshot, failedRefresh))
            }
        }

        compose.waitUntil(5_000) {
            current.get()?.items == listOf("generation-1") &&
                failed.get()?.let { it.items.isEmpty() && it.refresh is LoadState.Error } == true
        }
        val originalPresenter = presenter.get()
        sources.single().invalidate()
        compose.waitUntil(5_000) {
            sources.size == 2 && current.get()?.items == listOf("generation-2")
        }
        assertSame(originalPresenter, presenter.get())
        assertEquals("stable", current.get().identity)
    }

    private data class PagingObservation(val identity: String, val items: List<String>, val refresh: LoadState)

    private class WindowPagingSource : PagingSource<Int, String>() {
        val requests = CopyOnWriteArrayList<LoadParams<Int>>()

        override suspend fun load(params: LoadParams<Int>): LoadResult<Int, String> {
            requests += params
            val start = params.key ?: 4
            val end = minOf(start + params.loadSize, 10)
            return LoadResult.Page(
                data = (start until end).map(Int::toString),
                prevKey = (start - 2).takeIf { it >= 0 },
                nextKey = end.takeIf { it < 10 },
            )
        }

        override fun getRefreshKey(state: PagingState<Int, String>): Int? = null
    }

    private class GenerationPagingSource(
        private val generation: Int,
    ) : PagingSource<Int, String>() {
        override suspend fun load(params: LoadParams<Int>): LoadResult<Int, String> = LoadResult.Page(
            data = listOf("generation-$generation"),
            prevKey = null,
            nextKey = null,
        )

        override fun getRefreshKey(state: PagingState<Int, String>): Int? = null
    }

    private class InitialErrorPagingSource : PagingSource<Int, String>() {
        override suspend fun load(params: LoadParams<Int>): LoadResult<Int, String> =
            LoadResult.Error(IllegalStateException("controlled"))

        override fun getRefreshKey(state: PagingState<Int, String>): Int? = null
    }

    private fun trackedPages(
        values: List<String>,
        active: AtomicInteger,
        closed: AtomicInteger,
        totalActive: AtomicInteger,
        peakActive: AtomicInteger,
    ): Flow<PagingData<String>> = flow {
        active.incrementAndGet()
        val total = totalActive.incrementAndGet()
        peakActive.accumulateAndGet(total, ::maxOf)
        try {
            emit(PagingData.from(values))
            awaitCancellation()
        } finally {
            active.decrementAndGet()
            totalActive.decrementAndGet()
            closed.incrementAndGet()
        }
    }

    private companion object {
        val IDLE_LOAD_STATES = LoadStates(
            refresh = LoadState.NotLoading(false),
            prepend = LoadState.NotLoading(false),
            append = LoadState.NotLoading(false),
        )
    }
}
