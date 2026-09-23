package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.media.*
import kotlin.math.abs
import kotlinx.coroutines.flow.collectLatest

internal data class PreviewCell(val key: String, val source: PreviewSource?, val fullSpan: Boolean = false,
    val position: com.mudlej.mjgallery.domain.media.TimelinePosition? = null)

internal fun nearbyPreviewSources(cells: List<PreviewCell>, visible: IntRange, columns: Int, forward: Boolean,
    nearUnits: Int): List<PreviewSource> {
    if (visible.isEmpty()) return emptyList()
    val indices = if (forward) (visible.last + 1 until cells.size) else (visible.first - 1 downTo 0)
    var units = 0
    return buildList {
        for (index in indices) {
            val cell = cells[index]
            units += if (cell.fullSpan) columns else 1
            if (size == PREVIEW_VIEWPORT_MAX_CANDIDATES) break
            cell.source?.let { source ->
                add(if (units <= nearUnits || source.actualEdgePx <= FAR_PREVIEW_EDGE_PX) source
                    else source.copy(actualEdgePx = FAR_PREVIEW_EDGE_PX))
            }
        }
    }
}

@Composable
internal fun CollectionViewportDemandEffect(
    grid: LazyGridState,
    cells: List<PreviewCell>,
    generation: Long,
    query: String,
    columns: Int,
    eligible: Boolean,
    prefetch: PreviewPrefetchLifecycle?,
    neighborLookup: PreviewNeighborLookup? = null,
) {
    if (prefetch == null) return
    val demandActive = LocalPreviewDemandActive.current
    var demand by remember(query, generation) { mutableStateOf<PreviewViewportDemand?>(null) }
    var slow by remember(query) { mutableStateOf(false) }
    var forward by remember(query) { mutableStateOf(true) }
    var previous by remember(query) { mutableStateOf<Pair<Float, Long>?>(null) }
    val currentLookup by rememberUpdatedState(neighborLookup)
    val gapPx = with(LocalDensity.current) { TIMELINE_GRID_ITEM_GAP_DP.dp.toPx() }
    prefetch(demand, demandActive && eligible && (!grid.isScrollInProgress || slow))
    LaunchedEffect(grid, cells, generation, query, columns, eligible, demandActive, gapPx) {
        snapshotFlow { grid.layoutInfo to grid.isScrollInProgress }.collectLatest { (layout, scrolling) ->
            val visible = layout.visibleItemsInfo.filter { cells.getOrNull(it.index)?.key == it.key }
            val first = visible.firstOrNull()
            if (!eligible || !demandActive || first == null) { demand = null; return@collectLatest }
            val position = first.row - first.offset.y.toFloat() / first.size.height.coerceAtLeast(1)
            val now = System.nanoTime()
            val old = previous
            if (old != null && position != old.first) forward = position > old.first
            slow = !scrolling || old != null && now > old.second && abs(position - old.first) * 1_000_000_000 / (now - old.second) <= 4f
            previous = position to now
            val range = visible.minOf { it.index }..visible.maxOf { it.index }
            val direction = if (forward) PreviewViewportDirection.FORWARD else PreviewViewportDirection.BACKWARD
            val shown = visible.mapNotNull { cells[it.index].source }
            val viewportHeight = (layout.viewportEndOffset - layout.viewportStartOffset).toFloat().coerceAtLeast(0f)
            val tileEdge = shown.firstOrNull()?.actualEdgePx?.toFloat() ?: FAR_PREVIEW_EDGE_PX.toFloat()
            val nearUnits = pagePrefetchUnits(viewportHeight, tileEdge, gapPx, columns)
            val nearby = nearbyPreviewSources(cells, range, columns, forward, nearUnits)
            demand = PreviewViewportDemand(generation, query, direction, shown, nearby)
            if (currentLookup != null && (!scrolling || slow) && nearby.size < PREVIEW_VIEWPORT_MAX_CANDIDATES) {
                val anchor = nearby.lastOrNull()?.let { source ->
                    cells.firstOrNull { it.source?.key == source.key }?.position
                } ?: (if (forward) visible.asReversed() else visible).firstNotNullOfOrNull { info ->
                    cells[info.index].position
                }
                if (anchor != null) {
                    val farther = currentLookup?.invoke(anchor, direction, PREVIEW_VIEWPORT_MAX_CANDIDATES - nearby.size).orEmpty()
                    val nearMissing = (nearUnits - nearby.count { it.actualEdgePx > FAR_PREVIEW_EDGE_PX }).coerceAtLeast(0)
                    demand = PreviewViewportDemand(generation, query, direction, shown,
                        (nearby + viewportPrefetchRenditions(farther.map { it.toPreviewSource(shown.firstOrNull()?.actualEdgePx ?: FAR_PREVIEW_EDGE_PX) }, nearMissing))
                            .take(PREVIEW_VIEWPORT_MAX_CANDIDATES))
                }
            }
        }
    }
}
