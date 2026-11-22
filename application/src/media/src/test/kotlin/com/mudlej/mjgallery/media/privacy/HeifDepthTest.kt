package com.mudlej.mjgallery.media.privacy

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HeifDepthTest {
    private fun hvcC(lumaMinus8: Int, chromaMinus8: Int = lumaMinus8) =
        ByteArray(23).also {
            it[0] = 1
            it[16] = 0xFD.toByte()
            it[17] = (0xF8 or lumaMinus8).toByte()
            it[18] = (0xF8 or chromaMinus8).toByte()
        }

    private fun pixi(vararg bits: Int) = concat(ByteArray(4), byteArrayOf(bits.size.toByte()), bits.map { it.toByte() }.toByteArray())

    private fun av1C(third: Int) = byteArrayOf(0x81.toByte(), 0, third.toByte(), 0)

    private fun single(type: String, payload: ByteArray, item: String = "hvc1") = withFile(heifFile(
        items = listOf(HeifTestItem(1, item, ascii("PIXELS"))),
        refs = emptyList(),
        primary = 1,
        properties = listOf(type, "ispe"),
        associations = mapOf(1 to listOf(1, 2)),
        payloads = mapOf(type to payload),
    ).bytes, { channel -> HeifDepth.deep(channel) })

    @Test fun theDecoderConfigurationTellsTheDepth() {
        assertTrue(single("hvcC", hvcC(2)))
        assertTrue(single("hvcC", hvcC(0, 2)))
        assertFalse(single("hvcC", hvcC(0)))
        assertTrue(single("av1C", av1C(0x4c), "av01"))
        assertFalse(single("av1C", av1C(0x0c), "av01"))
    }

    @Test fun pixelInformationAboveEightBitsIsDeep() {
        assertTrue(single("pixi", pixi(10, 10, 10)))
        assertTrue(single("pixi", pixi(8, 8, 12)))
        assertFalse(single("pixi", pixi(8, 8, 8)))
        assertFalse(single("pixi", pixi()))
    }

    @Test fun aGridIsDeepWhenItsTilesAre() {
        fun grid(tileDepth: Int) = withFile(heifFile(
            items = listOf(HeifTestItem(5, "grid", ascii("GRID"), method = 1), HeifTestItem(1, "hvc1", ascii("A")),
                HeifTestItem(2, "hvc1", ascii("B"))),
            refs = listOf(HeifTestRef("dimg", 5, 1, 2)),
            primary = 5,
            properties = listOf("hvcC", "ispe"),
            associations = mapOf(5 to listOf(2), 1 to listOf(1, 2), 2 to listOf(1, 2)),
            payloads = mapOf("hvcC" to hvcC(tileDepth)),
        ).bytes, { channel -> HeifDepth.deep(channel) })
        assertTrue(grid(2))
        assertFalse(grid(0))
    }

    @Test fun aDeepPictureThatIsNotThePrimaryDoesNotCount() {
        val file = heifFile(
            items = listOf(HeifTestItem(1, "hvc1", ascii("PRIMARY")), HeifTestItem(4, "hvc1", ascii("THUMB"))),
            refs = listOf(HeifTestRef("thmb", 4, 1)),
            primary = 1,
            properties = listOf("hvcC", "pixi"),
            associations = mapOf(1 to listOf(1), 4 to listOf(2)),
            payloads = mapOf("hvcC" to hvcC(0), "pixi" to pixi(10, 10, 10)),
        )
        assertFalse(withFile(file.bytes, { channel -> HeifDepth.deep(channel) }))
    }

    @Test fun aFileWithoutMetaIsNotDeep() {
        assertFalse(withFile(isoBox("ftyp", ascii("heic")), { channel -> HeifDepth.deep(channel) }))
    }
}
