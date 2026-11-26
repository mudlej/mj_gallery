package com.mudlej.mjgallery.feature.browse

import com.mudlej.mjgallery.preferences.AppPreferences
import com.mudlej.mjgallery.preferences.CollectionLayout
import com.mudlej.mjgallery.preferences.MediaGridDensity
import com.mudlej.mjgallery.preferences.MediaGridSurface
import kotlin.math.roundToInt

internal fun albumsGridConfiguration(configured: MediaGridConfiguration, widthDp: Float): MediaGridConfiguration =
    if (configured.density == MediaGridDensity.AUTOMATIC) {
        MediaGridConfiguration(requireNotNull(MediaGridDensity.fixed(resolveCollectionGridColumnCount(widthDp))))
    } else configured

internal const val ALBUM_GRID_SIDE_PADDING_DP = 16
internal const val ALBUM_GRID_GAP_DP = 12
internal const val ALBUM_GRID_ROW_GAP_DP = 12
internal const val ALBUM_COVER_ASPECT_RATIO = 3f / 4f

internal fun folderCoverEdgePx(density: Float): Int = (64 * density).roundToInt()

internal fun collectionTileEdgePx(widthPx: Int, columns: Int, density: Float, layout: CollectionLayout): Int =
    if (layout == CollectionLayout.LIST) folderCoverEdgePx(density)
    else (resolveTimelineTileEdgePx(widthPx, columns, (ALBUM_GRID_SIDE_PADDING_DP * density).roundToInt(),
        (ALBUM_GRID_GAP_DP * density).roundToInt()) / ALBUM_COVER_ASPECT_RATIO).roundToInt()

internal fun albumsCoverEdgePx(widthPx: Int, density: Float, preferences: AppPreferences): Int {
    val widthDp = widthPx / density
    val configuration = albumsGridConfiguration(preferences.collectionGridConfiguration(MediaGridSurface.ALBUMS, widthDp), widthDp)
    val columns = resolveMediaGridColumnCount(widthDp, configuration,
        ALBUM_GRID_SIDE_PADDING_DP.toFloat(), ALBUM_GRID_GAP_DP.toFloat())
    return collectionTileEdgePx(widthPx, columns, density, preferences.albumsLayout)
}

internal fun timelineTileEdgePx(widthPx: Int, density: Float, preferences: AppPreferences): Int {
    val widthDp = widthPx / density
    val profile = resolveTimelineGridProfile(widthDp)
    val columns = resolveTimelineColumnCount(widthDp, TimelineGridConfiguration(profile, preferences.timelineGridColumns(profile)))
    return resolveTimelineTileEdgePx(widthPx, columns, (TIMELINE_GRID_HORIZONTAL_PADDING_DP * density).roundToInt(),
        (TIMELINE_GRID_ITEM_GAP_DP * density).roundToInt())
}

internal fun timelineStartTileCount(widthPx: Int, heightPx: Int, density: Float, preferences: AppPreferences, pages: Int = 2): Int {
    val widthDp = widthPx / density
    val profile = resolveTimelineGridProfile(widthDp)
    val columns = resolveTimelineColumnCount(widthDp, TimelineGridConfiguration(profile, preferences.timelineGridColumns(profile)))
    val row = timelineTileEdgePx(widthPx, density, preferences) + (TIMELINE_GRID_ITEM_GAP_DP * density).roundToInt()
    return columns * pages * ((heightPx + row - 1) / row)
}
