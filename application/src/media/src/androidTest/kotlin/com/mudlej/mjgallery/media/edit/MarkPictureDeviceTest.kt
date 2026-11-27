package com.mudlej.mjgallery.media.edit

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MarkPictureDeviceTest {
    private val items = HashMap<ContentHash, ByteArray>()
    private val pictures = MarkPictures({ items[it] }, MarkFonts.PHONE)
    private val source = PixelSize(4000, 3000)
    private val recipe = EditRecipe(EditCrop(0, 0, source.width, source.height))
    private val blue = -0xe1771b

    private fun keep(bytes: ByteArray) = ContentHash(MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })
        .also { items[it] = bytes }

    private fun text(body: MarkTextBody, look: TextLook = TextLook.PLAIN, font: String = MarkFonts.SANS, color: Int = blue) =
        TextMark(1, keep(body.encode()), ImagePoint(2000f, 1500f), 0.05f, color, font, look)

    private fun drawn(mark: MarkItem, recipe: EditRecipe = this.recipe, size: Int = 160) =
        checkNotNull(runBlocking { pictures.of(mark, recipe, source, size) })

    private fun MarkPicture.inked() = pixels.count { it ushr 24 >= 128 }

    @Test fun aTextsPictureHasItsInkInItsColourInEveryLook() {
        val body = MarkTextBody("Hello 42", false, "en")
        val plain = drawn(text(body))
        assertEquals(160, maxOf(plain.width, plain.height))
        assertTrue("plain ${plain.inked()}", plain.inked() in 300 until plain.pixels.size / 2)
        assertTrue(plain.pixels.filter { it ushr 24 == 255 }.all { it == blue })
        val plate = drawn(text(body, TextLook.PLATE))
        assertTrue("plate ${plate.inked()}", plate.inked() > 2 * plain.inked())
        assertTrue(plate.pixels.count { it == blue } > plate.inked() / 2)
        assertTrue(plate.pixels.any { it == -0x1 })
        val outline = drawn(text(body, TextLook.OUTLINE, color = -0x1))
        assertTrue(outline.pixels.any { it == -0x1 } && outline.pixels.any { it == -0x1000000 })
        assertFalse(plain.pixels.contentEquals(drawn(text(body, font = MarkFonts.SERIF)).pixels))
    }

    @Test fun arabicIsJoinedAndALongLineShowsWhereItsReadingStarts() {
        val joined = MarkTextBody("بسم الله", true, "ar")
        val apart = MarkTextBody(joined.text.toCharArray().joinToString("‌"), true, "ar")
        val whole = drawn(text(joined))
        assertTrue("arabic ${whole.inked()}", whole.inked() > 300)
        assertFalse(whole.pixels.contentEquals(drawn(text(apart)).pixels))
        val long = drawn(text(MarkTextBody("MMM" + " ".repeat(60) + ".", false, "en")))
        val longRtl = drawn(text(MarkTextBody("MMM" + " ".repeat(60) + ".", true, "en")))
        fun MarkPicture.leftShare(): Double {
            var left = 0
            var all = 0
            for (y in 0 until height) for (x in 0 until width) if (pixels[y * width + x] ushr 24 >= 128) {
                all++
                if (x < width / 2) left++
            }
            return left.toDouble() / all.coerceAtLeast(1)
        }
        assertTrue("${long.width} × ${long.height}", long.height >= 40 && long.inked() > 100)
        assertTrue("left to right ${long.leftShare()}", long.leftShare() > 0.9)
        assertTrue("right to left ${longRtl.leftShare()}", longRtl.inked() > 100 && longRtl.leftShare() < 0.1)
    }

    @Test fun everyKindHasAPictureAndATurnedPhotoTurnsIt() {
        val points = (0..40).map { ImagePoint(400f + it * 70f, 1200f + 300f * (it % 5)) }
        val marks = listOf(
            StrokeMark(1, false, keep(StrokePoints.encode(points)), StrokePoints.bounds(points), 0.004f, -0x1),
            StrokeMark(2, true, keep(StrokePoints.encode(points)), StrokePoints.bounds(points), 0.012f, -0x227cb),
            LineMark(3, true, ImagePoint(3200f, 2700f), ImagePoint(2000f, 1800f), 0.004f, -0x1000000),
            ShapeMark(4, EditShape.RECTANGLE, ImageRect(800f, 600f, 2400f, 1500f), 0.004f, blue),
            ShapeMark(5, EditShape.ELLIPSE, ImageRect(1600f, 300f, 3600f, 2100f), 0.004f, blue),
            text(MarkTextBody("مرحبا\n١٢٣", true, "ar"), TextLook.PLATE),
        )
        for (mark in marks) {
            val picture = drawn(mark)
            assertTrue("${mark.kind} ${picture.inked()}", picture.inked() > 100)
            val turned = drawn(mark, recipe.copy(orientation = EditOrientation(1, true)))
            assertEquals("${mark.kind}", picture.width to picture.height, turned.height to turned.width)
            assertEquals("${mark.kind}", picture.inked(), turned.inked())
        }
    }
}
