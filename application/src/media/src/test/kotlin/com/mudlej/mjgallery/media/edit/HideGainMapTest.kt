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

    private fun area(id: Long, style: HideStyle, shape: EditShape) = HideArea(id, shape, ImageRect(100f, 70f, 230f, 170f), style, 30)

    private fun stacks() = listOf(
        listOf(area(1, HideStyle.REDACT, EditShape.RECTANGLE), stroke(2, HideStyle.BLUR)),
        listOf(stroke(1, HideStyle.BLUR), area(2, HideStyle.REDACT, EditShape.RECTANGLE)),
        listOf(area(1, HideStyle.REDACT, EditShape.ELLIPSE), stroke(2, HideStyle.PIXELATE)),
        listOf(stroke(1, HideStyle.REDACT), area(2, HideStyle.BLUR, EditShape.ELLIPSE)),
        listOf(stroke(1, HideStyle.REDACT), area(2, HideStyle.PIXELATE, EditShape.RECTANGLE), box(3, HideStyle.BLUR)),
        listOf(box(1, HideStyle.PIXELATE), area(2, HideStyle.REDACT, EditShape.ELLIPSE), stroke(3, HideStyle.BLUR), box(4, HideStyle.REDACT)),
    )

    private fun redacted(recipe: EditRecipe, strokes: HideStrokes?): BooleanArray {
        val places = HideLayout(recipe.hides, picture, null, strokes).places.filter { it.area.style == HideStyle.REDACT }
        return BooleanArray(width * height) { at -> places.any { it.inSource(at % width + 0.5, at / width + 0.5) } }
    }

    @Test fun `the gain under a redaction never reaches the saved map, whatever is drawn over or under it`() {
        for (hides in stacks()) for (channels in listOf(1, 3)) {
            val recipe = whole(*hides.toTypedArray())
            val brushed = strokes(recipe)
            val secret = redacted(recipe, brushed)
            assertTrue(secret.count { it } > 2_000)
            val first = noise(channels, 21)
            val other = noise(channels, 22)
            val second = GainPlane(width, height, channels, IntArray(width * height) { if (secret[it]) other.pixels[it] else first.pixels[it] })
            HideGainMap.apply(first, picture, recipe, brushed, 9)
            HideGainMap.apply(second, picture, recipe, brushed, 9)
            for (at in 0 until width * height) assertEquals(first.pixels[at], second.pixels[at],
                "${hides.map { it.style }} $channels at ${at % width}, ${at / width}")
        }
    }

    @Test fun `a smaller gain map gives away nothing under a redaction either, not even along its edge`() {
        val small = PixelSize(100, 75)
        val step = width / small.width
        for (hides in stacks()) for (channels in listOf(1, 3)) {
            val recipe = whole(*hides.toTypedArray())
            val brushed = strokes(recipe)
            val secret = redacted(recipe, brushed)
            val touched = BooleanArray(small.width * small.height) { texel ->
                val left = texel % small.width * step
                val top = texel / small.width * step
                (0 until step).any { dy -> (0 until step).any { dx -> secret[(top + dy) * width + left + dx] } }
            }
            val first = noise(channels, 31, small.width, small.height)
            val other = noise(channels, 32, small.width, small.height)
            val second = GainPlane(small.width, small.height, channels,
                IntArray(small.width * small.height) { if (touched[it]) other.pixels[it] else first.pixels[it] })
            val kept = first.pixels.copyOf()
            val a = MarkGainMap.exact(first, picture, picture, recipe, null, brushed, 9)
            val b = MarkGainMap.exact(second, picture, picture, recipe, null, brushed, 9)
            assertTrue(kept.contentEquals(first.pixels))
            for (at in 0 until width * height) assertEquals(a.pixels[at], b.pixels[at],
                "${hides.map { it.style }} $channels at ${at % width}, ${at / width}")
        }
    }

    @Test fun `a gain map finer than the picture along one side gives away nothing under a redaction`() {
        val fine = PixelSize(width * 2, height / 2)
        for (hides in stacks()) for (channels in listOf(1, 3)) {
            val recipe = whole(*hides.toTypedArray())
            val brushed = strokes(recipe)
            val places = HideLayout(recipe.hides, picture, null, brushed).places.filter { it.area.style == HideStyle.REDACT }
            val touched = BooleanArray(fine.width * fine.height) { texel ->
                val x = (texel % fine.width + 0.5) / 2
                val top = texel / fine.width * 2
                places.any { it.inSource(x, top + 0.5) || it.inSource(x, top + 1.5) }
            }
            assertTrue(touched.count { it } > 1_000)
            val first = noise(channels, 41, fine.width, fine.height)
            val other = noise(channels, 42, fine.width, fine.height)
            val second = GainPlane(fine.width, fine.height, channels,
                IntArray(fine.width * fine.height) { if (touched[it]) other.pixels[it] else first.pixels[it] })
            val a = MarkGainMap.exact(first, picture, picture, recipe, null, brushed, 9)
            val b = MarkGainMap.exact(second, picture, picture, recipe, null, brushed, 9)
            assertEquals(fine.width, a.width)
            assertEquals(height, a.height)
            for (at in a.pixels.indices) assertEquals(a.pixels[at], b.pixels[at],
                "${hides.map { it.style }} $channels at ${at % a.width}, ${at / a.width}")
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
