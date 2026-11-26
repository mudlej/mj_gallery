package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TenBitStillProof {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val fixtures = StillFixtures(instrumentation.targetContext)
    private val probe = DeepProbe(instrumentation, TAG)

    @After fun cleanUp() = fixtures.cleanUp()

    private fun asset(name: String): File = fixtures.file(name.substringAfterLast('/')).also { file ->
        instrumentation.context.assets.open(name).use { input -> file.outputStream().use { input.copyTo(it) } }
    }

    private fun heic(): File {
        val mp4 = asset("deep/ramp10-hevc.mp4")
        val out = fixtures.file("ramp10.heic")
        val extractor = MediaExtractor()
        extractor.setDataSource(mp4.path)
        extractor.selectTrack(0)
        val format = extractor.getTrackFormat(0)
        val buffer = ByteBuffer.allocate(1 shl 20)
        val length = extractor.readSampleData(buffer, 0)
        extractor.release()
        val annexB = java.io.ByteArrayOutputStream()
        if (length >= 4 && buffer.getInt(0) == 1) annexB.write(buffer.array(), 0, length)
        else {
            var at = 0
            while (at + 4 <= length) {
                val nal = buffer.getInt(at)
                annexB.write(byteArrayOf(0, 0, 0, 1))
                annexB.write(buffer.array(), at + 4, nal)
                at += 4 + nal
            }
        }
        val sample = ByteBuffer.wrap(annexB.toByteArray())
        val size = sample.remaining()
        val track = MediaFormat().apply {
            setString(MediaFormat.KEY_MIME, MediaFormat.MIMETYPE_IMAGE_ANDROID_HEIC)
            setInteger(MediaFormat.KEY_WIDTH, format.getInteger(MediaFormat.KEY_WIDTH))
            setInteger(MediaFormat.KEY_HEIGHT, format.getInteger(MediaFormat.KEY_HEIGHT))
            setByteBuffer("csd-0", format.getByteBuffer("csd-0"))
        }
        val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_HEIF)
        try {
            val id = muxer.addTrack(track)
            muxer.start()
            muxer.writeSampleData(id, sample, MediaCodec.BufferInfo().apply { set(0, size, 0, MediaCodec.BUFFER_FLAG_KEY_FRAME) })
            muxer.stop()
        } finally {
            muxer.release()
        }
        probe.log("heic fixture ${out.length()} bytes from csd ${format.getByteBuffer("csd-0")?.remaining()} sample $size")
        return out
    }

    @Test fun p1AndP2TenBitStills() {
        probe.log("API ${Build.VERSION.SDK_INT}")
        for (info in android.media.MediaCodecList(android.media.MediaCodecList.ALL_CODECS).codecInfos) {
            if (info.isEncoder) continue
            for (type in info.supportedTypes.filter { it == MediaFormat.MIMETYPE_VIDEO_HEVC || it == MediaFormat.MIMETYPE_VIDEO_AV1 }) {
                val caps = info.getCapabilitiesForType(type)
                probe.log("decoder ${info.name} $type profiles=${caps.profileLevels.map { it.profile }.distinct()} colorFormats=${caps.colorFormats.toList()}")
            }
        }
        try {
            val retriever = android.media.MediaMetadataRetriever()
            retriever.setDataSource(asset("deep/ramp10-hevc.mp4").path)
            val frame = retriever.getFrameAtTime(0)
            probe.log("mp4 frame: ${frame?.let { RawPixels.of(it).let { r -> r.describe() + " levels=" + r.levels(0) } }}")
            retriever.release()
        } catch (failure: Throwable) {
            probe.log("mp4 frame failed $failure")
        }
        val sources = ArrayList<Pair<String, File>>()
        sources += "avif10" to asset("deep/ramp10.avif")
        try {
            sources += "heic10" to heic()
        } catch (failure: Throwable) {
            probe.log("heic fixture failed: $failure")
        }
        for ((name, file) in sources) {
            probe.log("$name:")
            for ((decoder, decode) in probe.decoders(file, region = name.startsWith("heic"))) {
                val bitmap = try {
                    decode()
                } catch (failure: Throwable) {
                    probe.log("  $decoder: failed ${failure.javaClass.simpleName}: ${failure.message}")
                    continue
                }
                val raw = RawPixels.of(bitmap)
                val levels = (0 until 3).map { raw.levels(it) }
                val png = fixtures.file("$name-${decoder.replace(' ', '_')}.png")
                val written = png.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                val file16 = if (written) DeepPngFixture.read(png) else null
                val again = if (written) probe.measure("re-decode") { probe.imageDecoder(png) } else null
                val exact = again != null && again.config == raw.config && (0 until 4).all { raw.channels[it].contentEquals(again.channels[it]) }
                probe.log("  $decoder: ${raw.describe()} ${raw.width}x${raw.height} levels=$levels -> PNG depth=${file16?.bitDepth} " +
                    "pngLevels=${file16?.levels(0)} re-decode=${again?.describe()} exactRoundTrip=$exact")
                bitmap.recycle()
            }
            val still = try {
                StillDecoder.decode(instrumentation.targetContext.contentResolver, fixtures.uri(file))
            } catch (failure: Throwable) {
                probe.log("  StillDecoder failed $failure")
                null
            }
            still?.let {
                probe.log("  StillDecoder: config=${it.bitmap.config} space=${it.colorSpace.name} depthReduced=${it.depthReduced} " +
                    "levels=${RawPixels.of(it.bitmap).levels(0)}")
                it.bitmap.recycle()
            }
        }
    }

    private companion object {
        const val TAG = "TenBitStillProof"
    }
}
