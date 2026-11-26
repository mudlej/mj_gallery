package com.mudlej.mjgallery.media.edit

import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal fun interface SweepSource {
    fun region(rect: EditCrop): SweepRegion
}

internal interface SweepRegion : AutoCloseable {
    fun read(part: EditCrop, into: IntArray)
}

internal class StillSweep(private val pipeline: StillPipeline, private val crop: EditCrop,
    private val geometry: PictureGeometry = PictureGeometry.Exact) {
    private val picture = pipeline.picture
    val halo: Int = pipeline.halo()
    private var buffer = IntArray(0)
    private var spare: IntArray? = null
    private var inner = IntArray(0)
    private var taps = IntArray(0)

    fun regionArea(band: EditCrop): EditCrop = geometry.sourceArea(grown(band, halo))

    fun tapPixels(chunk: EditCrop): Long =
        if (geometry.warp == null) 0L else geometry.sourceArea(grown(chunk, halo)).let { it.width.toLong() * it.height }

    private suspend fun read(region: SweepRegion, area: EditCrop, into: IntArray) {
        val warp = geometry.warp ?: return region.read(area, into)
        val from = geometry.sourceArea(area)
        val count = from.width * from.height
        if (taps.size < count) taps = IntArray(count)
        region.read(from, taps)
        WarpResampler.run(warp, WarpTaps(taps, from.width, from.height, from.left.toDouble(), from.top.toDouble()),
            StageFrame.exact(area, picture, crop), into, clear = false)
    }

    suspend fun chunk(region: SweepRegion, chunk: EditCrop): IntArray = run(region, chunk, pipeline.stages, halo)

    private suspend fun run(region: SweepRegion, chunk: EditCrop, stages: List<PictureStage>, halo: Int): IntArray {
        val area = grown(chunk, halo)
        val count = area.width * area.height
        if (buffer.size < count) buffer = IntArray(count)
        read(region, area, buffer)
        if (stages.isEmpty()) return buffer
        val needsSpare = stages.any { it is NeighbourStage }
        if (needsSpare && (spare?.size ?: 0) < count) spare = IntArray(count)
        val result = runStages(stages, buffer, StageFrame.exact(area, picture, crop), if (needsSpare) spare else null)
        if (result !== buffer) {
            spare = buffer
            buffer = result
        }
        if (area == chunk) return result
        val size = chunk.width * chunk.height
        if (inner.size < size) inner = IntArray(size)
        for (row in 0 until chunk.height) {
            System.arraycopy(result, (chunk.top - area.top + row) * area.width + chunk.left - area.left, inner, row * chunk.width, chunk.width)
        }
        return inner
    }

    suspend fun prepare(source: SweepSource, bands: (area: EditCrop, halo: Int) -> List<EditCrop>) {
        for (base in pipeline.bases) {
            val before = pipeline.stages.takeWhile { it !== base }
            val halo = StillPipeline.halo(before, 1.0)
            val area = base.area
            for (band in bands(area, halo)) {
                currentCoroutineContext().ensureActive()
                source.region(geometry.sourceArea(grown(band, halo))).use { region ->
                    for (part in StillTilePlanner.chunks(band)) {
                        val pixels = run(region, part, before, halo)
                        base.collect(pixels, StageFrame.exact(part, picture, crop), EditCrop(0, 0, part.width, part.height))
                    }
                }
            }
            base.complete()
        }
    }

    private fun grown(rect: EditCrop, by: Int): EditCrop = if (by == 0) rect else
        EditCrop(max(0, rect.left - by), max(0, rect.top - by), min(picture.width, rect.right + by), min(picture.height, rect.bottom + by))
}
