package com.mudlej.mjgallery.media.edit

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LooksTest {
    private val looks = Looks.all.drop(1)
    private val edited = EditRecipe(EditCrop(10, 20, 300, 200), EditOrientation(1, true),
        ToneColor(exposure = -40, contrast = 70, tint = -90), detail = EditDetail(sharpness = 30), finish = EditFinish(vignette = -80, grain = 5, grainSeed = 9),
        warp = EditWarp(straighten = 30))

    private fun values(recipe: EditRecipe) = Looks.fields(recipe.tone, recipe.finish.vignette, recipe.finish.grain)

    @Test fun `there are thirty named looks after None, in six families, five of them plain mono`() {
        assertEquals(Looks.NONE, Looks.all.first())
        assertEquals(30, looks.size)
        assertEquals(Looks.all.size, Looks.all.map { it.id }.toSet().size)
        assertEquals(5, looks.count { it.family == LookFamily.MONO })
        assertTrue(looks.filter { it.family == LookFamily.MONO }.all { it.tone.saturation == -100 })
        assertEquals(setOf(LookFamily.NATURAL, LookFamily.WARM, LookFamily.COOL, LookFamily.FADED, LookFamily.DRAMATIC, LookFamily.MONO),
            looks.map { it.family }.toSet())
        assertTrue(looks.any { it.grain > 0 && it.vignette > 0 })
        Looks.all.forEach { assertEquals(it, Looks.byId(it.id)) }
    }

    @Test fun `every look at every strength stays in every slider's range`() {
        for (look in Looks.all) for (strength in 0..Looks.FULL) {
            val recipe = Looks.apply(edited, look, strength) { 77 }
            val shown = values(recipe)
            shown.forEachIndexed { index, value -> assertTrue(value in Looks.range(index), "$look $strength field $index = $value") }
            assertTrue(recipe.tone.let { listOf(it.exposure, it.brightness, it.contrast, it.highlights, it.shadows, it.blackPoint,
                it.saturation, it.vibrance, it.warmth, it.tint) }.all { it in -EDIT_ADJUSTMENT_LIMIT..EDIT_ADJUSTMENT_LIMIT })
            assertTrue(recipe.finish.vignette in -100..100 && recipe.finish.grain in 0..100)
        }
    }

    @Test fun `choosing a look then reading the values back recognises the same look and strength`() {
        for (look in Looks.all) for (strength in 0..Looks.FULL) {
            val chosen = LookChoice(look, strength)
            val recipe = Looks.apply(edited, look, strength) { 77 }
            assertEquals(chosen, Looks.match(recipe, listOf(chosen)), "$chosen")
            assertEquals(chosen, Looks.match(recipe.tone, listOf(chosen)), "$chosen on light and colour alone")
            assertEquals(edited.copy(tone = recipe.tone, finish = recipe.finish), recipe)
        }
    }

    @Test fun `without the last choice the values alone name the same look from strength 5, at a strength of equal values`() {
        for (look in looks) for (strength in 0..Looks.FULL) {
            val recipe = Looks.apply(edited, look, strength) { 77 }
            val found = checkNotNull(Looks.match(recipe)) { "$look $strength" }
            assertArrayEquals(values(recipe), values(Looks.apply(edited, found.look, found.strength) { 77 }), "$look $strength")
            if (strength >= 5) assertEquals(look, found.look, "$look $strength")
            val tone = checkNotNull(Looks.match(recipe.tone))
            assertEquals(recipe.tone, tone.look.tone(tone.strength))
            if (strength >= 5) assertEquals(look, tone.look, "$look $strength on light and colour alone")
        }
    }

    @Test fun `a hint for an undone strength finds the nearest strength with the same values`() {
        val warm = checkNotNull(Looks.byId("warm"))
        val recipe = Looks.apply(edited, warm, 40) { 77 }
        val found = checkNotNull(Looks.match(recipe, listOf(LookChoice(warm, 80))))
        assertEquals(warm, found.look)
        assertEquals(recipe.tone, warm.tone(found.strength))
        assertTrue(found.strength in 38..42)
        assertEquals(null, Looks.match(recipe.copy(tone = recipe.tone.copy(exposure = 1)), listOf(LookChoice(warm, 40))))
    }

    @Test fun `an undone choice of an older look shows the strength last set for it`() {
        val warm = checkNotNull(Looks.byId("warm"))
        val film = checkNotNull(Looks.byId("film"))
        val recent = listOf(LookChoice(film, 100), LookChoice(warm, 40))
        for (strength in 1..Looks.FULL) {
            val recipe = Looks.apply(edited, warm, strength) { 77 }
            assertEquals(LookChoice(warm, strength), Looks.match(recipe, listOf(LookChoice(film, 70), LookChoice(warm, strength))))
        }
        assertEquals(LookChoice(warm, 40), Looks.match(Looks.apply(edited, warm, 40) { 77 }, recent))
        assertEquals(LookChoice(film, 100), Looks.match(Looks.apply(edited, film, 100) { 77 }, recent))
        assertEquals(Looks.NONE, Looks.match(Looks.base(edited), recent)?.look)
        assertEquals(LookChoice(warm, 0), Looks.match(Looks.base(edited), listOf(LookChoice(warm, 0)) + recent))
    }

    @Test fun `the identity look at any strength, and any look at strength zero, is no change`() {
        val plain = EditRecipe(EditCrop(0, 0, 400, 300))
        for (strength in 0..Looks.FULL) {
            val none = Looks.apply(edited, Looks.NONE, strength) { 77 }
            assertTrue(none.tone.isIdentity)
            assertEquals(0 to 0, none.finish.vignette to none.finish.grain)
            assertEquals(Looks.base(edited), none)
            assertTrue(Looks.apply(plain, Looks.NONE, strength) { 77 }.isIdentity(400, 300))
            assertEquals(LookChoice(Looks.NONE, strength), Looks.match(none, listOf(LookChoice(Looks.NONE, strength))))
        }
        for (look in Looks.all) assertTrue(Looks.apply(plain, look, 0) { 77 }.isIdentity(400, 300), "$look")
        assertEquals(Looks.NONE, Looks.match(plain)?.look)
    }

    @Test fun `a look sets only light, colour, vignette and grain, and grain draws a seed only when none is kept`() {
        val film = checkNotNull(Looks.byId("film"))
        val fresh = Looks.apply(EditRecipe(EditCrop(0, 0, 10, 10)), film, 100) { 1234 }
        assertEquals(EditFinish(25, 30, 1234), fresh.finish)
        assertEquals(9L, Looks.apply(edited, film, 100) { 1234 }.finish.grainSeed)
        assertEquals(0L, Looks.apply(EditRecipe(EditCrop(0, 0, 10, 10)), checkNotNull(Looks.byId("warm")), 100) { 1234 }.finish.grainSeed)
        val applied = Looks.apply(edited, film, 60) { 1234 }
        assertEquals(edited.crop to edited.orientation, applied.crop to applied.orientation)
        assertEquals(edited.detail to edited.warp, applied.detail to applied.warp)
        assertFalse(Looks.byId("warm")!!.usesFinish)
    }

    @Test fun `a thumbnail at the preview's own size is the centre square of the preview through the same stages`() = runBlocking {
        val width = 241
        val height = 181
        val picture = PixelSize(width, height)
        val source = StillGoldenCases.photo(width, height, 4)
        for (orientation in listOf(EditOrientation(), EditOrientation(1, true), EditOrientation(2))) {
            for (crop in listOf(EditCrop(0, 0, width, height), EditCrop(21, 11, 221, 151))) for (look in Looks.all) {
                val recipe = Looks.apply(EditRecipe(crop, orientation), look, 100) { 5 }
                val square = minOf(crop.width, crop.height)
                val base = LookBase.of(source, width, height, picture, crop, 1000)
                assertEquals(square, base.frame.width)
                val preview = StillArrays.preview(source, width, height, recipe)
                val left = crop.left + (crop.width - square) / 2
                val top = crop.top + (crop.height - square) / 2
                val expected = StillArrays.oriented(StillArrays.crop(preview, EditCrop(left, top, left + square, top + square)), orientation)
                assertArrayEquals(expected.values, base.render(recipe), "$look $crop $orientation")
            }
        }
    }

    @Test fun `a smaller thumbnail is the box mean of the picture and keeps the requested size`() = runBlocking {
        val width = 400
        val height = 300
        val source = IntArray(width * height) { if (it % width < 200) 0xff204060.toInt() else 0xffa0c0e0.toInt() }
        val base = LookBase.of(source, width, height, PixelSize(width, height), EditCrop(0, 0, width, height), 30)
        assertEquals(30, base.frame.width)
        assertEquals(10.0, base.frame.stepX)
        assertEquals(0xff204060.toInt(), base.pixels[0])
        assertEquals(0xffa0c0e0.toInt(), base.pixels[29])
        val half = LookBase.of(source, 200, 150, PixelSize(width, height), EditCrop(0, 0, width, height), 1000)
        assertEquals(150, half.frame.width)
        assertEquals(2.0, half.frame.stepX)
    }

    @Test fun `thumbnails of a recipe with hide areas and markup still render at the requested size`() = runBlocking {
        val width = 240
        val height = 180
        val source = StillGoldenCases.photo(width, height, 6)
        val crop = EditCrop(0, 0, width, height)
        val hides = listOf(HideArea(1, EditShape.RECTANGLE, ImageRect(20f, 20f, 120f, 100f), HideStyle.REDACT),
            HideArea(2, EditShape.ELLIPSE, ImageRect(60f, 40f, 200f, 160f), HideStyle.BLUR, 30),
            HideArea(3, EditShape.RECTANGLE, ImageRect(130f, 10f, 230f, 90f), HideStyle.PIXELATE, 10))
        val marks = listOf(ShapeMark(4, EditShape.RECTANGLE, ImageRect(30f, 30f, 150f, 130f), 0.02f, -1))
        val base = LookBase.of(source, width, height, PixelSize(width, height), crop, 64)
        for (look in Looks.all) {
            val recipe = Looks.apply(EditRecipe(crop, hides = hides, marks = marks), look, 100) { 5 }
            assertEquals(64 * 64, base.render(recipe).size, look.toString())
        }
    }
}
