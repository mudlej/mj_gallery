package com.mudlej.mjgallery.feature.browse

import com.mudlej.mjgallery.media.PreviewSource
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.PreviewNeighborSide
import com.mudlej.mjgallery.media.PreviewViewportDirection
import kotlin.math.ceil

typealias PreviewNeighborLookup = suspend (TimelinePosition, PreviewViewportDirection, Int) -> List<MediaTile>

internal fun PreviewViewportDirection.neighborSide(): PreviewNeighborSide = when (this) {
    PreviewViewportDirection.FORWARD -> PreviewNeighborSide.NEXT
    PreviewViewportDirection.BACKWARD -> PreviewNeighborSide.PREVIOUS
}

internal fun pagePrefetchUnits(viewportHeightPx: Float, tileEdgePx: Float, gapPx: Float, columns: Int): Int {
    require(viewportHeightPx >= 0f && tileEdgePx > 0f && gapPx >= 0f && columns > 0)
    return ceil((viewportHeightPx + gapPx) / (tileEdgePx + gapPx)).toInt().coerceAtLeast(1) * columns
}

internal fun viewportPrefetchRenditions(
    candidates: List<PreviewSource>,
    nearCount: Int,
): List<PreviewSource> {
    require(nearCount >= 0)
    return candidates.mapIndexed { index, source ->
        if (index < nearCount || source.actualEdgePx <= FAR_PREVIEW_EDGE_PX) source
        else source.copy(actualEdgePx = FAR_PREVIEW_EDGE_PX)
    }
}

internal const val FAR_PREVIEW_EDGE_PX = 128
