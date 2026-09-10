package com.mudlej.mjgallery.feature.browse

import android.app.Instrumentation
import androidx.compose.runtime.mutableStateOf
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest

@OptIn(ExperimentalCoroutinesApi::class)
internal class TimelineProductPagingFixture(
    dates: List<String>,
    private val failure: PageFailure?,
    initialWindow: Int,
    private val instrumentation: Instrumentation,
    private val await: (String, () -> Boolean) -> Unit,
) {
    val values = dates.flatMapIndexed { dayIndex, date ->
        (0 until 12).map { withinDay ->
            val ordinal = dayIndex * 12 + withinDay
            val key = requireNotNull(
                MediaKey.create("external_primary", MediaKind.IMAGE, ordinal + 1L).getOrNull(),
            )
            val instant = LocalDate.parse(date).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() +
                12 - withinDay
            val media = MediaTile(
                key,
                "parity-$date-${withinDay.toString().padStart(2, '0')}",
                "image/jpeg",
                10,
                10,
                0,
                instant,
                1,
                1,
                1,
            )
            TimelinePageItem(
                media,
                TimelinePosition(instant, 1, key),
                ordinal,
                7,
                LocalDate.parse(date).toEpochDay(),
                withinDay == 0,
            )
        }
    }
    val dateTargets = CopyOnWriteArrayList<LocalDate>()
    private val navigationIndex = TimelineDayIndex.Builder(7, "UTC").apply {
        dates.asReversed().forEach { append(LocalDate.parse(it).toEpochDay(), 12) }
    }.build()
    val initialLoad = CompletableDeferred<Unit>()
    private val targetLoad = CompletableDeferred<Unit>()
    private val allowTargetPages = CompletableDeferred<Unit>()
    private val request = MutableStateFlow(1L to 0)
    private var placementSequence = 0L
    val state = mutableStateOf(content(1, 0, placement = false))
    val pages = request.flatMapLatest { (generation, ordinal) ->
        Pager(PagingConfig(pageSize = values.size, enablePlaceholders = false)) {
            object : PagingSource<Int, TimelinePagingItem>() {
                override fun getRefreshKey(state: PagingState<Int, TimelinePagingItem>): Int? = null

                override suspend fun load(params: LoadParams<Int>): LoadResult<Int, TimelinePagingItem> {
                    if (generation > 1) {
                        targetLoad.complete(Unit)
                        allowTargetPages.await()
                    } else {
                        initialLoad.complete(Unit)
                    }
                    val identity = TimelineGenerationIdentity(generation, PRODUCT_QUERY)
                    if (generation == 2L) when (failure) {
                        PageFailure.EMPTY -> return LoadResult.Page(emptyList(), null, null)
                        PageFailure.ERROR -> return LoadResult.Error(
                            java.io.IOException("controlled target page failure"),
                        )
                        PageFailure.MISSING_KEY -> return LoadResult.Page(
                            values.drop(ordinal + 1).map { TimelinePagingItem(identity, it) },
                            null,
                            null,
                        )
                        null -> Unit
                    }
                    val page = if (generation == 1L) {
                        values.take(initialWindow)
                    } else {
                        values.drop(ordinal).take(60)
                    }
                    return LoadResult.Page(page.map { TimelinePagingItem(identity, it) }, null, null)
                }
            }
        }.flow
    }
    val callbacks = TimelineCallbacks(
        onRequestAccess = {},
        onChangeAccess = {},
        onRetry = {
            state.value.navigationRequest?.let {
                select(
                    it.position.globalOrdinal,
                    it.copy(status = TimelineNavigationStatus.PENDING, localAnchor = null),
                )
            }
        },
        onOpenSettings = {},
        onGridColumnsChanged = { _, _ -> TimelineGridPreferenceWriteResult.SAVED },
        onReflowRequested = { false },
        onViewportAnchorChanged = {},
        onPlacementAcknowledged = { id, _ ->
            if (state.value.settledPlacement?.placementId == id) {
                state.value = state.value.copy(
                    settledPlacement = null,
                    navigationRequest = state.value.navigationRequest?.copy(
                        status = TimelineNavigationStatus.PLACED,
                    ),
                    navigationFailed = false,
                )
            }
        },
        onPlacementRejected = { id ->
            check(failure != null) { "Fixture target must exist in its page: $id" }
            if (state.value.settledPlacement?.placementId == id) {
                state.value = state.value.copy(
                    settledPlacement = null,
                    navigationRequest = state.value.navigationRequest?.copy(
                        status = TimelineNavigationStatus.FAILED,
                    ),
                    navigationFailed = true,
                )
            }
        },
        onNavigationRequested = { navigation ->
            dateTargets += LocalDate.ofEpochDay(navigation.position.epochDay)
            if (navigation.localAnchor == null) {
                select(navigation.position.globalOrdinal, navigation)
            } else {
                val position = navigation.position
                state.value = state.value.copy(
                    navigationRequest = navigation,
                    navigationFailed = false,
                    settledPlacement = TimelineSettledPlacement(
                        ++placementSequence,
                        TimelinePlacementTarget(values[position.globalOrdinal].position, position.globalOrdinal, 7),
                        -position.scrollOffset,
                        navigation.requestId,
                        position.header,
                    ),
                )
            }
            navigation
        },
    )

    private fun select(ordinal: Int, navigation: TimelineNavigationRequest? = null) {
        val generation = request.value.first + 1
        val content = content(generation, ordinal, placement = true)
        state.value = content.copy(
            navigationRequest = navigation,
            settledPlacement = content.settledPlacement?.copy(
                navigationRequestId = navigation?.requestId,
                header = navigation?.position?.header == true,
                pixelOffset = -(navigation?.position?.scrollOffset ?: 0),
            ),
        )
        request.value = generation to ordinal
    }

    fun replaceWindow(ordinal: Int) = select(ordinal)

    private fun content(
        generation: Long,
        ordinal: Int,
        placement: Boolean,
    ): TimelineScreenState.Content {
        val selected = values[ordinal]
        return TimelineScreenState.Content(
            scope = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL),
            itemCount = values.size,
            presentationRevision = 7,
            generationIdentity = TimelineGenerationIdentity(generation, PRODUCT_QUERY),
            navigationIndex = navigationIndex,
            settledPlacement = if (placement) {
                TimelineSettledPlacement(
                    ++placementSequence,
                    TimelinePlacementTarget(selected.position, ordinal, 7),
                    0,
                )
            } else {
                null
            },
        )
    }

    fun awaitDelayedLoad() = await("Target page is blocked at the PagingSource") { targetLoad.isCompleted }

    fun releasePages() {
        allowTargetPages.complete(Unit)
    }

    fun awaitPlacement() = await("Screen acknowledges visible target placement; dateTargets=$dateTargets") {
        var placed = false
        instrumentation.runOnMainSync {
            placed = request.value.first > 1 && state.value.settledPlacement == null
        }
        placed
    }
}

private val PRODUCT_QUERY = TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")
