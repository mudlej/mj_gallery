package com.mudlej.mjgallery.preferences

import kotlin.math.floor

const val GRID_SAFE_EDGE_DP = 48f
const val MEDIA_GRID_PADDING_DP = 4f
const val MEDIA_GRID_GAP_DP = 2f
const val ALBUMS_GRID_PADDING_DP = 16
const val ALBUMS_GRID_GAP_DP = 12

fun fittingGridColumns(widthDp: Float, edgeDp: Float, paddingDp: Float, gapDp: Float): Int =
    maxOf(1, floor((maxOf(0f, widthDp - 2f * paddingDp) + gapDp) / (edgeDp + gapDp)).toInt())

fun GridSetting.maximumColumns(profile: TimelineGridProfile, narrowWidthDp: Int): Int {
    val maximum = if (surface == null) profile.maximumColumns else MediaGridDensity.entries.maxOf { it.columns ?: 0 }
    if (profile != TimelineGridProfile.COMPACT || narrowWidthDp !in 1 until 600) return maximum
    val albums = surface == MediaGridSurface.ALBUMS
    val fitting = fittingGridColumns(
        narrowWidthDp.toFloat(),
        GRID_SAFE_EDGE_DP,
        if (albums) ALBUMS_GRID_PADDING_DP.toFloat() else MEDIA_GRID_PADDING_DP,
        if (albums) ALBUMS_GRID_GAP_DP.toFloat() else MEDIA_GRID_GAP_DP,
    )
    return fitting.coerceIn(2, maximum)
}
