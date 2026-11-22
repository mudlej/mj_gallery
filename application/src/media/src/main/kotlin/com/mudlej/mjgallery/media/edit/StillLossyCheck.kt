package com.mudlej.mjgallery.media.edit

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import com.mudlej.mjgallery.media.privacy.ImageContainer
import java.io.File
import java.io.FileInputStream
import kotlin.math.max
import kotlin.math.min

internal object StillLossyCheck {
    val BOUND = LossyBound(region = 8.0, blockLuma = 12.0, blockChroma = 60.0)
    private const val BAND_PIXELS = 4L shl 20

    fun verify(resolver: ContentResolver, file: File, expected: Bitmap, space: ColorSpace, bound: LossyBound = BOUND): LossyError {
        fun fail(): Nothing = throw Refusal(EditFailure.VERIFY_FAILED)
        val width = expected.width
        val height = expected.height
        val header = StillHeaders.read(ImageDecoder.createSource(file))
        if (header.width != width || header.height != height || header.colorSpace != space) fail()
        val container = FileInputStream(file).channel.use(ImageContainer::sniff) ?: fail()
        val uri = Uri.fromFile(file)
        val policy = RegionTiles.policy(container)
        val tiles: StillTiles = if (policy != null) RegionTiles.open(resolver, uri, container, header, policy) ?: fail()
        else WholeTiles(StillDecoder.decode(resolver, uri))
        val error = LossyError(width)
        tiles.use { source ->
            if (source.width != width || source.height != height || source.colorSpace != space) fail()
            val rows = bandRows(width, height)
            val want = IntArray(rows * width)
            val got = IntArray(rows * width)
            StillDecoder.relabel(expected, StillDecoder.srgb())
            try {
                for (top in 0 until height step rows) {
                    val band = EditCrop(0, top, width, min(height, top + rows))
                    source.region(band).use { it.read(band, got) }
                    expected.getPixels(want, 0, width, 0, top, width, band.height)
                    error.add(want, got, band.height)
                }
            } finally {
                StillDecoder.relabel(expected, space)
            }
        }
        if (!error.within(bound)) fail()
        return error
    }

    fun bandRows(width: Int, height: Int): Int {
        val regions = max(1L, BAND_PIXELS / (width.toLong() * LossyError.REGION)).toInt()
        return min(height, regions * LossyError.REGION)
    }

    fun memory(output: StillOutput, pixels: Long): Long {
        val band = min(pixels, BAND_PIXELS)
        return 2 * 4 * band + if (output == StillOutput.AVIF) 8 * pixels else 4 * band + 2 * pixels
    }
}
