package com.mudlej.mjgallery.feature.editor

import com.mudlej.mjgallery.media.edit.ContentHash
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditOrientation
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.EditShape
import com.mudlej.mjgallery.media.edit.EditWarp
import com.mudlej.mjgallery.media.edit.ImagePoint
import com.mudlej.mjgallery.media.edit.ImageRect
import com.mudlej.mjgallery.media.edit.LineMark
import com.mudlej.mjgallery.media.edit.PixelSize
import com.mudlej.mjgallery.media.edit.PlanePoint
import com.mudlej.mjgallery.media.edit.ShapeMark
import com.mudlej.mjgallery.media.edit.StrokeMark
import com.mudlej.mjgallery.media.edit.TextExtent
import com.mudlej.mjgallery.media.edit.TextMark
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MarkupEditsTest {
    private val picture = PixelSize(400, 300)
    private val hash = ContentHash("b".repeat(64))
    private val line = LineMark(1, true, ImagePoint(10f, 20f), ImagePoint(110f, 70f), 0.01f, -1)
    private val shape = ShapeMark(2, EditShape.RECTANGLE, ImageRect(100f, 100f, 200f, 160f), 0.01f, -1)
    private val stroke = StrokeMark(3, false, hash, ImageRect(50f, 50f, 90f, 80f), 0.01f, -1)
    private val text = TextMark(4, hash, ImagePoint(300f, 200f), 0.05f, -1)
    private val recipe = EditRecipe(EditCrop(0, 0, 400, 300), marks = listOf(line, shape, stroke, text))
    private val extent = TextExtent(512.0, 256.0)

    @Test fun `ids are new, order moves one place, removal keeps the rest in order`() {
        assertEquals(5, MarkupEdits.nextId(recipe))
        assertEquals(1, MarkupEdits.nextId(recipe.copy(marks = emptyList())))
        assertEquals(listOf(2L, 1L, 3L, 4L), MarkupEdits.reordered(recipe, 1, up = true).marks.map { it.id })
        assertEquals(recipe, MarkupEdits.reordered(recipe, 4, up = true))
        assertEquals(listOf(1L, 3L, 2L, 4L), MarkupEdits.reordered(recipe, 3, up = false).marks.map { it.id })
        assertEquals(listOf(1L, 3L, 4L), MarkupEdits.removed(recipe, 2).marks.map { it.id })
    }

    @Test fun `reframing scales every kind from its box and moving keeps sizes`() {
        val moved = MarkupEdits.moved(shape, shape.frame, 5f, -10f) as ShapeMark
        assertEquals(ImageRect(105f, 90f, 205f, 150f), moved.frame)
        val stretched = MarkupEdits.reframed(stroke, stroke.bounds, ImageRect(50f, 50f, 130f, 110f)) as StrokeMark
        assertEquals(ImageRect(50f, 50f, 130f, 110f), stretched.bounds)
        assertEquals(stroke.points, stretched.points)
        val box = checkNotNull(MarkupEdits.box(line, picture, null))
        val longer = MarkupEdits.reframed(line, box, MarkupEdits.scaled(box, 2f)) as LineMark
        assertEquals(ImagePoint(-40f, -5f), longer.start)
        assertEquals(ImagePoint(160f, 95f), longer.end)
        val textBox = checkNotNull(MarkupEdits.box(text, picture, extent))
        assertEquals(0.05f * 300 / 256 * 512, textBox.width, 0.01f)
        val bigger = MarkupEdits.reframed(text, textBox, MarkupEdits.scaled(textBox, 1.5f)) as TextMark
        assertEquals(0.075f, bigger.size, 1e-5f)
        assertEquals(text.center, bigger.center)
        val wider = MarkupEdits.reframed(text, textBox, MarkupEdits.edge(textBox, MarkEdge.RIGHT, textBox.right + textBox.width)) as TextMark
        assertEquals(0.1f, wider.size, 1e-5f)
        assertEquals(ImageRect(100f, 100f, 102f, 160f), MarkupEdits.edge(shape.frame, MarkEdge.RIGHT, 50f))
    }

    @Test fun `a tap picks the topmost mark near its line or inside its box`() {
        assertEquals(1L, MarkupEdits.hit(recipe, picture, PlanePoint(20.0, 25.5), 3.0) { null }?.id)
        assertNull(MarkupEdits.hit(recipe, picture, PlanePoint(20.0, 40.0), 3.0) { null })
        assertEquals(2L, MarkupEdits.hit(recipe, picture, PlanePoint(150.0, 130.0), 3.0) { null }?.id)
        val over = recipe.copy(marks = recipe.marks + shape.copy(id = 9))
        assertEquals(9L, MarkupEdits.hit(over, picture, PlanePoint(150.0, 130.0), 3.0) { null }?.id)
        assertNull(MarkupEdits.hit(recipe, picture, PlanePoint(300.0, 200.0), 3.0) { null })
        assertEquals(4L, MarkupEdits.hit(recipe, picture, PlanePoint(300.0, 200.0), 3.0) { extent }?.id)
    }

    @Test fun `marks go to the screen and back through every turn, flip and warp`() {
        for (turns in 0..3) for (mirrored in listOf(false, true)) for (warp in listOf(EditWarp.NONE, EditWarp(-123, 40, -20))) {
            val view = MarkView(picture, EditOrientation(turns, mirrored), warp)
            for ((x, y) in listOf(10.0 to 20.0, 200.0 to 150.0, 390.0 to 290.0)) {
                val shown = view.toDisplay(x, y)
                val back = checkNotNull(view.toSource(shown.x, shown.y))
                assertEquals(x, back.x, 1e-6, "$turns $mirrored $warp")
                assertEquals(y, back.y, 1e-6, "$turns $mirrored $warp")
            }
            val box = ImageRect(10f, 20f, 110f, 70f)
            assertEquals(box, view.unturned(view.turned(box)))
        }
        val turned = MarkView(picture, EditOrientation(1), EditWarp.NONE)
        assertEquals(ImageRect(230f, 10f, 280f, 110f), turned.turned(ImageRect(10f, 20f, 110f, 70f)))
    }

    @Test fun `pen points closer than the spacing are dropped but the ends stay`() {
        val points = listOf(ImagePoint(0f, 0f), ImagePoint(0.1f, 0f), ImagePoint(0.2f, 0.1f), ImagePoint(2f, 0f), ImagePoint(2.1f, 0f))
        assertEquals(listOf(ImagePoint(0f, 0f), ImagePoint(2f, 0f), ImagePoint(2.1f, 0f)), MarkupEdits.thinned(points, 1f))
    }

    @Test fun `the direction of a text is fixed from its first strong letter, or the screen's`() {
        assertTrue(typedRightToLeft("مرحبا Hello", false))
        assertFalse(typedRightToLeft("Hello مرحبا", true))
        assertTrue(typedRightToLeft("123", true))
        assertFalse(typedRightToLeft("123", false))
    }
}
