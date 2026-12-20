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

    @Test fun `copied text strips display and embedded bidi controls`() {
        assertEquals("phototxt.exe", detailCopyText("photo\u202Etxt.exe"))
        assertEquals("Pictures/رحلة/صور", detailCopyText(ltrSegmentsIsolated("Pictures/رحلة/صور")))
        assertEquals("33.888630, 35.495480", detailCopyText(ltrIsolated("33.888630, 35.495480")))
        assertEquals("صورة.jpg", detailCopyText("صورة\u200F.jpg"))
    }

    @Test fun `displayed values drop embedded bidi overrides before isolation`() {
        val (lri, fsi, pdi) = listOf(0x2066, 0x2068, 0x2069).map { Char(it).toString() }
        val hostile = "photo\u202Etxt.exe"
        assertEquals("phototxt.exe", detailDisplayText(hostile, ltr = false))
        assertEquals("${lri}phototxt.exe$pdi", detailDisplayText("$lri$hostile$pdi", ltr = false))
        assertEquals("${fsi}phototxt.exe$pdi", detailDisplayText("$fsi$hostile$pdi", ltr = false))
        assertEquals("${lri}${fsi}Pictures$pdi/${fsi}phototxt.exe$pdi$pdi",
            detailDisplayText("Pictures/$hostile", ltr = true))
    }

    @Test fun `detail lines keep rows in order when pairing is disabled`() {
        val rows = listOf(MjDetail("Name", "photo.jpg"), MjDetail("Type", "image/jpeg"), MjDetail("Size", "1.2 MB"))
        assertEquals(rows.map { listOf(it) }, detailLines(rows, pairs = false))
    }

    @Test fun `detail lines pair only adjacent short rows`() {
        val shortName = MjDetail("Name", "photo.jpg")
        val wrappedShort = MjDetail("Name", ltrIsolated("صورة.jpg"))
        val longLabel = MjDetail("A label longer than sixteen chars", "x")
        val shortSize = MjDetail("Size", "1.2 MB")
        val longValue = MjDetail("Type", "a-value-longer-than-16")
        val finalRow = MjDetail("Folder", "DCIM")
        val rows = listOf(shortName, wrappedShort, longLabel, shortSize, longValue, finalRow)

        assertEquals(
            listOf(listOf(shortName, wrappedShort), listOf(longLabel), listOf(shortSize), listOf(longValue), listOf(finalRow)),
            detailLines(rows, pairs = true),
        )
        assertEquals(rows, detailLines(rows, pairs = true).flatten())
    }
}
