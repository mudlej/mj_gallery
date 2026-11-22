package com.mudlej.mjgallery.media.edit

import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.util.Half
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal class RawPixels(val config: Bitmap.Config?, val width: Int, val height: Int, val space: ColorSpace?, val premultiplied: Boolean,
    val channels: Array<IntArray>, val bytes: ByteArray) {
    fun levels(channel: Int, from: Int = 0, to: Int = width * height): Int {
        val seen = HashSet<Int>()
        for (i in from until to) seen += channels[channel][i]
        return seen.size
    }

    fun describe(): String = "config=$config space=${space?.name} premul=$premultiplied"

    companion object {
        fun of(bitmap: Bitmap): RawPixels {
            val buffer = ByteBuffer.allocate(bitmap.rowBytes * bitmap.height).order(ByteOrder.nativeOrder())
            bitmap.copyPixelsToBuffer(buffer)
            val bytes = buffer.array()
            val count = bitmap.width * bitmap.height
            val channels = Array(4) { IntArray(count) }
            val bpp = bitmap.rowBytes / bitmap.width
            for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
                val i = y * bitmap.width + x
                val at = y * bitmap.rowBytes + x * bpp
                when {
                    bitmap.config == Bitmap.Config.RGBA_F16 -> for (c in 0 until 4) channels[c][i] = buffer.getShort(at + 2 * c).toInt() and 0xffff
                    Build.VERSION.SDK_INT >= 33 && bitmap.config == Bitmap.Config.RGBA_1010102 -> {
                        val v = buffer.getInt(at)
                        channels[0][i] = v and 0x3ff
                        channels[1][i] = (v shr 10) and 0x3ff
                        channels[2][i] = (v shr 20) and 0x3ff
                        channels[3][i] = (v ushr 30) and 0x3
                    }
                    bitmap.config == Bitmap.Config.ARGB_8888 -> for (c in 0 until 4) channels[c][i] = bytes[at + c].toInt() and 0xff
                    else -> error("config ${bitmap.config}")
                }
            }
            return RawPixels(bitmap.config, bitmap.width, bitmap.height, bitmap.colorSpace, bitmap.isPremultiplied, channels, bytes)
        }

        fun half(bits: Int): Double = Half.toFloat(bits.toShort()).toDouble()
    }
}

internal class DeepProbe(private val instrumentation: Instrumentation, private val tag: String) {
    fun log(line: String) {
        Log.i(tag, line)
        instrumentation.sendStatus(0, Bundle().apply { putString("stream", "$tag $line\n") })
    }

    fun decoders(file: File, region: Boolean): List<Pair<String, () -> Bitmap>> {
        val out = ArrayList<Pair<String, () -> Bitmap>>()
        out += "ImageDecoder" to { imageDecoder(file) }
        out += "ImageDecoder+working" to { imageDecoder(file, working = true) }
        out += "BitmapFactory" to { factory(file, null) }
        out += "BitmapFactory F16" to { factory(file, Bitmap.Config.RGBA_F16) }
        if (Build.VERSION.SDK_INT >= 33) out += "BitmapFactory 1010102" to { factory(file, Bitmap.Config.RGBA_1010102) }
        if (region) {
            out += "RegionDecoder" to { region(file, null) }
            out += "RegionDecoder F16" to { region(file, Bitmap.Config.RGBA_F16) }
            if (Build.VERSION.SDK_INT >= 33) out += "RegionDecoder 1010102" to { region(file, Bitmap.Config.RGBA_1010102) }
        }
        return out
    }

    fun imageDecoder(file: File, working: Boolean = false, sample: Int = 1): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isUnpremultipliedRequired = true
            if (sample > 1) decoder.setTargetSampleSize(sample)
            if (working) {
                val space = StillDecoder.workingSpace(info.colorSpace)
                if (space != info.colorSpace) decoder.setTargetColorSpace(space)
            }
        }

    fun factory(file: File, config: Bitmap.Config?): Bitmap = checkNotNull(BitmapFactory.decodeFile(file.path, options(config)))

    @Suppress("DEPRECATION")
    fun region(file: File, config: Bitmap.Config?, rect: Rect? = null, sample: Int = 1): Bitmap {
        val decoder = checkNotNull(BitmapRegionDecoder.newInstance(file.path, false))
        try {
            val area = rect ?: Rect(0, 0, decoder.width, decoder.height)
            return checkNotNull(decoder.decodeRegion(area, options(config).apply { inSampleSize = sample }))
        } finally {
            decoder.recycle()
        }
    }

    private fun options(config: Bitmap.Config?) = BitmapFactory.Options().apply {
        inPremultiplied = false
        if (config != null) inPreferredConfig = config
    }

    fun measure(name: String, decode: () -> Bitmap): RawPixels? = try {
        val bitmap = decode()
        RawPixels.of(bitmap).also { bitmap.recycle() }
    } catch (failure: Throwable) {
        log("  $name: failed ${failure.javaClass.simpleName}: ${failure.message}")
        null
    }
}
