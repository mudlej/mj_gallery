package com.mudlej.mjgallery.media.edit

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.Gainmap
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import com.mudlej.mjgallery.media.privacy.ImageContainer
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal class AreaPixels(val area: EditCrop, val width: Int, val height: Int, val pixels: IntArray)

internal fun interface StillAreaRead : AutoCloseable {
    fun read(area: EditCrop, sample: Int): AreaPixels

    override fun close() = Unit
}

internal class StillAreaReader(
    private val resolver: ContentResolver,
    private val uri: Uri,
    private val container: ImageContainer,
    private val header: StillHeader,
) : StillAreaRead {
    private var regions: RegionTiles? = null
    private var tried = false

    override fun read(area: EditCrop, sample: Int): AreaPixels {
        val tiles = regions ?: if (tried) null else {
            tried = true
            RegionTiles.policy(container)?.let { RegionTiles.open(resolver, uri, container, header, it) }.also { regions = it }
        }
        if (tiles != null) return tiles.sampled(area, sample)
        return decoded(area, sample)
    }

    private fun decoded(area: EditCrop, sample: Int): AreaPixels {
        val width = max(1, (header.width.toDouble() / sample).roundToInt())
        val height = max(1, (header.height.toDouble() / sample).roundToInt())
        val sx = width.toDouble() / header.width
        val sy = height.toDouble() / header.height
        val left = min(width - 1, (area.left * sx).toInt())
        val top = min(height - 1, (area.top * sy).toInt())
        val crop = Rect(left, top, max(left + 1, min(width, ceil(area.right * sx).toInt())),
            max(top + 1, min(height, ceil(area.bottom * sy).toInt())))
        val decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            if (info.size.width != header.width || info.size.height != header.height) throw Refusal(EditFailure.SOURCE_CHANGED)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isUnpremultipliedRequired = true
            decoder.setTargetSize(width, height)
            decoder.crop = crop
            decoder.setTargetColorSpace(header.colorSpace)
        }
        val bitmap = if (decoded.config == Bitmap.Config.ARGB_8888) decoded else {
            decoded.copy(Bitmap.Config.ARGB_8888, false).also { decoded.recycle() } ?: throw Refusal(EditFailure.UNREADABLE)
        }
        try {
            StillDecoder.relabel(bitmap, StillDecoder.srgb())
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            val covered = EditCrop((crop.left / sx).roundToInt(), (crop.top / sy).roundToInt(),
                min(header.width, (crop.right / sx).roundToInt()), min(header.height, (crop.bottom / sy).roundToInt()))
            return AreaPixels(covered, bitmap.width, bitmap.height, pixels)
        } finally {
            bitmap.recycle()
        }
    }

    override fun close() {
        regions?.close()
        regions = null
        tried = false
    }
}

@RequiresApi(34)
internal fun areaGainmap(map: Gainmap, area: EditCrop, picture: PixelSize): Gainmap {
    val contents = map.gainmapContents
    val sx = contents.width.toDouble() / picture.width
    val sy = contents.height.toDouble() / picture.height
    val left = min(contents.width - 1, (area.left * sx).toInt())
    val top = min(contents.height - 1, (area.top * sy).toInt())
    val right = max(left + 1, min(contents.width, ceil(area.right * sx).toInt()))
    val bottom = max(top + 1, min(contents.height, ceil(area.bottom * sy).toInt()))
    return withContents(map, Bitmap.createBitmap(contents, left, top, right - left, bottom - top))
}

@RequiresApi(34)
internal fun withContents(map: Gainmap, contents: Bitmap): Gainmap {
    return Gainmap(contents).apply {
        val ratioMin = map.ratioMin
        val ratioMax = map.ratioMax
        val gamma = map.gamma
        val epsilonSdr = map.epsilonSdr
        val epsilonHdr = map.epsilonHdr
        setRatioMin(ratioMin[0], ratioMin[1], ratioMin[2])
        setRatioMax(ratioMax[0], ratioMax[1], ratioMax[2])
        setGamma(gamma[0], gamma[1], gamma[2])
        setEpsilonSdr(epsilonSdr[0], epsilonSdr[1], epsilonSdr[2])
        setEpsilonHdr(epsilonHdr[0], epsilonHdr[1], epsilonHdr[2])
        displayRatioForFullHdr = map.displayRatioForFullHdr
        minDisplayRatioForHdrTransition = map.minDisplayRatioForHdrTransition
        if (Build.VERSION.SDK_INT >= 36) {
            gainmapDirection = map.gainmapDirection
            alternativeImagePrimaries = map.alternativeImagePrimaries
        }
    }
}
