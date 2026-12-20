package com.mudlej.mjgallery.media.edit.gif

import arrow.core.getOrElse
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Movie
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import pl.droidsonroids.gif.GifDecoder
import pl.droidsonroids.gif.InputSource

@RunWith(AndroidJUnit4::class)
class GifCompositorPlatformTest {
    private val colors = intArrayOf(0x000000, 0xff0000, 0x00ff00, 0x0000ff, 0xffffff, 0x808080, 0x00ffff, 0xffff00)

    private fun fixtures(): Map<String, ByteArray> = linkedMapOf(
        "keep and transparency" to DeviceGif(8, 6, colors).frame(0, 0, 8, 6, IntArray(48) { it % 5 }, disposal = 1)
            .frame(2, 1, 4, 3, IntArray(12) { if (it % 3 == 0) 7 else 6 }, transparent = 7, disposal = 0)
            .frame(5, 3, 3, 3, IntArray(9) { 2 }).bytes(),
        "restore to background" to DeviceGif(8, 6, colors).frame(0, 0, 8, 6, IntArray(48) { 1 }, disposal = 1)
            .frame(2, 2, 4, 2, IntArray(8) { 3 }, disposal = 2).frame(0, 0, 2, 2, IntArray(4) { 4 }, disposal = 1)
            .frame(3, 3, 2, 2, IntArray(4) { 5 }).bytes(),
        "restore to previous" to DeviceGif(8, 6, colors).frame(0, 0, 8, 6, IntArray(48) { it % 3 }, disposal = 1)
            .frame(1, 1, 3, 3, IntArray(9) { 4 }, disposal = 3).frame(4, 2, 3, 3, IntArray(9) { if (it == 4) 0 else 5 }, transparent = 0, disposal = 3)
            .frame(0, 0, 1, 1, intArrayOf(6)).bytes(),
        "partial first frame" to DeviceGif(8, 6, colors).frame(2, 2, 3, 2, IntArray(6) { 3 }, disposal = 1)
            .frame(0, 0, 2, 2, IntArray(4) { 2 }, disposal = 2).frame(6, 4, 2, 2, IntArray(4) { 1 }).bytes(),
        "local tables and interlace" to DeviceGif(8, 11, colors).frame(0, 0, 8, 11, IntArray(88) { (it / 8) % 8 }, disposal = 1,
            interlaced = true).frame(1, 1, 6, 9, IntArray(54) { (it / 6) % 4 }, local = intArrayOf(0x112233, 0x445566, 0x778899, 0xaabbcc),
            interlaced = true).bytes(),
        "restore to previous first frame" to DeviceGif(8, 6, colors).frame(0, 0, 8, 3, IntArray(24) { 2 }, disposal = 3)
            .frame(0, 3, 8, 3, IntArray(24) { 3 }, disposal = 1).frame(3, 0, 2, 6, IntArray(12) { 4 }).bytes(),
    )

    @Test
    fun theViewersDecoderAgreesOnEveryFrameButTheEmptyCanvas() {
        val unexplained = fixtures().flatMap { (name, bytes) -> compare(name, bytes, "gif-drawable", ::gifDrawable) }
        assertEquals(unexplained.joinToString("\n"), 0, unexplained.size)
    }

    @Test
    fun thePlatformDecodersAgreeButTheEmptyCanvas() {
        val movie = fixtures().flatMap { (name, bytes) -> compare(name, bytes, "Movie", ::movie) }
        val first = fixtures().flatMap { (name, bytes) -> compare(name, bytes, "ImageDecoder", ::imageDecoder, firstOnly = true, exact = true) }
        assertEquals((movie + first).joinToString("\n"), 0, movie.size + first.size)
    }

    @Test
    fun aTrimmedGifLooksTheSameOnTheDevice() {
        val cases = fixtures()
        var compared = 0
        for ((name, bytes) in cases) {
            val source = GifBytes.of(bytes)
            val facts = GifTrim.read(source).getOrNull()!!
            val kept = 1..facts.frames.lastIndex
            val plan = GifTrim.plan(source, facts, kept).getOrElse {
                if (it.problem == GifProblem.NOT_ANIMATED) null else throw AssertionError("$name plan refused: $it")
            } ?: continue
            val out = ByteArrayOutputStream()
            GifTrim.write(source, facts, plan, out).getOrNull()!!
            val expected = ours(bytes).drop(1)
            val shown = gifDrawable(out.toByteArray(), facts.width, facts.height, kept.count())
            val differences = expected.indices.mapNotNull { frame ->
                differs(expected[frame], shown[frame], null)?.let { "$name trimmed frame ${frame + 1}: $it" }
            }
            val movie = movie(out.toByteArray(), facts.width, facts.height, kept.count())
            val inMovie = expected.indices.count { differs(expected[it], movie[it], null) != null }
            Log.i(TAG, "$name trimmed: rebuilt ${plan.rebuilt}, ${differences.size} frames differ in gif-drawable, $inMovie in Movie")
            assertEquals(differences.joinToString("\n"), 0, differences.size)
            compared++
        }
        assertTrue("no fixture was compared", compared > 0)
    }

    @Test
    fun theViewersDecoderTimesShortDelaysAsLogged() {
        val delays = intArrayOf(0, 1, 2, 5, 10)
        val bytes = DeviceGif(2, 2, colors).apply { delays.forEach { frame(0, 0, 2, 2, IntArray(4) { 1 }, delayCs = it) } }.bytes()
        val decoder = GifDecoder(InputSource.ByteArraySource(bytes))
        try {
            val times = delays.indices.map(decoder::getFrameDuration)
            Log.i(TAG, "gif-drawable frame durations for delays ${delays.toList()} cs: $times ms")
            assertEquals(delays.size, times.size)
        } finally {
            decoder.recycle()
        }
    }

    private fun compare(name: String, bytes: ByteArray, decoder: String, decode: (ByteArray, Int, Int, Int) -> List<IntArray>,
        firstOnly: Boolean = false, exact: Boolean = false): List<String> {
        val expected = ours(bytes).let { if (firstOnly) it.take(1) else it }
        val facts = GifTrim.read(GifBytes.of(bytes)).getOrNull()!!
        val actual = decode(bytes, facts.width, facts.height, expected.size)
        val background = (0xff shl 24) or colors[0]
        return expected.indices.mapNotNull { frame ->
            differs(expected[frame], actual[frame], null)?.let { Log.i(TAG, "$decoder, $name, frame $frame: $it") }
            differs(expected[frame], actual[frame], background.takeUnless { exact })?.let { "$decoder, $name, frame $frame: $it" }
        }
    }

    private fun differs(expected: IntArray, actual: IntArray, background: Int?): String? {
        fun other(index: Int) = expected[index] != actual[index] && !(background != null && expected[index] == 0 && actual[index] == background)
        val first = expected.indices.firstOrNull(::other) ?: return null
        val count = expected.indices.count(::other)
        return "$count pixels differ, first at $first: ours %08x, theirs %08x".format(expected[first], actual[first])
    }

    private fun ours(bytes: ByteArray): List<IntArray> {
        val source = GifBytes.of(bytes)
        val facts = GifTrim.read(source).getOrNull()!!
        val pictures = GifPictures(source, facts)
        return facts.frames.indices.map { pictures.picture(it).getOrNull()!!.copyOf() }
    }

    private fun gifDrawable(bytes: ByteArray, width: Int, height: Int, frames: Int): List<IntArray> {
        val decoder = GifDecoder(InputSource.ByteArraySource(bytes))
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            return (0 until frames).map { frame ->
                decoder.seekToFrame(frame, bitmap)
                IntArray(width * height).also { bitmap.getPixels(it, 0, width, 0, 0, width, height) }
            }
        } finally {
            decoder.recycle()
            bitmap.recycle()
        }
    }

    @Suppress("DEPRECATION")
    private fun movie(bytes: ByteArray, width: Int, height: Int, frames: Int): List<IntArray> {
        val movie = Movie.decodeByteArray(bytes, 0, bytes.size)
        return (0 until frames).map { frame ->
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            movie.setTime(frame * DELAY_MS + DELAY_MS / 2)
            movie.draw(Canvas(bitmap), 0f, 0f)
            IntArray(width * height).also { bitmap.getPixels(it, 0, width, 0, 0, width, height); bitmap.recycle() }
        }
    }

    private fun imageDecoder(bytes: ByteArray, width: Int, height: Int, frames: Int): List<IntArray> {
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        return listOf(IntArray(width * height).also { bitmap.getPixels(it, 0, width, 0, 0, width, height); bitmap.recycle() })
    }

    private class DeviceGif(private val width: Int, private val height: Int, global: IntArray) {
        private val out = ByteArrayOutputStream()

        init {
            out.write("GIF89a".toByteArray())
            word(width); word(height)
            out.write(0xf0 or (bits(global.size) - 1)); out.write(0); out.write(0)
            table(global)
        }

        fun frame(left: Int, top: Int, w: Int, h: Int, indices: IntArray, disposal: Int = 0, transparent: Int = -1,
            local: IntArray? = null, interlaced: Boolean = false, delayCs: Int = DELAY_MS / 10) = apply {
            out.write(0x21); out.write(0xf9); out.write(4)
            out.write((disposal shl 2) or if (transparent >= 0) 1 else 0)
            word(delayCs); out.write(maxOf(transparent, 0)); out.write(0)
            out.write(0x2c); word(left); word(top); word(w); word(h)
            out.write((if (local != null) 0x80 or (bits(local.size) - 1) else 0) or if (interlaced) 0x40 else 0)
            if (local != null) table(local)
            val rows = if (interlaced) listOf(0 to 8, 4 to 8, 2 to 4, 1 to 2).flatMap { (s, step) -> (s until h step step).toList() }
                else (0 until h).toList()
            val ordered = ByteArray(w * h) { indices[rows[it / w] * w + it % w].toByte() }
            GifLzwEncoder.encode(ordered, ordered.size, 3, out)
        }

        fun bytes(): ByteArray = out.toByteArray() + 0x3b.toByte()

        private fun table(colors: IntArray) {
            for (index in 0 until (1 shl bits(colors.size))) {
                val color = colors.getOrElse(index) { 0 }
                out.write((color shr 16) and 0xff); out.write((color shr 8) and 0xff); out.write(color and 0xff)
            }
        }

        private fun word(value: Int) { out.write(value and 0xff); out.write(value shr 8) }

        private fun bits(colors: Int): Int {
            var bits = 1
            while ((1 shl bits) < colors) bits++
            return bits
        }
    }

    private companion object {
        const val TAG = "GifPlatform"
        const val DELAY_MS = 100
    }
}
