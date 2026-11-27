package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TonedCopiesTest {
    @Test fun eachToneGetsItsOwnCopyDrawnByTheToneTablesAndTheFrameIsLeftAsItWas() = runBlocking {
        val width = 7
        val height = 5
        val source = IntArray(width * height) { Color.argb(255, it * 7, 200 - it * 5, 40 + it * 3) }
        val frame = Bitmap.createBitmap(source, width, height, Bitmap.Config.ARGB_8888)
        val tones = listOf(ToneColor.IDENTITY, ToneColor(exposure = 60, warmth = -40), ToneColor(saturation = -100))

        val copies = tonedCopies(frame, tones)

        assertEquals(tones.size, copies.size)
        copies.zip(tones).forEach { (copy, tone) ->
            assertFalse(copy === frame)
            assertEquals(width, copy.width)
            assertEquals(height, copy.height)
            val expected = source.copyOf().also { ToneColorTables.of(tone).apply(it, 0, it.size) }
            assertArrayEquals(expected, pixels(copy))
        }
        assertArrayEquals(source, pixels(copies.first()))
        assertFalse(source.contentEquals(pixels(copies[1])))
        assertArrayEquals(source, pixels(frame))
    }

    private fun pixels(bitmap: Bitmap) = IntArray(bitmap.width * bitmap.height).also {
        bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    }
}
