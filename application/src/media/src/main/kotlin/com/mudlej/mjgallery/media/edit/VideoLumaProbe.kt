package com.mudlej.mjgallery.media.edit

import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat

internal class VideoLumaProbe(private val open: (MediaExtractor) -> Unit) {
    private class Luma(val width: Int, val height: Int, val values: ByteArray)

    fun grids(timesUs: Collection<Long>, crop: EditCrop?, orientation: EditOrientation,
        tone: ToneColor = ToneColor.IDENTITY): Map<Long, DoubleArray> {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        val grids = HashMap<Long, DoubleArray>()
        try {
            open(extractor)
            val track = (0 until extractor.trackCount).first { extractor.getTrackFormat(it).mime().startsWith("video/") }
            val format = extractor.getTrackFormat(track)
            extractor.selectTrack(track)
            val upright = EditOrientation(Math.floorMod(format.int(MediaFormat.KEY_ROTATION) ?: 0, 360) / 90 % 4)
            val curve = VideoToneTable.lumaCurve(tone, format.int(MediaFormat.KEY_COLOR_RANGE) == MediaFormat.COLOR_RANGE_FULL)
            val name = MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(format)
            codec = (if (name != null) MediaCodec.createByCodecName(name) else MediaCodec.createDecoderByType(format.mime())).apply {
                configure(format, null, null, 0)
                start()
            }
            var fresh = true
            fun from(timeUs: Long, mode: Int) {
                extractor.seekTo(timeUs, mode)
                if (!fresh) {
                    codec.flush()
                    configData(codec, format)
                }
                fresh = false
            }
            for (target in timesUs.toSortedSet()) {
                from(target, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                val luma = decodeTo(codec, extractor, target) ?: run {
                    from(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                    decodeTo(codec, extractor, target)
                }
                luma?.let { grids[target] = grid(it, upright, crop, orientation, curve) }
            }
        } finally {
            codec?.let { runCatching { it.stop() }; runCatching { it.release() } }
            extractor.release()
        }
        return grids
    }

    private fun configData(codec: MediaCodec, format: MediaFormat) {
        for (key in listOf("csd-0", "csd-1", "csd-2")) {
            val data = format.getByteBuffer(key) ?: continue
            val input = codec.dequeueInputBuffer(TIMEOUT_US * 10)
            if (input < 0) return
            val buffer = checkNotNull(codec.getInputBuffer(input))
            buffer.clear()
            buffer.put(data.duplicate().apply { rewind() })
            codec.queueInputBuffer(input, 0, buffer.position(), 0, MediaCodec.BUFFER_FLAG_CODEC_CONFIG)
        }
    }

    private fun decodeTo(codec: MediaCodec, extractor: MediaExtractor, target: Long): Luma? {
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var idle = 0
        while (idle < IDLE_LIMIT) {
            if (!inputDone) {
                val input = codec.dequeueInputBuffer(TIMEOUT_US)
                if (input >= 0) {
                    val size = extractor.readSampleData(checkNotNull(codec.getInputBuffer(input)), 0)
                    if (size < 0) {
                        codec.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(input, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val index = codec.dequeueOutputBuffer(info, TIMEOUT_US)
            if (index < 0) {
                idle++
                continue
            }
            idle = 0
            val luma = if (info.size > 0 && info.presentationTimeUs == target) codec.getOutputImage(index)?.use { image ->
                val crop = image.cropRect
                val plane = image.planes[0]
                val buffer = plane.buffer
                val values = ByteArray(crop.width() * crop.height())
                for (y in 0 until crop.height()) {
                    val row = (crop.top + y) * plane.rowStride
                    for (x in 0 until crop.width()) values[y * crop.width() + x] = buffer.get(row + (crop.left + x) * plane.pixelStride)
                }
                Luma(crop.width(), crop.height(), values)
            } else null
            val ended = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0 || info.presentationTimeUs > target + LATE_US
            codec.releaseOutputBuffer(index, false)
            if (luma != null) return luma
            if (ended) return null
        }
        return null
    }

    private fun grid(luma: Luma, upright: EditOrientation, crop: EditCrop?, orientation: EditOrientation, curve: IntArray?): DoubleArray {
        val region = crop?.let { EditGeometry.toSource(it, luma.width, luma.height, upright) } ?: EditCrop(0, 0, luma.width, luma.height)
        val left = region.left.coerceIn(0, luma.width - 1)
        val top = region.top.coerceIn(0, luma.height - 1)
        val right = region.right.coerceIn(left + 1, luma.width)
        val bottom = region.bottom.coerceIn(top + 1, luma.height)
        val sums = DoubleArray(GRID * GRID)
        val counts = IntArray(GRID * GRID)
        for (y in top until bottom) for (x in left until right) {
            val cell = (y - top) * GRID / (bottom - top) * GRID + (x - left) * GRID / (right - left)
            val value = luma.values[y * luma.width + x].toInt() and 0xff
            sums[cell] += (curve?.get(value) ?: value).toDouble()
            counts[cell]++
        }
        val means = IntArray(GRID * GRID) { (if (counts[it] > 0) sums[it] / counts[it] * 1000 else 0.0).toInt() }
        val oriented = EditGeometry.orient(EditGeometry.orient(means, GRID, GRID, upright), GRID, GRID, orientation)
        return DoubleArray(oriented.size) { oriented[it] / 1000.0 }
    }

    companion object {
        const val GRID = 12
        private const val TIMEOUT_US = 10_000L
        private const val IDLE_LIMIT = 500
        private const val LATE_US = 1_000_000L
    }
}
