package com.mudlej.mjgallery.feature.editor

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.media.edit.ContentHash
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.ImagePoint
import com.mudlej.mjgallery.media.edit.MarkPictures
import com.mudlej.mjgallery.media.edit.MarkTextAlign
import com.mudlej.mjgallery.media.edit.MarkTextBody
import com.mudlej.mjgallery.media.edit.PixelSize
import com.mudlej.mjgallery.media.edit.TextLook
import com.mudlej.mjgallery.media.edit.TextMark
import java.security.MessageDigest
import kotlin.math.max
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MarkEmojiFontDeviceTest {
    private val items = HashMap<ContentHash, ByteArray>()
    private val pictures = MarkPictures({ items[it] }, EditorMarkFonts(InstrumentationRegistry.getInstrumentation().targetContext))
    private val source = PixelSize(1600, 1200)
    private val recipe = EditRecipe(EditCrop(0, 0, source.width, source.height))

    private fun keep(bytes: ByteArray) = ContentHash(MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })
        .also { items[it] = bytes }

    private fun colourful(text: String, font: MarkFont, look: TextLook): Int {
        val mark = TextMark(1, keep(MarkTextBody(text, false, "en").encode()), ImagePoint(800f, 600f), MarkupEdits.EMOJI_SIZE, MarkColour.BLUE.argb,
            font.key, look, MarkTextAlign.CENTER)
        val picture = checkNotNull(runBlocking { pictures.of(mark, recipe, source, 160) })
        return picture.pixels.count {
            val r = (it shr 16) and 0xff
            val g = (it shr 8) and 0xff
            val b = it and 0xff
            it ushr 24 >= 128 && max(r, max(g, b)) - minOf(r, g, b) > 80 && !(r < 40 && g < 140 && b > 200)
        }
    }

    @Test fun emojiKeepTheirColourInEveryFontAndLook() {
        for (text in listOf("😀", "🇯🇵", "🏳️‍🌈", "👩🏽‍🚀", "👍🏽", "❤️")) {
            val plain = colourful(text, MarkFont.SANS, TextLook.PLAIN)
            assertTrue("$text plain $plain", plain > 300)
            for (font in MarkFont.entries) for (look in TextLook.entries) {
                val kept = colourful(text, font, look)
                Log.i("MARKEMOJI", "$text ${font.name} $look: $kept of $plain")
                assertTrue("$text ${font.name} $look $kept of $plain", kept >= plain / 4)
            }
        }
    }

    @Test fun aTypedTextWithAnEmojiKeepsItsColourInEveryFont() {
        for (font in MarkFont.entries) {
            val letters = colourful("Hi مرحبا", font, TextLook.PLAIN)
            val mixed = colourful("Hi 😀 مرحبا", font, TextLook.PLAIN)
            Log.i("MARKEMOJI", "mixed ${font.name}: $mixed, letters alone $letters")
            assertTrue("${font.name} letters $letters", letters == 0)
            assertTrue("${font.name} mixed $mixed", mixed > 20)
        }
    }
}
