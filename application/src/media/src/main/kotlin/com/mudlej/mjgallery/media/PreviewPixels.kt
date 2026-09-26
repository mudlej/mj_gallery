package com.mudlej.mjgallery.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

internal const val PREVIEW_PIXEL_MAX_BYTES = 16 * 1024 * 1024
internal fun previewPixelBudget(): Int = minOf(PREVIEW_PIXEL_MAX_BYTES.toLong(), Runtime.getRuntime().maxMemory() / 32L).toInt()

internal object PreviewPixels {
    private const val QUALITY = 85

    fun write(bitmap: Bitmap, output: OutputStream) {
        if (bitmap.config == Bitmap.Config.HARDWARE || bitmap.byteCount > PREVIEW_PIXEL_MAX_BYTES) {
            throw IOException("Preview pixel allocation unsupported")
        }
        if (!bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, QUALITY, output)) throw IOException("Preview encoding failed")
    }

    fun read(input: InputStream): Bitmap {
        val bytes = input.readBytes()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outMimeType != "image/webp" || bounds.outWidth <= 0 || bounds.outHeight <= 0 ||
            bounds.outWidth.toLong() * bounds.outHeight * 4 > previewPixelBudget()
        ) throw IOException("Invalid preview allocation")
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 })
            ?: throw IOException("Preview could not be decoded")
    }

    fun allocation(bitmap: Bitmap): Long = bitmap.allocationByteCount.toLong() +
        if (Build.VERSION.SDK_INT >= 34) (bitmap.gainmap?.gainmapContents?.allocationByteCount ?: 0) else 0
}
