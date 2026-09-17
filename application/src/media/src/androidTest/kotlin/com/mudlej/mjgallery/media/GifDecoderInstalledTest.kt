package com.mudlej.mjgallery.media

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import pl.droidsonroids.gif.GifDecoder
import pl.droidsonroids.gif.InputSource

@RunWith(AndroidJUnit4::class)
class GifDecoderInstalledTest {
    @Test fun decodesAndSeeksCompositedFrames() {
        val decoder = GifDecoder(InputSource.ByteArraySource(twoFrameGif()))
        val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        try {
            decoder.seekToFrame(0, bitmap)
            assertEquals(Color.BLACK, bitmap.getPixel(0, 0))
            decoder.seekToFrame(1, bitmap)
            assertTrue(Color.red(bitmap.getPixel(0, 0)) > 200)
        } finally {
            decoder.recycle()
            bitmap.recycle()
        }
    }

    private fun twoFrameGif(): ByteArray {
        val output = ByteArrayOutputStream()
        fun raw(vararg bytes: Int) = bytes.forEach(output::write)
        fun word(value: Int) = raw(value and 255, value shr 8)
        fun frame(index: Int) {
            raw(0x21, 0xf9, 4, 0); word(50); raw(0, 0, 0x2c)
            repeat(2) { word(0) }; repeat(2) { word(1) }
            raw(0, 2, 2, if (index == 0) 0x44 else 0x4c, 1, 0)
        }
        output.write("GIF89a".toByteArray(Charsets.US_ASCII))
        word(1); word(1); raw(0x80, 0, 0, 0, 0, 0, 255, 64, 32)
        frame(0); frame(1); raw(0x3b)
        return output.toByteArray()
    }
}
