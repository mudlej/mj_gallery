package com.mudlej.mjgallery.feature.editor

import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditOrientation
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.EditShape
import com.mudlej.mjgallery.media.edit.EditWarp
import com.mudlej.mjgallery.media.edit.ImagePoint
import com.mudlej.mjgallery.media.edit.ImageRect
import com.mudlej.mjgallery.media.edit.LineMark
import com.mudlej.mjgallery.media.edit.MarkPictures
import com.mudlej.mjgallery.media.edit.PixelSize
import com.mudlej.mjgallery.media.edit.ShapeMark
import com.mudlej.mjgallery.media.edit.ToneColor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

class MarkupItemsTest {
    private val picture = PixelSize(400, 300)
    private val line = LineMark(1, true, ImagePoint(10f, 20f), ImagePoint(110f, 70f), 0.01f, -1)
    private val shape = ShapeMark(2, EditShape.RECTANGLE, ImageRect(100f, 100f, 200f, 160f), 0.01f, -1)
    private val recipe = EditRecipe(EditCrop(0, 0, 400, 300), marks = listOf(line, shape))

    @Test fun `a picture is kept through reordering, cropping and colour changes of the photo, and other marks' edits`() {
        val key = MarkThumbKey.of(line, recipe, picture, 147)
        assertEquals(key, MarkThumbKey.of(line, MarkupEdits.reordered(recipe, 1, up = true), picture, 147))
        assertEquals(key, MarkThumbKey.of(line, recipe.copy(crop = EditCrop(10, 10, 200, 200), tone = ToneColor(contrast = 30)), picture, 147))
        assertEquals(key, MarkThumbKey.of(line, MarkupEdits.replaced(recipe, shape.copy(color = -0x10000)), picture, 147))
    }

    @Test fun `a picture is drawn again when its mark, the photo's turn or its straightening changes`() {
        val key = MarkThumbKey.of(line, recipe, picture, 147)
        assertNotEquals(key, MarkThumbKey.of(line.copy(color = -0x10000), recipe, picture, 147))
        assertNotEquals(key, MarkThumbKey.of(line.copy(end = ImagePoint(120f, 70f)), recipe, picture, 147))
        assertNotEquals(key, MarkThumbKey.of(line, recipe.copy(orientation = EditOrientation(1)), picture, 147))
        assertNotEquals(key, MarkThumbKey.of(line, recipe.copy(warp = EditWarp(50, 0, 0)), picture, 147))
        assertNotEquals(key, MarkThumbKey.of(line, recipe, picture, 160))
    }

    @Test fun `the request carries the turn and straightening over the whole photo`() {
        val turned = recipe.copy(crop = EditCrop(10, 10, 200, 200), orientation = EditOrientation(3, true), warp = EditWarp(-20, 5, 0))
        val request = MarkThumbKey.of(shape, turned, picture, 147).recipe
        assertEquals(EditRecipe(EditCrop(0, 0, 400, 300), EditOrientation(3, true), warp = EditWarp(-20, 5, 0)), request)
    }

    @Test fun `pictures are asked for at the tile's own pixels, within the bounds`() {
        assertEquals(56, markThumbPixels(1f))
        assertEquals(147, markThumbPixels(2.625f))
        assertEquals(MARK_THUMB_MOST, markThumbPixels(3f))
        assertEquals(MARK_THUMB_MOST, markThumbPixels(4f))
        assertEquals(MarkPictures.MIN_SIZE, markThumbPixels(0.1f))
    }
}
