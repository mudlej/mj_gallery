package com.mudlej.mjgallery.feature.browse

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.PagingData
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import arrow.core.Either
import arrow.core.right
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.domain.navigation.SecondaryRouteDescriptor
import com.mudlej.mjgallery.preferences.AppLocale
import com.mudlej.mjgallery.preferences.AppPalette
import com.mudlej.mjgallery.preferences.AppPreferences
import com.mudlej.mjgallery.preferences.AppTheme
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.PreferenceStore
import com.mudlej.mjgallery.preferences.PreferenceUpdateFailure
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import com.mudlej.mjgallery.feature.browse.TimelineFractionMillionths
import com.mudlej.mjgallery.feature.browse.TimelineScreenState
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.TimelineGeneration
import com.mudlej.mjgallery.library.TimelineReader
import com.mudlej.mjgallery.library.TimelineReaderCounters
import com.mudlej.mjgallery.library.TimelineReaderFailure
import com.mudlej.mjgallery.library.TimelineReaderSnapshot
import com.mudlej.mjgallery.library.TimelineResolvedTarget
import com.mudlej.mjgallery.library.TimelineTarget
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineGenerationSwapCrashTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun retainedSlot85DoesNotIndexIntoSixtyItemReplacementPage() {
        val reader = GenerationSwapReader()
        val savedState = SavedStateHandle()
        lateinit var viewModel: TimelineViewModel
        compose.activityRule.scenario.onActivity { activity ->
            viewModel = TimelineViewModel(
                MutableStateFlow(LibraryState.Ready(FULL_ACCESS, TOTAL_ITEM_COUNT, REVISION)),
                reader,
                savedState,
            )
            activity.setContent {
                val presentation by viewModel.presentation.collectAsStateWithLifecycle()
                val paging = PagingCollection(
                    identity = (presentation.state as? TimelineScreenState.Content)?.generationIdentity,
                    pages = presentation.pages,
                ).collectAsPresentedPagingCollection()
                MjGalleryTheme {
                    TimelineScreen(
                        state = presentation.state,
                        items = paging.items,
                        pagingGenerationIdentity = paging.identity,
                        gridConfiguration = TimelineGridConfiguration(
                            TimelineGridProfile.COMPACT,
                            TimelineGridColumnChoice.THREE,
                        ),
                        callbacks = TimelineCallbacks(
                            onRequestAccess = {},
                            onChangeAccess = {},
                            onRetry = viewModel::retry,
                            onOpenSettings = {},
                            onGridColumnsChanged = { _, _ -> TimelineGridPreferenceWriteResult.SAVED },
                            onReflowRequested = viewModel::requestReflow,
                            onViewportAnchorChanged = viewModel::updateViewportAnchor,
                            onPlacementAcknowledged = { id, measured ->
                                viewModel.acknowledgePlacementFromRoute(null, id, measured)
                            },
                            onPlacementRejected = viewModel::rejectPlacement,
                            onNavigationRequested = viewModel::navigate,
                        ),
                        preview = TimelinePreview { _, _, _, _, modifier -> Box(modifier) },
                        previewPrefetchLifecycle = EMPTY_PREVIEW_PREFETCH,
                    )
                }
            }
        }

        compose.onNodeWithContentDescription("retained-$FIRST_GLOBAL_ORDINAL", substring = true)
            .assertExists()

        compose.runOnIdle {
            viewModel.requestOrdinal(REPLACEMENT_TARGET_ORDINAL)
        }
        compose.waitUntil(TIMEOUT_MILLIS) { reader.openCount.get() == 2 }
        compose.waitUntil(TIMEOUT_MILLIS) {
            val state = viewModel.presentation.value.state as? TimelineScreenState.Content
            viewModel.presentation.value.generationId == 2L || state?.navigationFailed == true
        }
        val replacementState = viewModel.presentation.value.state as TimelineScreenState.Content
        assertTrue(
            "Replacement generation was rejected: request=${replacementState.navigationRequest}",
            !replacementState.navigationFailed,
        )
        assertTrue(
            "Replacement placement was rejected before its Paging flow produced an outcome",
            replacementState.settledPlacement != null,
        )
        compose.waitUntil(TIMEOUT_MILLIS) { reader.replacementCollectionStarted.isCompleted }
        compose.onNodeWithTag("timeline-scroll-handle").assertExists()
        compose.onNodeWithContentDescription("retained-$REPLACEMENT_TARGET_ORDINAL", substring = true)
            .assertExists()

        assertEquals(REPLACEMENT_PAGE_SIZE, reader.replacementPage.size)
        val staleScrollAction = requireNotNull(
            compose.onNodeWithTag("timeline-grid")
                .fetchSemanticsNode()
                .config[SemanticsActions.ScrollToIndex]
                .action,
        )
        val snapshotApplied = CountDownLatch(1)
        val armed = AtomicBoolean(false)
        val observer = Snapshot.registerApplyObserver { _, _ ->
            if (armed.get()) snapshotApplied.countDown()
        }
        compose.mainClock.autoAdvance = false
        try {
            armed.set(true)
            reader.emitReplacement.complete(Unit)
            assertTrue(
                "The exact 60-item replacement did not reach LazyPagingItems",
                snapshotApplied.await(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS),
            )
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                assertTrue(staleScrollAction(STALE_GRID_SLOT_INDEX))
            }
            compose.mainClock.advanceTimeByFrame()
        } finally {
            observer.dispose()
            compose.mainClock.autoAdvance = true
        }

        compose.waitUntil(TIMEOUT_MILLIS) {
            val state = viewModel.presentation.value.state as? TimelineScreenState.Content
            state?.settledPlacement == null
        }
        compose.onNodeWithContentDescription(
            "replacement-$REPLACEMENT_TARGET_ORDINAL",
            substring = true,
        )
            .assertExists()
    }

    private class GenerationSwapReader : TimelineReader {
        override suspend fun prepareNavigation(query: TimelineQuery) =
            com.mudlej.mjgallery.domain.media.TimelineDayIndex.Builder(REVISION, query.timeZoneId).apply {
                append(DAY.minusDays(1).toEpochDay(), TOTAL_ITEM_COUNT - STALE_GLOBAL_ORDINAL)
                append(DAY.toEpochDay(), STALE_GLOBAL_ORDINAL)
            }.build().right()
        val openCount = AtomicInteger()
        val replacementCollectionStarted = CompletableDeferred<Unit>()
        val emitReplacement = CompletableDeferred<Unit>()
        val replacementPage = (100 until 160).map { ordinal -> item(ordinal, "replacement") }
        private val retainedPage = (100 until 190).map { ordinal -> item(ordinal, "retained") }

        override suspend fun open(
            query: TimelineQuery,
            target: TimelineTarget,
        ): Either<TimelineReaderFailure, TimelineGeneration> = when (openCount.incrementAndGet()) {
            1 -> generation(
                query = query,
                settledItem = retainedPage.first(),
                pages = flowOf(PagingData.from(retainedPage)),
            ).right()
            2 -> generation(
                query = query,
                settledItem = replacementPage[REPLACEMENT_LOCAL_INDEX],
                pages = flow {
                    replacementCollectionStarted.complete(Unit)
                    emitReplacement.await()
                    emit(PagingData.from(replacementPage))
                },
            ).right()
            else -> error("Unexpected Timeline generation open for $target")
        }

        override fun counters() = EMPTY_COUNTERS
    }

    private companion object {
        const val REVISION = 7L
        const val TOTAL_ITEM_COUNT = 1_000
        const val FIRST_GLOBAL_ORDINAL = 100
        const val STALE_PAGE_INDEX = 85
        const val STALE_GLOBAL_ORDINAL = FIRST_GLOBAL_ORDINAL + STALE_PAGE_INDEX
        const val COLUMNS = 3
        const val STALE_GRID_SLOT_INDEX = 1 + (STALE_GLOBAL_ORDINAL + COLUMNS - 1) / COLUMNS + 1
        const val REPLACEMENT_PAGE_SIZE = 60
        const val REPLACEMENT_LOCAL_INDEX = 30
        const val REPLACEMENT_TARGET_ORDINAL = FIRST_GLOBAL_ORDINAL + REPLACEMENT_LOCAL_INDEX
        const val TIMEOUT_MILLIS = 5_000L
        val FULL_ACCESS = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
        val EMPTY_COUNTERS = TimelineReaderCounters(0, 0, 0, 0, 0, 0, 0, 0, 0)

        fun item(globalOrdinal: Int, generationLabel: String): TimelinePageItem {
            val id = globalOrdinal.toLong() + 1L
            val key = requireNotNull(
                MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull(),
            )
            val itemDay = if (globalOrdinal < STALE_GLOBAL_ORDINAL) DAY else DAY.minusDays(1)
            val timelineInstant = itemDay.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() +
                TOTAL_ITEM_COUNT - globalOrdinal
            val media = MediaTile(
                key = key,
                displayName = "$generationLabel-$globalOrdinal",
                mimeType = "image/jpeg",
                width = 10,
                height = 10,
                durationMillis = 0,
                timelineInstant = timelineInstant,
                dateAdded = TOTAL_ITEM_COUNT.toLong() - globalOrdinal,
                generationModified = 1,
                size = 1,
            )
            return TimelinePageItem(
                media = media,
                position = TimelinePosition(timelineInstant, media.dateAdded, key),
                globalOrdinal = globalOrdinal,
                presentationRevision = REVISION,
                epochDay = itemDay.toEpochDay(),
                startsEpochDay = globalOrdinal == FIRST_GLOBAL_ORDINAL ||
                    globalOrdinal == STALE_GLOBAL_ORDINAL,
            )
        }

        fun generation(
            query: TimelineQuery,
            settledItem: TimelinePageItem,
            pages: Flow<PagingData<TimelinePageItem>>,
        ): TimelineGeneration {
            val snapshot = TimelineReaderSnapshot(query, REVISION, TOTAL_ITEM_COUNT)
            return TimelineGeneration(
                snapshot,
                TimelineResolvedTarget(
                    settledItem.position,
                    settledItem.globalOrdinal,
                    snapshot,
                ),
                pages,
            )
        }

        val DAY: LocalDate = LocalDate.of(2026, 8, 31)
    }
}
