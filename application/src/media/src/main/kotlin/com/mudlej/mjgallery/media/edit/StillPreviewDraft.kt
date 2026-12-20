package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.os.Build

internal fun stillPreviewDraft(source: StillSource, original: Bitmap, pixels: IntArray, width: Int, height: Int,
    colorSpace: ColorSpace, painter: MarkTextPainter? = null): StillPreviewSession? {
    if (width < DRAFT_MIN_SIDE * 2 || height < DRAFT_MIN_SIDE * 2) return null
    val w = width / 2
    val h = height / 2
    val half = IntArray(w * h)
    for (y in 0 until h) {
        var at = 2 * y * width
        var out = y * w
        for (x in 0 until w) {
            val a = pixels[at]
            val b = pixels[at + 1]
            val c = pixels[at + width]
            val d = pixels[at + width + 1]
            var value = 0
            for (shift in CHANNEL_SHIFTS) {
                val sum = ((a ushr shift) and 0xff) + ((b ushr shift) and 0xff) + ((c ushr shift) and 0xff) + ((d ushr shift) and 0xff)
                value = value or (((sum + 2) shr 2) shl shift)
            }
            half[out++] = value
            at += 2
        }
    }
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888, original.hasAlpha(), StillDecoder.srgb())
    bitmap.setPixels(half, 0, w, 0, 0, w, h)
    StillDecoder.relabel(bitmap, colorSpace)
    if (Build.VERSION.SDK_INT >= 34 && original.hasGainmap()) bitmap.gainmap = original.gainmap
    return StillPreviewSession(source, bitmap, half, w, h, colorSpace, painter = painter)
}

private val CHANNEL_SHIFTS = intArrayOf(24, 16, 8, 0)

private const val DRAFT_MIN_SIDE = 256
