package com.mudlej.mjgallery.media.edit

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

internal class AudioLevel(val rms: Double, val peak: Double) {
    override fun toString() = "rms %.4f peak %.4f".format(rms, peak)
}

internal enum class Swatch(val r: Int, val g: Int, val b: Int) {
    RED(255, 0, 0), GREEN(0, 255, 0), BLUE(0, 0, 255), YELLOW(255, 255, 0), BLACK(0, 0, 0), WHITE(255, 255, 255);

    companion object {
        fun nearest(pixel: Int): Swatch = entries.minBy {
            val dr = Color.red(pixel) - it.r
            val dg = Color.green(pixel) - it.g
            val db = Color.blue(pixel) - it.b
            dr * dr + dg * dg + db * db
        }
    }
}

internal class VideoFixtures(private val context: Context) {
    private val directory = File(context.cacheDir, "video-edit-tests").apply { mkdirs() }
    val staging = File(context.noBackupFilesDir, "video-edit-staging")

    fun cleanUp() {
        directory.deleteRecursively()
    }

    fun file(name: String) = File(directory, name)

    fun uri(file: File): Uri = Uri.fromFile(file)

    fun stagedFiles(): List<File> = staging.listFiles()?.toList().orEmpty()

    fun clip(name: String, width: Int = 640, height: Int = 360, frames: Int = 120, fps: Int = 30, audio: Boolean = true,
        rotation: Int = 0, location: Pair<Float, Float>? = null, createdUtcSeconds: Long? = null, encoding: Encoding = Encoding(),
        pulseEvery: Int = 0): File {
        val video = encodeVideo(width, height, frames, fps, encoding)
        val tone = if (audio) encodeAudio(frames * 1_000_000L / fps, pulseEvery, fps) else null
        val target = file(name)
        val muxer = MediaMuxer(target.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val videoTrack = muxer.addTrack(video.format)
        val audioTrack = tone?.let { muxer.addTrack(it.format) }
        if (rotation != 0) muxer.setOrientationHint(rotation)
        location?.let { muxer.setLocation(it.first, it.second) }
        muxer.start()
        val samples = video.samples.map { videoTrack to it } + (tone?.samples?.map { checkNotNull(audioTrack) to it } ?: emptyList())
        samples.sortedBy { it.second.time }.forEach { (track, sample) ->
            val info = MediaCodec.BufferInfo().apply { set(0, sample.bytes.size, sample.time, sample.flags) }
            muxer.writeSampleData(track, ByteBuffer.wrap(sample.bytes), info)
        }
        muxer.stop()
        muxer.release()
        createdUtcSeconds?.let { patchCreation(target, it) }
        return target
    }

    fun injectLoci(file: File, latitude: Double, longitude: Double) {
        val bytes = file.readBytes()
        val boxes = topLevel(bytes)
        val moov = boxes.indexOfFirst { it.first == "moov" }
        val (_, moovStart, moovEnd) = boxes[moov]
        val body = java.io.ByteArrayOutputStream().apply {
            write(byteArrayOf(0, 0, 0, 0, 0x15, 0xC7.toByte()))
            write("Paris\u0000".toByteArray(Charsets.UTF_8))
            write(0)
            write(ByteBuffer.allocate(12).putInt((longitude * 65536).roundToInt()).putInt((latitude * 65536).roundToInt()).putInt(0).array())
            write("earth\u0000\u0000".toByteArray(Charsets.US_ASCII))
        }.toByteArray()
        val loci = box("loci", body)
        val children = topLevel(bytes, moovStart + 8, moovEnd).filter { it.first != "udta" }
            .map { bytes.copyOfRange(it.second, it.third) }
        val udta = box("udta", loci)
        val newMoov = box("moov", children.fold(ByteArray(0)) { all, child -> all + child } + udta)
        val growth = newMoov.size - (moovEnd - moovStart)
        val after = boxes.getOrNull(moov + 1)
        val rest = when {
            after == null -> ByteArray(0)
            after.first == "free" && after.third - after.second - growth >= 8 ->
                box("free", ByteArray(after.third - after.second - growth - 8)) + bytes.copyOfRange(after.third, bytes.size)
            else -> error("no room after moov: ${boxes.map { it.first }}")
        }
        file.writeBytes(bytes.copyOfRange(0, moovStart) + newMoov + rest)
    }

    private fun box(type: String, payload: ByteArray) = ByteBuffer.allocate(8).putInt(8 + payload.size)
        .put(type.toByteArray(Charsets.ISO_8859_1)).array() + payload

    private fun topLevel(bytes: ByteArray, start: Int = 0, end: Int = bytes.size): List<Triple<String, Int, Int>> {
        val result = ArrayList<Triple<String, Int, Int>>()
        var at = start
        while (end - at >= 8) {
            val size = ByteBuffer.wrap(bytes, at, 4).int
            if (size < 8) break
            result += Triple(String(bytes, at + 4, 4, Charsets.ISO_8859_1), at, at + size)
            at += size
        }
        return result
    }

    fun truncate(file: File) {
        RandomAccessFile(file, "rw").use { it.setLength(0) }
    }

    private class Sample(val bytes: ByteArray, val time: Long, val flags: Int)

    private class Encoded(val format: MediaFormat, val samples: List<Sample>)

    class Encoding(val mime: String = MediaFormat.MIMETYPE_VIDEO_AVC, val profile: Int? = null, val colour: Boolean = false,
        val keySeconds: Int = 1, val noise: Boolean = false)

    private fun encodeVideo(width: Int, height: Int, frames: Int, fps: Int, encoding: Encoding): Encoded {
        val format = MediaFormat.createVideoFormat(encoding.mime, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, 4_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, encoding.keySeconds)
        }
        val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        val name = checkNotNull(codecs.findEncoderForFormat(format)
            ?: codecs.codecInfos.firstOrNull { it.isEncoder && encoding.mime in it.supportedTypes }?.name) { "no ${encoding.mime} encoder" }
        encoding.profile?.let { format.setInteger(MediaFormat.KEY_PROFILE, it) }
        if (encoding.colour) {
            format.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
            format.setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
            format.setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        }
        val codec = MediaCodec.createByCodecName(name)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val base = baseFrame(width, height)
        var next = 0
        val samples = ArrayList<Sample>()
        var output: MediaFormat? = null
        val info = MediaCodec.BufferInfo()
        try {
            while (true) {
                if (next <= frames) {
                    val input = codec.dequeueInputBuffer(10_000)
                    if (input >= 0) {
                        if (next == frames) {
                            codec.queueInputBuffer(input, 0, 0, next * 1_000_000L / fps, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        } else {
                            val image = checkNotNull(codec.getInputImage(input))
                            fill(image, base, width, height, next, encoding.noise)
                            codec.queueInputBuffer(input, 0, width * height * 3 / 2, next * 1_000_000L / fps, 0)
                        }
                        next++
                    }
                }
                val index = codec.dequeueOutputBuffer(info, 10_000)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) output = codec.outputFormat
                if (index >= 0) {
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                        val buffer = checkNotNull(codec.getOutputBuffer(index))
                        val bytes = ByteArray(info.size).also { buffer.position(info.offset); buffer.get(it) }
                        samples += Sample(bytes, info.presentationTimeUs, info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME)
                    }
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        } finally {
            codec.stop()
            codec.release()
        }
        check(samples.size == frames) { "encoded ${samples.size} of $frames" }
        return Encoded(checkNotNull(output), samples)
    }

    private class Planes(val y: ByteArray, val u: ByteArray, val v: ByteArray)

    private fun yuv(swatch: Swatch): Triple<Int, Int, Int> {
        val r = swatch.r / 255.0
        val g = swatch.g / 255.0
        val b = swatch.b / 255.0
        return Triple((16 + 65.481 * r + 128.553 * g + 24.966 * b).toInt(), (128 - 37.797 * r - 74.203 * g + 112 * b).toInt(),
            (128 + 112 * r - 93.786 * g - 18.214 * b).toInt())
    }

    private fun quadrant(x: Int, y: Int, width: Int, height: Int) = when {
        y < height / 2 -> if (x < width / 2) Swatch.RED else Swatch.GREEN
        else -> if (x < width / 2) Swatch.BLUE else Swatch.YELLOW
    }

    private fun baseFrame(width: Int, height: Int): Planes {
        val y = ByteArray(width * height)
        val u = ByteArray(width * height / 4)
        val v = ByteArray(width * height / 4)
        for (row in 0 until height) for (column in 0 until width) {
            y[row * width + column] = yuv(quadrant(column, row, width, height)).first.toByte()
        }
        for (row in 0 until height / 2) for (column in 0 until width / 2) {
            val (_, cu, cv) = yuv(quadrant(column * 2, row * 2, width, height))
            u[row * (width / 2) + column] = cu.toByte()
            v[row * (width / 2) + column] = cv.toByte()
        }
        return Planes(y, u, v)
    }

    private fun fill(image: android.media.Image, base: Planes, width: Int, height: Int, frame: Int, noise: Boolean = false) {
        var seed = frame * 7919 + 1
        val (top, bottom) = band(height)
        val planes = image.planes
        fun write(plane: android.media.Image.Plane, values: ByteArray, w: Int, h: Int, value: (Int, Int, Byte) -> Byte) {
            val buffer = plane.buffer
            for (row in 0 until h) for (column in 0 until w) {
                buffer.put(row * plane.rowStride + column * plane.pixelStride, value(column, row, values[row * w + column]))
            }
        }
        write(planes[0], base.y, width, height) { x, y, original ->
            if (y in top until bottom) (if (bit(frame, x, width)) 235 else 16).toByte()
            else if (noise) {
                seed = seed * 1103515245 + 12345
                ((original.toInt() and 0xff) + (seed ushr 16 and 63) - 32).coerceIn(16, 235).toByte()
            } else original
        }
        write(planes[1], base.u, width / 2, height / 2) { _, y, original -> if (y * 2 in top until bottom) 128.toByte() else original }
        write(planes[2], base.v, width / 2, height / 2) { _, y, original -> if (y * 2 in top until bottom) 128.toByte() else original }
    }

    private fun bit(frame: Int, x: Int, width: Int): Boolean = (frame shr (7 - x * 8 / width)) and 1 == 1

    private fun encodeAudio(durationUs: Long, pulseEvery: Int = 0, fps: Int = 30): Encoded {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, CHANNELS).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 1024 * CHANNELS * 2 * 4)
        }
        val name = checkNotNull(MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format)) { "no AAC encoder" }
        val codec = MediaCodec.createByCodecName(name)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val total = durationUs * SAMPLE_RATE / 1_000_000
        var written = 0L
        var ended = false
        val samples = ArrayList<Sample>()
        var output: MediaFormat? = null
        val info = MediaCodec.BufferInfo()
        try {
            while (true) {
                if (!ended) {
                    val input = codec.dequeueInputBuffer(10_000)
                    if (input >= 0) {
                        val time = written * 1_000_000 / SAMPLE_RATE
                        if (written >= total) {
                            codec.queueInputBuffer(input, 0, 0, time, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            ended = true
                        } else {
                            val count = minOf(1024L, total - written).toInt()
                            val buffer = checkNotNull(codec.getInputBuffer(input)).order(ByteOrder.LITTLE_ENDIAN)
                            buffer.clear()
                            for (i in 0 until count) {
                                val sample = written + i
                                val on = pulseEvery <= 0 || (sample * fps / SAMPLE_RATE) % pulseEvery == 0L
                                val value = if (!on) 0 else (TONE_AMPLITUDE * Short.MAX_VALUE * sin(2 * PI * TONE_HZ * sample / SAMPLE_RATE)).toInt()
                                repeat(CHANNELS) { buffer.putShort(value.toShort()) }
                            }
                            codec.queueInputBuffer(input, 0, count * CHANNELS * 2, time, 0)
                            written += count
                        }
                    }
                }
                val index = codec.dequeueOutputBuffer(info, 10_000)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) output = codec.outputFormat
                if (index >= 0) {
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                        val buffer = checkNotNull(codec.getOutputBuffer(index))
                        val bytes = ByteArray(info.size).also { buffer.position(info.offset); buffer.get(it) }
                        samples += Sample(bytes, info.presentationTimeUs, 0)
                    }
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        } finally {
            codec.stop()
            codec.release()
        }
        return Encoded(checkNotNull(output), samples)
    }

    private fun patchCreation(file: File, unixSeconds: Long) {
        val bytes = file.readBytes()
        val at = (0 until bytes.size - 4).first { bytes[it] == 'm'.code.toByte() && String(bytes, it, 4, Charsets.US_ASCII) == "mvhd" }
        check(bytes[at + 4].toInt() == 0) { "mvhd version ${bytes[at + 4]}" }
        val seconds = unixSeconds + MP4_EPOCH_OFFSET
        RandomAccessFile(file, "rw").use { out ->
            out.seek((at + 8).toLong())
            out.writeInt(seconds.toInt())
            out.writeInt(seconds.toInt())
        }
    }

    companion object {
        const val SAMPLE_RATE = 44_100
        const val CHANNELS = 2
        const val TONE_HZ = 440.0
        const val TONE_AMPLITUDE = 0.5
        const val MP4_EPOCH_OFFSET = 2_082_844_800L

        fun band(height: Int) = height * 2 / 5 to height * 3 / 5

        fun code(bitmap: Bitmap): Int {
            val (top, bottom) = band(bitmap.height)
            val y = (top + bottom) / 2
            var value = 0
            for (cell in 0 until 8) {
                val x = (2 * cell + 1) * bitmap.width / 16
                val pixel = bitmap.getPixel(x, y)
                value = value shl 1 or if ((Color.red(pixel) + Color.green(pixel) + Color.blue(pixel)) / 3 > 128) 1 else 0
            }
            return value
        }

        fun swatch(bitmap: Bitmap, x: Int, y: Int): Swatch = Swatch.nearest(bitmap.getPixel(x, y))

        fun frame(file: File, index: Int): Bitmap {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(file.path)
                return checkNotNull(retriever.getFrameAtIndex(index)) { "frame $index" }
            } finally {
                retriever.release()
            }
        }

        fun frameAt(file: File, timeUs: Long): Bitmap {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(file.path)
                return checkNotNull(retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)) { "frame at $timeUs" }
            } finally {
                retriever.release()
            }
        }

        fun formats(file: File): List<MediaFormat> {
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(file.path)
                return (0 until extractor.trackCount).map(extractor::getTrackFormat)
            } finally {
                extractor.release()
            }
        }

        fun video(file: File): MediaFormat = formats(file).single { it.mime().startsWith("video/") }

        fun audio(file: File): MediaFormat? = formats(file).singleOrNull { it.mime().startsWith("audio/") }

        fun firstVideoSample(file: File): ByteArray {
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(file.path)
                val track = (0 until extractor.trackCount).first { extractor.getTrackFormat(it).mime().startsWith("video/") }
                extractor.selectTrack(track)
                val buffer = ByteBuffer.allocate(1 shl 20)
                val size = extractor.readSampleData(buffer, 0)
                return ByteArray(size).also { buffer.get(it) }
            } finally {
                extractor.release()
            }
        }

        fun metadata(file: File, key: Int): String? {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(file.path)
                return retriever.extractMetadata(key)
            } finally {
                retriever.release()
            }
        }

        fun rms(file: File, fromUs: Long, toUs: Long): Double = level(file, fromUs, toUs).rms

        fun level(file: File, fromUs: Long, toUs: Long): AudioLevel {
            val extractor = MediaExtractor()
            extractor.setDataSource(file.path)
            val track = (0 until extractor.trackCount).first { extractor.getTrackFormat(it).mime().startsWith("audio/") }
            val format = extractor.getTrackFormat(track)
            extractor.selectTrack(track)
            val codec = MediaCodec.createDecoderByType(format.mime())
            codec.configure(format, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var sum = 0.0
            var count = 0L
            var peak = 0
            var inputDone = false
            try {
                while (true) {
                    if (!inputDone) {
                        val input = codec.dequeueInputBuffer(10_000)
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
                    val index = codec.dequeueOutputBuffer(info, 10_000)
                    if (index >= 0) {
                        if (info.presentationTimeUs in fromUs until toUs && info.size > 0) {
                            val shorts = checkNotNull(codec.getOutputBuffer(index)).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            while (shorts.hasRemaining()) {
                                val sample = shorts.get().toInt()
                                peak = maxOf(peak, abs(sample))
                                val value = sample / Short.MAX_VALUE.toDouble()
                                sum += value * value
                                count++
                            }
                        }
                        codec.releaseOutputBuffer(index, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            } finally {
                codec.stop()
                codec.release()
                extractor.release()
            }
            check(count > 0)
            return AudioLevel(sqrt(sum / count), peak / 32768.0)
        }

        fun near(expected: Double, actual: Double, tolerance: Double) = abs(expected - actual) <= tolerance

        fun hasXyz(file: File): Boolean {
            val bytes = file.readBytes()
            val marker = "udta".toByteArray(Charsets.ISO_8859_1)
            val xyz = "\u00A9xyz".toByteArray(Charsets.ISO_8859_1)
            fun at(index: Int, pattern: ByteArray) = pattern.indices.all { bytes[index + it] == pattern[it] }
            val udta = (0..bytes.size - 4).firstOrNull { at(it, marker) } ?: return false
            val end = udta - 4 + ByteBuffer.wrap(bytes, udta - 4, 4).int
            return (udta + 4..end - 4).any { at(it, xyz) }
        }
    }
}
