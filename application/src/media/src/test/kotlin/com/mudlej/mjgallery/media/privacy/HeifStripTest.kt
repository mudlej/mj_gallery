package com.mudlej.mjgallery.media.privacy

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HeifStripTest {
    private val primaryPixels = ascii("PRIMARYPIXELS")
    private val exifData = concat(bin { u32(0) }, EXIF_PREFIX, privateExif(6))
    private val xmpData = ascii("<x:xmpmeta>SecretXmp</x:xmpmeta>")
    private val thumbPixels = ascii("THUMBPIXELS")

    private fun standard(wide: Boolean = false, metaFree: Boolean = false, trailingBoxes: ByteArray = ByteArray(0)) = heifFile(
        items = listOf(
            HeifTestItem(1, "hvc1", primaryPixels),
            HeifTestItem(2, "Exif", exifData),
            HeifTestItem(3, "mime", xmpData),
            HeifTestItem(4, "hvc1", thumbPixels),
        ),
        refs = listOf(HeifTestRef("thmb", 4, 1), HeifTestRef("cdsc", 2, 1), HeifTestRef("cdsc", 3, 1)),
        primary = 1,
        associations = mapOf(1 to listOf(1, 2), 4 to listOf(1, 2)),
        metaFree = metaFree,
        trailingBoxes = trailingBoxes,
        wide = wide,
    )

    @Test
    fun `strip removes exif, xmp and thumbnail items while every kept offset stays valid`() {
        for (wide in listOf(false, true)) {
            val input = standard(wide = wide)
            val output = HeifStrip.stripBytes(input.bytes)
            assertEquals(input.bytes.size, output.size)
            val meta = parsedHeifMeta(output)
            assertEquals(listOf(1L), meta.items.map { it.id })
            assertEquals(listOf(1L), meta.locations.map { it.id })
            assertTrue(meta.references.isEmpty())
            assertEquals(listOf(1L), meta.associations.flatMap { it.entries }.map { it.first })
            val extent = meta.locations.single().extents.single()
            assertEquals(input.dataAt.getValue(1), extent.offset)
            assertBytes(primaryPixels, output.copyOfRange(extent.offset.toInt(), extent.end.toInt()))
            for (id in 2..4) assertZeroed(output, input.dataAt.getValue(id), input.item(id).data.size)
            assertNoPrivateExif(output)
            assertAbsent(output, "SecretXmp", "THUMBPIXELS", "SecretGap", "application/rdf+xml")
            val inputBoxes = topLevel(input.bytes)
            val outputBoxes = topLevel(output)
            assertEquals(listOf("ftyp", "meta", "free", "mdat"), outputBoxes.map { it.type })
            assertEquals(inputBoxes.last().start, outputBoxes.last().start)
            HeifStrip.inspectBytes(output)
            HeifStrip.assertInspectRejected(input.bytes)
        }
    }

    @Test
    fun `idat data of removed items is zeroed in place`() {
        val grid = ascii("GRIDDESC")
        val idatExif = concat(bin { u32(0) }, EXIF_PREFIX, privateExif(3))
        val input = heifFile(
            items = listOf(
                HeifTestItem(1, "hvc1", primaryPixels),
                HeifTestItem(2, "Exif", idatExif, method = 1),
                HeifTestItem(5, "grid", grid, method = 1),
            ),
            refs = listOf(HeifTestRef("dimg", 5, 1), HeifTestRef("cdsc", 2, 5)),
            primary = 5,
            associations = mapOf(5 to listOf(2)),
        )
        val output = HeifStrip.stripBytes(input.bytes)
        assertEquals(input.bytes.size, output.size)
        val meta = parsedHeifMeta(output)
        val idat = meta.idat!!
        assertEquals(idatExif.size + grid.size, idat.size)
        val gridExtent = meta.locations.single { it.id == 5L }.extents.single()
        assertBytes(grid, idat.copyOfRange(gridExtent.offset.toInt(), gridExtent.end.toInt()))
        assertTrue(idat.copyOfRange(0, idatExif.size).all { it == 0.toByte() })
        assertEquals(listOf(1L, 5L), meta.items.map { it.id })
        assertEquals(listOf("dimg"), meta.references.map { it.type })
        assertNoPrivateExif(output)
        HeifStrip.inspectBytes(output)
    }

    @Test
    fun `thumbnail grids, their tiles and items attached to them go while unrelated auxiliaries stay`() {
        val depth = ascii("DEPTHMAP")
        val input = heifFile(
            items = listOf(
                HeifTestItem(1, "hvc1", primaryPixels),
                HeifTestItem(9, "hvc1", ascii("TILEALPHA")),
                HeifTestItem(6, "grid", ascii("THUMBGRID"), method = 1),
                HeifTestItem(7, "hvc1", ascii("TILESEVEN")),
                HeifTestItem(8, "hvc1", ascii("TILEEIGHT")),
                HeifTestItem(10, "hvc1", depth),
                HeifTestItem(11, "mime", ascii("SecretDepthXmp")),
            ),
            refs = listOf(
                HeifTestRef("thmb", 6, 1), HeifTestRef("dimg", 6, 7, 8), HeifTestRef("auxl", 9, 7),
                HeifTestRef("auxl", 10, 1), HeifTestRef("cdsc", 11, 10),
            ),
            primary = 1,
        )
        val output = HeifStrip.stripBytes(input.bytes)
        val meta = parsedHeifMeta(output)
        assertEquals(listOf(1L, 10L), meta.items.map { it.id })
        assertEquals(listOf("auxl" to listOf(10L, 1L)), meta.references.map { it.type to listOf(it.from) + it.to })
        assertBytes(depth, output.copyOfRange(input.dataAt.getValue(10).toInt(), input.dataAt.getValue(10).toInt() + depth.size))
        assertAbsent(output, "THUMBGRID", "TILESEVEN", "TILEEIGHT", "TILEALPHA", "SecretDepthXmp")
        HeifStrip.inspectBytes(output)
    }

    @Test
    fun `meta free children and top-level free payloads are dropped or zeroed`() {
        val input = standard(metaFree = true, trailingBoxes = isoBox("free", ascii("SecretTopFree")))
        val output = HeifStrip.stripBytes(input.bytes)
        assertEquals(input.bytes.size, output.size)
        assertAbsent(output, "SecretFreeInMeta", "SecretTopFree")
        HeifStrip.inspectBytes(output)
    }

    @Test
    fun `inspect rejects leftover data in free boxes and mdat gaps`() {
        val output = HeifStrip.stripBytes(standard().bytes)
        val boxes = topLevel(output)
        val free = boxes.single { it.type == "free" }
        HeifStrip.assertInspectRejected(output.copyOf().also { it[free.payloadStart.toInt()] = 1 })
        HeifStrip.assertInspectRejected(output.copyOf().also { it[it.size - 1] = 1 })
        val cleanWithFree = heifFile(listOf(HeifTestItem(1, "hvc1", primaryPixels)), emptyList(), 1, gap = ByteArray(0), metaFree = true)
        HeifStrip.assertInspectRejected(cleanWithFree.bytes)
        HeifStrip.inspectBytes(heifFile(listOf(HeifTestItem(1, "hvc1", primaryPixels)), emptyList(), 1, gap = ByteArray(0)).bytes)
    }

    @Test
    fun `unsafe removals are rejected`() {
        val exifInMethodTwo = heifFile(
            items = listOf(HeifTestItem(1, "hvc1", primaryPixels), HeifTestItem(2, "Exif", exifData, method = 2)),
            refs = listOf(HeifTestRef("cdsc", 2, 1)),
            primary = 1,
        )
        HeifStrip.assertStripRejected(exifInMethodTwo.bytes)
        val exifPrimary = heifFile(listOf(HeifTestItem(1, "hvc1", primaryPixels), HeifTestItem(2, "Exif", exifData)), emptyList(), primary = 2)
        HeifStrip.assertStripRejected(exifPrimary.bytes)
        val thumbnailPrimary = heifFile(
            items = listOf(HeifTestItem(1, "hvc1", primaryPixels), HeifTestItem(4, "hvc1", thumbPixels)),
            refs = listOf(HeifTestRef("thmb", 4, 1)),
            primary = 4,
        )
        HeifStrip.assertStripRejected(thumbnailPrimary.bytes)
        val shared = heifFile(
            items = listOf(HeifTestItem(1, "hvc1", primaryPixels), HeifTestItem(2, "Exif", primaryPixels, sharesWith = 1)),
            refs = listOf(HeifTestRef("cdsc", 2, 1)),
            primary = 1,
        )
        HeifStrip.assertStripRejected(shared.bytes)
        val brokenGrid = heifFile(
            items = listOf(HeifTestItem(5, "grid", ascii("GRID"), method = 1), HeifTestItem(1, "hvc1", primaryPixels), HeifTestItem(4, "hvc1", thumbPixels)),
            refs = listOf(HeifTestRef("dimg", 5, 1, 4), HeifTestRef("thmb", 4, 5)),
            primary = 5,
        )
        HeifStrip.assertStripRejected(brokenGrid.bytes)
    }

    @Test
    fun `unsupported structures are rejected`() {
        val plain = listOf(HeifTestItem(1, "hvc1", primaryPixels))
        HeifStrip.assertStripRejected(heifFile(listOf(HeifTestItem(1, "hvc1", primaryPixels, dataReference = 1)), emptyList(), 1).bytes)
        HeifStrip.assertStripRejected(heifFile(plain, emptyList(), 1, properties = listOf("hvcC", "udes")).bytes)
        HeifStrip.assertStripRejected(heifFile(plain, emptyList(), 1, properties = listOf("hvcC", "altt")).bytes)
        HeifStrip.assertStripRejected(heifFile(plain + HeifTestItem(2, "jpeg", ascii("JPEGTHUMB")), emptyList(), 1).bytes)
        HeifStrip.assertStripRejected(heifFile(plain, emptyList(), 1, trailingBoxes = isoBox("moov", ByteArray(0))).bytes)
        HeifStrip.assertStripRejected(heifFile(plain, emptyList(), 1, trailingBoxes = isoBox("uuid", ByteArray(16))).bytes)
        val second = heifFile(plain, emptyList(), 1).bytes
        val metaBox = topLevel(second).single { it.type == "meta" }
        HeifStrip.assertStripRejected(concat(second, second.copyOfRange(metaBox.start.toInt(), metaBox.end.toInt())))
        HeifStrip.assertStripRejected(heifFile(plain, emptyList(), 7).bytes)
        HeifStrip.assertStripRejected(heifFile(plain, listOf(HeifTestRef("cdsc", 3, 1)), 1).bytes)
    }

    @Test
    fun `truncated and inconsistent files are rejected`() {
        val whole = standard().bytes
        for (cut in listOf(7, 20, 60, whole.size - 1)) HeifStrip.assertStripRejected(whole.copyOf(cut))
        HeifStrip.assertStripRejected(concat(whole, byteArrayOf(0, 0, 0)))
        val boxes = topLevel(whole)
        HeifStrip.assertStripRejected(concat(whole.copyOfRange(boxes[1].start.toInt(), whole.size), whole.copyOfRange(0, boxes[1].start.toInt())))
        val inflated = whole.copyOf().also { it[boxes[1].start.toInt() + 3] = (it[boxes[1].start.toInt() + 3] + 1).toByte() }
        HeifStrip.assertStripRejected(inflated)
    }

    private fun assertZeroed(bytes: ByteArray, at: Long, length: Int) {
        assertTrue(bytes.copyOfRange(at.toInt(), at.toInt() + length).all { it == 0.toByte() }, "Expected zeros at $at")
    }
}
