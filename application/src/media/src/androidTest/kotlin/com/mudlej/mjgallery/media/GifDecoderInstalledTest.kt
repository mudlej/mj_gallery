package com.mudlej.mjgallery.media

import android.graphics.Bitmap
import android.graphics.Color
import android.content.ContentUris
import android.content.ContentValues
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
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

    @Test fun missingSourceIsTypedAndClosureIsAwaitable() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = ViewerGif(context)
        try {
            withContext(Dispatchers.Main) {
                engine.select(source(Long.MAX_VALUE))
                engine.setViewport(20, 20)
            }
            val failed = withTimeout(3000) { engine.state.first { it.failure != null } }
            assertEquals(GifFailure.UNAVAILABLE, failed.failure)
            assertFalse(failed.frameReady)
        } finally {
            val closed = withContext(Dispatchers.Main) { engine.close() }
            withTimeout(3000) { closed.join() }
            assertTrue(closed.isCompleted)
            assertSame(closed, withContext(Dispatchers.Main) { engine.close() })
        }
    }

    @Test fun resizeAndMemoryTrimRetainPausedPosition() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.getContentUri("external_primary"),
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "gif-decoder-resize.gif")
                put(MediaStore.Images.Media.MIME_TYPE, "image/gif")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/MJGifDecoderTest/")
            }))
        val engine = ViewerGif(context)
        try {
            resolver.openOutputStream(uri).use { requireNotNull(it).write(twoFrameGif(8, 4)) }
            withContext(Dispatchers.Main) {
                engine.select(source(ContentUris.parseId(uri)))
                engine.pause()
                engine.setViewport(2, 2)
            }
            val initial = withTimeout(3000) { engine.state.first { it.frameReady } }
            withContext(Dispatchers.Main) {
                engine.setViewport(8, 4)
                engine.setViewport(2, 2)
                engine.seek(600)
            }
            val paused = withTimeout(3000) { engine.state.first { it.frameVersion > initial.frameVersion } }
            assertEquals(initial.frameVersion + 1, paused.frameVersion)
            withContext(Dispatchers.Main) { engine.setViewport(8, 4) }
            val resized = withTimeout(3000) { engine.state.first { it.frameVersion > paused.frameVersion } }
            assertEquals(600, resized.positionMs)
            assertFalse(resized.playing)
            withContext(Dispatchers.Main) { engine.trimMemory(); engine.setForeground(true) }
            val restored = withTimeout(3000) { engine.state.first { it.frameVersion > resized.frameVersion } }
            assertEquals(600, restored.positionMs)
            assertFalse(restored.playing)
        } finally {
            val closed = withContext(Dispatchers.Main) { engine.close() }
            withTimeout(3000) { closed.join() }
            resolver.delete(uri, null, null)
        }
    }

    @Test fun aSeekWhilePreparingIsKeptWhenTheDurationIsKnown() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.getContentUri("external_primary"),
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "gif-decoder-prepare.gif")
                put(MediaStore.Images.Media.MIME_TYPE, "image/gif")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/MJGifDecoderTest/")
            }))
        val engine = ViewerGif(context)
        try {
            resolver.openOutputStream(uri).use { requireNotNull(it).write(twoFrameGif(8, 4)) }
            withContext(Dispatchers.Main) {
                engine.select(source(ContentUris.parseId(uri)))
                engine.pause()
                engine.setViewport(8, 4)
                engine.seek(600)
            }
            val ready = withTimeout(3000) { engine.state.first { it.frameReady } }
            assertEquals(1_000, ready.durationMs)
            assertEquals(600, ready.positionMs)
        } finally {
            val closed = withContext(Dispatchers.Main) { engine.close() }
            withTimeout(3000) { closed.join() }
            resolver.delete(uri, null, null)
        }
    }

    private fun source(id: Long) = MediaTile(
        requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()),
        "source.gif", "image/gif", 8, 4, 0, 0, 0, 1, 100,
    )

    private fun twoFrameGif(width: Int = 1, height: Int = 1): ByteArray {
        val output = ByteArrayOutputStream()
        fun raw(vararg bytes: Int) = bytes.forEach(output::write)
        fun word(value: Int) = raw(value and 255, value shr 8)
        fun frame(index: Int) {
            raw(0x21, 0xf9, 4, 0); word(50); raw(0, 0, 0x2c)
            repeat(2) { word(0) }; repeat(2) { word(1) }
            raw(0, 2, 2, if (index == 0) 0x44 else 0x4c, 1, 0)
        }
        output.write("GIF89a".toByteArray(Charsets.US_ASCII))
        word(width); word(height); raw(0x80, 0, 0, 0, 0, 0, 255, 64, 32)
        frame(0); frame(1); raw(0x3b)
        return output.toByteArray()
    }
}
