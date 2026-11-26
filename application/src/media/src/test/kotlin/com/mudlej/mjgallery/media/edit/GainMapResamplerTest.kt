package com.mudlej.mjgallery.media.edit

import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class GainMapResamplerTest {
    private val orientations = (0..3).flatMap { listOf(EditOrientation(it, false), EditOrientation(it, true)) }

    private fun noise(width: Int, height: Int, channels: Int, seed: Int): GainPlane {
        val random = Random(seed)
        return GainPlane(width, height, channels, IntArray(width * height) {
            if (channels == 1) random.nextInt(256) else random.nextInt() or (0xff shl 24)
        })
    }

    private fun value(plane: GainPlane, x: Int, y: Int) = plane.pixels[y * plane.width + x]

    @Test fun `nothing changed carries the very pixels without resampling`() {
        for (channels in listOf(1, 3)) {
            val map = noise(37, 23, channels, channels)
            val carried = GainMapResampler.carry(map, 148, 92, EditCrop(0, 0, 148, 92), EditOrientation())
            assertSame(map, carried)
        }
    }

    @Test fun `turns and flips of an uncropped map are exact permutations`() {
        for (channels in listOf(1, 3)) {
            val map = noise(37, 23, channels, 7 + channels)
            for (orientation in orientations) {
                val carried = GainMapResampler.carry(map, 150, 91, EditCrop(0, 0, 150, 91), orientation)
                val expected = EditGeometry.orient(map.pixels, map.width, map.height, orientation)
                val size = EditGeometry.displaySize(37, 23, orientation)
                assertEquals(size.width to size.height, carried.width to carried.height, "$orientation")
                assertArrayEquals(expected, carried.pixels, "$orientation")
                assertEquals(map.pixels.sorted(), carried.pixels.sorted())
            }
        }
    }

    @Test fun `quarter turn puts the top left map pixel at the top right`() {
        val map = GainPlane(3, 2, 1, intArrayOf(1, 2, 3, 4, 5, 6))
        val turned = GainMapResampler.carry(map, 12, 8, EditCrop(0, 0, 12, 8), EditOrientation(1))
        assertEquals(2 to 3, turned.width to turned.height)
        assertArrayEquals(intArrayOf(4, 1, 5, 2, 6, 3), turned.pixels)
        val mirrored = GainMapResampler.carry(map, 12, 8, EditCrop(0, 0, 12, 8), EditOrientation(0, true))
        assertArrayEquals(intArrayOf(3, 2, 1, 6, 5, 4), mirrored.pixels)
    }

    @Test fun `size is round half up of the crop at the map scale and never zero`() {
        assertEquals(50, GainMapResampler.span(200, 256, 64))
        assertEquals(64, GainMapResampler.span(256, 256, 64))
        assertEquals(1, GainMapResampler.span(1, 4000, 1000))
        assertEquals(1, GainMapResampler.span(2, 4000, 1000))
        assertEquals(2, GainMapResampler.span(6, 4000, 1000))
        assertEquals(1, GainMapResampler.span(1, 4001, 1000))
        assertEquals(751, GainMapResampler.span(3003, 4001, 1000))
        assertEquals(PixelSize(30, 50), GainMapResampler.size(EditCrop(10, 20, 210, 140), 256, 192, 64, 48, EditOrientation(1)))
    }

    @Test fun `a ramp cropped between map pixels gives the analytic bilinear values`() {
        val map = GainPlane(64, 48, 1, IntArray(64 * 48) { (3 * (it % 64)).coerceAtMost(255) })
        val carried = GainMapResampler.carry(map, 256, 192, EditCrop(11, 6, 211, 70), EditOrientation())
        assertEquals(50 to 16, carried.width to carried.height)
        for (x in 0 until carried.width) {
            val expected = floor(3 * (x + 2.75) + 0.5).toInt()
            for (y in 0 until carried.height) assertEquals(expected, value(carried, x, y), "x=$x y=$y")
        }
    }

    @Test fun `a vertical ramp in three channels resamples each channel on its own`() {
        val map = GainPlane(20, 30, 3, IntArray(20 * 30) {
            val y = it / 20
            (0xff shl 24) or ((5 * y) shl 16) or ((200 - 4 * y) shl 8) or 77
        })
        val crop = EditCrop(0, 5, 80, 101)
        val carried = GainMapResampler.carry(map, 80, 120, crop, EditOrientation())
        assertEquals(20 to 24, carried.width to carried.height)
        for (y in 0 until carried.height) {
            val p = (5 + (y + 0.5) * 96.0 / 24) * 30 / 120 - 0.5
            val red = floor(5 * p + 0.5).toInt()
            val green = floor(200 - 4 * p + 0.5).toInt()
            val pixel = value(carried, 3, y)
            assertEquals(0xff, pixel ushr 24)
            assertEquals(red, (pixel shr 16) and 0xff, "red y=$y")
            assertEquals(green, (pixel shr 8) and 0xff, "green y=$y")
            assertEquals(77, pixel and 0xff)
        }
    }

    @Test fun `samples beyond the outer pixel centres take the edge value`() {
        val map = GainPlane(4, 1, 1, intArrayOf(10, 50, 90, 130))
        val carried = GainMapResampler.carry(map, 400, 100, EditCrop(0, 0, 50, 100), EditOrientation())
        assertEquals(1 to 1, carried.width to carried.height)
        assertEquals(10, carried.pixels[0])
        val right = GainMapResampler.carry(map, 400, 100, EditCrop(360, 0, 400, 100), EditOrientation())
        assertEquals(130, right.pixels[0])
        assertEquals(10, GainMapResampler.sample(map, -3.0, 0.0))
        assertEquals(30, GainMapResampler.sample(map, 0.5, 0.0))
        assertEquals(130, GainMapResampler.sample(map, 9.0, 4.0))
    }

    @Test fun `crop then turn equals turning the cropped map`() {
        val map = noise(31, 17, 3, 4)
        val crop = EditCrop(13, 9, 101, 57)
        val plain = GainMapResampler.carry(map, 124, 68, crop, EditOrientation())
        for (orientation in orientations) {
            val turned = GainMapResampler.carry(map, 124, 68, crop, orientation)
            assertArrayEquals(EditGeometry.orient(plain.pixels, plain.width, plain.height, orientation), turned.pixels, "$orientation")
        }
    }

    @Test fun `results stay between the neighbouring values`() {
        val map = noise(16, 16, 1, 11)
        val carried = GainMapResampler.carry(map, 64, 64, EditCrop(3, 5, 61, 59), EditOrientation())
        for (y in 0 until carried.height) for (x in 0 until carried.width) {
            val p = (3 + (x + 0.5) * 58.0 / carried.width) * 16 / 64 - 0.5
            val q = (5 + (y + 0.5) * 54.0 / carried.height) * 16 / 64 - 0.5
            val xs = listOf(floor(p).toInt(), floor(p).toInt() + 1).map { it.coerceIn(0, 15) }
            val ys = listOf(floor(q).toInt(), floor(q).toInt() + 1).map { it.coerceIn(0, 15) }
            val near = ys.flatMap { yy -> xs.map { xx -> value(map, xx, yy) } }
            assertEquals(true, value(carried, x, y) in near.min()..near.max())
        }
    }

    @Test fun `neutral decodes to a gain of one`() {
        val encoding = GainEncoding(floatArrayOf(0.5f, 1f, 2f), floatArrayOf(8f, 4f, 4f), floatArrayOf(1f, 0.5f, 2f))
        val packed = GainMapResampler.neutral(encoding, 3)
        val red = (packed shr 16) and 0xff
        val green = (packed shr 8) and 0xff
        val blue = packed and 0xff
        assertEquals(floor(255 * (ln(2.0) / ln(16.0)) + 0.5).toInt(), red)
        assertEquals(0, green)
        assertEquals(0, blue)
        val decoded = ln(0.5) + (ln(8.0) - ln(0.5)) * (red / 255.0)
        assertEquals(0.0, decoded, (ln(16.0)) / 255)
        val gamma = GainEncoding(floatArrayOf(0.25f), floatArrayOf(4f), floatArrayOf(2f))
        assertEquals(floor(255 * 0.5.pow(0.5) + 0.5).toInt(), GainMapResampler.neutral(gamma, 1))
        assertEquals(0xff, GainMapResampler.neutral(encoding, 3) ushr 24)
    }

    @Test fun `fill sets exactly the map pixels whose centres lie in the area`() {
        val map = GainPlane(8, 4, 1, IntArray(32) { 200 })
        GainMapResampler.fill(map, 32, 16, EditCrop(6, 2, 18, 6), 9)
        val filled = (0 until 32).filter { map.pixels[it] == 9 }.map { (it % 8) to (it / 8) }
        assertEquals(listOf(1 to 0, 2 to 0, 3 to 0), filled)
        GainMapResampler.fill(map, 32, 16, EditCrop(0, 0, 1, 1), 5)
        assertEquals(0, map.pixels.count { it == 5 })
    }

    @Test fun `a crop outside the picture is refused`() {
        val map = noise(4, 4, 1, 1)
        assertThrows(IllegalArgumentException::class.java) { GainMapResampler.carry(map, 16, 16, EditCrop(0, 0, 17, 16), EditOrientation()) }
    }
}
