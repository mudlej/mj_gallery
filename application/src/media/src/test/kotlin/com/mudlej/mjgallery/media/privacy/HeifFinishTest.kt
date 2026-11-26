package com.mudlej.mjgallery.media.privacy

import java.nio.file.Files
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class HeifFinishTest {
    private val tile = ascii("TILEPIXELS-0")
    private val other = ascii("TILEPIXELS-1")
    private val icc = ByteArray(530) { (it * 7).toByte() }

    private fun grid(wide: Boolean) = heifFile(
        items = listOf(HeifTestItem(1, "hvc1", tile), HeifTestItem(2, "hvc1", other), HeifTestItem(3, "grid", ascii("GRID"), method = 1)),
        refs = listOf(HeifTestRef("dimg", 3, 1, 2)),
        primary = 3,
        associations = mapOf(1 to listOf(1), 2 to listOf(1), 3 to listOf(2)),
        gap = ByteArray(0),
        wide = wide,
    )

    private fun tagged(bytes: ByteArray): ByteArray {
        val file = Files.createTempFile("colr", ".heic").toFile()
        return try {
            file.writeBytes(bytes)
            HeifFinish.tag(file, icc)
            file.readBytes()
        } finally {
            file.delete()
        }
    }

    @Test
    fun `the primary item and its tiles get an ICC colour property and every tile still points at its own bytes`() {
        for (wide in listOf(false, true)) {
            val input = grid(wide)
            val output = tagged(input.bytes)
            val meta = parsedHeifMeta(output)
            assertEquals(listOf("hvcC", "ispe", "colr"), meta.properties)
            val colr = meta.propertyBoxes.last()
            assertEquals("prof", String(output.copyOfRange(colr.payloadStart.toInt() + meta.offsetIn(output), colr.payloadStart.toInt() + meta.offsetIn(output) + 4), Charsets.ISO_8859_1))
            for (id in 1L..3L) {
                val entry = meta.associations.single().entries.single { it.first == id }.second
                assertEquals(2, entry[if (wide) 4 else 2].toInt() and 0xff)
                assertEquals(3, (if (wide) ((entry[7].toInt() and 0x7f) shl 8) or (entry[8].toInt() and 0xff) else entry[4].toInt() and 0x7f))
            }
            for ((id, bytes) in listOf(1L to tile, 2L to other)) {
                val extent = meta.locations.single { it.id == id }.extents.single()
                assertArrayEquals(bytes, output.copyOfRange(extent.offset.toInt(), extent.end.toInt()), "item $id wide=$wide")
            }
            assertEquals(input.bytes.size + 8 + 4 + icc.size + 3 * (if (wide) 2 else 1), output.size)
            HeifStrip.inspectBytes(output)
        }
    }

    @Test
    fun `free payloads are cleared in place and nothing else changes`() {
        val input = heifFile(listOf(HeifTestItem(1, "hvc1", tile)), emptyList(), primary = 1, associations = mapOf(1 to listOf(1)),
            gap = ByteArray(0), trailingBoxes = isoBox("free", ascii("STALE-MUXER-BYTES")))
        val file = Files.createTempFile("free", ".heic").toFile()
        try {
            file.writeBytes(input.bytes)
            HeifFinish.clearFree(file)
            val output = file.readBytes()
            val free = topLevel(output).single { it.type == "free" }
            assertEquals(input.bytes.size, output.size)
            assertTrue(output.copyOfRange(free.payloadStart.toInt(), free.end.toInt()).all { it == 0.toByte() })
            assertArrayEquals(input.bytes.copyOf(free.payloadStart.toInt()), output.copyOf(free.payloadStart.toInt()))
            HeifStrip.inspectBytes(output)
        } finally {
            file.delete()
        }
    }

    @Test
    fun `a primary without its own association entry is refused and the file is left as it was`() {
        val input = heifFile(listOf(HeifTestItem(1, "hvc1", tile)), emptyList(), primary = 1, associations = emptyMap(), gap = ByteArray(0))
        val file = Files.createTempFile("colr", ".heic").toFile()
        try {
            file.writeBytes(input.bytes)
            assertThrows<StripRejected> { HeifFinish.tag(file, icc) }
            assertArrayEquals(input.bytes, file.readBytes())
            assertFalse(java.io.File(file.path + ".colr").exists())
        } finally {
            file.delete()
        }
    }

    @Test
    fun `alpha is declared only by an auxiliary alpha image attached to the primary`() {
        val alpha = bin { u32(0); ascii("urn:mpeg:hevc:2015:auxid:1"); u8(0) }
        val depth = bin { u32(0); ascii("urn:mpeg:hevc:2015:auxid:2"); u8(0) }
        fun file(urn: ByteArray, reference: String) = heifFile(
            items = listOf(HeifTestItem(1, "hvc1", tile), HeifTestItem(2, "hvc1", other)),
            refs = listOf(HeifTestRef(reference, 2, 1)),
            primary = 1,
            properties = listOf("hvcC", "ispe", "auxC"),
            associations = mapOf(1 to listOf(1, 2), 2 to listOf(1, 2, 3)),
            payloads = mapOf("auxC" to urn),
        )
        assertTrue(HeifAlpha.declared(parsedHeifMeta(file(alpha, "auxl").bytes)))
        assertFalse(HeifAlpha.declared(parsedHeifMeta(file(depth, "auxl").bytes)))
        assertFalse(HeifAlpha.declared(parsedHeifMeta(file(alpha, "cdsc").bytes)))
        assertTrue(withFile(file(alpha, "auxl").bytes) { HeifAlpha.declared(it) })
        assertFalse(HeifAlpha.declared(parsedHeifMeta(grid(false).bytes)))
    }

    private fun HeifMeta.offsetIn(file: ByteArray): Int = topLevel(file).single { it.type == "meta" }.start.toInt()
}
