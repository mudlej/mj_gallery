package com.mudlej.mjgallery.media.edit.session

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EditHistoryLogTest {
    private val entries = listOf(0 to "first", 1 to "second entry", 2 to "the third and last entry")

    private fun log(vararg frames: Pair<Int, String>): ByteArray =
        frames.fold(EditHistoryLog.header()) { bytes, (position, text) -> bytes + EditHistoryLog.frame(position, text.toByteArray()) }

    private fun valid(bytes: ByteArray) = EditHistoryLog.scan(bytes) as EditHistoryLog.Scan.Valid

    private fun texts(bytes: ByteArray, scan: EditHistoryLog.Scan.Valid) =
        scan.frames.map { it.position to String(bytes, it.offset, it.length) }

    @Test fun `appended frames read back in order with their positions`() {
        val bytes = log(*entries.toTypedArray())
        val scan = valid(bytes)
        assertEquals(entries, texts(bytes, scan))
        assertFalse(scan.torn)
        assertEquals(bytes.size, scan.end)
    }

    @Test fun `a last frame cut anywhere is a torn write and is dropped`() {
        val whole = log(*entries.toTypedArray())
        val lastStart = log(*entries.take(2).toTypedArray()).size
        for (cut in lastStart + 1 until whole.size) {
            val bytes = whole.copyOf(cut)
            val scan = valid(bytes)
            assertTrue(scan.torn, "cut at $cut")
            assertEquals(entries.take(2), texts(bytes, scan))
            assertEquals(lastStart, scan.end)
        }
    }

    @Test fun `a last frame whose bytes never reached the disk is torn, not corrupt`() {
        val whole = log(*entries.toTypedArray())
        val lastStart = log(*entries.take(2).toTypedArray()).size
        val zeroed = whole.copyOf().also { it.fill(0, lastStart, it.size) }
        assertEquals(entries.take(2), texts(zeroed, valid(zeroed)))
        val garbled = whole.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        val scan = valid(garbled)
        assertTrue(scan.torn)
        assertEquals(entries.take(2), texts(garbled, scan))
    }

    @Test fun `a checksum failure with whole frames after it is corruption`() {
        val whole = log(*entries.toTypedArray())
        val secondPayload = log(entries[0]).size + 8 + 4
        assertSame(EditHistoryLog.Scan.Corrupt, EditHistoryLog.scan(whole.copyOf().also { it[secondPayload] = 'X'.code.toByte() }))
        assertSame(EditHistoryLog.Scan.Corrupt, EditHistoryLog.scan(whole.copyOf().also { it[log(entries[0]).size + 3] = 1 }))
    }

    @Test fun `a foreign header or a newer log version is corruption and a cut header is an empty torn log`() {
        val whole = log(*entries.toTypedArray())
        assertSame(EditHistoryLog.Scan.Corrupt, EditHistoryLog.scan(whole.copyOf().also { it[0] = 'X'.code.toByte() }))
        assertSame(EditHistoryLog.Scan.Corrupt, EditHistoryLog.scan(whole.copyOf().also { it[5] = 2 }))
        val cut = valid(whole.copyOf(3))
        assertTrue(cut.torn)
        assertTrue(cut.frames.isEmpty())
        assertFalse(valid(ByteArray(0)).torn)
    }
}
