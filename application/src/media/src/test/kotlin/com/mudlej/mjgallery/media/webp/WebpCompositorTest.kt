package com.mudlej.mjgallery.media.webp

import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WebpCompositorTest {
    private class Frames(width: Int, height: Int, infos: List<WebpFrameInfo>, private val pixels: List<IntArray>) : WebpFrames {
        override val facts = WebpFacts(width, height, 0, 0, WebpFacts.ANIMATION_FLAG, infos)
        var decodes = 0

        override fun decode(index: Int, canvas: IntArray): Boolean {
            decodes++
            val frame = facts.frames[index]
            for (row in 0 until frame.height) System.arraycopy(pixels[index], row * frame.width, canvas, (frame.y + row) * facts.width + frame.x, frame.width)
            return true
        }
    }

    private fun info(x: Int, y: Int, w: Int, h: Int, dispose: Boolean = false, noBlend: Boolean = false, alpha: Boolean = true) =
        WebpFrameInfo(x, y, w, h, 100, dispose, noBlend, alpha, 0, 0)

    @Test
    fun `blending follows libwebp's integer formula`() {
        assertEquals(0x11223344, blendPixel(0x00ffffff, 0x11223344))
        assertEquals(0x03fefefe, blendPixel(0x03ffffff, 0x00000000))
        val mixed = blendPixel(0x80ff0000.toInt(), 0xff0000ff.toInt())
        val dstFactor = (255 * (256 - 128)) ushr 8
        val scale = (1 shl 24) / (128 + dstFactor)
        assertEquals((((255 * 128) * scale) ushr 24), (mixed ushr 16) and 0xff)
        assertEquals((((255 * dstFactor) * scale) ushr 24), mixed and 0xff)
        assertEquals(128 + dstFactor, mixed ushr 24)
    }

    @Test
    fun `key frames follow libwebp's rule`() {
        val facts = WebpFacts(4, 4, 0, 0, WebpFacts.ANIMATION_FLAG, listOf(
            info(0, 0, 2, 2),
            info(0, 0, 4, 4, alpha = false),
            info(0, 0, 4, 4, noBlend = false),
            info(0, 0, 4, 4, noBlend = true, dispose = true),
            info(2, 2, 2, 2),
            info(0, 0, 2, 2, dispose = true),
            info(2, 0, 2, 2),
        ))
        assertArrayEquals(booleanArrayOf(true, true, false, true, true, false, false), facts.keyFrames)
    }

    @Test
    fun `a blending frame mixes only where the previous frame did not clear`() {
        val red = 0xffff0000.toInt()
        val half = 0x800000ff.toInt()
        val frames = Frames(4, 2, listOf(info(0, 0, 4, 2, noBlend = true), info(0, 0, 2, 2, dispose = true), info(0, 0, 4, 1)),
            listOf(IntArray(8) { red }, IntArray(4) { red }, IntArray(4) { half }))
        val compositor = WebpCompositor(frames)
        val picture = compositor.picture(2)!!
        assertEquals(half, picture[0])
        assertEquals(half, picture[1])
        assertEquals(blendPixel(half, red), picture[2])
        assertEquals(0, picture[4])
        assertEquals(red, picture[6])
        val disposed = compositor.disposedAfter(1)!!
        assertEquals(0, disposed[0])
        assertEquals(red, disposed[3])
    }

    @Test
    fun `any frame reached by seeking equals the same frame reached in order`() {
        val random = Random(7)
        val width = 9
        val height = 7
        val infos = List(40) { index ->
            if (index == 0) info(0, 0, width, height, noBlend = true) else {
                val x = random.nextInt(0, 4) * 2
                val y = random.nextInt(0, 3) * 2
                info(x, y, random.nextInt(1, width - x + 1), random.nextInt(1, height - y + 1), random.nextBoolean(), random.nextInt(4) == 0)
            }
        }
        val pixels = infos.map { frame ->
            IntArray(frame.width * frame.height) { (random.nextInt(0, 4) * 85 shl 24) or random.nextInt(0x1000000) }
        }
        val ordered = WebpCompositor(Frames(width, height, infos, pixels))
        val expected = infos.indices.map { ordered.picture(it)!!.copyOf() }
        for (budget in listOf(0L, 4L * width * height * 3, Long.MAX_VALUE / 2)) {
            val seeking = WebpCompositor(Frames(width, height, infos, pixels), budget)
            repeat(200) {
                val index = random.nextInt(infos.size)
                assertArrayEquals(expected[index], seeking.picture(index), "frame $index with budget $budget")
            }
            if (budget > 0) assertTrue(seeking.snapshotCount > 0)
        }
    }

    @Test
    fun `seeking back starts at the nearest key frame`() {
        val infos = List(20) { index -> if (index % 5 == 0) info(0, 0, 4, 4, alpha = false) else info(0, 0, 2, 2) }
        val frames = Frames(4, 4, infos, infos.map { IntArray(it.width * it.height) { 0xff000000.toInt() or it } })
        val compositor = WebpCompositor(frames)
        compositor.picture(19)
        val before = frames.decodes
        compositor.picture(12)
        assertEquals(3, frames.decodes - before)
    }

    @Test
    fun `pictures compare with every transparent pixel as one value`() {
        assertTrue(samePicture(intArrayOf(0x00123456, 0xff000000.toInt()), intArrayOf(0, 0xff000000.toInt())))
        assertFalse(samePicture(intArrayOf(0x01123456), intArrayOf(0x01000000)))
        assertNull(differenceBounds(intArrayOf(0x00aaaaaa, 5), intArrayOf(0, 5), 2, 1))
        assertArrayEquals(intArrayOf(1, 0, 2, 2), differenceBounds(intArrayOf(0, 0, 0, 0), intArrayOf(0, -1, 0, -1), 2, 2))
    }
}
