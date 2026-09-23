package com.mudlej.mjgallery.feature.browse

import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.library.PreviewNeighborSide

internal suspend fun TimelineViewModel.warmupNeighbors(
    query: TimelineQuery,
    revision: Long,
    anchor: TimelinePosition,
    side: PreviewNeighborSide,
    limit: Int,
): List<MediaTile> = warmupReader?.neighbors(query, revision, anchor, side, limit)?.getOrNull().orEmpty()
