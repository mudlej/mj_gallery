package com.mudlej.mjgallery.media.edit

import com.mudlej.mjgallery.media.privacy.ImageContainer
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StillTilePlanTest {
    private val all = (0..3).flatMap { q -> listOf(EditOrientation(q, false), EditOrientation(q, true)) }
    private val chunks = 3 * 4L * StillTilePlanner.CHUNK_PIXELS
    private val margin = 32L shl 20

    private fun stored(width: Int, height: Int, layout: EditOrientation) = EditGeometry.displaySize(width, height, layout)

    private fun covered(rects: List<EditCrop>, area: EditCrop): IntArray {
        val counts = IntArray(area.width * area.height)
        rects.forEach { rect ->
            for (y in rect.top until rect.bottom) for (x in rect.left until rect.right) counts[(y - area.top) * area.width + x - area.left]++
        }
        return counts
    }

    @Test fun `bands cover the crop once and are whole stored rows of it in every layout`() {
        val random = Random(1)
        for (layout in all) repeat(40) {
            val width = 1 + random.nextInt(300)
            val height = 1 + random.nextInt(300)
            val left = random.nextInt(width)
            val top = random.nextInt(height)
            val crop = EditCrop(left, top, left + 1 + random.nextInt(width - left), top + 1 + random.nextInt(height - top))
            val budget = 1L + random.nextInt(20_000)
            val bands = StillTilePlanner.bands(crop, width, height, layout, budget, 2)
            assertTrue(covered(bands, crop).all { it == 1 }, "$layout $crop")
            val size = stored(width, height, layout)
            val storedCrop = EditGeometry.toSource(crop, size.width, size.height, layout)
            val heights = bands.map { band ->
                val area = EditGeometry.toSource(band, size.width, size.height, layout)
                assertEquals(storedCrop.left to storedCrop.right, area.left to area.right, "$layout $band")
                area.height
            }
            assertTrue(heights.max() - heights.min() <= 1, "$layout balanced $heights")
        }
    }

    @Test fun `a band with its margin fits the budget whenever one row does`() {
        val crop = EditCrop(100, 50, 4100, 3050)
        for (layout in all) for (budget in listOf(200_000L, 1_000_000L, 5_000_000L, 64L shl 20)) {
            val size = stored(5000, 4000, layout).let { PixelSize(it.width, it.height) }
            val bands = StillTilePlanner.bands(crop, 5000, 4000, layout, budget, 16)
            bands.forEach { band ->
                val area = EditGeometry.toSource(band, size.width, size.height, layout)
                val decoded = minOf(size.width.toLong(), area.width + 32L) * (area.height + 32L)
                assertTrue(decoded <= budget, "$layout $budget $band")
            }
        }
        assertEquals(1, StillTilePlanner.bands(crop, 5000, 4000, EditOrientation(), 1L shl 40, 16).size)
        assertEquals(3000, StillTilePlanner.bands(crop, 5000, 4000, EditOrientation(), 1, 16).size)
    }

    @Test fun `chunks are row strips that cover their band within the chunk size`() {
        val band = EditCrop(7, 11, 3007, 1411)
        val parts = StillTilePlanner.chunks(band, 100_000)
        assertTrue(covered(parts, band).all { it == 1 })
        assertTrue(parts.all { it.left == band.left && it.right == band.right && it.width * it.height <= 100_000 })
        val wide = EditCrop(0, 0, 200_000, 3)
        assertEquals(3, StillTilePlanner.chunks(wide, 100_000).size)
    }

    @Test fun `a block oriented alone equals its place in the oriented whole`() {
        val random = Random(2)
        for (orientation in all) repeat(30) {
            val width = 1 + random.nextInt(40)
            val height = 1 + random.nextInt(40)
            val source = IntArray(width * height) { random.nextInt() }
            val turned = EditGeometry.orient(source, width, height, orientation)
            val out = EditGeometry.displaySize(width, height, orientation)
            val left = random.nextInt(width)
            val top = random.nextInt(height)
            val block = EditCrop(left, top, left + 1 + random.nextInt(width - left), top + 1 + random.nextInt(height - top))
            val pixels = IntArray(block.width * block.height) { source[(block.top + it / block.width) * width + block.left + it % block.width] }
            val placed = EditGeometry.toDisplay(block, width, height, orientation)
            assertEquals(block, EditGeometry.toSource(placed, width, height, orientation))
            val expected = IntArray(placed.width * placed.height) { turned[(placed.top + it / placed.width) * out.width + placed.left + it % placed.width] }
            assertArrayEquals(expected, EditGeometry.orient(pixels, block.width, block.height, orientation), "$orientation $block")
        }
    }

    @Test fun `exif orientation tags map to the standard stored-to-upright transforms`() {
        val width = 3
        val height = 2
        val source = IntArray(width * height) { it }
        fun at(pixels: IntArray, w: Int, x: Int, y: Int) = pixels[y * w + x]
        val expected: Map<Int, (Int, Int) -> Int> = mapOf(
            1 to { x, y -> at(source, width, x, y) },
            2 to { x, y -> at(source, width, width - 1 - x, y) },
            3 to { x, y -> at(source, width, width - 1 - x, height - 1 - y) },
            4 to { x, y -> at(source, width, x, height - 1 - y) },
            5 to { x, y -> at(source, width, y, x) },
            6 to { x, y -> at(source, width, y, height - 1 - x) },
            7 to { x, y -> at(source, width, width - 1 - y, height - 1 - x) },
            8 to { x, y -> at(source, width, width - 1 - y, x) },
        )
        for ((tag, pixel) in expected) {
            val orientation = checkNotNull(exifOrientation(tag))
            val size = EditGeometry.displaySize(width, height, orientation)
            val upright = EditGeometry.orient(source, width, height, orientation)
            assertArrayEquals(IntArray(size.width * size.height) { pixel(it % size.width, it / size.width) }, upright, "tag $tag")
        }
        assertEquals(EditOrientation(), exifOrientation(0))
        assertNull(exifOrientation(9))
    }

    @Test fun `memory is the output plus the larger of the read and the encoder, the chunks and a margin`() {
        for (output in StillOutput.entries) {
            val encoder = stillEncoderMemory(output, 48_000_000)
            assertEquals(4 * 48_000_000L + maxOf(4 * 16_000_000L, encoder) + chunks + margin,
                stillExportMemory(48_000_000, output, StillSourceRead.Bands(16_000_000)), "$output")
            assertEquals(4 * 48_000_000L + maxOf(4 * 1_000_000L + 4 * 60_000_000L, encoder) + chunks + margin,
                stillExportMemory(48_000_000, output, StillSourceRead.Bands(1_000_000, 4 * 60_000_000L)), "$output decoder")
            assertEquals(4 * 50_000_000L + encoder.coerceAtLeast(0) + chunks + margin,
                stillExportMemory(48_000_000, output, StillSourceRead.Whole(50_000_000, inPlace = true)), "$output in place")
            assertEquals(4 * 48_000_000L + maxOf(4 * 50_000_000L, encoder) + chunks + margin,
                stillExportMemory(48_000_000, output, StillSourceRead.Whole(50_000_000, inPlace = false)), "$output whole")
        }
    }

    @Test fun `a band uses what the encoder needs anyway or half of what is left, within the container's bounds`() {
        val output = 50_000_000L
        val fixed = 3 * 4L * StillTilePlanner.CHUNK_PIXELS + margin
        val room = 200L shl 20
        val available = 4 * output + fixed + room
        assertEquals(room / 2 / 4, StillTilePlanner.bandPixels(available, output, StillOutput.PNG, 0, ImageContainer.PNG))
        val encoder = stillEncoderMemory(StillOutput.JPEG, output)
        assertTrue(encoder > room / 2)
        assertEquals(encoder / 4, StillTilePlanner.bandPixels(available, output, StillOutput.JPEG, 0, ImageContainer.JPEG))
        assertEquals((room / 2 - 100_000_000) / 4, StillTilePlanner.bandPixels(available, output, StillOutput.PNG, 100_000_000, ImageContainer.PNG))
        assertEquals((32L shl 20) / 4, StillTilePlanner.bandPixels(0, output, StillOutput.PNG, 0, ImageContainer.PNG))
        assertEquals(StillTilePlanner.MIN_BAND_PIXELS, StillTilePlanner.bandPixels(0, output, StillOutput.PNG, 1L shl 30, ImageContainer.PNG))
        assertEquals(64L shl 20, StillTilePlanner.bandPixels(Long.MAX_VALUE / 4, output, StillOutput.PNG, 0, ImageContainer.PNG))
        assertEquals(4L shl 20, StillTilePlanner.bandPixels(Long.MAX_VALUE / 4, output, StillOutput.JPEG, 0, ImageContainer.HEIC))
        val band = StillTilePlanner.bandPixels(available, output, StillOutput.JPEG, 0, ImageContainer.JPEG)
        assertEquals(stillExportMemory(output, StillOutput.JPEG, StillSourceRead.Bands(0)),
            stillExportMemory(output, StillOutput.JPEG, StillSourceRead.Bands(band)))
    }

    @Test fun `the encoder terms follow the measured bytes per pixel`() {
        val pixels = 48_000_000L
        assertEquals(156_000_000L, stillEncoderMemory(StillOutput.JPEG, pixels))
        assertEquals(32L shl 20, stillEncoderMemory(StillOutput.PNG, pixels))
        assertEquals(456_000_000L, stillEncoderMemory(StillOutput.WEBP_LOSSY, pixels))
        assertEquals(1_200_000_000L, stillEncoderMemory(StillOutput.WEBP_LOSSLESS, pixels))
    }

    @Test fun `the region decoder's own memory is charged where it holds the whole source`() {
        val source = 48_000_000L
        assertEquals(0L, StillTilePlanner.decoderMemory(ImageContainer.JPEG, false, source))
        assertEquals(0L, StillTilePlanner.decoderMemory(ImageContainer.PNG, true, source))
        assertEquals(0L, StillTilePlanner.decoderMemory(ImageContainer.WEBP, false, source))
        assertEquals(4 * source, StillTilePlanner.decoderMemory(ImageContainer.WEBP, true, source))
        assertEquals(2 * source, StillTilePlanner.decoderMemory(ImageContainer.HEIC, false, source))
    }
}
