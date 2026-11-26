package com.mudlej.mjgallery.media.edit

import java.security.MessageDigest
import kotlinx.coroutines.runBlocking

internal object StillArrays {
    class Result(val width: Int, val height: Int, val values: IntArray)

    fun export(source: IntArray, width: Int, height: Int, recipe: EditRecipe, bandRows: Int = Int.MAX_VALUE,
        chunkPixels: Int = StillTilePlanner.CHUNK_PIXELS, pipeline: StillPipeline = StillPipeline(recipe, PixelSize(width, height))): Result =
        runBlocking {
            val crop = recipe.crop
            val orientation = recipe.orientation
            val size = EditGeometry.displaySize(crop.width, crop.height, orientation)
            val out = IntArray(size.width * size.height)
            val sweep = StillSweep(pipeline, crop, PictureGeometry.of(recipe, width, height))
            val sourceOf = SweepSource { rect -> region(source, width, rect) }
            if (pipeline.bases.isNotEmpty()) sweep.prepare(sourceOf, { area, _ -> bands(area, bandRows) }) { StillTilePlanner.chunks(it, chunkPixels) }
            for (band in bands(crop, bandRows)) {
                sourceOf.region(sweep.regionArea(band)).use { region ->
                    for (part in StillTilePlanner.chunks(band, chunkPixels)) {
                        val pixels = sweep.chunk(region, part).copyOf(part.width * part.height)
                        val local = EditCrop(part.left - crop.left, part.top - crop.top, part.right - crop.left, part.bottom - crop.top)
                        val turned = EditGeometry.orient(pixels, part.width, part.height, orientation)
                        val placed = EditGeometry.toDisplay(local, crop.width, crop.height, orientation)
                        for (row in 0 until placed.height) {
                            System.arraycopy(turned, row * placed.width, out, (placed.top + row) * size.width + placed.left, placed.width)
                        }
                    }
                }
            }
            Result(size.width, size.height, out)
        }

    fun preview(source: IntArray, width: Int, height: Int, recipe: EditRecipe, picture: PixelSize = PixelSize(width, height),
        finish: Boolean = true, pipeline: StillPipeline = StillPipeline(recipe, picture, finish), cache: StageCache? = null): Result = runBlocking {
        val frame = StageFrame.of(EditCrop(0, 0, picture.width, picture.height), width, height, picture, recipe.crop, cache)
        val input = PictureWarp.of(recipe.warp, picture.width, picture.height)?.let { warp ->
            IntArray(source.size).also {
                WarpResampler.run(warp, WarpTaps(source, width, height, scaleX = width.toDouble() / picture.width,
                    scaleY = height.toDouble() / picture.height), frame, it, clear = true)
            }
        } ?: source
        if (pipeline.bases.isNotEmpty()) prepareBases(pipeline, input, frame)
        val values = runStages(pipeline.stages, IntArray(source.size), frame, IntArray(source.size), input).copyOf()
        for (i in values.indices) if (values[i] ushr 24 == 0) values[i] = 0
        Result(width, height, values)
    }

    fun crop(result: Result, rect: EditCrop) = Result(rect.width, rect.height, IntArray(rect.width * rect.height) {
        result.values[(rect.top + it / rect.width) * result.width + rect.left + it % rect.width]
    })

    fun oriented(result: Result, orientation: EditOrientation): Result {
        val size = EditGeometry.displaySize(result.width, result.height, orientation)
        return Result(size.width, size.height, EditGeometry.orient(result.values, result.width, result.height, orientation))
    }

    private fun bands(area: EditCrop, rows: Int): List<EditCrop> {
        val step = rows.coerceAtMost(area.height)
        return (area.top until area.bottom step step).map { EditCrop(area.left, it, area.right, minOf(area.bottom, it + step)) }
    }

    private fun region(source: IntArray, width: Int, rect: EditCrop) = object : SweepRegion {
        override fun read(part: EditCrop, into: IntArray) {
            require(part.left >= rect.left && part.top >= rect.top && part.right <= rect.right && part.bottom <= rect.bottom) { "$part outside $rect" }
            for (row in 0 until part.height) System.arraycopy(source, (part.top + row) * width + part.left, into, row * part.width, part.width)
        }

        override fun close() = Unit
    }

    fun hash(width: Int, height: Int, values: IntArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("${width}x$height".toByteArray())
        val bytes = ByteArray(4)
        for (value in values) {
            bytes[0] = (value ushr 24).toByte()
            bytes[1] = (value ushr 16).toByte()
            bytes[2] = (value ushr 8).toByte()
            bytes[3] = value.toByte()
            digest.update(bytes)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
