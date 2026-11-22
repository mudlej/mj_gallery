package com.mudlej.mjgallery.media.edit.gif

import arrow.core.getOrElse
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class GifCompositorTest {
    private val colors = palette(0x000000, 0xff0000, 0x00ff00, 0x0000ff)
    private val K = opaque(0x000000)
    private val R = opaque(0xff0000)
    private val G = opaque(0x00ff00)
    private val B = opaque(0x0000ff)
    private val T = 0

    @Test
    fun `the canvas starts transparent and a frame paints all but its transparent index`() {
        val bytes = GifFixture(4, 2, colors).frame(1, 0, 2, 2, intArrayOf(1, 2, 3, 0), transparent = 0, disposal = 1).bytes()
        assertArrayEquals(intArrayOf(T, R, G, T, T, B, T, T), pictures(bytes)[0])
    }

    @Test
    fun `unspecified and keep leave the frame in place`() {
        for (disposal in 0..1) {
            val bytes = GifFixture(3, 1, colors).frame(0, 0, 3, 1, intArrayOf(1, 1, 1), disposal = disposal)
                .frame(1, 0, 1, 1, intArrayOf(0), transparent = 0, disposal = disposal).frame(2, 0, 1, 1, intArrayOf(3)).bytes()
            val shown = pictures(bytes)
            assertArrayEquals(intArrayOf(R, R, R), shown[1])
            assertArrayEquals(intArrayOf(R, R, B), shown[2])
        }
    }

    @Test
    fun `restore to background clears the rectangle to transparent, not to the background colour`() {
        val bytes = GifFixture(4, 1, colors, background = 2).frame(0, 0, 4, 1, intArrayOf(1, 1, 1, 1), disposal = 1)
            .frame(1, 0, 2, 1, intArrayOf(2, 3), disposal = 2).frame(0, 0, 1, 1, intArrayOf(3)).bytes()
        val shown = pictures(bytes)
        assertArrayEquals(intArrayOf(R, G, B, R), shown[1])
        assertArrayEquals(intArrayOf(B, T, T, R), shown[2])
    }

    @Test
    fun `restore to previous puts back the rectangle as it was before the frame`() {
        val bytes = GifFixture(4, 1, colors).frame(0, 0, 4, 1, intArrayOf(1, 1, 2, 2), disposal = 1)
            .frame(1, 0, 2, 1, intArrayOf(3, 0), transparent = 0, disposal = 3)
            .frame(2, 0, 2, 1, intArrayOf(0, 3), transparent = 0, disposal = 3)
            .frame(0, 0, 1, 1, intArrayOf(0)).bytes()
        val shown = pictures(bytes)
        assertArrayEquals(intArrayOf(R, B, G, G), shown[1])
        assertArrayEquals(intArrayOf(R, R, G, B), shown[2])
        assertArrayEquals(intArrayOf(K, R, G, G), shown[3])
    }

    @Test
    fun `restore to previous on the first frame returns to the empty canvas`() {
        val bytes = GifFixture(2, 2, colors).frame(0, 0, 2, 1, intArrayOf(2, 2), disposal = 3).frame(1, 1, 1, 1, intArrayOf(3)).bytes()
        assertArrayEquals(intArrayOf(T, T, T, B), pictures(bytes)[1])
    }

    @Test
    fun `restore to background then restore to previous chains`() {
        val bytes = GifFixture(3, 1, colors).frame(0, 0, 3, 1, intArrayOf(1, 1, 1), disposal = 2)
            .frame(0, 0, 2, 1, intArrayOf(2, 2), disposal = 3).frame(2, 0, 1, 1, intArrayOf(3), disposal = 3)
            .frame(1, 0, 1, 1, intArrayOf(1)).bytes()
        val shown = pictures(bytes)
        assertArrayEquals(intArrayOf(R, R, R), shown[0])
        assertArrayEquals(intArrayOf(G, G, T), shown[1])
        assertArrayEquals(intArrayOf(T, T, B), shown[2])
        assertArrayEquals(intArrayOf(T, R, T), shown[3])
    }

    @Test
    fun `interlaced rows land where non-interlaced rows do, for every height`() {
        for (height in 1..17) {
            val indices = IntArray(3 * height) { (it / 3 + it % 3) % 4 }
            val plain = pictures(GifFixture(3, height, colors).frame(0, 0, 3, height, indices).bytes())
            val interlaced = pictures(GifFixture(3, height, colors).frame(0, 0, 3, height, indices, interlaced = true).bytes())
            assertArrayEquals(plain[0], interlaced[0], "height $height")
            if (height > 1) assertEquals(colors[(1 + 2) % 4] or (0xff shl 24), plain[0][3 + 2])
        }
    }

    @Test
    fun `a local colour table applies to its frame only`() {
        val local = palette(0xffffff, 0x123456)
        val bytes = GifFixture(2, 1, colors).frame(0, 0, 1, 1, intArrayOf(1), local = local, disposal = 1)
            .frame(1, 0, 1, 1, intArrayOf(1)).bytes()
        assertArrayEquals(intArrayOf(opaque(0x123456), R), pictures(bytes)[1])
    }

    @Test
    fun `a colour index outside the table is malformed`() {
        val bytes = GifFixture(2, 1, palette(0, 0xffffff)).control().image(0, 0, 2, 1, intArrayOf(0, 3), minCodeSize = 2)
            .frame(0, 0, 1, 1, intArrayOf(1)).bytes()
        val source = GifBytes.of(bytes)
        val facts = GifTrim.read(source).getOrElse { throw AssertionError(it) }
        assertEquals(GifProblem.MALFORMED, GifPictures(source, facts).picture(0).leftOrNull()?.problem)
    }

    @Test
    fun `pictures can be asked for in any order`() {
        val bytes = GifFixture(4, 1, colors).frame(0, 0, 4, 1, intArrayOf(1, 1, 2, 2), disposal = 1)
            .frame(1, 0, 2, 1, intArrayOf(3, 0), transparent = 0, disposal = 3).frame(2, 0, 2, 1, intArrayOf(0, 3), transparent = 0, disposal = 2)
            .frame(0, 0, 1, 1, intArrayOf(0)).bytes()
        val expected = pictures(bytes)
        val source = GifBytes.of(bytes)
        val pictures = GifPictures(source, GifTrim.read(source).getOrElse { throw AssertionError(it) })
        for (frame in listOf(3, 1, 1, 0, 2, 3, 0, 3)) assertArrayEquals(expected[frame], pictures.picture(frame).getOrNull(), "frame $frame")
        assertEquals(GifProblem.OUT_OF_RANGE, pictures.picture(4).leftOrNull()?.problem)
    }
}

internal fun pictures(bytes: ByteArray): List<IntArray> {
    val source = GifBytes.of(bytes)
    val facts = GifTrim.read(source).getOrElse { throw AssertionError(it.toString()) }
    val pictures = GifPictures(source, facts)
    return facts.frames.indices.map { pictures.picture(it).getOrElse { error -> throw AssertionError(error.toString()) }.copyOf() }
}
