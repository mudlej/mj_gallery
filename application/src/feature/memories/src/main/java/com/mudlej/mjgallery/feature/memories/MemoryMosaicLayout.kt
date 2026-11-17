package com.mudlej.mjgallery.feature.memories

import kotlin.math.roundToInt

internal data class MosaicCell(val left: Int, val top: Int, val width: Int, val height: Int) {
    val longEdge: Int get() = maxOf(width, height)
}

internal const val MOSAIC_MAX_TILES = 4
private const val MOSAIC_TOP_SHARE = 0.60f
private const val MOSAIC_START_SHARE = 0.62f

internal fun mosaicCells(count: Int, width: Int, height: Int, gap: Int): List<MosaicCell> {
    require(count in 1..MOSAIC_MAX_TILES)
    require(width > 0 && height > 0 && gap >= 0)
    return when {
        count == 1 -> listOf(MosaicCell(0, 0, width, height))
        count == 2 -> split(width, 2, gap).map { (left, cellWidth) -> MosaicCell(left, 0, cellWidth, height) }
        height > width -> {
            val top = (height * MOSAIC_TOP_SHARE).roundToInt().coerceIn(1, (height - gap - 1).coerceAtLeast(1))
            val below = top + gap
            listOf(MosaicCell(0, 0, width, top)) + split(width, count - 1, gap).map { (left, cellWidth) ->
                MosaicCell(left, below, cellWidth, (height - below).coerceAtLeast(1))
            }
        }
        else -> {
            val start = (width * MOSAIC_START_SHARE).roundToInt().coerceIn(1, (width - gap - 1).coerceAtLeast(1))
            val beside = start + gap
            listOf(MosaicCell(0, 0, start, height)) + split(height, count - 1, gap).map { (top, cellHeight) ->
                MosaicCell(beside, top, (width - beside).coerceAtLeast(1), cellHeight)
            }
        }
    }
}

private fun split(extent: Int, parts: Int, gap: Int): List<Pair<Int, Int>> {
    val available = (extent - gap * (parts - 1)).coerceAtLeast(parts)
    val base = available / parts
    return List(parts) { index ->
        val offset = index * (base + gap)
        offset to if (index == parts - 1) (extent - offset).coerceAtLeast(1) else base
    }
}

internal data class MemoryGridSpec(
    val columns: Int,
    val heroWidthDp: Float,
    val heroHeightDp: Float,
    val cardWidthDp: Float,
    val cardHeightDp: Float,
)

internal const val MEMORY_GRID_SIDE_PADDING_DP = 16f
internal const val MEMORY_GRID_GAP_DP = 16f
private const val MEMORY_WIDE_REGION_DP = 600f
private const val MEMORY_MIN_CELL_DP = 320f
private const val MEMORY_MAX_VIEWPORT_SHARE = 0.72f

internal fun memoryGridSpec(regionWidthDp: Float, viewportHeightDp: Float): MemoryGridSpec {
    require(regionWidthDp >= 0f && viewportHeightDp >= 0f)
    val content = (regionWidthDp - 2 * MEMORY_GRID_SIDE_PADDING_DP).coerceAtLeast(1f)
    val wide = regionWidthDp >= MEMORY_WIDE_REGION_DP
    val columns = if (wide) ((content + MEMORY_GRID_GAP_DP) / (MEMORY_MIN_CELL_DP + MEMORY_GRID_GAP_DP)).toInt().coerceAtLeast(1) else 1
    val cell = (content - MEMORY_GRID_GAP_DP * (columns - 1)) / columns
    val tallest = (viewportHeightDp * MEMORY_MAX_VIEWPORT_SHARE).coerceAtLeast(1f)
    return MemoryGridSpec(
        columns = columns,
        heroWidthDp = content,
        heroHeightDp = minOf(content / if (wide) 16f / 9f else 4f / 5f, tallest),
        cardWidthDp = cell,
        cardHeightDp = minOf(cell / if (wide) 4f / 3f else 3f / 2f, tallest),
    )
}
