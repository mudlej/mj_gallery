package com.mudlej.mjgallery.media.edit.gif

import arrow.core.getOrElse
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GifPicturesSnapshotTest {
    private val colors = palette(0x000000, 0xff0000, 0x00ff00, 0x0000ff, 0xffffff, 0x808080, 0x00ffff, 0xffff00)

    private fun sprites(frames: Int, w: Int = 12, h: Int = 9): ByteArray {
        val random = Random(frames)
        val gif = GifFixture(w, h, colors).loop(0).frame(0, 0, w, h, IntArray(w * h) { it % 8 }, disposal = 1)
        repeat(frames - 1) { index ->
            val fw = random.nextInt(1, w + 1)
            val fh = random.nextInt(1, h + 1)
            val left = random.nextInt(0, w - fw + 1)
            val top = random.nextInt(0, h - fh + 1)
            val transparent = if (index % 3 == 0) 7 else -1
            gif.frame(left, top, fw, fh, IntArray(fw * fh) { random.nextInt(8) }, delayCs = 1 + index % 4, disposal = index % 4,
                transparent = transparent)
        }
        return gif.bytes()
    }

    private fun picture(pictures: GifPictures, frame: Int) = pictures.picture(frame).getOrElse { throw AssertionError(it.toString()) }.copyOf()

    @Test
    fun `seeking anywhere with kept canvases gives the pictures of a pass from the first frame`() {
        val bytes = sprites(120)
        val source = GifBytes.of(bytes)
        val facts = GifTrim.read(source).getOrElse { throw AssertionError(it.toString()) }
        val expected = pictures(bytes)
        val canvasBytes = 4L * facts.canvasPixels
        for (budget in listOf(0L, canvasBytes, 7 * canvasBytes, 1000 * canvasBytes)) {
            val cached = GifPictures(source, facts, budget)
            val order = (0 until 400).map { Random(it).nextInt(facts.frames.size) } + listOf(119, 0, 60, 59, 61, 119, 1)
            order.forEach { frame -> assertArrayEquals(expected[frame], picture(cached, frame), "budget $budget frame $frame") }
        }
    }

    @Test
    fun `a backward seek with kept canvases decodes fewer frames than one from the start`() {
        val bytes = sprites(400, 64, 48)
        val source = GifBytes.of(bytes)
        val facts = GifTrim.read(source).getOrElse { throw AssertionError(it.toString()) }
        val counted = object : GifBytes {
            var reads = 0L
            override val size: Long get() = source.size
            override fun read(position: Long, target: ByteArray, offset: Int, length: Int) {
                reads += length
                source.read(position, target, offset, length)
            }
        }
        val plain = GifPictures(counted, facts)
        picture(plain, 399)
        counted.reads = 0
        picture(plain, 390)
        val fromStart = counted.reads
        val cached = GifPictures(counted, facts, 20 * 4L * facts.canvasPixels)
        picture(cached, 399)
        counted.reads = 0
        picture(cached, 390)
        assertTrue(counted.reads * 5 < fromStart, "${counted.reads} of $fromStart bytes read")
    }
}
