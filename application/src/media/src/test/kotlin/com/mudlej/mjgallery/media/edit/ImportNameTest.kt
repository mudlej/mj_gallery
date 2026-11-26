package com.mudlej.mjgallery.media.edit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ImportNameTest {
    @Test fun `ordinary names keep their base and take the sniffed extension`() {
        assertEquals("IMG_2024.jpg", sanitizeImportName("IMG_2024.jpg", "jpg"))
        assertEquals("holiday.png", sanitizeImportName("holiday.jpg", "png"))
        assertEquals("clip.mp4", sanitizeImportName("clip", "mp4"))
        assertEquals("photo.JPG.jpg", sanitizeImportName("photo.JPG.exe", "jpg"))
        assertEquals("صورة العيد.jpg", sanitizeImportName("صورة العيد.jpeg", "jpg"))
    }

    @Test fun `paths are cut to their last segment`() {
        assertEquals("passwd.jpg", sanitizeImportName("../../etc/passwd", "jpg"))
        assertEquals("c.jpg", sanitizeImportName("a/b\\c.png", "jpg"))
        assertEquals("shadow.jpg", sanitizeImportName("/data/data/com.mudlej.mjgallery/shadow", "jpg"))
        assertEquals(IMPORT_DEFAULT_NAME + ".jpg", sanitizeImportName("dir/", "jpg"))
    }

    @Test fun `control, format and bidirectional characters are removed`() {
        assertEquals("ab c.jpg", sanitizeImportName("a\u0000b\nc.jpg", "jpg"))
        assertEquals("txt.jpg", sanitizeImportName("‮txt.exe", "jpg"))
        assertEquals("ab.jpg", sanitizeImportName("a‏b⁦.jpg", "jpg"))
        assertEquals("a b.jpg", sanitizeImportName("a\tb.jpg", "jpg"))
        assertEquals("a b.jpg", sanitizeImportName("a　  b.jpg", "jpg"))
        assertEquals("ab.jpg", sanitizeImportName("a\uD800b.jpg", "jpg"))
        assertEquals("ab.jpg", sanitizeImportName("ab.jpg", "jpg"))
    }

    @Test fun `leading dots, reserved names and characters FAT cards refuse are neutralised`() {
        assertEquals("hidden.jpg", sanitizeImportName(".hidden.png", "jpg"))
        assertEquals("x.jpg", sanitizeImportName("...x", "jpg"))
        listOf("....", ".", "..", "CON.jpg", "con", "Nul.png", "COM1", "lpt9.gif", "   ", "", null).forEach {
            assertEquals("$IMPORT_DEFAULT_NAME.jpg", sanitizeImportName(it, "jpg"), "$it")
        }
        assertEquals("console.jpg", sanitizeImportName("console.jpg", "jpg"))
        assertEquals("a_b_c_d_e_f_g_.jpg", sanitizeImportName("a:b*c?d\"e<f>g|.jpg", "jpg"))
        assertEquals("name.jpg", sanitizeImportName("name. . .", "jpg"))
    }

    @Test fun `the length is bounded without splitting a character`() {
        val long = sanitizeImportName("a".repeat(500) + ".jpg", "jpg")
        assertEquals("a".repeat(100) + ".jpg", long)
        val emoji = sanitizeImportName("😀".repeat(150), "png")
        assertEquals(100, emoji.removeSuffix(".png").codePointCount(0, emoji.length - 4))
        assertFalse(Character.isHighSurrogate(emoji.removeSuffix(".png").last()))
    }

    @Test fun `the extension is only letters and digits`() {
        assertEquals("a.x", sanitizeImportName("a.jpg", "../x"))
        assertEquals("a", sanitizeImportName("a.jpg", ""))
        assertTrue(sanitizeImportName("a", "MP4").endsWith(".mp4"))
    }
}
