package com.mudlej.mjgallery.media.edit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class StillExportMemoryTest {
    private val overhead = 2 * 4L * (1 shl 20) + (32L shl 20)

    @Test
    fun `an edit without geometry is charged the decoded bitmap only`() {
        assertEquals(4 * 50_000_000L + overhead, stillExportMemory(50_000_000, 50_000_000, inPlace = true))
    }

    @Test
    fun `a crop or an orientation is charged the decoded bitmap and the output`() {
        assertEquals(4 * (50_000_000L + 12_000_000L) + overhead, stillExportMemory(50_000_000, 12_000_000, inPlace = false))
        assertEquals(2 * 4 * 50_000_000L + overhead, stillExportMemory(50_000_000, 50_000_000, inPlace = false))
    }
}
