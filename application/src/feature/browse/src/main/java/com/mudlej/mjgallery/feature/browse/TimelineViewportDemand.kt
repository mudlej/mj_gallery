package com.mudlej.mjgallery.feature.browse

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.lazy.LazyListState
import com.mudlej.mjgallery.media.PREVIEW_VIEWPORT_MAX_CANDIDATES
import com.mudlej.mjgallery.media.PreviewPrefetchLifecycle
import com.mudlej.mjgallery.media.PreviewViewportDemand
import com.mudlej.mjgallery.media.PreviewViewportDirection
import com.mudlej.mjgallery.media.LocalPreviewDemandActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest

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
    neighborLookup: PreviewNeighborLookup? = null,
) {
    var demand by remember(gridState, generationIdentity) { mutableStateOf<PreviewViewportDemand?>(null) }
    val demandActive = LocalPreviewDemandActive.current
    val currentLookup by rememberUpdatedState(neighborLookup)
    val inputEligible = demandActive && geometryAvailable && placementEligible &&
        !gridState.isScrollInProgress && !interactionEligibility.active
    lifecycle(demand, inputEligible)
    LaunchedEffect(
        gridState,
        localLayout,
        generationIdentity,
        settledTileEdgePx,
        columns,
        geometryAvailable,
        placementEligible,
        demandActive,
    ) {
        if (!geometryAvailable || !placementEligible || !demandActive) {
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
        }.distinctUntilChanged().collectLatest { window ->
            if (window == null || gridState.isScrollInProgress) { demand = null; return@collectLatest }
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
                limit = PREVIEW_VIEWPORT_MAX_CANDIDATES,
            )
            val queryToken = buildString {
                append(generationIdentity.query.direction.name)
                append('|').append(generationIdentity.query.timeZoneId.length)
                append(':').append(generationIdentity.query.timeZoneId)
            }
            val shown = visible.map { it.media.toPreviewSource(settledTileEdgePx) }
            fun publish(ahead: List<com.mudlej.mjgallery.domain.media.MediaTile>) {
                demand = PreviewViewportDemand(generationIdentity.generationId, queryToken, direction, shown,
                    selectViewportPrefetchSources(ahead.take(PREVIEW_VIEWPORT_MAX_CANDIDATES).map {
                        ViewportPrefetchCandidate(it.toPreviewSource(settledTileEdgePx))
                    },
                        nearUnits = pagePrefetchUnits(navigation.viewportHeightPx, navigation.tileEdgePx,
                            navigation.gapPx, columns),
                    ))
            }
            publish(candidates.map { it.media })
            if (currentLookup != null && candidates.size < PREVIEW_VIEWPORT_MAX_CANDIDATES) {
                val anchor = candidates.lastOrNull()?.position ?: when (direction) {
                    PreviewViewportDirection.FORWARD -> visible.maxByOrNull { it.globalOrdinal }?.position
                    PreviewViewportDirection.BACKWARD -> visible.minByOrNull { it.globalOrdinal }?.position
                }
                if (anchor != null) {
                    val farther = currentLookup?.invoke(anchor, direction, PREVIEW_VIEWPORT_MAX_CANDIDATES - candidates.size).orEmpty()
                    publish(candidates.map { it.media } + farther)
                }
            }
        }
    }
}
