package com.mudlej.mjgallery.media.edit

import kotlin.math.abs
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HideGainMapTest {
    private val width = 400
    private val height = 300
    private val picture = PixelSize(width, height)
    private val fixtures = MarkFixtures()
    private val path = listOf(ImagePoint(40f, 60f), ImagePoint(150f, 120f), ImagePoint(260f, 90f), ImagePoint(360f, 240f))

    private fun stroke(id: Long, style: HideStyle) = HideArea(id, EditShape.STROKE, StrokePoints.bounds(path), style, 0, OPAQUE_BLACK,
        fixtures.keep(StrokePoints.encode(path, StrokePoints.bounds(path))), 0.08f)

    private fun box(id: Long, style: HideStyle, shape: EditShape = EditShape.RECTANGLE) =
        HideArea(id, shape, ImageRect(60f, 170f, 190f, 280f), style, 30)

    private fun whole(vararg hides: HideArea) = EditRecipe(EditCrop(0, 0, width, height), hides = hides.toList())

    private fun strokes(recipe: EditRecipe): HideStrokes? = runBlocking { HideStrokeLibrary(fixtures.contents).of(recipe) }

    private fun noise(channels: Int, seed: Int, w: Int = width, h: Int = height): GainPlane {
        val random = Random(seed)
        return GainPlane(w, h, channels, IntArray(w * h) { if (channels == 1) random.nextInt(256) else random.nextInt() or OPAQUE_BLACK })
    }

    private fun under(recipe: EditRecipe, strokes: HideStrokes?): IntArray {
        val places = HideLayout(recipe.hides, picture, null, strokes).places
        return IntArray(width * height) { at ->
            places.indexOfLast { it.inSource(at % width + 0.5, at / width + 0.5) }
        }
    }

    @Test fun `nothing outside a hidden area changes, so the map has no blocks around it`() {
        for (style in HideStyle.entries) for (channels in listOf(1, 3)) {
            val recipe = whole(stroke(1, style), box(2, style, EditShape.ELLIPSE))
            val brushed = strokes(recipe)
            val map = noise(channels, 3)
            val original = map.pixels.copyOf()
            HideGainMap.apply(map, picture, recipe, brushed, 9)
            val top = under(recipe, brushed)
            var inside = 0
            for (at in 0 until width * height) {
                if (top[at] < 0) assertEquals(original[at], map.pixels[at], "$style $channels outside at ${at % width}, ${at / width}")
                else inside++
            }
            assertTrue(inside > 5_000)
        }
    }

    @Test fun `redact makes the gain map neutral over exactly its own pixels`() {
        val recipe = whole(stroke(1, HideStyle.REDACT), box(2, HideStyle.REDACT))
        val brushed = strokes(recipe)
        val map = noise(3, 5)
        HideGainMap.apply(map, picture, recipe, brushed, OPAQUE_BLACK or 0x101010)
        val top = under(recipe, brushed)
        for (at in 0 until width * height) if (top[at] >= 0) assertEquals(OPAQUE_BLACK or 0x101010, map.pixels[at])
    }

    @Test fun `a blur or pixelate drawn over a redaction takes nothing from the gain under it`() {
        for (style in listOf(HideStyle.BLUR, HideStyle.PIXELATE)) for (channels in listOf(1, 3)) {
            val neutral = if (channels == 1) 0x40 else OPAQUE_BLACK or 0x404040
            val cover = HideArea(1, EditShape.RECTANGLE, ImageRect(0f, 0f, width.toFloat(), height.toFloat()), HideStyle.REDACT, 0)
            val recipe = whole(cover, stroke(2, style))
            val map = noise(channels, 11)
            HideGainMap.apply(map, picture, recipe, strokes(recipe), neutral)
            for (at in 0 until width * height) assertEquals(neutral, map.pixels[at], "$style $channels at ${at % width}, ${at / width}")
        }
    }

    @Test fun `blur smooths the gain map and pixelate makes it cells, so no detail is left under either`() {
        for (style in listOf(HideStyle.BLUR, HideStyle.PIXELATE)) {
            val recipe = whole(stroke(1, style))
            val brushed = strokes(recipe)
            val map = noise(1, 7)
            val original = map.pixels.copyOf()
            HideGainMap.apply(map, picture, recipe, brushed, 0)
            val top = under(recipe, brushed)
            var before = 0L
            var after = 0L
            var pairs = 0
            for (y in 0 until height) for (x in 0 until width - 1) {
                val at = y * width + x
                if (top[at] < 0 || top[at + 1] < 0) continue
                pairs++
                before += abs(original[at] - original[at + 1])
                after += abs(map.pixels[at] - map.pixels[at + 1])
            }
            assertTrue(pairs > 5_000)
            assertTrue(after * 20 < before, "$style steps $after against $before")
        }
    }

    @Test fun `a small gain map is scaled to the picture before areas are hidden, so their edges follow the picture`() {
        val recipe = whole(stroke(1, HideStyle.BLUR))
        val brushed = strokes(recipe)
        val small = GainPlane(100, 75, 1, IntArray(100 * 75) { (it % 100) * 2 })
        val exact = MarkGainMap.exact(small, picture, picture, recipe, null, brushed, 0)
        assertEquals(width, exact.width)
        assertEquals(height, exact.height)
        val scaled = GainMapResampler.scaled(small, width, height)
        val top = under(recipe, brushed)
        for (at in 0 until width * height) if (top[at] < 0) assertEquals(scaled.pixels[at], exact.pixels[at])
    }
}
