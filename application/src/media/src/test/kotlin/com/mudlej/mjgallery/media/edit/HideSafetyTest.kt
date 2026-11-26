package com.mudlej.mjgallery.media.edit

import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.media.PreviewSource
import kotlin.math.floor
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HideSafetyTest {
    private val width = 401
    private val height = 297
    private val source = PixelSize(width, height)

    private fun redact(id: Long, l: Float, t: Float, r: Float, b: Float, shape: EditShape = EditShape.RECTANGLE, color: Int = OPAQUE_BLACK) =
        HideArea(id, shape, ImageRect(l, t, r, b), HideStyle.REDACT, 0, color)

    private fun inside(warp: EditWarp): EditCrop =
        CropFrame(width, height, EditCrop(0, 0, width, height), bounds = PictureWarp.of(warp, width, height)?.edges.orEmpty()).fitted().rect

    private val recipes = listOf(
        EditRecipe(EditCrop(0, 0, width, height), hides = listOf(redact(1, 50f, 40f, 160f, 120f))),
        EditRecipe(EditCrop(20, 10, 380, 290), EditOrientation(1, true), hides = listOf(redact(1, 200f, 100f, 330f, 260f, EditShape.ELLIPSE),
            HideArea(2, EditShape.RECTANGLE, ImageRect(0f, 0f, 90f, 297f), HideStyle.BLUR, 10))),
        EditRecipe(inside(EditWarp(-170, 50, 30)), EditOrientation(3), warp = EditWarp(-170, 50, 30),
            hides = listOf(redact(1, 150f, 80f, 260f, 200f), redact(2, 100f, 150f, 140f, 190f, EditShape.ELLIPSE))),
    )

    private fun covered(recipe: EditRecipe, redacted: Boolean = false): Pair<PixelSize, BooleanArray> {
        val layout = HideLayout.of(recipe, source)
        val crop = recipe.crop
        val output = EditGeometry.displaySize(crop.width, crop.height, recipe.orientation)
        val mask = BooleanArray(output.width * output.height) { index ->
            val p = EditGeometry.toSource(index % output.width + 0.5, index / output.width + 0.5, crop.width, crop.height, recipe.orientation)
            val top = layout.top(p.x + crop.left, p.y + crop.top)
            top >= 0 && (!redacted || layout.places[top].area.style == HideStyle.REDACT)
        }
        return output to mask
    }

    @Test fun `the gain map is neutral wherever an area reaches it and untouched away from the areas`() {
        for (recipe in recipes) for (scale in listOf(1, 3, 4)) for (channels in listOf(1, 3)) {
            val (output, mask) = covered(recipe)
            val mw = (output.width + scale - 1) / scale
            val mh = (output.height + scale - 1) / scale
            val random = Random(scale)
            val original = IntArray(mw * mh) { if (channels == 1) random.nextInt(1, 256) else random.nextInt() or OPAQUE_BLACK }
            val neutral = if (channels == 1) 0 else OPAQUE_BLACK
            val plane = GainPlane(mw, mh, channels, original.copyOf())
            NeutralGainMap.apply(plane, output, neutral, HideCovers.of(recipe, source))
            val reached = BooleanArray(mw * mh)
            val near = BooleanArray(mw * mh)
            for (y in 0 until output.height) for (x in 0 until output.width) {
                if (!mask[y * output.width + x]) continue
                val i = floor(x.toDouble() * mw / output.width).toInt()
                val j = floor(y.toDouble() * mh / output.height).toInt()
                for (dj in -1..1) for (di in -1..1) {
                    val a = i + di
                    val b = j + dj
                    if (a in 0 until mw && b in 0 until mh) reached[b * mw + a] = true
                }
                for (dj in -5..5) for (di in -5..5) {
                    val a = i + di
                    val b = j + dj
                    if (a in 0 until mw && b in 0 until mh) near[b * mw + a] = true
                }
            }
            var neutralised = 0
            for (k in 0 until mw * mh) {
                if (reached[k]) assertEquals(neutral, plane.pixels[k], "$recipe 1/$scale at ${k % mw}, ${k / mw}")
                if (!near[k]) assertEquals(original[k], plane.pixels[k], "$recipe 1/$scale far at ${k % mw}, ${k / mw}")
                if (plane.pixels[k] == neutral) neutralised++
            }
            assertTrue(neutralised > 0)
        }
    }

    @Test fun `the neutral value is a gain of one, or the end of the map's range nearest to it`() {
        assertEquals(0, GainMapResampler.neutral(GainEncoding(floatArrayOf(1f), floatArrayOf(4f), floatArrayOf(1f)), 1))
        assertEquals(128, GainMapResampler.neutral(GainEncoding(floatArrayOf(0.5f), floatArrayOf(2f), floatArrayOf(1f)), 1))
        assertEquals(0, GainMapResampler.neutral(GainEncoding(floatArrayOf(2f), floatArrayOf(8f), floatArrayOf(1f)), 1))
    }

    @Test fun `the check passes the export and fails any redacted pixel that is not its colour`() {
        val photo = StillGoldenCases.photo(width, height, 5)
        for (recipe in recipes) for (output in listOf(StillOutput.PNG, StillOutput.JPEG, StillOutput.HEIC)) {
            val export = StillArrays.export(photo, width, height, recipe, bandRows = 31)
            val tolerance = HideCheck.tolerance(output)
            val pass = HideTargets(recipe, source, tolerance)
            pass.judge(EditCrop(0, 0, export.width, export.height), export.values)
            val result = pass.result()
            assertTrue(result.passed && result.checked.all { it > 0 }, "$recipe $output ${result.checked}")
            val (size, mask) = covered(recipe, redacted = true)
            val deep = (0 until size.width * size.height).filter { mask[it] }.maxByOrNull { distance(mask, size, it) }!!
            val level = tolerance.tiers.first().level
            for ((change, passes) in listOf(level to true, level + 1 to false)) {
                val changed = export.values.copyOf()
                changed[deep] = shifted(changed[deep], change)
                val targets = HideTargets(recipe, source, tolerance)
                targets.judge(EditCrop(0, 0, export.width, export.height), changed)
                assertEquals(passes, targets.result().passed, "$recipe $output change $change")
            }
            val transparent = export.values.copyOf().also { it[deep] = it[deep] and 0x00ffffff }
            HideTargets(recipe, source, tolerance).let {
                it.judge(EditCrop(0, 0, export.width, export.height), transparent)
                assertFalse(it.result().passed)
            }
        }
    }

    @Test fun `lossy formats are checked inside a margin and small areas more loosely`() {
        val photo = StillGoldenCases.photo(width, height, 6)
        val recipe = EditRecipe(EditCrop(0, 0, width, height), hides = listOf(redact(1, 50f, 40f, 160f, 120f), redact(2, 300f, 200f, 310f, 212f)))
        val export = StillArrays.export(photo, width, height, recipe).values
        val tolerance = HideCheck.tolerance(StillOutput.JPEG)
        val edge = export.copyOf().also { it[45 * width + 55] = shifted(it[45 * width + 55], 200) }
        HideTargets(recipe, source, tolerance).let {
            it.judge(EditCrop(0, 0, width, height), edge)
            assertTrue(it.result().passed)
        }
        val small = export.copyOf().also { it[206 * width + 305] = shifted(it[206 * width + 305], tolerance.tiers[1].level + 1) }
        HideTargets(recipe, source, tolerance).let {
            it.judge(EditCrop(0, 0, width, height), small)
            val result = it.result()
            assertFalse(result.passed)
            assertTrue(result.checked[1] in 1..100, "${result.checked}")
        }
        val later = recipe.copy(hides = recipe.hides + HideArea(3, EditShape.RECTANGLE, ImageRect(100f, 40f, 160f, 120f), HideStyle.PIXELATE, 0))
        val pixelated = StillArrays.export(photo, width, height, later).values
        HideTargets(later, source, tolerance).let {
            it.judge(EditCrop(0, 0, width, height), pixelated)
            assertTrue(it.result().passed)
        }
    }

    @Test fun `the thumbnail key changes with the generation and the size a replace gives the item`() {
        val key = MediaKey.create("external_primary", MediaKind.IMAGE, 7).getOrNull()!!
        val before = PreviewSource(key, 10, 2048, 256).identity.canonicalKey
        assertNotEquals(before, PreviewSource(key, 11, 2048, 256).identity.canonicalKey)
        assertNotEquals(before, PreviewSource(key, 10, 3000, 256).identity.canonicalKey)
    }

    private fun distance(mask: BooleanArray, size: PixelSize, index: Int): Int {
        val x = index % size.width
        val y = index / size.width
        var d = 0
        while (d < 200) {
            val l = x - d - 1
            val r = x + d + 1
            val t = y - d - 1
            val b = y + d + 1
            if (l < 0 || t < 0 || r >= size.width || b >= size.height) return d
            if (!mask[y * size.width + l] || !mask[y * size.width + r] || !mask[t * size.width + x] || !mask[b * size.width + x]) return d
            d++
        }
        return d
    }

    private fun shifted(pixel: Int, by: Int): Int {
        val g = (pixel shr 8) and 0xff
        val moved = if (g + by <= 255) g + by else g - by
        return (pixel and 0xffff00ff.toInt()) or (moved shl 8)
    }
}
