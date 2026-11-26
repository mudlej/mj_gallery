package com.mudlej.mjgallery.media.edit

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StillStagesTest {
    private val width = 301
    private val height = 213
    private val source = StillGoldenCases.photo(width, height, 21)
    private val picture = PixelSize(width, height)
    private val orientations = (0..3).flatMap { listOf(EditOrientation(it, false), EditOrientation(it, true)) }
    private val tone = ToneColor(exposure = 15, contrast = 30, shadows = -20, saturation = 25, warmth = 10)
    private val finishes = listOf(EditFinish(vignette = 100), EditFinish(vignette = -100), EditFinish(vignette = 35),
        EditFinish(grain = 100, grainSeed = 3), EditFinish(grain = 20, grainSeed = Long.MIN_VALUE),
        EditFinish(vignette = -60, grain = 55, grainSeed = 12345))
    private val crops = listOf(EditCrop(0, 0, width, height), EditCrop(31, 7, 288, 199), EditCrop(150, 100, 151, 213))

    @Test fun `the preview equals the export at equal size for every built stage, crop and orientation`() {
        for (finish in finishes + EditFinish.NONE) for (crop in crops) for (orientation in orientations) {
            val recipe = EditRecipe(crop, orientation, if (finish.grain > 50) ToneColor() else tone, finish = finish)
            val preview = StillArrays.preview(source, width, height, recipe)
            val expected = StillArrays.oriented(StillArrays.crop(preview, crop), orientation)
            val actual = StillArrays.export(source, width, height, recipe, bandRows = 23, chunkPixels = 2_000)
            assertArrayEquals(expected.values, actual.values, "$finish $crop $orientation")
        }
    }

    @Test fun `bands and chunks of any height equal the whole picture`() {
        val recipe = EditRecipe(EditCrop(5, 3, 297, 210), EditOrientation(1, true), tone, finish = EditFinish(-40, 70, 99))
        val whole = StillArrays.export(source, width, height, recipe).values
        for (rows in listOf(1, 2, 3, 7, 64, 211, Int.MAX_VALUE)) for (chunk in listOf(1, 290, 293, 997, 4_000, 1 shl 20)) {
            assertArrayEquals(whole, StillArrays.export(source, width, height, recipe, rows, chunk).values, "$rows rows, $chunk")
        }
    }

    @Test fun `a neighbour stage and a base stage see the same pixels in every band as in the whole picture`() {
        val crop = EditCrop(12, 9, 290, 200)
        val recipe = EditRecipe(crop, tone = tone, finish = EditFinish(vignette = 50, grain = 40, grainSeed = 8))
        fun pipeline(halo: Int) = StillPipeline(picture, (StillPipeline(recipe, picture).stages + Blur(halo) + MeanShift(EditCrop(0, 0, width, height)))
            .sortedBy { it.slot })
        for (halo in listOf(1, 3, 6)) {
            val preview = StillArrays.preview(source, width, height, recipe, pipeline = pipeline(halo))
            val expected = StillArrays.crop(preview, crop).values
            for (rows in listOf(1, 5, 40, Int.MAX_VALUE)) for (chunk in listOf(278, 1_000, 1 shl 20)) {
                val actual = StillArrays.export(source, width, height, recipe, rows, chunk, pipeline(halo)).values
                assertArrayEquals(expected, actual, "halo $halo, $rows rows, $chunk")
            }
        }
    }

    @Test fun `a smaller preview stays within the stated bound of the export scaled down`() {
        val big = PixelSize(1200, 900)
        val smooth = IntArray(big.width * big.height) {
            val x = it % big.width
            val y = it / big.width
            -0x1000000 or ((60 + x * 140 / big.width) shl 16) or ((70 + y * 120 / big.height) shl 8) or (90 + (x + y) * 80 / (big.width + big.height))
        }
        val full = EditCrop(0, 0, big.width, big.height)
        for (k in listOf(2, 3, 4, 6)) {
            val reduced = box(smooth, big.width, big.height, k)
            val w = big.width / k
            val h = big.height / k
            for (recipe in listOf(EditRecipe(full, tone = tone), EditRecipe(full, finish = EditFinish(vignette = 100)),
                EditRecipe(full, finish = EditFinish(vignette = -100)), EditRecipe(EditCrop(100, 50, 1000, 880), tone = tone,
                    finish = EditFinish(vignette = 70)))) {
                val preview = StillArrays.preview(reduced, w, h, recipe, big).values
                val export = box(StillArrays.export(smooth, big.width, big.height, recipe.copy(crop = full, finish =
                    recipe.finish), pipeline = StillPipeline(recipe, big)).values, big.width, big.height, k)
                println("bound k=$k ${recipe.tone.isIdentity} ${recipe.finish.vignette} largest=${largest(preview, export)}")
                assertTrue(largest(preview, export) <= SMOOTH_BOUND, "$k $recipe ${largest(preview, export)}")
            }
            for (grain in listOf(30, 100)) {
                val recipe = EditRecipe(full, finish = EditFinish(grain = grain, grainSeed = 4242))
                val preview = StillArrays.preview(reduced, w, h, recipe, big).values
                val export = box(StillArrays.export(smooth, big.width, big.height, recipe).values, big.width, big.height, k)
                val previewSpread = spread(preview, reduced)
                val exportSpread = spread(export, reduced)
                println("grain k=$k g=$grain spread ${previewSpread / exportSpread} mean ${mean(preview, reduced) - mean(export, reduced)}")
                assertTrue(abs(previewSpread / exportSpread - 1) <= GRAIN_SPREAD_BOUND, "k $k grain $grain $previewSpread $exportSpread")
                assertTrue(abs(mean(preview, reduced) - mean(export, reduced)) <= GRAIN_MEAN_BOUND, "k $k grain $grain mean")
            }
        }
    }

    @Test fun `the preview's kept tables give the same pixels as computing them each time`() {
        val cache = StageCache()
        val crop = EditCrop(20, 10, 280, 200)
        for (step in listOf(10, -30, 90, 45)) for (at in listOf(crop, EditCrop(0, 0, width, height))) {
            val recipe = EditRecipe(at, tone = tone, finish = EditFinish(step, step.coerceAtLeast(0), 6))
            assertArrayEquals(StillArrays.preview(source, width, height, recipe).values,
                StillArrays.preview(source, width, height, recipe, cache = cache).values, "$step $at")
        }
        val reduced = PixelSize(width * 3, height * 3)
        val recipe = EditRecipe(EditCrop(0, 0, reduced.width, reduced.height), finish = EditFinish(-50, 60, 2))
        assertArrayEquals(StillArrays.preview(source, width, height, recipe, reduced).values,
            StillArrays.preview(source, width, height, recipe, reduced, cache = cache).values)
    }

    @Test fun `vignette follows the final frame and its sign`() {
        val grey = IntArray(width * height) { -0x1000000 or 0x808080 }
        val crop = EditCrop(40, 20, 260, 200)
        val dark = StillArrays.preview(grey, width, height, EditRecipe(crop, finish = EditFinish(vignette = 100))).values
        val light = StillArrays.preview(grey, width, height, EditRecipe(crop, finish = EditFinish(vignette = -100))).values
        val centre = 110 * width + 150
        val corner = 20 * width + 40
        assertEquals(grey[centre], dark[centre])
        assertEquals(grey[centre], light[centre])
        assertTrue((dark[corner] and 0xff) < 0x50, Integer.toHexString(dark[corner]))
        assertTrue((light[corner] and 0xff) > 0xb0, Integer.toHexString(light[corner]))
        assertEquals(grey[corner] ushr 24, dark[corner] ushr 24)
        val turned = StillArrays.preview(grey, width, height, EditRecipe(crop, EditOrientation(1, true), finish = EditFinish(vignette = 100)))
        assertArrayEquals(dark, turned.values)
    }

    @Test fun `grain depends on its seed and amount only, and a seed alone changes nothing`() {
        val crop = EditCrop(0, 0, width, height)
        fun render(finish: EditFinish, at: EditCrop = crop) = StillArrays.preview(source, width, height, EditRecipe(at, finish = finish)).values
        val first = render(EditFinish(grain = 50, grainSeed = 1))
        assertArrayEquals(first, render(EditFinish(grain = 50, grainSeed = 1), EditCrop(10, 10, 100, 100)))
        assertFalse(first.contentEquals(render(EditFinish(grain = 50, grainSeed = 2))))
        assertFalse(first.contentEquals(source))
        assertArrayEquals(source, render(EditFinish(grainSeed = 77)))
        assertTrue(StillPipeline(EditRecipe(crop, finish = EditFinish(grainSeed = 77)), picture).isEmpty)
        assertEquals(1.0, GrainStage.attenuation(1.0, 0.7))
        assertTrue(GrainStage.attenuation(4.0, 2.0) < GrainStage.attenuation(2.0, 2.0))
        val values = (0 until 20_000).map { GrainStage.lattice(5, it % 141, it / 141) }
        assertTrue(values.all { it >= -1.0 && it < 1.0 })
        assertTrue(abs(values.average()) < 0.02)
    }

    @Test fun `the preview key and the finish switch follow what the stages read`() {
        val base = EditRecipe(EditCrop(0, 0, 100, 80), tone = tone)
        val moved = base.copy(crop = EditCrop(5, 5, 90, 70), orientation = EditOrientation(1))
        assertEquals(StillPipeline.key(base, true), StillPipeline.key(moved, true))
        val vignette = base.copy(finish = EditFinish(vignette = 20))
        assertNotEquals(StillPipeline.key(vignette, true), StillPipeline.key(vignette.copy(crop = moved.crop), true))
        assertEquals(StillPipeline.key(vignette, true), StillPipeline.key(vignette.copy(orientation = EditOrientation(3, true)), true))
        assertEquals(StillPipeline.key(base, false), StillPipeline.key(vignette.copy(finish = EditFinish(-5, 9, 1)), false))
        val grain = base.copy(finish = EditFinish(grain = 10, grainSeed = 1))
        assertEquals(StillPipeline.key(grain, true), StillPipeline.key(grain.copy(crop = moved.crop), true))
        assertEquals(listOf(PictureSlot.TABLES, PictureSlot.VIGNETTE, PictureSlot.GRAIN),
            StillPipeline(base.copy(finish = EditFinish(1, 1, 1)), PixelSize(100, 80)).stages.map { it.slot })
        assertEquals(listOf(PictureSlot.TABLES), StillPipeline(base.copy(finish = EditFinish(1, 1, 1)), PixelSize(100, 80), false).stages.map { it.slot })
        assertTrue(PICTURE_STAGES.zipWithNext().all { (a, b) -> a.slot < b.slot })
        assertTrue(STILL_BUILT_PARTS == setOf(EditPart.WARP, EditPart.DETAIL, EditPart.FINISH, EditPart.HIDES, EditPart.MARKS))
    }

    @Test fun `per-pixel stages add almost nothing to the export memory and a halo is charged`() {
        val recipe = EditRecipe(EditCrop(0, 0, 12_000, 9_000), tone = tone, finish = EditFinish(80, 60, 5))
        val pipeline = StillPipeline(recipe, PixelSize(12_000, 9_000))
        assertTrue(pipeline.perPixel)
        assertEquals(0, pipeline.memory.halo)
        assertTrue(pipeline.memory.bytes(12_000) < 2L shl 20, "${pipeline.memory}")
        val read = StillSourceRead.Bands(16L shl 20)
        assertEquals(stillExportMemory(108_000_000, StillOutput.JPEG, read),
            stillExportMemory(108_000_000, StillOutput.JPEG, read, StageMemory.NONE, 12_000))
        val halo = StageMemory(halo = 8)
        assertTrue(halo.bytes(12_000) >= 4L * 2 * 8 * 12_000)
        assertTrue(StageMemory(base = 5).bytes(100) == 5L && StageMemory(tiles = 7).bytes(100) == 7L)
        assertFalse(StillPipeline(picture, listOf(Blur(2))).perPixel)
    }

    private class Blur(private val radius: Int) : NeighbourStage {
        override val slot = PictureSlot.SHARPNESS
        override fun halo(step: Double) = radius
        override suspend fun filter(input: IntArray, output: IntArray, frame: StageFrame, inner: EditCrop) {
            val w = frame.width
            for (y in inner.top until inner.bottom) for (x in inner.left until inner.right) {
                var sum = 0
                var count = 0
                for (dy in -radius..radius) for (dx in -radius..radius) {
                    sum += input[min(frame.height - 1, max(0, y + dy)) * w + min(w - 1, max(0, x + dx))] and 0xff
                    count++
                }
                output[y * w + x] = (input[y * w + x] and 0xffffff00.toInt()) or (sum / count)
            }
        }
    }

    private class MeanShift(override val area: EditCrop) : BaseStage {
        override val slot = PictureSlot.CLARITY
        override val baseBytes = 16L
        private var shift = 0

        private inner class Mean : StageBase {
            override val key = Unit
            var sum = 0L
            var count = 0L
            override fun collect(pixels: IntArray, frame: StageFrame, inner: EditCrop) {
                for (y in inner.top until inner.bottom) for (x in inner.left until inner.right) { sum += (pixels[y * frame.width + x] shr 8) and 0xff; count++ }
            }
            override fun complete() = Unit
        }

        override fun base(area: EditCrop): StageBase = Mean()
        override fun adopt(base: StageBase) { shift = (128 - (base as Mean).sum / base.count).toInt() }
        override fun on(frame: StageFrame) = StageRows { pixels, from, to ->
            for (i in from * frame.width until to * frame.width) {
                val g = (((pixels[i] shr 8) and 0xff) + shift).coerceIn(0, 255)
                pixels[i] = (pixels[i] and 0xffff00ff.toInt()) or (g shl 8)
            }
        }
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

    private fun largest(a: IntArray, b: IntArray): Int = a.indices.maxOf { i ->
        maxOf(abs(((a[i] shr 16) and 0xff) - ((b[i] shr 16) and 0xff)), abs(((a[i] shr 8) and 0xff) - ((b[i] shr 8) and 0xff)),
            abs((a[i] and 0xff) - (b[i] and 0xff)))
    }

    private fun spread(values: IntArray, base: IntArray): Double {
        val d = values.indices.map { ((values[it] shr 8) and 0xff) - ((base[it] shr 8) and 0xff).toDouble() }
        val m = d.average()
        return kotlin.math.sqrt(d.sumOf { (it - m) * (it - m) } / d.size)
    }

    private fun mean(values: IntArray, base: IntArray): Double =
        values.indices.map { ((values[it] shr 8) and 0xff) - ((base[it] shr 8) and 0xff).toDouble() }.average()

    private companion object {
        const val SMOOTH_BOUND = 2
        const val GRAIN_SPREAD_BOUND = 0.15
        const val GRAIN_MEAN_BOUND = 0.25
    }
}
