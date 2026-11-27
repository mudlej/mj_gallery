package com.mudlej.mjgallery.media.edit

import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.math.abs
import kotlin.math.max
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MarkTextDeviceTest {
    private val painter = AndroidMarkText(MarkFonts.PHONE)
    private val picture = PixelSize(1600, 1200)

    private fun log(text: String) = Log.i("MARKTEXT", "API${Build.VERSION.SDK_INT} $text")

    private fun mark(body: MarkTextBody, font: String = MarkFonts.SANS, look: TextLook = TextLook.PLAIN, size: Float = 0.08f) =
        TextMark(1, ContentHash("c".repeat(64)), ImagePoint(800f, 600f), size, -0xe1771b, font, look, MarkTextAlign.CENTER)

    private fun drawn(body: MarkTextBody, width: Int, height: Int, rows: Int, warp: EditWarp = EditWarp(-123, 0, 0), font: String = MarkFonts.SANS,
        look: TextLook = TextLook.PLAIN): IntArray {
        val mark = mark(body, font, look)
        val frame = StageFrame.of(EditCrop(0, 0, picture.width, picture.height), width, height, picture, EditCrop(0, 0, picture.width, picture.height))
        val placement = TextPlacement.of(mark, painter.measure(body, font), picture,
            MarkSpace.array(PictureWarp.of(warp, picture.width, picture.height), frame))
        return IntArray(width * height) { -0x1 }.also {
            TextTiles(painter, body, mark, mark.color, placement, width, height, TileCache(), rows).paint(it, width, 0, height)
        }
    }

    @Test fun textInTilesEqualsTextInOnePiece() {
        val body = MarkTextBody("Tiles 123 مرحبا\nسطر ثانٍ 😀", false, "en")
        for (look in TextLook.entries) {
            val whole = drawn(body, 800, 600, 600, look = look)
            assertTrue("$look inked", whole.count { it != -0x1 } > 2_000)
            for (rows in listOf(1, 2, 7, 31, 128)) assertArrayEquals("$look $rows rows", whole, drawn(body, 800, 600, rows, look = look))
        }
        val serif = drawn(body, 800, 600, 600, font = MarkFonts.SERIF)
        assertArrayEquals(serif, drawn(body, 800, 600, 3, font = MarkFonts.SERIF))
        assertNotEquals(serif.toList(), drawn(body, 800, 600, 600).toList())
    }

    @Test fun arabicStaysJoinedAcrossTileEdges() {
        val joined = MarkTextBody("بسم الله الرحمن", true, "ar")
        val apart = MarkTextBody(joined.text.toCharArray().joinToString("‌"), true, "ar")
        val whole = drawn(joined, 800, 600, 600, EditWarp.NONE)
        for (rows in listOf(1, 3, 16)) assertArrayEquals("$rows rows", whole, drawn(joined, 800, 600, rows, EditWarp.NONE))
        val separate = drawn(apart, 800, 600, 600, EditWarp.NONE)
        val differing = whole.indices.count { whole[it] != separate[it] }
        log("joined and separated letters differ in $differing pixels")
        assertTrue(differing > 1_000)
    }

    private fun colourful(pixels: IntArray) = pixels.count {
        val r = (it shr 16) and 0xff
        val g = (it shr 8) and 0xff
        val b = it and 0xff
        max(r, max(g, b)) - minOf(r, g, b) > 80 && !(r < 40 && g < 140 && b > 200)
    }

    @Test fun emojiKeepTheirColour() {
        val colourful = colourful(drawn(MarkTextBody("😀", false, "en"), 800, 600, 600, EditWarp.NONE))
        log("emoji pixels away from the ink colour: $colourful")
        assertTrue(colourful > 200)
    }

    @Test fun emojiOfSeveralCodePointsKeepTheirColourInEveryLookAndFont() {
        val emoji = listOf("😀", "🇯🇵", "🏳️‍🌈", "👩🏽‍🚀", "👍🏽", "❤️")
        for (text in emoji) {
            val body = MarkTextBody(text, false, "en")
            val plain = colourful(drawn(body, 800, 600, 600, EditWarp.NONE))
            assertTrue("$text plain $plain", plain > 200)
            assertTrue("$text is one glyph", painter.measure(body, MarkFonts.SANS).width < 2.5 * MarkTextPainter.LAYOUT_SIZE)
            for (look in TextLook.entries) for (font in listOf(MarkFonts.SANS, MarkFonts.SERIF, MarkFonts.MONOSPACE)) {
                val kept = colourful(drawn(body, 800, 600, 600, EditWarp.NONE, font, look))
                log("$text $look '$font': $kept of $plain")
                assertTrue("$text $look '$font' $kept of $plain", kept >= plain * 9 / 10)
            }
        }
        val mixed = colourful(drawn(MarkTextBody("Hi 😀 مرحبا", false, "en"), 800, 600, 600, EditWarp.NONE))
        assertTrue("mixed $mixed", mixed > 100)
    }

    @Test fun lineBreaksOnlyWhereTyped() {
        val one = painter.measure(MarkTextBody("A long line that never wraps however wide it grows on the page", false, "en"), MarkFonts.SANS)
        val two = painter.measure(MarkTextBody("A long line\nthat wraps once", false, "en"), MarkFonts.SANS)
        assertTrue(one.width > 4 * one.height)
        assertTrue(two.height > 1.5 * one.height - 2 * AndroidMarkText.PAD_Y * MarkTextPainter.LAYOUT_SIZE)
    }

    @Test fun theSameTextAtPreviewAndExportScaleStaysWithinTheBound() {
        val body = MarkTextBody("Preview 42 مرحبا", false, "en")
        val export = drawn(body, 1600, 1200, 1200)
        for (k in listOf(2, 4)) {
            val preview = drawn(body, 1600 / k, 1200 / k, 1200 / k)
            val expected = box(export, 1600, 1200, k)
            var largest = 0
            var total = 0L
            var count = 0
            for (i in preview.indices) for (shift in intArrayOf(0, 8, 16)) {
                val d = abs(((preview[i] shr shift) and 0xff) - ((expected[i] shr shift) and 0xff))
                largest = max(largest, d)
                total += d
                count++
            }
            val mean = total.toDouble() / count
            log("text at 1/$k: largest $largest mean ${"%.3f".format(mean)}")
            assertTrue("1/$k largest $largest", largest <= SCALED_LARGEST)
            assertTrue("1/$k mean $mean", mean <= SCALED_MEAN)
        }
    }

    @Test fun measuringAndDrawingAgreeOnTheBox() {
        val body = MarkTextBody("Box", false, "en")
        val extent = painter.measure(body, MarkFonts.SANS)
        assertEquals(extent, painter.measure(body, MarkFonts.SANS))
        val box = mark(body).textBox(extent, picture)
        val pixels = drawn(body, 1600, 1200, 1200, EditWarp.NONE, look = TextLook.PLATE)
        for (y in 0 until 1200) for (x in 0 until 1600) if (pixels[y * 1600 + x] != -0x1) {
            assertTrue("($x, $y) outside $box", x + 0.5 >= box.left - 1 && x + 0.5 <= box.right + 1 && y + 0.5 >= box.top - 1 && y + 0.5 <= box.bottom + 1)
        }
    }

    private fun box(values: IntArray, w: Int, h: Int, k: Int): IntArray {
        val ow = w / k
        val oh = h / k
        return IntArray(ow * oh) { index ->
            val ox = index % ow
            val oy = index / ow
            var r = 0
            var g = 0
            var b = 0
            for (y in oy * k until oy * k + k) for (x in ox * k until ox * k + k) {
                val p = values[y * w + x]
                r += (p shr 16) and 0xff
                g += (p shr 8) and 0xff
                b += p and 0xff
            }
            val n = k * k
            -0x1000000 or (((r + n / 2) / n) shl 16) or (((g + n / 2) / n) shl 8) or ((b + n / 2) / n)
        }
    }

    private companion object {
        const val SCALED_LARGEST = 160
        const val SCALED_MEAN = 2.0
    }
}
