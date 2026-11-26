package com.mudlej.mjgallery.media.edit

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.Gainmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import com.mudlej.mjgallery.media.privacy.ImageContainer
import com.mudlej.mjgallery.media.privacy.UltraHdrJpeg
import com.mudlej.mjgallery.media.privacy.readFully
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max
import androidx.exifinterface.media.ExifInterface as X

@RequiresApi(34)
internal class GainMapSource(val image: UltraHdrJpeg.MapImage, val layout: EditOrientation, val metadata: Gainmap,
    internal val reduced: PixelSize) {
    val upright: PixelSize get() = EditGeometry.displaySize(image.width, image.height, layout)
}

internal class CarriedGainMap(val plane: GainPlane, val metadata: List<Any?>)

internal object UltraHdrMaps {
    private const val METADATA_PIXELS = 1L shl 16
    private const val METADATA_TOLERANCE = 1e-4
    private const val PIXEL_LARGEST = 16.0
    private const val PIXEL_MEAN = 2.5

    val encoderWritesMap: Boolean by lazy { Build.VERSION.SDK_INT >= 34 && probeEncoder() }

    fun locate(resolver: ContentResolver, uri: Uri): UltraHdrJpeg.MapImage? =
        resolver.openFileDescriptor(uri, "r")?.use { FileInputStream(it.fileDescriptor).channel.use(UltraHdrJpeg::locate) }

    fun carries(container: ImageContainer, output: StillOutput): Boolean =
        Build.VERSION.SDK_INT >= 34 && container == ImageContainer.JPEG && output == StillOutput.JPEG && encoderWritesMap

    fun readMemory(map: UltraHdrJpeg.MapImage): Long =
        (map.end - map.start) + map.width.toLong() * map.height * (bytes(map.channels) + 8)

    fun carryMemory(outputMapPixels: Long, channels: Int): Long = outputMapPixels * (8 + bytes(channels)) + outputMapPixels * 13 / 4

    private fun bytes(channels: Int): Int = if (channels == 1) 1 else 4

    @RequiresApi(34)
    fun prepare(resolver: ContentResolver, uri: Uri, pictureWidth: Int, pictureHeight: Int): GainMapSource? {
        val (image, tag) = resolver.openFileDescriptor(uri, "r")?.use { descriptor ->
            val stream = FileInputStream(descriptor.fileDescriptor)
            val image = UltraHdrJpeg.locate(stream.channel) ?: return null
            stream.channel.position(0)
            image to X(stream).getAttributeInt(X.TAG_ORIENTATION, X.ORIENTATION_UNDEFINED)
        } ?: return null
        val layout = exifOrientation(tag) ?: return null
        val (metadata, reduced) = metadata(ImageDecoder.createSource(resolver, uri), pictureWidth, pictureHeight) ?: return null
        val source = GainMapSource(image, layout, metadata, reduced)
        val platform = metadata.gainmapContents
        if (abs(platform.width - source.upright.width.toDouble() * reduced.width / pictureWidth) > 1.5 ||
            abs(platform.height - source.upright.height.toDouble() * reduced.height / pictureHeight) > 1.5) return null
        return source
    }

    @RequiresApi(34)
    fun read(resolver: ContentResolver, uri: Uri, source: GainMapSource): GainPlane? {
        val image = source.image
        val bytes = resolver.openFileDescriptor(uri, "r")?.use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).channel.readFully(image.start, (image.end - image.start).toInt())
        } ?: return null
        val config = if (image.channels == 1) Bitmap.Config.ALPHA_8 else Bitmap.Config.ARGB_8888
        val declared = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            .also { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it) }.outColorSpace
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inPreferredConfig = config
            inPremultiplied = false
            if (image.channels == 3 && declared is ColorSpace.Rgb) inPreferredColorSpace = declared
        }) ?: return null
        val stored = try {
            if (bitmap.width != image.width || bitmap.height != image.height || bitmap.config != config) return null
            plane(bitmap, image.channels)
        } finally {
            bitmap.recycle()
        }
        if (source.layout.isIdentity) return stored
        val size = source.upright
        return GainPlane(size.width, size.height, stored.channels, EditGeometry.orient(stored.pixels, stored.width, stored.height, source.layout))
    }

    @RequiresApi(34)
    private fun metadata(source: ImageDecoder.Source, width: Int, height: Int): Pair<Gainmap, PixelSize>? {
        val sample = StillHeaders.sample(width, height, METADATA_PIXELS)
        val reduced = ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSampleSize(sample)
        }
        return try {
            reduced.gainmap?.let { it to PixelSize(reduced.width, reduced.height) }
        } finally {
            reduced.recycle()
        }
    }

    @RequiresApi(34)
    fun attach(picture: Bitmap, plane: GainPlane, metadata: Gainmap) {
        metadata.gainmapContents = bitmap(plane)
        picture.gainmap = metadata
    }

    @RequiresApi(34)
    fun describe(gainmap: Gainmap): List<Any?> = buildList {
        add(gainmap.ratioMin.toList()); add(gainmap.ratioMax.toList()); add(gainmap.gamma.toList())
        add(gainmap.epsilonSdr.toList()); add(gainmap.epsilonHdr.toList())
        add(gainmap.displayRatioForFullHdr); add(gainmap.minDisplayRatioForHdrTransition)
        if (Build.VERSION.SDK_INT >= 36) {
            add(gainmap.gainmapDirection)
            add(gainmap.alternativeImagePrimaries?.name)
        }
    }

    fun sameMetadata(expected: List<Any?>, actual: List<Any?>): Boolean = expected.size == actual.size &&
        expected.zip(actual).all { (a, b) -> same(a, b) }

    private fun same(a: Any?, b: Any?): Boolean = when {
        a is Float && b is Float -> abs(a - b) <= METADATA_TOLERANCE * max(1f, max(abs(a), abs(b)))
        a is List<*> && b is List<*> -> a.size == b.size && a.zip(b).all { (x, y) -> same(x, y) }
        else -> a == b
    }

    fun difference(expected: GainPlane, actual: GainPlane): Pair<Double, Double> {
        require(expected.width == actual.width && expected.height == actual.height && expected.channels == actual.channels)
        val shifts = if (expected.channels == 1) intArrayOf(0) else intArrayOf(16, 8, 0)
        var largest = 0.0
        var sum = 0L
        val count = expected.width * expected.height
        for (i in 0 until count) {
            val a = expected.pixels[i]
            val b = actual.pixels[i]
            for (shift in shifts) sum += abs(((a shr shift) and 0xff) - ((b shr shift) and 0xff))
            largest = max(largest, abs(full(a, expected.channels) - full(b, expected.channels)))
        }
        return largest to sum.toDouble() / (count.toLong() * shifts.size)
    }

    private fun full(pixel: Int, channels: Int): Double = if (channels == 1) (pixel and 0xff).toDouble() else
        0.299 * ((pixel shr 16) and 0xff) + 0.587 * ((pixel shr 8) and 0xff) + 0.114 * (pixel and 0xff)

    fun matches(expected: GainPlane, actual: GainPlane): Boolean {
        if (expected.width != actual.width || expected.height != actual.height || expected.channels != actual.channels) return false
        val (largest, mean) = difference(expected, actual)
        return largest <= PIXEL_LARGEST && mean <= PIXEL_MEAN
    }

    fun plane(bitmap: Bitmap, channels: Int): GainPlane {
        val width = bitmap.width
        val height = bitmap.height
        if (channels == 1) {
            val row = bitmap.rowBytes
            val buffer = ByteBuffer.allocate(row * height)
            bitmap.copyPixelsToBuffer(buffer)
            val bytes = buffer.array()
            return GainPlane(width, height, 1, IntArray(width * height) { bytes[(it / width) * row + it % width].toInt() and 0xff })
        }
        val pixels = IntArray(width * height)
        val space = bitmap.colorSpace
        StillDecoder.relabel(bitmap, StillDecoder.srgb())
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        if (space != null) StillDecoder.relabel(bitmap, space)
        for (i in pixels.indices) pixels[i] = pixels[i] or (0xff shl 24)
        return GainPlane(width, height, 3, pixels)
    }

    fun bitmap(plane: GainPlane): Bitmap {
        if (plane.channels == 3) {
            return Bitmap.createBitmap(plane.width, plane.height, Bitmap.Config.ARGB_8888).also {
                it.setPixels(plane.pixels, 0, plane.width, 0, 0, plane.width, plane.height)
            }
        }
        val bitmap = Bitmap.createBitmap(plane.width, plane.height, Bitmap.Config.ALPHA_8)
        val row = bitmap.rowBytes
        val bytes = ByteArray(row * plane.height)
        for (y in 0 until plane.height) for (x in 0 until plane.width) bytes[y * row + x] = plane.pixels[y * plane.width + x].toByte()
        bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(bytes))
        return bitmap
    }

    @RequiresApi(34)
    private fun probeEncoder(): Boolean = try {
        val picture = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val map = Bitmap.createBitmap(4, 4, Bitmap.Config.ALPHA_8)
        picture.gainmap = Gainmap(map).apply { setRatioMax(4f, 4f, 4f) }
        val out = ByteArrayOutputStream()
        val written = picture.compress(Bitmap.CompressFormat.JPEG, 95, out)
        picture.recycle()
        map.recycle()
        val decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(out.toByteArray()))) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        (written && decoded.hasGainmap()).also { decoded.recycle() }
    } catch (_: Exception) {
        false
    }
}
