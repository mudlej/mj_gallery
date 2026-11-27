package com.mudlej.mjgallery.media.edit

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EditRecipePartsTest {
    private val hash = ContentHash("ab".repeat(32))
    private val frame = ImageRect(0f, 0f, 10f, 10f)
    private val source = StillSource(4000, 3000, "image/heic", "image/heic", "heic", setOf(EditWarning.DEPTH_REDUCED),
        jpegOnFailure = true, oddSizes = false, maxSide = 3500)

    private fun today(crop: EditCrop, orientation: EditOrientation, tone: ToneColor) = EditRecipe(crop, orientation, tone)

    private fun spelledOut(crop: EditCrop, orientation: EditOrientation, tone: ToneColor) = EditRecipe(crop, orientation, tone,
        EDIT_RECIPE_VERSION, null, EditWarp(0, 0, 0), EditDetail(0, 0, 0), EditFinish(0, 0, 0), listOf(), listOf(), listOf())

    private val cases = listOf(
        Triple(EditCrop(0, 0, 4000, 3000), EditOrientation(), ToneColor()),
        Triple(EditCrop(1, 2, 3001, 2999), EditOrientation(1, true), ToneColor(contrast = 30)),
        Triple(EditCrop(0, 0, 3600, 3000), EditOrientation(2), ToneColor(tint = -4)),
    )

    @Test fun `a recipe with every new field at its default is today's recipe in equality, planning, memory and saving`() {
        for ((crop, orientation, tone) in cases) {
            val old = today(crop, orientation, tone)
            val new = spelledOut(crop, orientation, tone)
            assertEquals(old, new)
            assertEquals(old.hashCode(), new.hashCode())
            assertEquals(old.isIdentity(4000, 3000), new.isIdentity(4000, 3000))
            assertTrue(new.parts.isEmpty())
            assertNull(stillRecipeRefusal(new))
            StillOutputChoice.entries.forEach { assertEquals(source.plan(old, it), source.plan(new, it)) }
            val size = EditGeometry.displaySize(new.crop.width, new.crop.height, new.orientation)
            assertEquals(EditGeometry.displaySize(old.crop.width, old.crop.height, old.orientation), size)
            StillOutput.entries.forEach { output ->
                listOf(true, false).forEach { bands -> assertEquals(memory(old, output, bands), memory(new, output, bands)) }
            }
            assertEquals(StillTilePlanner.bands(old.crop, 4000, 3000, EditOrientation(), 1L shl 20, 2),
                StillTilePlanner.bands(new.crop, 4000, 3000, EditOrientation(), 1L shl 20, 2))
            assertArrayEquals(EditStateFormat.encode(old), EditStateFormat.encode(new))
            assertTrue(new.contentReferences.isEmpty())
        }
        assertTrue(spelledOut(EditCrop(0, 0, 4000, 3000), EditOrientation(), ToneColor()).isIdentity(4000, 3000))
    }

    private fun memory(recipe: EditRecipe, output: StillOutput, bands: Boolean): Long {
        val size = EditGeometry.displaySize(recipe.crop.width, recipe.crop.height, recipe.orientation)
        val read = if (bands) StillSourceRead.Bands(1L shl 20, 7)
            else StillSourceRead.Whole(12_000_000, recipe.crop.isFull(4000, 3000) && recipe.orientation.isIdentity)
        return stillExportMemory(size.width.toLong() * size.height, output, read)
    }

    @Test fun `each new field makes a change, and the still export refuses it with a typed failure unless its stage is built`() {
        val base = EditRecipe(EditCrop(0, 0, 4000, 3000))
        val changed = mapOf(
            EditPart.WARP to base.copy(warp = EditWarp(straighten = 1)),
            EditPart.DETAIL to base.copy(detail = EditDetail(clarity = 1)),
            EditPart.FINISH to base.copy(finish = EditFinish(grain = 1)),
            EditPart.HIDES to base.copy(hides = listOf(HideArea(1, EditShape.ELLIPSE, frame, HideStyle.REDACT))),
            EditPart.MARKS to base.copy(marks = listOf(LineMark(1, true, ImagePoint(0f, 0f), ImagePoint(1f, 1f), 0.01f, 0))),
            EditPart.PATCHES to base.copy(patches = listOf(ErasePatch(1, EditCrop(0, 0, 2, 2), hash))),
        )
        assertEquals(EditPart.entries.toSet(), changed.keys)
        changed.forEach { (part, recipe) ->
            assertEquals(setOf(part), recipe.parts)
            assertFalse(recipe.isIdentity(4000, 3000), "$part")
            assertNotEquals(base, recipe)
            assertEquals(if (part in STILL_BUILT_PARTS) null else EditError(EditFailure.UNSUPPORTED), stillRecipeRefusal(recipe), "$part")
        }
        assertEquals(setOf(EditPart.WARP, EditPart.DETAIL, EditPart.FINISH, EditPart.HIDES, EditPart.MARKS), STILL_BUILT_PARTS)
    }

    @Test fun `a grain seed alone changes nothing in the picture`() {
        val seeded = EditRecipe(EditCrop(0, 0, 10, 10), finish = EditFinish(grainSeed = 5))
        assertTrue(seeded.isIdentity(10, 10))
        assertNull(stillRecipeRefusal(seeded))
    }

    @Test fun `the large items a recipe names are its strokes, texts, patches and brushed hide areas`() {
        val other = ContentHash("cd".repeat(32))
        val third = ContentHash("ef".repeat(32))
        val brush = ContentHash("ab".repeat(32))
        val brushed = EditRecipe(EditCrop(0, 0, 10, 10), hides = listOf(HideArea(1, EditShape.RECTANGLE, frame, HideStyle.BLUR),
            HideArea(2, EditShape.STROKE, frame, HideStyle.BLUR, points = brush, width = 0.1f)))
        assertEquals(setOf(brush), brushed.contentReferences)
        val recipe = EditRecipe(EditCrop(0, 0, 10, 10),
            marks = listOf(StrokeMark(1, false, hash, frame, 0.1f, 0), ShapeMark(2, EditShape.RECTANGLE, frame, 0.1f, 0),
                TextMark(3, other, ImagePoint(1f, 1f), 0.1f, 0)),
            patches = listOf(ErasePatch(4, EditCrop(0, 0, 1, 1), third)))
        assertEquals(setOf(hash, other, third), recipe.contentReferences)
        assertEquals(setOf(brush), EditRecipe(EditCrop(0, 0, 10, 10), marks = listOf(PictureMark(1, brush, frame, PixelSize(4, 4)))).contentReferences)
    }
}
