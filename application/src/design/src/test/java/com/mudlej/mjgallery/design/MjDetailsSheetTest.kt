package com.mudlej.mjgallery.design

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MjDetailsSheetTest {
    @Test fun `copied text drops bidi controls only`() {
        assertEquals("33.888630, 35.495480", withoutBidiControls(ltrIsolated("33.888630, 35.495480")))
        val wrapped = listOf(0x200E, 0x200F, 0x061C, 0x202A, 0x202B, 0x202C, 0x202D, 0x202E, 0x2066, 0x2067, 0x2068, 0x2069)
            .joinToString("") { Char(it).toString() } + "صورة.jpg"
        assertEquals("صورة.jpg", withoutBidiControls(wrapped))
        assertEquals("a b", withoutBidiControls("a b"))
    }

    @Test fun `a path isolates each segment inside one left-to-right run`() {
        val (lri, fsi, pdi) = listOf(0x2066, 0x2068, 0x2069).map { Char(it).toString() }
        assertEquals("${lri}${fsi}Pictures$pdi/${fsi}رحلة$pdi/${fsi}صور$pdi$pdi", ltrSegmentsIsolated("Pictures/رحلة/صور"))
        assertEquals("$lri/$pdi", ltrSegmentsIsolated("/"))
        assertEquals("Pictures/رحلة/صور", withoutBidiControls(ltrSegmentsIsolated("Pictures/رحلة/صور")))
    }
}
