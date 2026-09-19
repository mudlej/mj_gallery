package com.mudlej.mjgallery.media

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.Gainmap
import android.os.Build
import androidx.annotation.RequiresApi
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream

internal const val PREVIEW_PIXEL_MAX_BYTES = 16 * 1024 * 1024
internal fun previewPixelBudget(): Int = minOf(PREVIEW_PIXEL_MAX_BYTES.toLong(), Runtime.getRuntime().maxMemory() / 32L).toInt()

internal object PreviewPixels {
    fun write(bitmap: Bitmap, output: OutputStream) {
        val deflater = Deflater(Deflater.BEST_SPEED)
        try {
            DataOutputStream(DeflaterOutputStream(output, deflater)).use { data ->
                data.writeInt(0x4d4a5001)
                writeBitmap(bitmap, data)
                val gainmap = if (Build.VERSION.SDK_INT >= 34) bitmap.gainmap else null
                data.writeBoolean(gainmap != null)
                if (Build.VERSION.SDK_INT >= 34 && gainmap != null) writeGainmap(gainmap, data)
            }
        } finally {
            deflater.end()
        }
    }

    fun read(input: InputStream): Bitmap = DataInputStream(InflaterInputStream(input)).use { data ->
        if (data.readInt() != 0x4d4a5001) throw IOException("Unknown preview pixel format")
        val budget = previewPixelBudget()
        val bitmap = readBitmap(data, budget)
        try {
            if (data.readBoolean()) {
                if (Build.VERSION.SDK_INT < 34) throw IOException("Gainmap unavailable")
                bitmap.setGainmap(readGainmap(data, budget - bitmap.byteCount))
            }
            if (data.read() != -1) throw IOException("Unexpected preview pixel payload")
            bitmap
        } catch (failure: Throwable) {
            bitmap.recycle()
            throw failure
        }
    }

    fun allocation(bitmap: Bitmap): Long = bitmap.allocationByteCount.toLong() +
        if (Build.VERSION.SDK_INT >= 34) (bitmap.gainmap?.gainmapContents?.allocationByteCount ?: 0) else 0

    private fun writeBitmap(bitmap: Bitmap, data: DataOutputStream) {
        if (bitmap.config == Bitmap.Config.HARDWARE || bitmap.byteCount > PREVIEW_PIXEL_MAX_BYTES) {
            throw IOException("Preview pixel allocation unsupported")
        }
        data.writeInt(bitmap.width)
        data.writeInt(bitmap.height)
        data.writeUTF(checkNotNull(bitmap.config).name)
        data.writeBoolean(bitmap.hasAlpha())
        data.writeBoolean(bitmap.isPremultiplied)
        data.writeInt(bitmap.density)
        writeColorSpace(bitmap.colorSpace, data)
        data.writeInt(bitmap.byteCount)
        val pixels = ByteBuffer.allocate(bitmap.byteCount)
        bitmap.copyPixelsToBuffer(pixels)
        data.write(pixels.array())
    }

    private fun writeColorSpace(space: ColorSpace?, data: DataOutputStream) {
        data.writeBoolean(space != null)
        if (space == null) return
        data.writeInt(space.id)
        if (space.id < 0) {
            val rgb = space as? ColorSpace.Rgb ?: throw IOException("Unsupported preview color space")
            val transfer = rgb.transferParameters ?: throw IOException("Unsupported preview transfer function")
            data.writeUTF(rgb.name)
            rgb.primaries.forEach(data::writeFloat)
            rgb.whitePoint.forEach(data::writeFloat)
            listOf(transfer.a, transfer.b, transfer.c, transfer.d, transfer.e, transfer.f, transfer.g).forEach(data::writeDouble)
        }
    }

    private fun readColorSpace(data: DataInputStream): ColorSpace? {
        if (!data.readBoolean()) return null
        val spaceId = data.readInt()
        if (spaceId >= 0) return ColorSpace.Named.entries.firstOrNull { ColorSpace.get(it).id == spaceId }?.let(ColorSpace::get)
            ?: throw IOException("Unknown preview color space")
        try {
            return ColorSpace.Rgb(data.readUTF(), FloatArray(6) { data.readFloat() }, FloatArray(2) { data.readFloat() },
                ColorSpace.Rgb.TransferParameters(data.readDouble(), data.readDouble(), data.readDouble(),
                    data.readDouble(), data.readDouble(), data.readDouble(), data.readDouble()))
        } catch (failure: IllegalArgumentException) {
            throw IOException("Invalid preview color space", failure)
        }
    }

    private fun readBitmap(data: DataInputStream, budget: Int): Bitmap {
        val width = data.readInt()
        val height = data.readInt()
        val config = when (data.readUTF()) {
            "ARGB_8888" -> Bitmap.Config.ARGB_8888
            "RGB_565" -> Bitmap.Config.RGB_565
            "ALPHA_8" -> Bitmap.Config.ALPHA_8
            "RGBA_F16" -> Bitmap.Config.RGBA_F16
            "RGBA_1010102" -> if (Build.VERSION.SDK_INT >= 33) Bitmap.Config.RGBA_1010102
                else throw IOException("Unsupported preview pixel config")
            else -> throw IOException("Invalid preview pixel config")
        }
        val alpha = data.readBoolean()
        val premultiplied = data.readBoolean()
        val density = data.readInt()
        val space = readColorSpace(data)
        if (space != null && space !is ColorSpace.Rgb) throw IOException("Invalid bitmap color space")
        val count = data.readInt()
        val bytesPerPixel = when (config) {
            Bitmap.Config.ALPHA_8 -> 1
            Bitmap.Config.RGB_565 -> 2
            Bitmap.Config.RGBA_F16 -> 8
            else -> 4
        }
        if (width <= 0 || height <= 0 || width > budget || height > budget || count <= 0 || count > budget ||
            width.toLong() * height * bytesPerPixel > count
        ) throw IOException("Invalid preview allocation")
        val pixels = ByteArray(count)
        data.readFully(pixels)
        val bitmap = try {
            if (space == null) Bitmap.createBitmap(width, height, config)
            else Bitmap.createBitmap(width, height, config, alpha, space)
        } catch (failure: IllegalArgumentException) {
            throw IOException("Invalid preview bitmap", failure)
        }
        try {
            if (bitmap.byteCount != count) throw IOException("Preview row stride changed")
            bitmap.setHasAlpha(alpha)
            bitmap.setPremultiplied(premultiplied)
            bitmap.density = density
            bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(pixels))
            return bitmap
        } catch (failure: Throwable) {
            bitmap.recycle()
            throw failure
        }
    }

    @RequiresApi(34)
    private fun writeGainmap(gainmap: Gainmap, data: DataOutputStream) {
        writeBitmap(gainmap.gainmapContents, data)
        listOf(gainmap.ratioMin, gainmap.ratioMax, gainmap.gamma, gainmap.epsilonSdr, gainmap.epsilonHdr)
            .forEach { values -> values.forEach(data::writeFloat) }
        data.writeFloat(gainmap.displayRatioForFullHdr)
        data.writeFloat(gainmap.minDisplayRatioForHdrTransition)
        if (Build.VERSION.SDK_INT >= 36) {
            data.writeInt(gainmap.gainmapDirection)
            writeColorSpace(gainmap.alternativeImagePrimaries, data)
        }
    }

    @RequiresApi(34)
    private fun readGainmap(data: DataInputStream, budget: Int): Gainmap {
        val contents = readBitmap(data, budget)
        try {
            return Gainmap(contents).apply {
                setRatioMin(data.readFloat(), data.readFloat(), data.readFloat())
                setRatioMax(data.readFloat(), data.readFloat(), data.readFloat())
                setGamma(data.readFloat(), data.readFloat(), data.readFloat())
                setEpsilonSdr(data.readFloat(), data.readFloat(), data.readFloat())
                setEpsilonHdr(data.readFloat(), data.readFloat(), data.readFloat())
                setDisplayRatioForFullHdr(data.readFloat())
                setMinDisplayRatioForHdrTransition(data.readFloat())
                if (Build.VERSION.SDK_INT >= 36) {
                    setGainmapDirection(data.readInt())
                    setAlternativeImagePrimaries(readColorSpace(data))
                }
            }
        } catch (failure: IllegalArgumentException) {
            contents.recycle()
            throw IOException("Invalid preview gainmap", failure)
        } catch (failure: Throwable) {
            contents.recycle()
            throw failure
        }
    }
}
