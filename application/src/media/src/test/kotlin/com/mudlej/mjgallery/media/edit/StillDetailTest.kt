package com.mudlej.mjgallery.media.edit

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StillDetailTest {
    private val width = 301
    private val height = 213
    private val source = StillGoldenCases.photo(width, height, 31)
    private val picture = PixelSize(width, height)
    private val details = listOf(EditDetail(noiseReduction = 70), EditDetail(sharpness = 80), EditDetail(clarity = 90),
        EditDetail(clarity = -60), EditDetail(sharpness = 100, clarity = 100, noiseReduction = 100), EditDetail(35, -25, 15))
    private val crops = listOf(EditCrop(0, 0, width, height), EditCrop(31, 7, 288, 199), EditCrop(150, 100, 151, 213))
    private val tone = ToneColor(contrast = 20, saturation = 15)

    private fun scene(w: Int, h: Int, seed: Int = 5): IntArray {
        val random = Random(seed)
        return IntArray(w * h) {
            val x = it % w
            val y = it / w
            val edge = if ((x / 97 + y / 71) % 2 == 0) 40 else 0
            val r = (110 + 70 * kotlin.math.sin(x / 41.0) * kotlin.math.cos(y / 53.0) + edge + random.nextInt(-10, 11)).toInt()
            val g = (x * 200 / w + 20 + random.nextInt(-10, 11)).coerceIn(0, 255)
            val b = (90 + 50 * kotlin.math.sin((x + y) / 37.0) + edge / 2 + random.nextInt(-10, 11)).toInt()
            -0x1000000 or (r.coerceIn(0, 255) shl 16) or (g shl 8) or b.coerceIn(0, 255)
        }
    }

    private fun inside(w: Int, h: Int, warp: EditWarp): EditCrop =
        CropFrame(w, h, EditCrop(0, 0, w, h), bounds = PictureWarp.of(warp, w, h)?.edges.orEmpty()).fitted().rect

    @Test fun `the preview equals the export at equal size for each filter, crop and orientation`() {
        for (detail in details) for (crop in crops) for (turns in listOf(0, 1, 3)) {
            val orientation = EditOrientation(turns, turns == 1)
            val recipe = EditRecipe(crop, orientation, tone, detail = detail, finish = EditFinish(vignette = 20))
            val preview = StillArrays.preview(source, width, height, recipe)
            val expected = StillArrays.oriented(StillArrays.crop(preview, crop), orientation)
            val actual = StillArrays.export(source, width, height, recipe, bandRows = 29, chunkPixels = 2_000)
            assertArrayEquals(expected.values, actual.values, "$detail $crop $orientation")
        }
    }

    @Test fun `bands and chunks of any size equal the whole picture, with and without a warp`() {
        for (warp in listOf(EditWarp.NONE, EditWarp(123, 0, 0), EditWarp(-200, 60, -40))) for (detail in details) {
            val crop = if (warp.isIdentity) EditCrop(5, 3, 297, 210) else inside(width, height, warp)
            val recipe = EditRecipe(crop, EditOrientation(1, true), tone, warp = warp, detail = detail)
            val whole = StillArrays.export(source, width, height, recipe).values
            for (rows in listOf(1, 2, 7, 40, Int.MAX_VALUE)) for (chunk in listOf(1, 290, 997, 1 shl 20)) {
                assertArrayEquals(whole, StillArrays.export(source, width, height, recipe, rows, chunk).values, "$warp $detail $rows rows, $chunk")
            }
            val preview = StillArrays.preview(source, width, height, recipe)
            assertArrayEquals(whole, StillArrays.oriented(StillArrays.crop(preview, crop), recipe.orientation).values, "preview $warp $detail")
        }
    }

    @Test fun `transparent pixels are left out of the sums and keep their place`() {
        val random = Random(9)
        val alpha = IntArray(width * height) {
            val x = it % width
            val y = it / width
            when {
                x in 60..120 && y in 40..90 -> random.nextInt() and 0x00ffffff
                (x + y) % 13 == 0 -> (source[it] and 0x00ffffff) or (0x80 shl 24)
                else -> source[it]
            }
        }
        for (detail in details) {
            val recipe = EditRecipe(EditCrop(10, 10, 290, 200), detail = detail)
            val preview = StillArrays.preview(alpha, width, height, recipe)
            val export = StillArrays.export(alpha, width, height, recipe, bandRows = 17, chunkPixels = 1_200)
            assertArrayEquals(StillArrays.crop(preview, recipe.crop).values, export.values.map { if (it ushr 24 == 0) 0 else it }.toIntArray(), "$detail")
            val noise = alpha.copyOf()
            for (y in 40..90) for (x in 60..120) noise[y * width + x] = Random(y * 1000 + x).nextInt() and 0x00ffffff
            assertArrayEquals(export.values.map { if (it ushr 24 == 0) 0 else it }.toIntArray(),
                StillArrays.export(noise, width, height, recipe).values.map { if (it ushr 24 == 0) 0 else it }.toIntArray(),
                "hidden colours leak $detail")
        }
    }

    @Test fun `a constant picture stays constant at every scale`() {
        val w = 640
        val h = 480
        val grey = IntArray(w * h) { -0x1000000 or 0x7a5c33 }
        for (detail in details) for (scale in listOf(1, 2, 3, 5)) {
            val big = PixelSize(w * scale, h * scale)
            val recipe = EditRecipe(EditCrop(0, 0, big.width, big.height), detail = detail)
            assertTrue(StillArrays.preview(grey, w, h, recipe, big).values.all { it == grey[0] }, "$detail at 1/$scale")
        }
        val recipe = EditRecipe(EditCrop(0, 0, w, h), detail = details[4])
        assertTrue(StillArrays.export(grey, w, h, recipe, bandRows = 50).values.all { it == grey[0] })
    }

    @Test fun `noise reduction lowers noise, sharpness and clarity raise local contrast, negative clarity lowers it`() {
        val w = 600
        val h = 400
        val pictureOf = scene(w, h)
        val full = EditCrop(0, 0, w, h)
        fun render(detail: EditDetail) = StillArrays.preview(pictureOf, w, h, EditRecipe(full, detail = detail)).values
        val plain = render(EditDetail.NONE)
        val denoised = render(EditDetail(noiseReduction = 60))
        val sharp = render(EditDetail(sharpness = 70))
        val clear = render(EditDetail(clarity = 80))
        val soft = render(EditDetail(clarity = -80))
        println("fine roughness: plain ${roughness(plain, w, h)} denoised ${roughness(denoised, w, h)} sharp ${roughness(sharp, w, h)}")
        assertTrue(roughness(denoised, w, h) < 0.6 * roughness(plain, w, h))
        assertTrue(roughness(sharp, w, h) > 1.3 * roughness(plain, w, h))
        val local = localContrast(plain, w, h)
        println("local contrast: plain $local clear ${localContrast(clear, w, h)} soft ${localContrast(soft, w, h)}")
        assertTrue(localContrast(clear, w, h) > 1.1 * local)
        assertTrue(localContrast(soft, w, h) < 0.95 * local)
        assertEquals(mean(plain), mean(denoised), 0.5)
        assertEquals(mean(plain), mean(sharp), 0.5)
    }

    @Test fun `a smaller preview stays within the stated bound of the export scaled down`() {
        val w = 2400
        val h = 1800
        val big = scene(w, h, 17)
        val full = EditCrop(0, 0, w, h)
        val report = StringBuilder()
        for (detail in listOf(EditDetail(noiseReduction = 100), EditDetail(sharpness = 100), EditDetail(clarity = 100),
            EditDetail(clarity = -100), EditDetail(100, 100, 100))) {
            val recipe = EditRecipe(full, detail = detail)
            val export = StillArrays.export(big, w, h, recipe).values
            for (k in listOf(2, 3, 4)) {
                val preview = StillArrays.preview(box(big, w, h, k), w / k, h / k, recipe, PixelSize(w, h)).values
                val expected = box(export, w, h, k)
                val plain = box(big, w, h, k)
                val (largest, average) = error(preview, expected, w / k, h / k, 4)
                val (effectLargest, effectAverage) = error(expected, plain, w / k, h / k, 4)
                report.append("$detail 1/$k largest $largest mean ${"%.2f".format(average)} (effect largest $effectLargest mean ${"%.2f".format(effectAverage)})\n")
                assertTrue(largest <= LARGEST_BOUND && average <= MEAN_BOUND, "$detail 1/$k largest $largest mean $average")
            }
        }
        println(report)
    }

    @Test fun `the export memory charges the filters' rows, the larger chunks and the clarity base`() {
        val size = PixelSize(12_000, 9_000)
        val recipe = EditRecipe(EditCrop(0, 0, size.width, size.height), detail = EditDetail(100, 100, 100))
        val pipeline = StillPipeline(recipe, size)
        val memory = pipeline.memory
        println("108 MP detail memory: halo ${memory.halo}, base ${memory.base}, tiles ${memory.tiles shr 20} MiB, " +
            "total ${memory.bytes(size.width) shr 20} MiB, chunk ${StillTilePlanner.chunkPixels(memory.halo, size.width)} px")
        assertEquals(2 * 9 + 6, memory.halo)
        assertTrue(memory.base in 1..(1L shl 20))
        assertTrue(memory.tiles > 0 && memory.bytes(size.width) < 160L shl 20, "$memory")
        assertTrue(StillTilePlanner.chunkPixels(memory.halo, size.width) >= 8 * memory.halo * size.width)
        assertTrue(StillTilePlanner.chunkPixels(0, size.width) == StillTilePlanner.CHUNK_PIXELS)
        assertTrue(!pipeline.perPixel && pipeline.bases.size == 1)
        val area = (pipeline.bases.single()).area
        assertEquals(EditCrop(0, 0, size.width, size.height), area)
        val cropped = StillPipeline(recipe.copy(crop = EditCrop(3000, 2000, 4000, 3000)), size).bases.single().area
        val cell = ClarityStage.cell(size)
        assertTrue(cropped.left <= 3000 - 2 * cell && cropped.right >= 4000 + 2 * cell && cropped.width < 1000 + 6 * cell, "$cropped")
    }

    @Test fun `the preview key and the parts follow the detail values`() {
        val base = EditRecipe(EditCrop(0, 0, 100, 80))
        val detail = base.copy(detail = EditDetail(10, 20, 30))
        assertEquals(StillPipeline.preColourKey(detail), StillPipeline.preColourKey(detail.copy(crop = EditCrop(4, 4, 90, 70), tone = tone)))
        assertTrue(StillPipeline.preColourKey(detail) != StillPipeline.preColourKey(detail.copy(detail = EditDetail(10, 21, 30))))
        assertEquals(listOf(PictureSlot.NOISE, PictureSlot.SHARPNESS, PictureSlot.CLARITY),
            StillPipeline(detail, PixelSize(100, 80)).stages.map { it.slot })
        assertTrue(StillPipeline(base.copy(detail = EditDetail.NONE), PixelSize(100, 80)).isEmpty)
        assertEquals(null, stillRecipeRefusal(detail))
        assertEquals(2, NoiseStage.radius(PixelSize(3000, 2000)).toInt())
        assertEquals(1.0, SharpnessStage.radius(PixelSize(1200, 900)))
    }

    @Test fun `the box with a fractional radius moves smoothly and sums exactly`() {
        val w = 37
        val h = 23
        val values = IntArray(w * h) { (it * 7919) % 1000 }
        for (radius in listOf(0.0, 0.3, 1.0, 1.5, 2.94, 6.0)) {
            val box = BoxRadius.of(radius)
            val sums = BoxSums(w, h, 1, box) { row, into, offset -> System.arraycopy(values, row * w, into, offset, w) }
            sums.begin(0)
            for (y in 0 until h) {
                val s = sums.next()
                for (x in 0 until w) {
                    var expected = 0L
                    for (dy in -box.reach..box.reach) for (dx in -box.reach..box.reach) {
                        val wy = if (abs(dy) <= box.whole) 16 else box.part
                        val wx = if (abs(dx) <= box.whole) 16 else box.part
                        expected += wx.toLong() * wy * values[(y + dy).coerceIn(0, h - 1) * w + (x + dx).coerceIn(0, w - 1)]
                    }
                    assertEquals(expected, s[x], "radius $radius at $x, $y")
                }
            }
        }
        assertEquals(BoxRadius.MAX_WHOLE, BoxRadius.of(100.0).whole)
    }

    private fun roughness(values: IntArray, w: Int, h: Int): Double {
        var total = 0.0
        var count = 0
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val g = (values[y * w + x] shr 8) and 0xff
            val n = ((values[y * w + x - 1] shr 8 and 0xff) + (values[y * w + x + 1] shr 8 and 0xff) +
                (values[(y - 1) * w + x] shr 8 and 0xff) + (values[(y + 1) * w + x] shr 8 and 0xff)) / 4.0
            total += (g - n) * (g - n)
            count++
        }
        return sqrt(total / count)
    }

    private fun localContrast(values: IntArray, w: Int, h: Int): Double {
        val cell = 24
        var total = 0.0
        var count = 0
        for (cy in 0 until h / cell) for (cx in 0 until w / cell) {
            val lumas = (0 until cell * cell).map { val p = values[(cy * cell + it / cell) * w + cx * cell + it % cell]; luma64(p) / 64.0 }
            val m = lumas.average()
            total += sqrt(lumas.sumOf { (it - m) * (it - m) } / lumas.size)
            count++
        }
        return total / count
    }

    private fun mean(values: IntArray) = values.map { luma64(it) / 64.0 }.average()

    private fun error(a: IntArray, b: IntArray, w: Int, h: Int, margin: Int): Pair<Int, Double> {
        var largest = 0
        var total = 0L
        var count = 0
        for (y in margin until h - margin) for (x in margin until w - margin) for (shift in intArrayOf(0, 8, 16)) {
            val d = abs(((a[y * w + x] shr shift) and 0xff) - ((b[y * w + x] shr shift) and 0xff))
            largest = max(largest, d)
            total += d
            count++
        }
        return largest to total.toDouble() / count
    }

    private fun box(values: IntArray, w: Int, h: Int, k: Int): IntArray {
        val ow = w / k
        val oh = h / k
        return IntArray(ow * oh) { index ->
            val ox = index % ow
            val oy = index / ow
            var r = 0
            var g = 0
            var b = 0
            for (y in oy * k until oy * k + k) for (x in ox * k until ox * k + k) {
                val p = values[y * w + x]
                r += (p shr 16) and 0xff
                g += (p shr 8) and 0xff
                b += p and 0xff
            }
            val n = k * k
            -0x1000000 or (((r + n / 2) / n) shl 16) or (((g + n / 2) / n) shl 8) or ((b + n / 2) / n)
        }
    }

    private companion object {
        const val LARGEST_BOUND = 16
        const val MEAN_BOUND = 2.0
    }
}
