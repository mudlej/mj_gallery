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
import com.mudlej.mjgallery.media.edit.MarkFonts
import com.mudlej.mjgallery.media.edit.MarkTextAlign
import com.mudlej.mjgallery.media.edit.PictureMark
import com.mudlej.mjgallery.media.edit.PixelSize
import com.mudlej.mjgallery.media.edit.PlanePoint
import com.mudlej.mjgallery.media.edit.ShapeMark
import com.mudlej.mjgallery.media.edit.StrokeMark
import com.mudlej.mjgallery.media.edit.TextExtent
import com.mudlej.mjgallery.media.edit.TextLook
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

    @Test fun `a picked emoji is a plain text in the phone's font at the middle of the visible picture`() {
        val plain = EditRecipe(EditCrop(100, 50, 300, 250))
        val view = MarkView(picture, plain.orientation, plain.warp)
        val mark = MarkupEdits.emoji(7, hash, plain, view, -0x10000)
        assertEquals(TextMark(7, hash, ImagePoint(200f, 150f), MarkupEdits.EMOJI_SIZE, -0x10000, MarkFonts.SANS, TextLook.PLAIN,
            MarkTextAlign.CENTER, EditOrientation()), mark)
        assertTrue(MarkupEdits.EMOJI_SIZE > MarkupEdits.TEXT_SIZE)
        val added = MarkupEdits.added(recipe, MarkupEdits.emoji(MarkupEdits.nextId(recipe), hash, recipe, view, -1))
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), added.marks.map { it.id })
        assertEquals(recipe, MarkupEdits.removed(added, 5))
        val turned = EditRecipe(EditCrop(0, 100, 150, 300), EditOrientation(quarterTurns = 1))
        val upright = MarkupEdits.emoji(1, hash, turned, MarkView(picture, turned.orientation, turned.warp), -1)
        assertEquals(turned.orientation, upright.upright)
        assertEquals(ImagePoint(75f, 200f), upright.center)
    }

    @Test fun `a picked picture lies in the middle of the visible picture, two fifths of its shorter side long, in its own proportions`() {
        val plain = EditRecipe(EditCrop(100, 50, 300, 250))
        val view = MarkView(picture, plain.orientation, plain.warp)
        val wide = MarkupEdits.picture(7, hash, PixelSize(2048, 1024), plain, view)
        assertEquals(PictureMark(7, hash, ImageRect(160f, 130f, 240f, 170f), PixelSize(2048, 1024), EditOrientation()), wide)
        val tall = MarkupEdits.picture(8, hash, PixelSize(300, 600), plain, view)
        assertEquals(ImageRect(180f, 110f, 220f, 190f), tall.frame)
        val turned = EditRecipe(EditCrop(0, 100, 150, 300), EditOrientation(quarterTurns = 1, mirrored = true))
        val upright = MarkupEdits.picture(1, hash, PixelSize(2048, 1024), turned, MarkView(picture, turned.orientation, turned.warp))
        assertEquals(turned.orientation, upright.upright)
        assertEquals(ImageRect(60f, 170f, 90f, 230f), upright.frame)
        val added = MarkupEdits.added(recipe, MarkupEdits.picture(MarkupEdits.nextId(recipe), hash, PixelSize(8, 8), recipe, view))
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), added.marks.map { it.id })
        assertEquals(recipe, MarkupEdits.removed(added, 5))
    }

    @Test fun `a picture keeps its proportions however it is resized, and moving keeps its size`() {
        val mark = PictureMark(9, hash, ImageRect(100f, 100f, 300f, 200f), PixelSize(200, 100))
        val box = checkNotNull(MarkupEdits.box(mark, picture, null))
        assertEquals(mark.frame, box)
        fun frame(to: ImageRect) = (MarkupEdits.reframed(mark, box, to) as PictureMark).frame
        assertEquals(ImageRect(100f, 100f, 400f, 250f), frame(ImageRect(100f, 100f, 400f, 210f)))
        assertEquals(ImageRect(100f, 100f, 400f, 250f), frame(ImageRect(100f, 100f, 310f, 250f)))
        assertEquals(ImageRect(140f, 120f, 300f, 200f), frame(ImageRect(200f, 120f, 300f, 200f)))
        assertEquals(ImageRect(300f, 200f, 400f, 250f), frame(ImageRect(300f, 200f, 400f, 210f)))
        assertEquals(ImageRect(100f, 75f, 400f, 225f), frame(MarkupEdits.edge(box, MarkEdge.RIGHT, 400f)))
        assertEquals(ImageRect(150f, 100f, 250f, 150f), frame(MarkupEdits.edge(box, MarkEdge.BOTTOM, 150f)))
        assertEquals(ImageRect(50f, 75f, 350f, 225f), frame(MarkupEdits.scaled(box, 1.5f)))
        val tiny = frame(ImageRect(100f, 100f, 100.5f, 100.2f))
        assertEquals(MarkupEdits.MIN_SIZE, tiny.height, 1e-4f)
        assertEquals(2 * MarkupEdits.MIN_SIZE, tiny.width, 1e-4f)
        assertEquals(ImageRect(107.5f, 80f, 307.5f, 180f), (MarkupEdits.moved(mark, box, 7.5f, -20f) as PictureMark).frame)
        assertEquals(mark.pixels, (MarkupEdits.reframed(mark, box, ImageRect(0f, 0f, 10f, 10f)) as PictureMark).pixels)
    }

    @Test fun `a picture is hit anywhere inside its frame, topmost first, and has no tool of its own`() {
        val mark = PictureMark(9, hash, ImageRect(100f, 100f, 300f, 200f), PixelSize(200, 100))
        val with = recipe.copy(marks = listOf(mark, shape))
        assertEquals(9L, MarkupEdits.hit(with, picture, PlanePoint(250.0, 180.0), 4.0) { null }?.id)
        assertEquals(2L, MarkupEdits.hit(with, picture, PlanePoint(100.0, 130.0), 4.0) { null }?.id)
        assertEquals(9L, MarkupEdits.hit(recipe.copy(marks = listOf(shape, mark)), picture, PlanePoint(100.0, 130.0), 4.0) { null }?.id)
        assertNull(MarkupEdits.hit(with, picture, PlanePoint(320.0, 130.0), 4.0) { null })
        assertNull(modeOf(mark))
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
        assertEquals(0.0921954f, wider.size, 1e-5f)
        assertEquals(ImageRect(100f, 100f, 102f, 160f), MarkupEdits.edge(shape.frame, MarkEdge.RIGHT, 50f))
    }

    @Test fun `a tap picks the topmost mark near its line or inside its box`() {
        assertEquals(1L, MarkupEdits.hit(recipe, picture, PlanePoint(20.0, 25.5), 3.0) { null }?.id)
        assertNull(MarkupEdits.hit(recipe, picture, PlanePoint(20.0, 40.0), 3.0) { null })
        assertEquals(2L, MarkupEdits.hit(recipe, picture, PlanePoint(150.0, 100.0), 3.0) { null }?.id)
        val over = recipe.copy(marks = recipe.marks + shape.copy(id = 9))
        assertEquals(9L, MarkupEdits.hit(over, picture, PlanePoint(150.0, 100.0), 3.0) { null }?.id)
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

    @Test fun `a shape is hit near its outline, not across its middle, and a small one all over`() {
        val rectangle = ShapeMark(10, EditShape.RECTANGLE, ImageRect(100f, 100f, 300f, 200f), 0.01f, -1)
        val ellipse = ShapeMark(11, EditShape.ELLIPSE, ImageRect(100f, 100f, 300f, 200f), 0.01f, -1)
        val small = ShapeMark(12, EditShape.RECTANGLE, ImageRect(350f, 250f, 353f, 252f), 0.01f, -1)
        val shapes = EditRecipe(EditCrop(0, 0, 400, 300), marks = listOf(rectangle, ellipse, small))
        assertNull(MarkupEdits.hit(shapes, picture, PlanePoint(200.0, 150.0), 3.0) { null })
        assertEquals(10L, MarkupEdits.hit(shapes, picture, PlanePoint(150.0, 100.0), 3.0) { null }?.id)
        assertEquals(11L, MarkupEdits.hit(shapes, picture, PlanePoint(270.7, 185.4), 3.0) { null }?.id)
        assertEquals(12L, MarkupEdits.hit(shapes, picture, PlanePoint(351.5, 251.0), 3.0) { null }?.id)
    }

    @Test fun `resizing a text follows the ratio of the box diagonals and never goes below the smallest size`() {
        val doubled = MarkupEdits.reframed(text, ImageRect(0f, 0f, 100f, 40f), ImageRect(0f, 0f, 200f, 80f)) as TextMark
        assertEquals(0.1f, doubled.size, 1e-5f)
        val stretched = MarkupEdits.reframed(text, ImageRect(0f, 0f, 100f, 40f), ImageRect(0f, 0f, 200f, 40.0001f)) as TextMark
        assertTrue(stretched.size > 0.05f)
        val shrunk = MarkupEdits.reframed(text, ImageRect(0f, 0f, 100f, 40f), ImageRect(0f, 0f, 10f, 4f)) as TextMark
        assertEquals(MarkupEdits.MIN_TEXT_SIZE, shrunk.size, 1e-9f)
    }

    @Test fun `a mark is shown at the display point of each of the eight orientations`() {
        assertEquals(PlanePoint(10.0, 20.0), MarkView(picture, EditOrientation(0, false), EditWarp.NONE).toDisplay(10.0, 20.0))
        assertEquals(PlanePoint(390.0, 20.0), MarkView(picture, EditOrientation(0, true), EditWarp.NONE).toDisplay(10.0, 20.0))
        assertEquals(PlanePoint(280.0, 10.0), MarkView(picture, EditOrientation(1, false), EditWarp.NONE).toDisplay(10.0, 20.0))
        assertEquals(PlanePoint(280.0, 390.0), MarkView(picture, EditOrientation(1, true), EditWarp.NONE).toDisplay(10.0, 20.0))
        assertEquals(PlanePoint(390.0, 280.0), MarkView(picture, EditOrientation(2, false), EditWarp.NONE).toDisplay(10.0, 20.0))
        assertEquals(PlanePoint(10.0, 280.0), MarkView(picture, EditOrientation(2, true), EditWarp.NONE).toDisplay(10.0, 20.0))
        assertEquals(PlanePoint(20.0, 390.0), MarkView(picture, EditOrientation(3, false), EditWarp.NONE).toDisplay(10.0, 20.0))
        assertEquals(PlanePoint(20.0, 10.0), MarkView(picture, EditOrientation(3, true), EditWarp.NONE).toDisplay(10.0, 20.0))
    }

    @Test fun `the direction of a text is fixed from its first strong letter, or the screen's`() {
        assertTrue(typedRightToLeft("مرحبا Hello", false))
        assertFalse(typedRightToLeft("Hello مرحبا", true))
        assertTrue(typedRightToLeft("123", true))
        assertFalse(typedRightToLeft("123", false))
    }
}
