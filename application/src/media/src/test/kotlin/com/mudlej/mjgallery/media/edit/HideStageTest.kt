package com.mudlej.mjgallery.media.edit

import kotlin.math.abs
import kotlin.math.max
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HideStageTest {
    private val width = 301
    private val height = 213
    private val source = StillGoldenCases.photo(width, height, 41)
    private val picture = PixelSize(width, height)
    private val tone = ToneColor(contrast = 25, saturation = -20)
    private val finish = EditFinish(vignette = 35, grain = 30, grainSeed = 77)

    private fun area(id: Long, style: HideStyle, l: Float, t: Float, r: Float, b: Float, shape: EditShape = EditShape.RECTANGLE,
        strength: Int = 0, color: Int = OPAQUE_BLACK) = HideArea(id, shape, ImageRect(l, t, r, b), style, strength, color)

    private val sets = listOf(
        listOf(area(1, HideStyle.REDACT, 20f, 30f, 120f, 90f)),
        listOf(area(1, HideStyle.PIXELATE, 40.5f, 20f, 200f, 150f, EditShape.ELLIPSE, 30)),
        listOf(area(1, HideStyle.BLUR, 0f, 0f, 160f, 213f)),
        listOf(area(1, HideStyle.REDACT, 100f, 60f, 180f, 140f, EditShape.ELLIPSE, color = -1),
            area(2, HideStyle.PIXELATE, 60f, 40f, 250f, 120f, strength = 100), area(3, HideStyle.BLUR, 150f, 90f, 301f, 213f, EditShape.ELLIPSE, 60),
            area(4, HideStyle.REDACT, 10f, 150f, 70f, 205f, color = 0xff808080.toInt())),
    )
    private val crops = listOf(EditCrop(0, 0, width, height), EditCrop(31, 7, 288, 199), EditCrop(150, 100, 151, 213))

    private fun inside(warp: EditWarp): EditCrop =
        CropFrame(width, height, EditCrop(0, 0, width, height), bounds = PictureWarp.of(warp, width, height)?.edges.orEmpty()).fitted().rect

    @Test fun `the preview equals the export at equal size for each style, crop and orientation`() {
        for (hides in sets) for (crop in crops) for (turns in listOf(0, 1, 3)) {
            val orientation = EditOrientation(turns, turns == 3)
            val recipe = EditRecipe(crop, orientation, tone, finish = finish, hides = hides, detail = EditDetail(sharpness = 40))
            val preview = StillArrays.preview(source, width, height, recipe)
            val expected = StillArrays.oriented(StillArrays.crop(preview, crop), orientation)
            val actual = StillArrays.export(source, width, height, recipe, bandRows = 23, chunkPixels = 1_500)
            assertArrayEquals(expected.values, actual.values, "$hides $crop $orientation")
        }
    }

    @Test fun `bands and chunks of any size equal the whole picture, with and without a warp`() {
        for (warp in listOf(EditWarp.NONE, EditWarp(123, 0, 0), EditWarp(-200, 60, -40))) for (hides in sets) {
            val crop = if (warp.isIdentity) EditCrop(5, 3, 297, 210) else inside(warp)
            val recipe = EditRecipe(crop, EditOrientation(1, true), tone, warp = warp, hides = hides,
                detail = EditDetail(noiseReduction = 50, clarity = 30), finish = finish)
            val whole = StillArrays.export(source, width, height, recipe).values
            for (rows in listOf(1, 7, 40, Int.MAX_VALUE)) for (chunk in listOf(1, 290, 1 shl 20)) {
                assertArrayEquals(whole, StillArrays.export(source, width, height, recipe, rows, chunk).values, "$warp $hides $rows rows, $chunk")
            }
            val preview = StillArrays.preview(source, width, height, recipe)
            assertArrayEquals(whole, StillArrays.oriented(StillArrays.crop(preview, crop), recipe.orientation).values, "preview $warp $hides")
        }
    }

    @Test fun `a redacted area is exactly its colour after light, colour, vignette, grain and detail`() {
        val colors = listOf(OPAQUE_BLACK, -1, 0xff808080.toInt())
        for (color in colors) for (shape in EditShape.entries) {
            val hide = area(1, HideStyle.REDACT, 33.5f, 21f, 190f, 160.25f, shape, color = color)
            val recipe = EditRecipe(EditCrop(0, 0, width, height), tone = tone, finish = finish, detail = EditDetail(50, 50, 50), hides = listOf(hide))
            val out = StillArrays.export(source, width, height, recipe, bandRows = 17).values
            val place = HidePlace(hide, picture, null)
            var inside = 0
            for (y in 0 until height) for (x in 0 until width) {
                if (place.contains(x + 0.5, y + 0.5)) {
                    inside++
                    assertEquals(color, out[y * width + x], "$shape at $x, $y")
                }
            }
            assertTrue(inside > 10_000)
            assertEquals(StillArrays.export(source, width, height, recipe.copy(hides = emptyList())).values.filterIndexed { i, _ ->
                !place.contains(i % width + 0.5, i / width + 0.5)
            }, out.filterIndexed { i, _ -> !place.contains(i % width + 0.5, i / width + 0.5) })
        }
    }

    @Test fun `an ellipse redact fills exactly its own ellipse and leaves every other pixel, in every orientation`() {
        val w = 200
        val h = 120
        val photo = StillGoldenCases.photo(w, h, 17)
        val hide = HideArea(1, EditShape.ELLIPSE, ImageRect(40f, 20f, 160f, 90f), HideStyle.REDACT)
        for (turns in 0..3) for (mirrored in listOf(false, true)) {
            val orientation = EditOrientation(turns, mirrored)
            val recipe = EditRecipe(EditCrop(0, 0, w, h), orientation, hides = listOf(hide))
            val out = StillArrays.export(photo, w, h, recipe, bandRows = 19).values
            val bare = StillArrays.export(photo, w, h, recipe.copy(hides = emptyList()), bandRows = 19).values
            val shown = EditGeometry.displaySize(w, h, orientation)
            var inside = 0
            var outside = 0
            for (y in 0 until shown.height) for (x in 0 until shown.width) {
                val source = EditGeometry.toSource(x + 0.5, y + 0.5, w, h, orientation)
                val u = (source.x - 100.0) / 60.0
                val v = (source.y - 55.0) / 35.0
                val d = u * u + v * v
                val value = out[y * shown.width + x]
                if (d < 0.9) {
                    inside++
                    assertEquals(OPAQUE_BLACK, value, "$orientation inside at $x, $y")
                } else if (d > 1.1) {
                    outside++
                    assertEquals(bare[y * shown.width + x], value, "$orientation outside at $x, $y")
                }
            }
            assertTrue(inside > 4_000, "$orientation inside $inside")
            assertTrue(outside > 4_000, "$orientation outside $outside")
        }
    }

    @Test fun `pixelate and blur keep cells of at least the stated size`() {
        assertEquals(100.0 / 8, HideRules.cell(100.0, 300.0, 0))
        assertEquals(1000.0 / 32, HideRules.cell(1000.0, 40.0, 0))
        assertEquals(2.0, HideRules.cell(6.0, 6.0, 0))
        assertEquals(4 * 100.0 / 8, HideRules.cell(100.0, 300.0, 100))
        for (w in listOf(3.0, 17.0, 100.0, 333.3, 4000.0)) for (h in listOf(5.0, 90.0, 1200.0)) for (s in listOf(0, 37, 100)) {
            val cell = HideRules.cell(w, h, s)
            val columns = HideRules.count(w, cell)
            val rows = HideRules.count(h, cell)
            assertTrue(columns <= HideRules.SHORT_CELLS || w > h, "$w × $h at $s")
            assertTrue(columns == 1 || w / columns >= cell, "$w × $h at $s")
            assertTrue(rows == 1 || h / rows >= cell, "$w × $h at $s")
            assertTrue(columns * rows <= HideRules.SHORT_CELLS * HideRules.LONG_CELLS)
        }
        val hide = area(1, HideStyle.PIXELATE, 20f, 20f, 180f, 180f)
        val out = StillArrays.export(source, width, height, EditRecipe(EditCrop(0, 0, width, height), hides = listOf(hide))).values
        val shown = (0 until width * height).filter { HidePlace(hide, picture, null).contains(it % width + 0.5, it / width + 0.5) }.map { out[it] }
        assertEquals(64, shown.toSet().size)
        val stronger = StillArrays.export(source, width, height, EditRecipe(EditCrop(0, 0, width, height), hides = listOf(hide.copy(strength = 100)))).values
        assertEquals(4, (0 until width * height).filter { HidePlace(hide, picture, null).contains(it % width + 0.5, it / width + 0.5) }
            .map { stronger[it] }.toSet().size)
    }

    @Test fun `blur keeps only the averages of its cells`() {
        val hide = area(1, HideStyle.BLUR, 40f, 30f, 240f, 190f)
        val recipe = EditRecipe(EditCrop(0, 0, width, height), hides = listOf(hide))
        val place = HidePlace(hide, picture, null)
        val grid = HideGrid(place)
        val shuffled = source.copyOf()
        for (y in 0 until height - 1) for (x in 0 until width) {
            if ((x + y) % 2 != 0 || !place.contains(x + 0.5, y + 0.5) || !place.contains(x + 0.5, y + 1.5)) continue
            if (grid.index(x + 0.5, y + 1.5) != grid.index(x + 0.5, y + 0.5)) continue
            val a = shuffled[y * width + x]
            shuffled[y * width + x] = shuffled[(y + 1) * width + x]
            shuffled[(y + 1) * width + x] = a
        }
        assertFalse(shuffled.contentEquals(source))
        val plain = StillArrays.export(source, width, height, recipe).values
        assertArrayEquals(plain, StillArrays.export(shuffled, width, height, recipe).values.mapIndexed { i, value ->
            if (place.contains(i % width + 0.5, i / width + 0.5)) value else plain[i]
        }.toIntArray())
        var largest = 0
        for (y in 1 until height - 1) for (x in 1 until width - 1) {
            if (!place.contains(x + 0.5, y + 0.5) || !place.contains(x + 1.5, y + 0.5)) continue
            largest = max(largest, abs(((plain[y * width + x] shr 8) and 0xff) - ((plain[y * width + x + 1] shr 8) and 0xff)))
        }
        assertTrue(largest <= 6, "neighbouring blurred pixels differ by $largest")
    }

    @Test fun `nothing a redact hides reaches a pixelate or blur above it`() {
        val redact = area(1, HideStyle.REDACT, 60f, 50f, 160f, 140f)
        for (style in listOf(HideStyle.PIXELATE, HideStyle.BLUR)) {
            val above = area(2, style, 30f, 20f, 220f, 180f, EditShape.ELLIPSE)
            val recipe = EditRecipe(EditCrop(0, 0, width, height), tone = tone, hides = listOf(redact, above))
            val changed = source.copyOf()
            for (y in 50 until 140) for (x in 60 until 160) changed[y * width + x] = Random(y * 997 + x).nextInt() or OPAQUE_BLACK
            assertArrayEquals(StillArrays.export(source, width, height, recipe).values, StillArrays.export(changed, width, height, recipe).values,
                "$style")
        }
    }

    @Test fun `areas follow the picture through crop, turns, flips and straighten`() {
        val hides = sets[3]
        val full = EditRecipe(EditCrop(0, 0, width, height), tone = tone, hides = hides)
        val upright = StillArrays.export(source, width, height, full)
        for (turns in 0..3) for (mirrored in listOf(false, true)) {
            val orientation = EditOrientation(turns, mirrored)
            assertArrayEquals(StillArrays.oriented(upright, orientation).values,
                StillArrays.export(source, width, height, full.copy(orientation = orientation)).values, "$orientation")
        }
        val crop = EditCrop(40, 30, 260, 200)
        assertArrayEquals(StillArrays.crop(upright, crop).values, StillArrays.export(source, width, height, full.copy(crop = crop)).values)
        val warp = EditWarp(-150, 40, 25)
        val warped = EditRecipe(inside(warp), warp = warp, hides = listOf(area(1, HideStyle.REDACT, 120f, 80f, 200f, 150f)))
        val out = StillArrays.export(source, width, height, warped)
        val bare = StillArrays.export(source, width, height, warped.copy(hides = emptyList()))
        val map = checkNotNull(PictureWarp.of(warp, width, height))
        var hidden = 0
        for (y in 0 until out.height) for (x in 0 until out.width) {
            val px = warped.crop.left + x + 0.5
            val py = warped.crop.top + y + 0.5
            val s = checkNotNull(map.toSource(px, py))
            val inArea = s.x >= 120 && s.x < 200 && s.y >= 80 && s.y < 150
            if (inArea) { hidden++; assertEquals(OPAQUE_BLACK, out.values[y * out.width + x]) }
            else assertEquals(bare.values[y * out.width + x], out.values[y * out.width + x])
        }
        assertTrue(hidden > 4_000)
    }

    @Test fun `a smaller preview stays within the stated bound of the export scaled down`() {
        val w = 1200
        val h = 900
        val big = StillGoldenCases.photo(w, h, 9)
        val report = StringBuilder()
        for (style in HideStyle.entries) for (shape in EditShape.entries) {
            val hide = HideArea(1, shape, ImageRect(150.5f, 100f, 1050f, 820.25f), style, 20)
            val recipe = EditRecipe(EditCrop(0, 0, w, h), tone = tone, hides = listOf(hide))
            val export = StillArrays.export(big, w, h, recipe).values
            for (k in listOf(2, 3, 4)) {
                val preview = StillArrays.preview(box(big, w, h, k), w / k, h / k, recipe, PixelSize(w, h)).values
                val expected = box(export, w, h, k)
                val (largest, average) = error(preview, expected, w / k, h / k)
                report.append("$style $shape 1/$k largest $largest mean ${"%.2f".format(average)}\n")
                assertTrue(average <= MEAN_BOUND, "$style $shape 1/$k mean $average")
                if (style == HideStyle.BLUR) assertTrue(largest <= BLUR_LARGEST, "$style $shape 1/$k largest $largest")
            }
        }
        println(report)
    }

    @Test fun `only areas with pixelate or blur need cells, and the export memory counts them`() {
        val redact = EditRecipe(EditCrop(0, 0, width, height), hides = sets[0])
        val pipeline = StillPipeline(redact, picture)
        assertTrue(pipeline.bases.isEmpty() && pipeline.perPixel)
        val mixed = StillPipeline(EditRecipe(EditCrop(0, 0, width, height), hides = sets[3]), picture)
        val late = mixed.bases.single()
        assertTrue(late is LateBaseStage && !mixed.perPixel)
        assertTrue(late.baseBytes in 1..(64L shl 10))
        assertTrue(late.area.left <= 60 && late.area.right == width && late.area.top <= 40 && late.area.bottom == height, "${late.area}")
        assertEquals(null, stillRecipeRefusal(redact))
        assertNotEquals(StillPipeline.key(redact, true), StillPipeline.key(redact.copy(hides = sets[1]), true))
        assertEquals(StillPipeline.preColourKey(redact), StillPipeline.preColourKey(redact.copy(hides = sets[1])))
        assertFalse(StillPipeline(redact.copy(hides = listOf(area(1, HideStyle.REDACT, 400f, 400f, 500f, 500f))), picture).stages.any {
            it.slot == PictureSlot.HIDES
        })
    }

    private fun error(a: IntArray, b: IntArray, w: Int, h: Int): Pair<Int, Double> {
        var largest = 0
        var total = 0L
        var count = 0
        for (y in 2 until h - 2) for (x in 2 until w - 2) for (shift in intArrayOf(0, 8, 16)) {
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
        const val MEAN_BOUND = 2.0
        const val BLUR_LARGEST = 16
    }
}
