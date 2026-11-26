package com.mudlej.mjgallery.media.edit

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import com.mudlej.mjgallery.media.privacy.ImageContainer
import java.io.FileInputStream
import kotlin.math.max
import kotlin.math.min
import androidx.exifinterface.media.ExifInterface as X

internal interface StillTiles : AutoCloseable {
    val width: Int
    val height: Int
    val layout: EditOrientation
    val colorSpace: ColorSpace
    val whole: Boolean

    fun region(rect: EditCrop): StillRegion
}

internal interface StillRegion : SweepRegion {
    val rect: EditCrop
    val alpha: Boolean
    val premultiplied: Boolean
}

internal class StillHeader(val width: Int, val height: Int, val mimeType: String, val colorSpace: ColorSpace)

internal object StillHeaders {
    private class Read(val header: StillHeader) : RuntimeException(null, null, false, false)

    fun read(source: ImageDecoder.Source): StillHeader = try {
        ImageDecoder.decodeBitmap(source) { _, info, _ ->
            if (info.isAnimated) throw Refusal(EditFailure.UNSUPPORTED)
            throw Read(StillHeader(info.size.width, info.size.height, info.mimeType, StillDecoder.workingSpace(info.colorSpace)))
        }
        throw Refusal(EditFailure.UNREADABLE)
    } catch (read: Read) {
        read.header
    }

    fun sampled(source: ImageDecoder.Source, header: StillHeader, sample: Int): Bitmap =
        ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isUnpremultipliedRequired = true
            decoder.setTargetSampleSize(sample)
            decoder.setTargetColorSpace(header.colorSpace)
        }

    fun sample(width: Int, height: Int, pixels: Long): Int {
        var sample = 1
        while (sample < 256 && (width.toLong() / sample) * (height.toLong() / sample) > pixels) sample *= 2
        return sample
    }
}

internal class WholeTiles(private val decoded: DecodedStill) : StillTiles {
    val bitmap: Bitmap get() = decoded.bitmap
    override val width = decoded.bitmap.width
    override val height = decoded.bitmap.height
    override val layout = EditOrientation()
    override val colorSpace = decoded.colorSpace
    override val whole = true

    init {
        StillDecoder.relabel(decoded.bitmap, StillDecoder.srgb())
    }

    override fun region(rect: EditCrop): StillRegion = object : StillRegion {
        override val rect = rect
        override val alpha = bitmap.hasAlpha()
        override val premultiplied = bitmap.isPremultiplied
        override fun read(part: EditCrop, into: IntArray) = bitmap.getPixels(into, 0, part.width, part.left, part.top, part.width, part.height)
        override fun close() = Unit
    }

    override fun close() = bitmap.recycle()
}

internal data class RegionPolicy(val margin: Int, val align: Int = 1)

internal class RegionTiles private constructor(
    private val descriptor: ParcelFileDescriptor,
    private val decoder: BitmapRegionDecoder,
    private val header: StillHeader,
    override val layout: EditOrientation,
    val policy: RegionPolicy,
) : StillTiles {
    override val width = header.width
    override val height = header.height
    override val colorSpace = header.colorSpace
    override val whole = false
    val storedWidth: Int = decoder.width
    val storedHeight: Int = decoder.height
    private var scratch = IntArray(0)

    override fun region(rect: EditCrop): StillRegion {
        require(rect.left >= 0 && rect.top >= 0 && rect.right <= width && rect.bottom <= height && rect.width > 0 && rect.height > 0)
        val stored = EditGeometry.toSource(rect, storedWidth, storedHeight, layout)
        val margin = policy.margin
        val area = EditCrop(aligned(stored.left - margin), aligned(stored.top - margin), min(storedWidth, stored.right + margin),
            min(storedHeight, stored.bottom + margin))
        val bitmap = decode(area, 1)
        if (bitmap.width != area.width || bitmap.height != area.height) {
            bitmap.recycle()
            throw Refusal(EditFailure.UNREADABLE)
        }
        return Region(rect, area, bitmap)
    }

    fun sampled(rect: EditCrop, sample: Int): AreaPixels {
        require(rect.left >= 0 && rect.top >= 0 && rect.right <= width && rect.bottom <= height && rect.width > 0 && rect.height > 0)
        val bitmap = decode(EditGeometry.toSource(rect, storedWidth, storedHeight, layout), sample)
        try {
            val raw = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(raw, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            val size = EditGeometry.displaySize(bitmap.width, bitmap.height, layout)
            return AreaPixels(rect, size.width, size.height, if (layout.isIdentity) raw else EditGeometry.orient(raw, bitmap.width, bitmap.height, layout))
        } finally {
            bitmap.recycle()
        }
    }

    private fun aligned(start: Int): Int = max(0, start) / policy.align * policy.align

    private fun decode(area: EditCrop, sample: Int): Bitmap {
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inPremultiplied = false
            inPreferredColorSpace = colorSpace
            inSampleSize = sample
        }
        val bitmap = decoder.decodeRegion(Rect(area.left, area.top, area.right, area.bottom), options) ?: throw Refusal(EditFailure.UNREADABLE)
        if (Build.VERSION.SDK_INT >= 34 && bitmap.hasGainmap()) bitmap.gainmap = null
        if (bitmap.config != Bitmap.Config.ARGB_8888 || (bitmap.colorSpace ?: StillDecoder.srgb()) != colorSpace) {
            bitmap.recycle()
            throw Refusal(EditFailure.UNREADABLE)
        }
        StillDecoder.relabel(bitmap, StillDecoder.srgb())
        return bitmap
    }

    private inner class Region(override val rect: EditCrop, private val area: EditCrop, private val bitmap: Bitmap) : StillRegion {
        override val alpha = bitmap.hasAlpha()
        override val premultiplied = false

        override fun read(part: EditCrop, into: IntArray) {
            val stored = EditGeometry.toSource(part, storedWidth, storedHeight, layout)
            require(stored.left >= area.left && stored.top >= area.top && stored.right <= area.right && stored.bottom <= area.bottom)
            val x = stored.left - area.left
            val y = stored.top - area.top
            if (layout.isIdentity) return bitmap.getPixels(into, 0, part.width, x, y, part.width, part.height)
            val count = stored.width * stored.height
            if (scratch.size < count) scratch = IntArray(count)
            bitmap.getPixels(scratch, 0, stored.width, x, y, stored.width, stored.height)
            EditGeometry.orientInto(scratch, stored.width, stored.height, layout, into)
        }

        override fun close() = bitmap.recycle()
    }

    fun matchesWholeDecode(source: ImageDecoder.Source): Boolean {
        val sample = StillHeaders.sample(storedWidth, storedHeight, CHECK_PIXELS)
        val whole = StillHeaders.sampled(source, header, sample)
        val stored = try {
            decode(EditCrop(0, 0, storedWidth, storedHeight), sample)
        } catch (failure: Throwable) {
            whole.recycle()
            throw failure
        }
        try {
            StillDecoder.relabel(whole, StillDecoder.srgb())
            val upright = EditGeometry.displaySize(stored.width, stored.height, layout)
            if (whole.width != upright.width || whole.height != upright.height || whole.config != Bitmap.Config.ARGB_8888) return false
            if (whole.hasAlpha() != stored.hasAlpha()) return false
            val raw = IntArray(stored.width * stored.height)
            stored.getPixels(raw, 0, stored.width, 0, 0, stored.width, stored.height)
            val turned = EditGeometry.orient(raw, stored.width, stored.height, layout)
            val expected = IntArray(raw.size)
            whole.getPixels(expected, 0, whole.width, 0, 0, whole.width, whole.height)
            return turned.contentEquals(expected)
        } finally {
            whole.recycle()
            stored.recycle()
        }
    }

    override fun close() {
        decoder.recycle()
        descriptor.close()
    }

    companion object {
        private const val CHECK_PIXELS = 1L shl 20

        fun policy(container: ImageContainer): RegionPolicy? = when (container) {
            ImageContainer.JPEG -> RegionPolicy(16)
            ImageContainer.PNG -> RegionPolicy(0)
            ImageContainer.WEBP -> RegionPolicy(8, 2)
            ImageContainer.HEIC, ImageContainer.HEIF -> RegionPolicy(0, 2)
            ImageContainer.AVIF, ImageContainer.GIF -> null
        }

        fun alignment(container: ImageContainer): Int = policy(container)?.align ?: 1

        fun open(resolver: ContentResolver, uri: Uri, container: ImageContainer, header: StillHeader, policy: RegionPolicy): RegionTiles? {
            var descriptor: ParcelFileDescriptor? = null
            try {
                val opened = resolver.openFileDescriptor(uri, "r") ?: return null
                descriptor = opened
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFileDescriptor(opened.fileDescriptor, null, bounds)
                if (bounds.outConfig != Bitmap.Config.ARGB_8888) return close(opened)
                val layout = layout(opened, container) ?: return close(opened)
                val upright = EditGeometry.displaySize(bounds.outWidth, bounds.outHeight, layout)
                if (upright.width != header.width || upright.height != header.height) return close(opened)
                FileInputStream(opened.fileDescriptor).channel.position(0)
                val decoder = newDecoder(opened) ?: return close(opened)
                if (decoder.width != bounds.outWidth || decoder.height != bounds.outHeight) {
                    decoder.recycle()
                    return close(opened)
                }
                return RegionTiles(opened, decoder, header, layout, policy)
            } catch (failure: Throwable) {
                descriptor?.close()
                if (failure is Refusal) throw failure
                return null
            }
        }

        private fun close(descriptor: ParcelFileDescriptor): RegionTiles? {
            descriptor.close()
            return null
        }

        @Suppress("DEPRECATION")
        private fun newDecoder(descriptor: ParcelFileDescriptor): BitmapRegionDecoder? = try {
            if (Build.VERSION.SDK_INT >= 31) BitmapRegionDecoder.newInstance(descriptor)
            else BitmapRegionDecoder.newInstance(descriptor.fileDescriptor, false)
        } catch (_: java.io.IOException) {
            null
        }

        private fun layout(descriptor: ParcelFileDescriptor, container: ImageContainer): EditOrientation? {
            val tag = FileInputStream(descriptor.fileDescriptor).let { stream ->
                stream.channel.position(0)
                X(stream).getAttributeInt(X.TAG_ORIENTATION, X.ORIENTATION_UNDEFINED)
            }
            val oriented = exifOrientation(tag)
            return when (container) {
                ImageContainer.JPEG, ImageContainer.WEBP -> oriented
                else -> oriented?.takeIf { it.isIdentity }
            }
        }
    }
}
