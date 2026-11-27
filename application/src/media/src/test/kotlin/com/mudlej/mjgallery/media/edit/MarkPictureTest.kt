package com.mudlej.mjgallery.media.edit

import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MarkPictureTest {
    private val fixtures = MarkFixtures()
    private val pictures = MarkPictures(MarkLibrary(fixtures.contents, MarkFixtures.BoxPainter) { it })
    private val source = PixelSize(4000, 3000)
    private val red = -0x10000
    private val blue = -0xffff01
    private val size = 160

    private fun recipe(orientation: EditOrientation = EditOrientation(), warp: EditWarp = EditWarp.NONE) =
        EditRecipe(EditCrop(0, 0, source.width, source.height), orientation, warp = warp)

    private fun drawn(mark: MarkItem, recipe: EditRecipe = recipe(), size: Int = this.size): MarkPicture =
        checkNotNull(runBlocking { pictures.of(mark, recipe, source, size) })

    private fun MarkPicture.alpha(x: Int, y: Int) = pixels[y * width + x] ushr 24

    private fun MarkPicture.inked() = pixels.count { it ushr 24 != 0 }

    private fun MarkPicture.assertEdgeClear(name: String) {
        for (x in 0 until width) assertTrue(alpha(x, 0) == 0 && alpha(x, height - 1) == 0, "$name column $x")
        for (y in 0 until height) assertTrue(alpha(0, y) == 0 && alpha(width - 1, y) == 0, "$name row $y")
    }

    private fun wave(width: Float, color: Int = red, highlighter: Boolean = false) = fixtures.stroke(1,
        (0..60).map { ImagePoint(500f + it * 50f, 1500f + 400f * kotlin.math.sin(it / 6f)) }, width, color, highlighter)

    @Test fun `every kind is drawn inside its picture, which is as long as asked`() {
        val marks = listOf(
            "pen" to wave(0.01f),
            "highlighter" to wave(0.03f, highlighter = true),
            "line" to LineMark(2, false, ImagePoint(300f, 2800f), ImagePoint(3700f, 200f), 0.008f, blue),
            "arrow" to LineMark(3, true, ImagePoint(3000f, 500f), ImagePoint(1000f, 600f), 0.008f, blue),
            "rectangle" to ShapeMark(4, EditShape.RECTANGLE, ImageRect(100f, 100f, 2100f, 1100f), 0.008f, blue),
            "ellipse" to ShapeMark(5, EditShape.ELLIPSE, ImageRect(-200f, 2000f, 900f, 3300f), 0.016f, blue),
        )
        for ((name, mark) in marks) {
            val picture = drawn(mark)
            assertEquals(picture.width * picture.height, picture.pixels.size, name)
            assertEquals(size, maxOf(picture.width, picture.height), name)
            assertTrue(picture.inked() > 60, "$name inked ${picture.inked()}")
            picture.assertEdgeClear(name)
        }
        val text = drawn(fixtures.text(6, MarkTextBody("Hi 12\nok", false, "en"), ImagePoint(2000f, 1500f), 0.1f, red))
        assertEquals(size, maxOf(text.width, text.height))
        assertTrue(text.inked() > 300, "text inked ${text.inked()}")
        assertTrue(text.pixels.all { it ushr 24 == 0 || it == red })
    }

    @Test fun `a stroke and a shape keep their colour and their proportions`() {
        val stroke = drawn(fixtures.stroke(1, listOf(ImagePoint(1000f, 1000f), ImagePoint(3000f, 1000f)), 0.05f, red))
        assertEquals(red, stroke.pixels[stroke.height / 2 * stroke.width + stroke.width / 2])
        assertTrue(stroke.pixels.all { it ushr 24 == 0 || it and 0xffffff == red and 0xffffff })
        val shape = drawn(ShapeMark(2, EditShape.RECTANGLE, ImageRect(1000f, 1000f, 3000f, 2000f), 0.01f, blue))
        assertTrue(shape.pixels.all { it ushr 24 == 0 || it and 0xffffff == blue and 0xffffff })
        val margin = 2 * (size / 12)
        assertTrue(abs(shape.width - margin - 2 * (shape.height - margin)) <= 4, "${shape.width} × ${shape.height}")
        assertEquals(0, shape.alpha(shape.width / 2, shape.height / 2), "hollow")
        val marker = drawn(wave(0.03f, color = -0x100, highlighter = true))
        assertTrue(marker.pixels.maxOf { it ushr 24 } in 120..136, "half ink")
    }

    @Test fun `a hairline across the whole photo is still plainly visible`() {
        val hair = fixtures.stroke(1, listOf(ImagePoint(100f, 200f), ImagePoint(3900f, 2800f)), 0.0005f, -0x1)
        val picture = drawn(hair)
        for (x in picture.width / 4 until 3 * picture.width / 4) {
            assertTrue((0 until picture.height).any { picture.alpha(x, it) >= 200 }, "column $x")
        }
        val box = drawn(ShapeMark(2, EditShape.ELLIPSE, ImageRect(0f, 0f, 4000f, 3000f), 0.0005f, -0x1000000))
        assertTrue(box.pixels.count { it ushr 24 >= 200 } > 300)
        val small = drawn(hair, size = 48)
        assertTrue(small.pixels.count { it ushr 24 >= 200 } > 20)
    }

    @Test fun `a dot stays small and a long text shows its start`() {
        val dot = drawn(fixtures.stroke(1, listOf(ImagePoint(700f, 700f)), 0.01f, red))
        assertTrue(dot.inked() in 200..(dot.width * dot.height / 6), "dot ${dot.inked()} of ${dot.width * dot.height}")
        val long = "Start" + " ".repeat(40) + "End"
        val ltr = drawn(fixtures.text(2, MarkTextBody(long, false, "en"), ImagePoint(2000f, 1500f), 0.05f, red))
        assertTrue(ltr.width <= size && ltr.height >= size / 5, "${ltr.width} × ${ltr.height}")
        fun MarkPicture.half(right: Boolean) = (0 until height).sumOf { y ->
            (0 until width / 2).count { x -> alpha(if (right) x + width / 2 else x, y) != 0 }
        }
        assertTrue(ltr.half(false) > 0 && ltr.half(true) == 0, "left to right starts at the left")
        val rtl = drawn(fixtures.text(3, MarkTextBody(long, true, "ar"), ImagePoint(2000f, 1500f), 0.05f, red))
        assertTrue(rtl.half(true) > 0 && rtl.half(false) == 0, "right to left starts at the right")
    }

    @Test fun `the picture follows the photo's turns, flips and straightening`() {
        val arrow = LineMark(1, true, ImagePoint(500f, 500f), ImagePoint(3500f, 1500f), 0.01f, red)
        val upright = drawn(arrow)
        for (turns in 0..3) for (mirrored in listOf(false, true)) {
            val orientation = EditOrientation(turns, mirrored)
            val turned = drawn(arrow, recipe(orientation))
            val expected = EditGeometry.orient(upright.pixels, upright.width, upright.height, orientation)
            assertEquals(if (turns % 2 == 1) upright.height else upright.width, turned.width)
            assertTrue(expected.contentEquals(turned.pixels), "$turns $mirrored")
        }
        val level = drawn(LineMark(2, false, ImagePoint(500f, 1500f), ImagePoint(3500f, 1500f), 0.01f, red))
        val tilted = drawn(LineMark(2, false, ImagePoint(500f, 1500f), ImagePoint(3500f, 1500f), 0.01f, red), recipe(warp = EditWarp(300, 0, 0)))
        assertTrue(tilted.height > 3 * level.height, "${level.height} then ${tilted.height}")
        tilted.assertEdgeClear("tilted")
    }

    @Test fun `a mark whose stroke or text cannot be read has no picture`() {
        val lost = StrokeMark(1, false, ContentHash("e".repeat(64)), ImageRect(0f, 0f, 100f, 100f), 0.01f, red)
        assertNull(runBlocking { pictures.of(lost, recipe(), source, size) })
        val text = TextMark(2, ContentHash("f".repeat(64)), ImagePoint(10f, 10f), 0.05f, red)
        assertNull(runBlocking { pictures.of(text, recipe(), source, size) })
        assertNotNull(runBlocking { pictures.of(wave(0.01f), recipe(), source, size) })
    }
}
