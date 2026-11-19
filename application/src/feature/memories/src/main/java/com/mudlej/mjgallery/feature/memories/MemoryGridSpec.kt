package com.mudlej.mjgallery.feature.memories

import kotlin.math.ceil

internal data class MemoryGridSpec(val columns: Int, val cardWidthDp: Float, val cardHeightDp: Float)

internal const val MEMORY_GRID_SIDE_PADDING_DP = 16f
internal const val MEMORY_GRID_GAP_DP = 12f
private const val MEMORY_MAX_CARD_DP = 220f
private const val MEMORY_MIN_COLUMNS = 2
private const val MEMORY_CARD_ASPECT = 3f / 4f

internal fun memoryGridSpec(regionWidthDp: Float): MemoryGridSpec {
    require(regionWidthDp >= 0f)
    val content = (regionWidthDp - 2 * MEMORY_GRID_SIDE_PADDING_DP).coerceAtLeast(1f)
    val columns = ceil((content + MEMORY_GRID_GAP_DP) / (MEMORY_MAX_CARD_DP + MEMORY_GRID_GAP_DP)).toInt()
        .coerceAtLeast(MEMORY_MIN_COLUMNS)
    val card = ((content - MEMORY_GRID_GAP_DP * (columns - 1)) / columns).coerceAtLeast(1f)
    return MemoryGridSpec(columns, card, card / MEMORY_CARD_ASPECT)
}
