package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.media.PREVIEW_VIEWPORT_MAX_CANDIDATES
import com.mudlej.mjgallery.media.PreviewViewportDemand
import com.mudlej.mjgallery.media.PreviewViewportDirection
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineViewportPrefetchTest {
    @get:Rule val compose = createComposeRule()
    private val fixture by lazy { TimelineScreenFixture(compose) }

    @Test
    fun settledViewportExposesFullSizedNearbyRowsAndSmallFartherPages() = with(fixture) {
        val prefetch = AtomicReference<PreviewViewportDemand>()
        val eligibleDemand = AtomicReference<Boolean>()
        val lifecycle = RecordingPrefetchLifecycle(onChanged = { demand, eligible ->
            if (demand?.candidates?.isNotEmpty() == true) {
                prefetch.set(demand)
                eligibleDemand.set(eligible)
            }
        })
        setTimeline(
            content(itemCount = 40),
            (1L..40L).mapIndexed { index, id -> item(id, index, startsDay = index == 0) },
            previewPrefetchLifecycle = lifecycle,
            modifier = Modifier.width(360.dp).height(320.dp),
            density = Density(3f),
        )

        compose.waitUntil(5_000) { prefetch.get() != null }
        val event = requireNotNull(prefetch.get())
        assertTrue(event.candidates.isNotEmpty())
        assertTrue(event.candidates.size > 6)
        assertTrue(event.candidates.size <= PREVIEW_VIEWPORT_MAX_CANDIDATES)
        val fullPage = pagePrefetchUnits(960f, event.visible.first().actualEdgePx.toFloat(), 12f, 3)
        assertTrue(fullPage > 6)
        assertTrue(event.candidates.take(fullPage).all { it.actualEdgePx > FAR_PREVIEW_EDGE_PX })
        assertTrue(event.candidates.drop(fullPage).all { it.actualEdgePx == FAR_PREVIEW_EDGE_PX })
        assertTrue(
            event.visible.map { it.key }.toSet()
                .intersect(event.candidates.map { it.key }.toSet()).isEmpty(),
        )
        assertEquals(PreviewViewportDirection.FORWARD, event.direction)
        assertEquals(true, eligibleDemand.get())
    }

    @Test
    fun boundedIndexedLookaheadWarmsBeyondTheLoadedSixtyItemPage() = with(fixture) {
        val latest = AtomicReference<PreviewViewportDemand>()
        val lifecycle = RecordingPrefetchLifecycle(onChanged = { demand, eligible ->
            if (eligible && demand != null) latest.set(demand)
        })
        val queryCount = AtomicInteger()
        setTimeline(content(itemCount = 1_200),
            (1L..60L).mapIndexed { index, id -> item(id, index, startsDay = index == 0) },
            previewPrefetchLifecycle = lifecycle,
            modifier = Modifier.width(360.dp).height(320.dp),
            density = Density(3f),
            neighborLookup = { anchor, direction, limit ->
                queryCount.incrementAndGet()
                assertEquals(PreviewViewportDirection.FORWARD, direction)
                ((anchor.key.mediaStoreId + 1)..(anchor.key.mediaStoreId + limit)).map { id ->
                    item(id, (id - 1).toInt()).media
                }
            })

        compose.waitUntil(5_000) { latest.get()?.candidates?.size == PREVIEW_VIEWPORT_MAX_CANDIDATES }
        val event = latest.get()
        assertTrue(queryCount.get() > 0)
        assertTrue(event.candidates.any { it.key.mediaStoreId > 60L })
        val fullPage = pagePrefetchUnits(960f, event.visible.first().actualEdgePx.toFloat(), 12f, 3)
        assertTrue(event.candidates.drop(fullPage).all { it.actualEdgePx == FAR_PREVIEW_EDGE_PX })
    }

    @Test
    fun hiddenRetainedTimelineDoesNotQueryFarNeighbors() = with(fixture) {
        val queries = AtomicInteger()
        val eligible = AtomicReference<Boolean>()
        setTimeline(content(itemCount = 400),
            (1L..60L).mapIndexed { index, id -> item(id, index, startsDay = index == 0) },
            previewPrefetchLifecycle = RecordingPrefetchLifecycle(onChanged = { _, active -> eligible.set(active) }),
            neighborLookup = { _, _, _ -> queries.incrementAndGet(); emptyList() },
            modifier = Modifier.width(360.dp).height(320.dp),
            demandActive = false)

        compose.waitForIdle()
        assertEquals(0, queries.get())
        assertEquals(false, eligible.get())
    }

    @Test
    fun activeScrollCancelsSettledPrefetchImmediately() = with(fixture) {
        val screenState = mutableStateOf<TimelineScreenState>(content(itemCount = 80))
        val activeDemands = AtomicInteger()
        val eligible = AtomicReference<Boolean>()
        val values = (1L..80L).mapIndexed { index, id -> item(id, index, startsDay = index == 0) }
        val lifecycle = RecordingPrefetchLifecycle(onChanged = { demand, isEligible ->
            eligible.set(isEligible)
            if (isEligible && demand != null) activeDemands.incrementAndGet()
        })
        compose.setContent {
            val items = remember {
                flowOf(PagingData.from(values.map { TimelinePagingItem(GENERATION, it) }))
            }.collectAsLazyPagingItems()
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                MjGalleryTheme {
                    TimelineScreen(
                        state = screenState.value,
                        items = items,
                        pagingGenerationIdentity = (screenState.value as? TimelineScreenState.Content)
                            ?.generationIdentity,
                        gridConfiguration = GRID,
                        callbacks = callbacks(),
                        preview = EMPTY_PREVIEW,
                        previewPrefetchLifecycle = lifecycle,
                        modifier = Modifier.width(360.dp).height(320.dp),
                    )
                }
            }
        }
        compose.waitUntil(5_000) { activeDemands.get() > 0 }
        val settledActiveDemands = activeDemands.get()

        val grid = compose.onNodeWithTag("timeline-grid")
        grid.performTouchInput {
            down(center)
            moveBy(Offset(0f, -24f), delayMillis = 100)
        }

        compose.waitUntil(5_000) { eligible.get() == false }
        compose.runOnIdle { screenState.value = content(itemCount = 81) }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(settledActiveDemands, activeDemands.get()) }
        grid.performTouchInput { up() }
        compose.waitUntil(5_000) { activeDemands.get() > settledActiveDemands }
    }

    @Test
    fun noMovementThumbReleaseReissuesUnchangedPrefetchCandidatesOnce() = with(fixture) {
        val screenState = mutableStateOf<TimelineScreenState>(content(itemCount = 80))
        val activeDemands = AtomicInteger()
        val inactiveTransitions = AtomicInteger()
        val values = (1L..80L).mapIndexed { index, id -> item(id, index, startsDay = index == 0) }
        val lifecycle = RecordingPrefetchLifecycle(onChanged = { demand, eligible ->
            if (eligible && demand != null) activeDemands.incrementAndGet()
            if (!eligible) inactiveTransitions.incrementAndGet()
        })
        compose.setContent {
            val items = remember {
                flowOf(PagingData.from(values.map { TimelinePagingItem(GENERATION, it) }))
            }.collectAsLazyPagingItems()
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                MjGalleryTheme {
                    TimelineScreen(
                        state = screenState.value,
                        items = items,
                        pagingGenerationIdentity = (screenState.value as? TimelineScreenState.Content)
                            ?.generationIdentity,
                        gridConfiguration = GRID,
                        callbacks = callbacks(),
                        preview = EMPTY_PREVIEW,
                        previewPrefetchLifecycle = lifecycle,
                        modifier = Modifier.width(360.dp).height(320.dp),
                    )
                }
            }
        }
        compose.waitUntil(5_000) { activeDemands.get() > 0 }
        compose.waitForIdle()
        val handle = compose.onNodeWithTag("timeline-scroll-handle")
        val handleBounds = handle.fetchSemanticsNode().boundsInRoot
        val thumbBounds = compose.onNodeWithTag("timeline-scroll-thumb").fetchSemanticsNode().boundsInRoot
        val thumbGrab = Offset(
            x = handleBounds.width - 8f,
            y = thumbBounds.top - handleBounds.top + 5f,
        )
        val inactiveBeforeDown = inactiveTransitions.get()
        val activeBeforeDown = activeDemands.get()

        handle.performTouchInput { down(thumbGrab) }
        compose.waitUntil(5_000) { inactiveTransitions.get() == inactiveBeforeDown + 1 }
        compose.runOnIdle { screenState.value = content(itemCount = 81) }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(activeBeforeDown, activeDemands.get()) }

        handle.performTouchInput { up() }
        compose.waitUntil(5_000) { activeDemands.get() == activeBeforeDown + 1 }
        assertEquals(inactiveBeforeDown + 1, inactiveTransitions.get())
    }

    @Test
    fun generationReplacementDuringGridInputRestoresPrefetchEligibility() = with(fixture) {
        val screenState = mutableStateOf<TimelineScreenState>(content(itemCount = 80))
        val eligibleGenerations = mutableListOf<Long>()
        val eligible = AtomicReference<Boolean>()
        val lifecycle = RecordingPrefetchLifecycle(onChanged = { demand, isEligible ->
            eligible.set(isEligible)
            if (isEligible && demand != null) {
                synchronized(eligibleGenerations) { eligibleGenerations += demand.generationId }
            }
        })
        val values = (1L..80L).mapIndexed { index, id -> item(id, index, startsDay = index == 0) }
        compose.setContent {
            val state = screenState.value
            val generation = (state as TimelineScreenState.Content).generationIdentity
            val items = remember(generation) {
                flowOf(PagingData.from(values.map { TimelinePagingItem(generation, it) }))
            }.collectAsLazyPagingItems()
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                MjGalleryTheme {
                    TimelineScreen(
                        state = state,
                        items = items,
                        pagingGenerationIdentity = state.generationIdentity,
                        gridConfiguration = GRID,
                        callbacks = callbacks(),
                        preview = EMPTY_PREVIEW,
                        previewPrefetchLifecycle = lifecycle,
                        modifier = Modifier.width(360.dp).height(320.dp),
                    )
                }
            }
        }
        compose.waitUntil(5_000) {
            synchronized(eligibleGenerations) { eligibleGenerations.lastOrNull() == 1L }
        }
        val grid = compose.onNodeWithTag("timeline-grid")
        grid.performTouchInput {
            down(center)
            moveBy(Offset(0f, -24f), delayMillis = 100)
        }
        compose.waitUntil(5_000) { eligible.get() == false }

        compose.runOnIdle { screenState.value = content(itemCount = 80, generationId = 2L) }
        grid.performTouchInput { up() }

        compose.waitUntil(5_000) {
            synchronized(eligibleGenerations) { eligibleGenerations.lastOrNull() == 2L }
        }
        compose.runOnIdle {
            assertEquals(1, synchronized(eligibleGenerations) { eligibleGenerations.count { it == 2L } })
        }
    }

    @Test
    fun retainedHandleNeverPairsAnOldIndexWithANewPendingRequest() = with(fixture) {
        val state = mutableStateOf<TimelineScreenState>(content(itemCount = 1))
        val newGeneration = GENERATION.copy(generationId = 2L)
        val newDay = DEFAULT_DAY - 10_000L
        val pending = TimelineNavigationRequest(
            requestId = 1L,
            generationIdentity = newGeneration,
            presentationRevision = REVISION,
            position = TimelineNavigationPosition(newDay, 0, 0, header = false),
        )
        compose.setContent {
            val content = state.value as TimelineScreenState.Content
            val day = if (content.generationIdentity.generationId == 1L) DEFAULT_DAY else newDay
            val items = remember(content.generationIdentity) {
                flowOf(
                    PagingData.from(
                        listOf(
                            TimelinePagingItem(
                                content.generationIdentity,
                                item(1, 0, epochDay = day, startsDay = true),
                            ),
                        ),
                    ),
                )
            }.collectAsLazyPagingItems()
            MjGalleryTheme {
                TimelineScreen(
                    state = content,
                    items = items,
                    pagingGenerationIdentity = content.generationIdentity,
                    gridConfiguration = GRID,
                    callbacks = callbacks(),
                    preview = EMPTY_PREVIEW,
                    previewPrefetchLifecycle = EMPTY_PREFETCH,
                )
            }
        }
        compose.onNodeWithTag("timeline-scroll-handle").assertExists()

        compose.runOnIdle {
            state.value = content(
                itemCount = 1,
                generationId = 2L,
                epochDay = newDay,
                navigationRequest = pending,
            )
        }

        compose.waitForIdle()
        compose.onNodeWithTag("timeline-scroll-handle").assertExists()
        Unit
    }

    @Test
    fun directionReversalCancelsThePriorSettledQueue() = with(fixture) {
        val directions = mutableListOf<PreviewViewportDirection>()
        val lifecycle = RecordingPrefetchLifecycle(onChanged = { demand, eligible ->
            if (eligible && demand != null) synchronized(directions) { directions += demand.direction }
        })
        setTimeline(
            content(itemCount = 80),
            (1L..80L).mapIndexed { index, id -> item(id, index, startsDay = index == 0) },
            previewPrefetchLifecycle = lifecycle,
            modifier = Modifier.width(360.dp).height(320.dp),
            density = Density(1f),
        )
        compose.waitUntil(5_000) { synchronized(directions) { directions.isNotEmpty() } }
        val grid = compose.onNodeWithTag("timeline-grid")
        val initialDirections = synchronized(directions) { directions.size }
        grid.performScrollToIndex(20)
        compose.waitUntil(5_000) { synchronized(directions) { directions.size > initialDirections } }

        grid.performScrollToIndex(5)

        compose.waitUntil(5_000) {
            synchronized(directions) { directions.lastOrNull() == PreviewViewportDirection.BACKWARD }
        }
    }

    @Test
    fun transientSkeletonDisposesTheGridPrefetchOwner() = with(fixture) {
        val screenState = mutableStateOf<TimelineScreenState>(content(itemCount = 40))
        val disposals = AtomicInteger()
        val values = (1L..40L).mapIndexed { index, id -> item(id, index, startsDay = index == 0) }
        val lifecycle = RecordingPrefetchLifecycle(onDisposed = disposals::incrementAndGet)
        compose.setContent {
            val items = remember {
                flowOf(PagingData.from(values.map { TimelinePagingItem(GENERATION, it) }))
            }.collectAsLazyPagingItems()
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                MjGalleryTheme {
                    TimelineScreen(
                        state = screenState.value,
                        items = items,
                        pagingGenerationIdentity = (screenState.value as? TimelineScreenState.Content)
                            ?.generationIdentity,
                        gridConfiguration = GRID,
                        callbacks = callbacks(),
                        preview = EMPTY_PREVIEW,
                        previewPrefetchLifecycle = lifecycle,
                        modifier = Modifier.width(360.dp).height(320.dp),
                    )
                }
            }
        }
        compose.waitForIdle()

        compose.runOnIdle { screenState.value = TimelineScreenState.Bootstrapping }

        compose.waitUntil(5_000) { disposals.get() == 1 }
    }
}
