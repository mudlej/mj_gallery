package com.mudlej.mjgallery.media.edit

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

internal object HeicFixture {
    fun write(file: File, width: Int, height: Int, tile: Int = 512, rotation: Int = 0, pixel: (x: Int, y: Int) -> Int): File? {
        val columns = (width + tile - 1) / tile
        val rows = (height + tile - 1) / tile
        val samples = ArrayList<ByteArray>()
        var output: MediaFormat? = null
        for (index in 0 until columns * rows) {
            val ox = (index % columns) * tile
            val oy = (index / columns) * tile
            val (format, bytes) = encode(tile) { x, y -> pixel((ox + x).coerceAtMost(width - 1), (oy + y).coerceAtMost(height - 1)) } ?: return null
            output = output ?: format
            samples += bytes
        }
        if (samples.size != columns * rows) return null
        val track = checkNotNull(output).apply {
            setString(MediaFormat.KEY_MIME, MediaFormat.MIMETYPE_IMAGE_ANDROID_HEIC)
            setInteger(MediaFormat.KEY_WIDTH, width)
            setInteger(MediaFormat.KEY_HEIGHT, height)
            if (columns * rows > 1) {
                setInteger(MediaFormat.KEY_TILE_WIDTH, tile)
                setInteger(MediaFormat.KEY_TILE_HEIGHT, tile)
                setInteger(MediaFormat.KEY_GRID_ROWS, rows)
                setInteger(MediaFormat.KEY_GRID_COLUMNS, columns)
            }
        }
        file.delete()
        val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_HEIF)
        try {
            if (rotation != 0) muxer.setOrientationHint(rotation)
            val id = muxer.addTrack(track)
            muxer.start()
            samples.forEachIndexed { index, bytes ->
                val sample = MediaCodec.BufferInfo().apply { set(0, bytes.size, index * 33_333L, MediaCodec.BUFFER_FLAG_KEY_FRAME) }
                muxer.writeSampleData(id, ByteBuffer.wrap(bytes), sample)
            }
            muxer.stop()
        } finally {
            muxer.release()
        }
        return file
    }

    private fun encode(tile: Int, pixel: (Int, Int) -> Int): Pair<MediaFormat, ByteArray>? {
        val codec = try {
            MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_HEVC)
        } catch (_: Exception) {
            return null
        }
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, tile, tile).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, tile * tile * 8)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 0)
        }
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        } catch (_: Exception) {
            codec.release()
            return null
        }
        codec.start()
        var output: MediaFormat? = null
        var sample: ByteArray? = null
        var fed = 0
        val info = MediaCodec.BufferInfo()
        try {
            while (true) {
                if (fed < 2) {
                    val index = codec.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        if (fed == 0) {
                            fill(checkNotNull(codec.getInputImage(index)), tile, pixel)
                            codec.queueInputBuffer(index, 0, tile * tile * 3 / 2, 0, 0)
                        } else codec.queueInputBuffer(index, 0, 0, 33_333, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        fed++
                    }
                }
                val out = codec.dequeueOutputBuffer(info, 10_000)
                if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) output = codec.outputFormat
                if (out < 0) continue
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0 && sample == null) {
                    val buffer = checkNotNull(codec.getOutputBuffer(out))
                    buffer.position(info.offset).limit(info.offset + info.size)
                    sample = ByteArray(info.size).also { buffer.get(it) }
                }
                val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                codec.releaseOutputBuffer(out, false)
                if (end) break
            }
        } finally {
            codec.stop()
            codec.release()
        }
        return (output ?: return null) to (sample ?: return null)
    }

    private fun fill(image: android.media.Image, tile: Int, pixel: (Int, Int) -> Int) {
        val planes = image.planes
        for (y in 0 until tile) for (x in 0 until tile) {
            val c = pixel(x, y)
            val r = c shr 16 and 0xff
            val g = c shr 8 and 0xff
            val b = c and 0xff
            val luma = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
            planes[0].buffer.put(y * planes[0].rowStride + x * planes[0].pixelStride, luma.toByte())
            if (x % 2 == 0 && y % 2 == 0) {
                val u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                val v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                planes[1].buffer.put((y / 2) * planes[1].rowStride + (x / 2) * planes[1].pixelStride, u.toByte())
                planes[2].buffer.put((y / 2) * planes[2].rowStride + (x / 2) * planes[2].pixelStride, v.toByte())
            }
        }
    }
}
