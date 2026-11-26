package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.os.Handler
import android.os.HandlerThread
import androidx.heifwriter.AvifWriter
import androidx.heifwriter.HeifWriter
import com.mudlej.mjgallery.media.privacy.HeifFinish
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap

internal interface StillWriter {
    fun write(bitmap: Bitmap, space: ColorSpace, file: File, exif: ByteArray?)
}

internal class CompressWriter(private val format: Bitmap.CompressFormat, private val quality: Int) : StillWriter {
    override fun write(bitmap: Bitmap, space: ColorSpace, file: File, exif: ByteArray?) {
        require(exif == null)
        FileOutputStream(file).use { stream ->
            val buffered = BufferedOutputStream(stream, 1 shl 20)
            if (!bitmap.compress(format, quality, buffered)) throw Refusal(EditFailure.ENCODE_FAILED)
            buffered.flush()
            stream.fd.sync()
        }
    }
}

internal class HeifFamilyWriter(private val av1: Boolean, private val quality: Int) : StillWriter {
    override fun write(bitmap: Bitmap, space: ColorSpace, file: File, exif: ByteArray?) {
        val thread = HandlerThread("still-writer").apply { start() }
        try {
            encode(bitmap, file, exif, Handler(thread.looper))
        } catch (failure: IOException) {
            throw failure
        } catch (failure: Exception) {
            if (failure is Refusal) throw failure
            throw IOException(failure)
        } finally {
            thread.quitSafely()
        }
        HeifFinish.clearFree(file)
        if (space != StillDecoder.srgb()) HeifFinish.tag(file, iccProfile(space))
        RandomAccessFile(file, "rw").use { it.fd.sync() }
    }

    private fun encode(bitmap: Bitmap, file: File, exif: ByteArray?, handler: Handler) {
        val timeout = STOP_BASE_MS + bitmap.width.toLong() * bitmap.height / 1_000_000 * STOP_PER_MEGAPIXEL_MS
        if (av1) {
            AvifWriter.Builder(file.path, bitmap.width, bitmap.height, AvifWriter.INPUT_MODE_BITMAP)
                .setQuality(quality).setGridEnabled(true).setHandler(handler).build().use {
                    it.start()
                    it.addBitmap(bitmap)
                    exif?.let { block -> it.addExifData(0, block, 0, block.size) }
                    it.stop(timeout)
                }
        } else {
            HeifWriter.Builder(file.path, bitmap.width, bitmap.height, HeifWriter.INPUT_MODE_BITMAP)
                .setQuality(quality).setGridEnabled(true).setHandler(handler).build().use {
                    it.start()
                    it.addBitmap(bitmap)
                    exif?.let { block -> it.addExifData(0, block, 0, block.size) }
                    it.stop(timeout)
                }
        }
    }

    private companion object {
        const val STOP_BASE_MS = 60_000L
        const val STOP_PER_MEGAPIXEL_MS = 2_000L
    }
}

internal data class WriterSupport(val oddSizes: Boolean, val maxSide: Int = Int.MAX_VALUE)

internal object StillWriters {
    private val probed = ConcurrentHashMap<StillOutput, Optional<WriterSupport>>()
    private val always = WriterSupport(oddSizes = true)

    fun of(output: StillOutput): StillWriter = when (output) {
        StillOutput.HEIC, StillOutput.HEIF -> HeifFamilyWriter(false, output.quality)
        StillOutput.AVIF -> HeifFamilyWriter(true, output.quality)
        else -> CompressWriter(checkNotNull(output.format), output.quality)
    }

    fun support(output: StillOutput, scratch: File): WriterSupport? {
        if (!output.heifFamily) return always
        return probed.getOrPut(output) {
            Optional.ofNullable(if (probe(output, scratch, PROBE_WIDTH, PROBE_HEIGHT)) {
                WriterSupport(probe(output, scratch, PROBE_WIDTH + 1, PROBE_HEIGHT + 1),
                    GlLimits.maxTextureSize.takeIf { it > 0 } ?: Int.MAX_VALUE)
            } else null)
        }.orElse(null)
    }

    private fun probe(output: StillOutput, scratch: File, width: Int, height: Int): Boolean {
        val file = File(scratch, "probe-${output.name}-$width.${output.extension}")
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, false, StillDecoder.srgb())
        return try {
            bitmap.eraseColor(PROBE_COLOR)
            of(output).write(bitmap, StillDecoder.srgb(), file, null)
            val header = StillHeaders.read(ImageDecoder.createSource(file))
            if (header.width != width || header.height != height) return false
            StillHeaders.sampled(ImageDecoder.createSource(file), header, 1).let { decoded ->
                (decoded.width == width && decoded.height == height).also { decoded.recycle() }
            }
        } catch (_: Exception) {
            false
        } finally {
            bitmap.recycle()
            file.delete()
        }
    }

    private const val PROBE_WIDTH = 96
    private const val PROBE_HEIGHT = 64
    private const val PROBE_COLOR = -0x7f3f20
}

private val profiles = ConcurrentHashMap<ColorSpace, ByteArray>()

internal fun iccProfile(space: ColorSpace): ByteArray = profiles.getOrPut(space) {
    val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888, false, space)
    val jpeg = ByteArrayOutputStream().also {
        val written = bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)
        bitmap.recycle()
        if (!written) throw Refusal(EditFailure.ENCODE_FAILED)
    }.toByteArray()
    jpegIcc(jpeg) ?: throw Refusal(EditFailure.ENCODE_FAILED)
}

internal fun jpegIcc(jpeg: ByteArray): ByteArray? {
    val signature = "ICC_PROFILE\u0000".toByteArray(Charsets.ISO_8859_1)
    val chunks = sortedMapOf<Int, ByteArray>()
    var count = 0
    var at = 2
    while (at + 4 <= jpeg.size && jpeg[at] == 0xFF.toByte()) {
        val marker = jpeg[at + 1].toInt() and 0xff
        if (marker == 0xDA || marker == 0xD9) break
        val length = ((jpeg[at + 2].toInt() and 0xff) shl 8) or (jpeg[at + 3].toInt() and 0xff)
        val start = at + 4
        val end = at + 2 + length
        if (length < 2 || end > jpeg.size) return null
        if (marker == 0xE2 && end - start > signature.size + 2 && signature.indices.all { jpeg[start + it] == signature[it] }) {
            chunks[jpeg[start + signature.size].toInt() and 0xff] = jpeg.copyOfRange(start + signature.size + 2, end)
            count = jpeg[start + signature.size + 1].toInt() and 0xff
        }
        at = end
    }
    if (chunks.isEmpty() || chunks.size != count || chunks.keys.toList() != (1..count).toList()) return null
    return chunks.values.fold(ByteArray(0)) { all, chunk -> all + chunk }
}
