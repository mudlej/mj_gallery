package com.mudlej.mjgallery.media.edit

import com.mudlej.mjgallery.media.privacy.ImageContainer
import kotlin.math.max
import kotlin.math.min

internal sealed interface StillSourceRead {
    data class Bands(val bandPixels: Long, val decoderBytes: Long = 0) : StillSourceRead
    data class Whole(val sourcePixels: Long, val inPlace: Boolean) : StillSourceRead
}

internal object StillTilePlanner {
    const val CHUNK_PIXELS = 1 shl 20
    const val MIN_BAND_PIXELS = 1L shl 20
    const val MAX_HALO_CHUNK_PIXELS = 4 shl 20

    fun bands(crop: EditCrop, width: Int, height: Int, layout: EditOrientation, bandPixels: Long, margin: Int): List<EditCrop> {
        val stored = EditGeometry.displaySize(width, height, layout)
        val area = EditGeometry.toSource(crop, stored.width, stored.height, layout)
        val decodedWidth = min(stored.width.toLong(), area.width + 2L * margin)
        val rows = (bandPixels / decodedWidth - 2L * margin).coerceIn(1L, area.height.toLong()).toInt()
        val count = (area.height + rows - 1) / rows
        return List(count) { index ->
            val top = area.top + (area.height.toLong() * index / count).toInt()
            val bottom = area.top + (area.height.toLong() * (index + 1) / count).toInt()
            EditGeometry.toDisplay(EditCrop(area.left, top, area.right, bottom), stored.width, stored.height, layout)
        }
    }

    fun chunkPixels(halo: Int, width: Int): Int = if (halo == 0) CHUNK_PIXELS else
        min(MAX_HALO_CHUNK_PIXELS.toLong(), max(CHUNK_PIXELS.toLong(), 8L * halo * width)).toInt()

    fun chunks(rect: EditCrop, pixels: Int = CHUNK_PIXELS): List<EditCrop> {
        val rows = max(1, min(rect.height, pixels / rect.width))
        return (rect.top until rect.bottom step rows).map { EditCrop(rect.left, it, rect.right, min(rect.bottom, it + rows)) }
    }

    fun warpChunks(rect: EditCrop, pixels: Int = CHUNK_PIXELS): List<EditCrop> {
        val side = max(1, kotlin.math.sqrt(pixels.toDouble()).toInt())
        val columns = (rect.width + side - 1) / side
        val width = (rect.width + columns - 1) / columns
        val rows = (rect.height + max(1, pixels / width) - 1) / max(1, pixels / width)
        return grid(rect, columns, rows)
    }

    fun warpBands(area: EditCrop, geometry: PictureGeometry, sourceWidth: Int, sourceHeight: Int, layout: EditOrientation,
        bandPixels: Long, halo: Int, margin: Int, restarts: Boolean): List<EditCrop> {
        val stored = EditGeometry.displaySize(sourceWidth, sourceHeight, layout)
        fun source(tile: EditCrop): EditCrop = geometry.sourceArea(EditCrop(max(0, tile.left - halo), max(0, tile.top - halo),
            min(sourceWidth, tile.right + halo), min(sourceHeight, tile.bottom + halo)))
        fun decoded(rect: EditCrop): Long =
            min(sourceWidth.toLong(), rect.width + 2L * margin + 2) * min(sourceHeight.toLong(), rect.height + 2L * margin + 2)
        fun fits(tiles: List<EditCrop>) = tiles.all { decoded(source(it)) <= bandPixels }
        fun cost(tiles: List<EditCrop>): Long = tiles.sumOf { tile ->
            val rect = source(tile)
            val passed = if (restarts) EditGeometry.toSource(rect, stored.width, stored.height, layout).top.toLong() * stored.width / 4 else 0L
            decoded(rect) + passed
        }
        var best: List<EditCrop>? = null
        var bestCost = Long.MAX_VALUE
        var bestColumns = 0
        for (columns in 1..max(1, min(64, area.width / 16))) {
            if (best != null && columns > 2 * bestColumns + 2) break
            var high = 1
            while (high < area.height && !fits(grid(area, columns, high))) high = min(area.height, high * 2)
            if (!fits(grid(area, columns, high))) continue
            var low = high / 2
            while (high - low > 1) {
                val middle = (low + high) / 2
                if (fits(grid(area, columns, middle))) high = middle else low = middle
            }
            val tiles = grid(area, columns, high)
            val tilesCost = cost(tiles)
            if (tilesCost < bestCost) {
                best = tiles
                bestCost = tilesCost
                bestColumns = columns
            }
        }
        return best ?: warpChunks(area, (MIN_BAND_PIXELS / 4).toInt())
    }

    private fun grid(area: EditCrop, columns: Int, rows: Int): List<EditCrop> = buildList {
        for (row in 0 until rows) {
            val top = area.top + (area.height.toLong() * row / rows).toInt()
            val bottom = area.top + (area.height.toLong() * (row + 1) / rows).toInt()
            if (bottom <= top) continue
            for (column in 0 until columns) {
                val left = area.left + (area.width.toLong() * column / columns).toInt()
                val right = area.left + (area.width.toLong() * (column + 1) / columns).toInt()
                if (right > left) add(EditCrop(left, top, right, bottom))
            }
        }
    }

    fun bandPixels(available: Long, outputPixels: Long, output: StillOutput, decoder: Long, container: ImageContainer): Long {
        val room = available - 4 * outputPixels - STILL_FIXED_MEMORY
        val budget = max(stillEncoderMemory(output, outputPixels), room / 2) - decoder
        return (budget / 4).coerceIn(MIN_BAND_PIXELS, maxBandPixels(container))
    }

    fun maxBandPixels(container: ImageContainer): Long = when (container) {
        ImageContainer.HEIC, ImageContainer.HEIF -> 4L shl 20
        else -> 64L shl 20
    }

    fun decoderMemory(container: ImageContainer, lossless: Boolean, sourcePixels: Long): Long = when (container) {
        ImageContainer.WEBP -> if (lossless) 4 * sourcePixels else 0L
        ImageContainer.HEIC, ImageContainer.HEIF -> 2 * sourcePixels
        else -> 0L
    }
}

internal fun exifOrientation(tag: Int): EditOrientation? = when (tag) {
    0, 1 -> EditOrientation()
    2 -> EditOrientation(0, true)
    3 -> EditOrientation(2)
    4 -> EditOrientation(2, true)
    5 -> EditOrientation(3, true)
    6 -> EditOrientation(1)
    7 -> EditOrientation(1, true)
    8 -> EditOrientation(3)
    else -> null
}

internal const val STILL_FIXED_MEMORY = 3 * 4L * StillTilePlanner.CHUNK_PIXELS + (32L shl 20)

internal fun stillEncoderMemory(output: StillOutput, pixels: Long): Long = when (output) {
    StillOutput.JPEG -> pixels * 13 / 4
    StillOutput.PNG -> 32L shl 20
    StillOutput.WEBP_LOSSY -> pixels * 19 / 2
    StillOutput.WEBP_LOSSLESS -> pixels * 25
    StillOutput.HEIC, StillOutput.HEIF, StillOutput.AVIF -> max(4 * pixels + HEIF_WRITER_FIXED, StillLossyCheck.memory(output, pixels))
}

private const val HEIF_WRITER_FIXED = 48L shl 20

internal fun stillExportMemory(outputPixels: Long, output: StillOutput, read: StillSourceRead, stages: StageMemory = StageMemory.NONE,
    outputWidth: Int = 0, warpTaps: Long = 0): Long {
    val inPlace = read is StillSourceRead.Whole && read.inPlace
    val target = if (inPlace) 4 * (read as StillSourceRead.Whole).sourcePixels else 4 * outputPixels
    val reading = when (read) {
        is StillSourceRead.Bands -> 4 * read.bandPixels + read.decoderBytes
        is StillSourceRead.Whole -> if (read.inPlace) 0L else 4 * read.sourcePixels
    }
    return target + max(reading, stillEncoderMemory(output, outputPixels)) + STILL_FIXED_MEMORY + stages.bytes(outputWidth) + 4 * warpTaps
}
