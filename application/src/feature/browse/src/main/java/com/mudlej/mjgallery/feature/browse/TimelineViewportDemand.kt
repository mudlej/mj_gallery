package com.mudlej.mjgallery.feature.browse

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.lazy.LazyListState
import com.mudlej.mjgallery.media.PREVIEW_VIEWPORT_MAX_CANDIDATES
import com.mudlej.mjgallery.media.PreviewPrefetchLifecycle
import com.mudlej.mjgallery.media.PreviewViewportDemand
import com.mudlej.mjgallery.media.PreviewViewportDirection
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull

private data class TimelineVisibleWindow(
    val firstOrdinal: Int,
    val visibleSlotIndices: Set<Int>,
)

internal enum class TimelinePrefetchInput { GRID, HANDLE }

internal class TimelinePrefetchEligibility {
    private var gridActive by mutableStateOf(false)
    private var handleActive by mutableStateOf(false)
    val active: Boolean get() = gridActive || handleActive

    fun begin(input: TimelinePrefetchInput) {
        when (input) {
            TimelinePrefetchInput.GRID -> gridActive = true
            TimelinePrefetchInput.HANDLE -> handleActive = true
        }
    }

    fun finish(input: TimelinePrefetchInput) {
        when (input) {
            TimelinePrefetchInput.GRID -> gridActive = false
            TimelinePrefetchInput.HANDLE -> handleActive = false
        }
    }
}

@Composable
internal fun TimelineViewportDemandEffect(
    gridState: LazyListState,
    navigation: TimelineNavigation,
    localLayout: TimelineLocalLayout,
    generationIdentity: TimelineGenerationIdentity,
    settledTileEdgePx: Int,
    columns: Int,
    geometryAvailable: Boolean,
    placementEligible: Boolean,
    interactionEligibility: TimelinePrefetchEligibility,
    lifecycle: PreviewPrefetchLifecycle,
) {
    var demand by remember(gridState, generationIdentity) { mutableStateOf<PreviewViewportDemand?>(null) }
    val inputEligible = geometryAvailable && placementEligible &&
        !gridState.isScrollInProgress && !interactionEligibility.active
    lifecycle(demand, inputEligible)
    LaunchedEffect(
        gridState,
        localLayout,
        generationIdentity,
        settledTileEdgePx,
        columns,
        geometryAvailable,
    ) {
        if (!geometryAvailable) {
            demand = null
            return@LaunchedEffect
        }
        var priorFirstOrdinal: Int? = null
        var direction = PreviewViewportDirection.FORWARD
        snapshotFlow {
            if (gridState.isScrollInProgress || interactionEligibility.active) {
                null
            } else {
                val visible = gridState.layoutInfo.visibleItemsInfo.flatMap { info ->
                    if (info.index >= navigation.lineCount || navigation.isHeader(info.index)) emptyList() else {
                        val first = navigation.ordinalAtLine(info.index)
                        (first until minOf(first + columns, navigation.ordinal(navigation.dayAtLine(info.index) + 1))).mapNotNull { ordinal ->
                            localLayout.mediaSlot(ordinal)?.let { slot -> localLayout.mediaAtSlot(slot)?.let { slot to it } }
                        }
                    }
                }
                if (visible.isEmpty()) null else TimelineVisibleWindow(
                    firstOrdinal = visible.minOf { (_, item) -> item.globalOrdinal },
                    visibleSlotIndices = visible.mapTo(linkedSetOf()) { (index, _) -> index },
                )
            }
        }.distinctUntilChanged().filterNotNull().collect { window ->
            if (gridState.isScrollInProgress) return@collect
            val previous = priorFirstOrdinal
            if (previous != null && window.firstOrdinal != previous) {
                direction = if (window.firstOrdinal > previous) {
                    PreviewViewportDirection.FORWARD
                } else {
                    PreviewViewportDirection.BACKWARD
                }
            }
            priorFirstOrdinal = window.firstOrdinal
            val visible = window.visibleSlotIndices.mapNotNull(localLayout::mediaAtSlot)
            val candidates = localLayout.prefetchCandidates(
                visibleSlotIndices = window.visibleSlotIndices,
                direction = direction,
                limit = minOf(PREVIEW_VIEWPORT_MAX_CANDIDATES, columns * TIMELINE_PREVIEW_PREFETCH_ROWS),
            )
            demand = PreviewViewportDemand(
                generationId = generationIdentity.generationId,
                queryToken = buildString {
                    append(generationIdentity.query.direction.name)
                    append('|').append(generationIdentity.query.timeZoneId.length)
                    append(':').append(generationIdentity.query.timeZoneId)
                },
                direction = direction,
                visible = visible.map { it.media.toPreviewSource(settledTileEdgePx) },
                candidates = candidates.map { it.media.toPreviewSource(settledTileEdgePx) },
            )
        }
    }
}
