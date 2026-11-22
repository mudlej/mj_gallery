package com.mudlej.mjgallery.media.edit

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import com.mudlej.mjgallery.media.privacy.HeifDepth
import com.mudlej.mjgallery.media.privacy.ImageContainer
import com.mudlej.mjgallery.media.privacy.StripRejected
import com.mudlej.mjgallery.media.privacy.readFully
import java.io.FileInputStream
import java.nio.channels.FileChannel
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

internal class Refusal(val error: EditError) : RuntimeException(error.failure.name, null, false, false) {
    constructor(failure: EditFailure) : this(EditError(failure))
}

internal enum class StillOutput(val mimeType: String, val extension: String, val format: Bitmap.CompressFormat?, val quality: Int) {
    JPEG("image/jpeg", "jpg", Bitmap.CompressFormat.JPEG, 95),
    PNG("image/png", "png", Bitmap.CompressFormat.PNG, 100),
    WEBP_LOSSLESS("image/webp", "webp", Bitmap.CompressFormat.WEBP_LOSSLESS, 75),
    WEBP_LOSSY("image/webp", "webp", Bitmap.CompressFormat.WEBP_LOSSY, 95),
    HEIC("image/heic", "heic", null, 80),
    HEIF("image/heif", "heif", null, 80),
    AVIF("image/avif", "avif", null, 90),
    ;

    val heifFamily: Boolean get() = format == null

    val containers: Set<ImageContainer> get() = when (this) {
        JPEG -> setOf(ImageContainer.JPEG)
        PNG -> setOf(ImageContainer.PNG)
        WEBP_LOSSLESS, WEBP_LOSSY -> setOf(ImageContainer.WEBP)
        HEIC, HEIF -> setOf(ImageContainer.HEIC, ImageContainer.HEIF)
        AVIF -> setOf(ImageContainer.AVIF)
    }
}

internal fun StillOutput.listedAs(mimeType: String?): StillOutput = when {
    this != StillOutput.HEIC && this != StillOutput.HEIF -> this
    mimeType.equals(StillOutput.HEIC.mimeType, ignoreCase = true) -> StillOutput.HEIC
    mimeType.equals(StillOutput.HEIF.mimeType, ignoreCase = true) -> StillOutput.HEIF
    else -> this
}

internal class StillFormat(val container: ImageContainer, val lossless: Boolean, val animated: Boolean, val deep: Boolean = false) {
    val output: StillOutput? get() = when (container) {
        ImageContainer.JPEG -> StillOutput.JPEG
        ImageContainer.HEIC -> StillOutput.HEIC
        ImageContainer.HEIF -> StillOutput.HEIF
        ImageContainer.AVIF -> StillOutput.AVIF
        ImageContainer.PNG -> StillOutput.PNG
        ImageContainer.WEBP -> if (lossless) StillOutput.WEBP_LOSSLESS else StillOutput.WEBP_LOSSY
        ImageContainer.GIF -> null
    }

    companion object {
        fun probe(resolver: ContentResolver, uri: Uri): StillFormat? {
            val descriptor = resolver.openFileDescriptor(uri, "r") ?: throw java.io.FileNotFoundException(uri.toString())
            return descriptor.use { FileInputStream(it.fileDescriptor).channel.use(::probe) }
        }

        fun probe(channel: FileChannel): StillFormat? {
            val container = ImageContainer.sniff(channel) ?: return null
            if (container != ImageContainer.WEBP) return StillFormat(container, container == ImageContainer.PNG, false, deep(channel, container))
            var at = 12L
            var animated = false
            while (at + 8 <= channel.size()) {
                val header = channel.readFully(at, 8)
                val id = String(header, 0, 4, Charsets.US_ASCII)
                val size = (header[4].toLong() and 0xff) or ((header[5].toLong() and 0xff) shl 8) or
                    ((header[6].toLong() and 0xff) shl 16) or ((header[7].toLong() and 0xff) shl 24)
                when (id) {
                    "VP8X" -> if (size >= 1 && at + 9 <= channel.size()) animated = (channel.readFully(at + 8, 1)[0].toInt() and 0x02) != 0
                    "ANIM", "ANMF" -> return StillFormat(container, false, true)
                    "VP8L" -> return StillFormat(container, true, animated)
                    "VP8 " -> return StillFormat(container, false, animated)
                }
                at += 8 + size + (size and 1)
            }
            return null
        }

        private fun deep(channel: FileChannel, container: ImageContainer): Boolean = try {
            when (container) {
                ImageContainer.PNG -> String(channel.readFully(12, 4), Charsets.US_ASCII) == "IHDR" &&
                    (channel.readFully(24, 1)[0].toInt() and 0xff) > 8
                ImageContainer.HEIC, ImageContainer.HEIF, ImageContainer.AVIF -> HeifDepth.deep(channel)
                else -> false
            }
        } catch (_: StripRejected) {
            false
        }
    }
}

internal class DecodedStill(val bitmap: Bitmap, val colorSpace: ColorSpace, val depthReduced: Boolean, val gainMap: Boolean,
    val uprightWidth: Int, val uprightHeight: Int, val hdrTransfer: Boolean = false)

internal object StillDecoder {
    private val srgb: ColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
    private val displayP3: ColorSpace = ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
    private val srgbFamily = listOf(ColorSpace.Named.SRGB, ColorSpace.Named.LINEAR_SRGB, ColorSpace.Named.EXTENDED_SRGB,
        ColorSpace.Named.LINEAR_EXTENDED_SRGB).map(ColorSpace::get)

    fun workingSpace(space: ColorSpace?): ColorSpace {
        if (space == null || space in srgbFamily) return srgb
        if (Build.VERSION.SDK_INT >= 34 &&
            (space == ColorSpace.get(ColorSpace.Named.BT2020_HLG) || space == ColorSpace.get(ColorSpace.Named.BT2020_PQ))) return displayP3
        val unitRange = (0..2).all { space.getMinValue(it) == 0f && space.getMaxValue(it) == 1f }
        return if (space is ColorSpace.Rgb && space.transferParameters != null && unitRange) space else displayP3
    }

    fun decode(resolver: ContentResolver, uri: Uri, maxWidth: Int = Int.MAX_VALUE, maxHeight: Int = Int.MAX_VALUE,
        keepGainmap: Boolean = false, preflight: (width: Int, height: Int) -> Unit = { _, _ -> }): DecodedStill {
        var width = 0
        var height = 0
        var hdrTransfer = false
        val decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            if (info.isAnimated) throw Refusal(EditFailure.UNSUPPORTED)
            width = info.size.width
            height = info.size.height
            preflight(width, height)
            val scale = min(1.0, min(maxWidth.toDouble() / width, maxHeight.toDouble() / height))
            val targetWidth = (width * scale).roundToInt().coerceIn(1, width)
            val targetHeight = (height * scale).roundToInt().coerceIn(1, height)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = true
            if (targetWidth != width || targetHeight != height) decoder.setTargetSize(targetWidth, targetHeight)
            else decoder.isUnpremultipliedRequired = true
            hdrTransfer = hdrTransfer(info.colorSpace)
            val working = workingSpace(info.colorSpace)
            if (working != info.colorSpace) decoder.setTargetColorSpace(working)
        }
        var gainMap = false
        if (Build.VERSION.SDK_INT >= 34 && decoded.hasGainmap()) {
            gainMap = true
            if (!keepGainmap) decoded.gainmap = null
        }
        val config = decoded.config
        val depthReduced = config == Bitmap.Config.RGBA_F16 || (Build.VERSION.SDK_INT >= 33 && config == Bitmap.Config.RGBA_1010102)
        val bitmap = if (config == Bitmap.Config.ARGB_8888) decoded else {
            val copy = decoded.copy(Bitmap.Config.ARGB_8888, true)
            decoded.recycle()
            copy ?: throw Refusal(EditFailure.UNSUPPORTED)
        }
        val space = bitmap.colorSpace ?: srgb
        if (workingSpace(space) != space) {
            bitmap.recycle()
            throw Refusal(EditFailure.UNSUPPORTED)
        }
        return DecodedStill(bitmap, space, depthReduced, gainMap, width, height, hdrTransfer)
    }

    private fun hdrTransfer(space: ColorSpace?): Boolean = Build.VERSION.SDK_INT >= 34 && space != null &&
        (space == ColorSpace.get(ColorSpace.Named.BT2020_HLG) || space == ColorSpace.get(ColorSpace.Named.BT2020_PQ))

    fun relabel(bitmap: Bitmap, space: ColorSpace) {
        if (bitmap.colorSpace != space) bitmap.setColorSpace(space)
    }

    fun srgb(): ColorSpace = srgb
}

internal suspend fun parallelRows(rows: Int, width: Int, block: (from: Int, to: Int) -> Unit) {
    val workers = if (rows.toLong() * width > 1_000_000L) min(min(4, rows), Runtime.getRuntime().availableProcessors()) else 1
    if (workers <= 1) {
        block(0, rows)
        return
    }
    coroutineScope {
        repeat(workers) { worker -> launch(Dispatchers.Default) { block(rows * worker / workers, rows * (worker + 1) / workers) } }
    }
}
