package com.mudlej.mjgallery.media.edit

import kotlin.math.abs
import kotlin.math.max
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StillWarpTest {
    private val warps = listOf(EditWarp(123, 0, 0), EditWarp(-450, 0, 0), EditWarp(0, 100, 0), EditWarp(0, 0, -100),
        EditWarp(450, -100, 100), EditWarp(-37, 41, -63))

    private fun resample(warp: PictureWarp, pixels: IntArray, width: Int, height: Int, clear: Boolean = false): IntArray = runBlocking {
        IntArray(width * height).also {
            WarpResampler.run(warp, WarpTaps(pixels, width, height), StageFrame.exact(EditCrop(0, 0, width, height), PixelSize(width, height),
                EditCrop(0, 0, width, height)), it, clear)
        }
    }

    private fun inside(width: Int, height: Int, warp: EditWarp): EditCrop =
        CropFrame(width, height, EditCrop(0, 0, width, height), bounds = PictureWarp.of(warp, width, height)?.edges.orEmpty()).fitted().rect

    private fun smooth(width: Int, height: Int): IntArray = IntArray(width * height) {
        val x = it % width
        val y = it / width
        val r = (128 + 90 * kotlin.math.sin(x / 23.0) * kotlin.math.cos(y / 31.0)).toInt()
        val g = (x * 255 / width + y * 40 / height).coerceIn(0, 255)
        val b = (100 + 60 * kotlin.math.sin((x + y) / 17.0)).toInt()
        -0x1000000 or (r shl 16) or (g shl 8) or b
    }

    @Test fun `bicubic weights have the known values and copy at whole pixels`() {
        assertArrayEquals(floatArrayOf(0f, 1f, 0f, 0f), FloatArray(4) { WarpResampler.weight(0, it) })
        assertArrayEquals(floatArrayOf(-0.0625f, 0.5625f, 0.5625f, -0.0625f), FloatArray(4) { WarpResampler.weight(128, it) })
        for (phase in 0..256) assertEquals(1f, (0..3).sumOf { WarpResampler.weight(phase, it).toDouble() }.toFloat(), 1e-6f)
    }

    @Test fun `an identity warp equals the exact copy bit for bit, with and without transparency`() {
        val random = Random(1)
        val width = 97
        val height = 61
        val opaque = StillGoldenCases.photo(width, height, 3)
        val alpha = IntArray(width * height) { random.nextInt() }
        val identity = PictureWarp(EditWarp.NONE, width, height)
        assertArrayEquals(opaque, resample(identity, opaque, width, height))
        assertArrayEquals(alpha.map { if (it ushr 24 == 0) 0 else it }.toIntArray(),
            resample(identity, alpha, width, height).mapIndexed { i, v -> if (alpha[i] ushr 24 == 0) 0 else v }.toIntArray())
    }

    @Test fun `a constant stays constant and a linear ramp is reproduced under every warp`() {
        val width = 160
        val height = 120
        val constant = IntArray(width * height) { -0x1000000 or 0x7f3a19 }
        val ramp = IntArray(width * height) { -0x1000000 or ((it % width) shl 8) or (it / width) }
        for (edit in warps) {
            val warp = checkNotNull(PictureWarp.of(edit, width, height))
            assertTrue(resample(warp, constant, width, height).all { it == constant[0] }, "constant $edit")
            val out = resample(warp, ramp, width, height)
            val crop = inside(width, height, edit)
            var largest = 0.0
            for (y in crop.top until crop.bottom) for (x in crop.left until crop.right) {
                val point = checkNotNull(warp.toSource(x + 0.5, y + 0.5))
                if (point.x < 2.5 || point.y < 2.5 || point.x > width - 2.5 || point.y > height - 2.5) continue
                val pixel = out[y * width + x]
                largest = max(largest, abs(((pixel shr 8) and 0xff) - (point.x - 0.5)))
                largest = max(largest, abs((pixel and 0xff) - (point.y - 0.5)))
            }
            assertTrue(largest <= 0.51, "ramp $edit off by $largest")
        }
    }

    @Test fun `a quarter turn in one step is exact and in two 45 degree steps within a small error`() {
        val side = 181
        val source = smooth(side, side)
        val once = resample(PictureWarp(EditWarp(900, 0, 0), side, side), source, side, side)
        assertArrayEquals(EditGeometry.orient(source, side, side, EditOrientation(1)), once)
        val half = PictureWarp(EditWarp(450, 0, 0), side, side)
        val twice = resample(half, resample(half, source, side, side), side, side)
        var largest = 0
        var total = 0L
        var count = 0
        val centre = side / 2.0
        for (y in 0 until side) for (x in 0 until side) {
            if ((x + 0.5 - centre) * (x + 0.5 - centre) + (y + 0.5 - centre) * (y + 0.5 - centre) > (side / 2.0 - 4) * (side / 2.0 - 4)) continue
            for (shift in intArrayOf(0, 8, 16)) {
                val d = abs(((once[y * side + x] shr shift) and 0xff) - ((twice[y * side + x] shr shift) and 0xff))
                largest = max(largest, d)
                total += d
                count++
            }
        }
        val mean = total.toDouble() / count
        println("quarter turn in two steps: largest $largest, mean $mean")
        assertTrue(largest <= 6 && mean <= 0.6, "largest $largest mean $mean")
    }

    @Test fun `bands and tiles equal the whole and the full-size preview equals the export`() {
        val width = 257
        val height = 193
        val source = StillGoldenCases.photo(width, height, 11)
        for ((index, edit) in warps.withIndex()) {
            val orientation = EditOrientation(index % 4, index % 2 == 1)
            val recipe = EditRecipe(inside(width, height, edit), orientation, ToneColor(contrast = 30), warp = edit,
                finish = EditFinish(vignette = 30))
            val whole = StillArrays.export(source, width, height, recipe)
            val banded = StillArrays.export(source, width, height, recipe, bandRows = 23, chunkPixels = 1_500)
            assertArrayEquals(whole.values, banded.values, "bands $edit")
            val preview = StillArrays.preview(source, width, height, recipe)
            val shown = StillArrays.oriented(StillArrays.crop(preview, recipe.crop), orientation)
            assertArrayEquals(whole.values, shown.values, "preview $edit")
        }
    }

    @Test fun `the preview at a smaller size stays within a small error of the reduced export`() {
        val width = 960
        val height = 720
        val source = smooth(width, height)
        for (factor in listOf(2, 3, 4)) for (edit in warps) {
            val recipe = EditRecipe(EditCrop(0, 0, width, height), warp = edit)
            val exported = StillArrays.export(source, width, height, recipe.copy(crop = EditCrop(0, 0, width, height)))
            val small = box(source, width, height, factor)
            val preview = StillArrays.preview(small, width / factor, height / factor, recipe, PixelSize(width, height))
            val expected = box(exported.values, width, height, factor)
            val crop = inside(width, height, edit)
            var largest = 0
            var total = 0L
            var count = 0
            for (y in (crop.top + factor * 3) / factor until (crop.bottom - factor * 3) / factor) {
                for (x in (crop.left + factor * 3) / factor until (crop.right - factor * 3) / factor) {
                    val a = preview.values[y * (width / factor) + x]
                    val b = expected[y * (width / factor) + x]
                    for (shift in intArrayOf(0, 8, 16)) {
                        val d = abs(((a shr shift) and 0xff) - ((b shr shift) and 0xff))
                        largest = max(largest, d)
                        total += d
                        count++
                    }
                }
            }
            val mean = total.toDouble() / count
            assertTrue(largest <= 8 && mean <= 1.0, "1/$factor $edit largest $largest mean $mean")
        }
    }

    @Test fun `outside the source the preview is transparent and the export never reaches there`() {
        val width = 200
        val height = 150
        val warp = checkNotNull(PictureWarp.of(EditWarp(300, 50, 0), width, height))
        val out = resample(warp, smooth(width, height), width, height, clear = true)
        assertEquals(0, out[0])
        assertEquals(-0x1000000, out[(height / 2) * width + width / 2] and -0x1000000)
        val crop = inside(width, height, warp.warp)
        assertTrue(warp.contains(crop))
        for (y in crop.top until crop.bottom) for (x in crop.left until crop.right) assertTrue(out[y * width + x] != 0)
    }

    @Test fun `warped bands fit the band budget and cover the frame once`() {
        val width = 12_000
        val height = 9_000
        for (edit in listOf(EditWarp(450, 0, 0), EditWarp(0, 100, 100), EditWarp(450, 100, -100))) {
            val geometry = PictureGeometry.of(EditRecipe(EditCrop(0, 0, width, height), warp = edit), width, height)
            val crop = inside(width, height, edit)
            for (budget in listOf(1L shl 20, 4L shl 20, 64L shl 20)) {
                val bands = StillTilePlanner.warpBands(crop, geometry, width, height, EditOrientation(), budget, 0, 16, true)
                assertEquals(crop.width.toLong() * crop.height, bands.sumOf { it.width.toLong() * it.height }, "cover $edit")
                for (band in bands) {
                    val area = geometry.sourceArea(band)
                    assertTrue(minOf(width.toLong(), area.width + 34L) * minOf(height.toLong(), area.height + 34L) <= budget,
                        "budget $edit $budget $band")
                    assertTrue(band.left >= crop.left && band.right <= crop.right && band.top >= crop.top && band.bottom <= crop.bottom)
                }
                val chunks = bands.flatMap { StillTilePlanner.warpChunks(it) }
                assertTrue(chunks.all { it.width * it.height <= StillTilePlanner.CHUNK_PIXELS })
                val taps = chunks.maxOf { geometry.sourceArea(it).let { a -> a.width.toLong() * a.height } }
                println("$edit budget ${budget shr 20} MP: ${bands.size} regions, largest chunk source ${taps / 1000} k pixels")
                assertTrue(taps <= 4L shl 20, "chunk source $taps")
            }
        }
    }

    @Test fun `the gain map is carried through the same warp`() {
        val map = GainPlane(80, 60, 1, IntArray(80 * 60) { (it % 80) * 3 })
        val warp = checkNotNull(PictureWarp.of(EditWarp(200, 30, 0), 320, 240))
        val crop = inside(320, 240, warp.warp)
        val carried = GainMapResampler.carry(map, 320, 240, crop, EditOrientation(), warp)
        assertEquals(GainMapResampler.span(crop.width, 320, 80), carried.width)
        for (y in 0 until carried.height) for (x in 0 until carried.width) {
            val point = checkNotNull(warp.toSource(crop.left + (x + 0.5) * crop.width / carried.width, crop.top + (y + 0.5) * crop.height / carried.height))
            val expected = ((point.x * 80 / 320 - 0.5).coerceIn(0.0, 79.0)) * 3
            assertEquals(expected, (carried.pixels[y * carried.width + x] and 0xff).toDouble(), 1.0)
        }
        assertArrayEquals(GainMapResampler.carry(map, 320, 240, crop, EditOrientation(1)).pixels,
            GainMapResampler.carry(map, 320, 240, crop, EditOrientation(1), null).pixels)
    }

    @Test fun `the memory check adds the warp's largest chunk source`() {
        val read = StillSourceRead.Bands(8L shl 20)
        assertEquals(stillExportMemory(1_000_000, StillOutput.JPEG, read) + 4 * 2_000_000L,
            stillExportMemory(1_000_000, StillOutput.JPEG, read, warpTaps = 2_000_000))
    }

    private fun box(pixels: IntArray, width: Int, height: Int, factor: Int): IntArray {
        val w = width / factor
        val h = height / factor
        return IntArray(w * h) { index ->
            val x0 = index % w * factor
            val y0 = index / w * factor
            var r = 0
            var g = 0
            var b = 0
            for (dy in 0 until factor) for (dx in 0 until factor) {
                val p = pixels[(y0 + dy) * width + x0 + dx]
                r += (p shr 16) and 0xff
                g += (p shr 8) and 0xff
                b += p and 0xff
            }
            val n = factor * factor
            -0x1000000 or ((r + n / 2) / n shl 16) or ((g + n / 2) / n shl 8) or ((b + n / 2) / n)
        }
    }
}
