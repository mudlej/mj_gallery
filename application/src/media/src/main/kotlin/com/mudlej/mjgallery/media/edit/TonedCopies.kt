package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

suspend fun tonedCopies(frame: Bitmap, tones: List<ToneColor>): List<Bitmap> = withContext(Dispatchers.Default) {
    val width = frame.width
    val height = frame.height
    val source = IntArray(width * height)
    frame.getPixels(source, 0, width, 0, 0, width, height)
    tones.map { tone ->
        val pixels = source.copyOf()
        ToneColorTables.of(tone).apply(pixels, 0, pixels.size)
        Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }
}
