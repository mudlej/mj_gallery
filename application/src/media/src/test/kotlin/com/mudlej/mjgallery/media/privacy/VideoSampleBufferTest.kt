package com.mudlej.mjgallery.media.privacy

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class VideoSampleBufferTest {
    @Test fun usesTheLargestDeclaredSizeAboveTheFloor() {
        assertEquals(2 * 1024 * 1024, sampleBufferSize(emptyList()))
        assertEquals(2 * 1024 * 1024, sampleBufferSize(listOf(4096L, -1L)))
        assertEquals(1920 * 1080 * 3 / 2 * 4, sampleBufferSize(listOf(1920L * 1080 * 3 / 2 * 4, 8192L)))
    }

    @Test fun anOversizedDeclaredSampleIsAFailedItemNotACrash() {
        assertThrows<StripRejected> { sampleBufferSize(listOf(1_500_000_000L)) }
        assertThrows<StripRejected> { sampleBufferSize(listOf(frameBytes(30_000, 30_000))) }
        assertThrows<StripRejected> { sampleBufferSize(listOf(Int.MAX_VALUE.toLong())) }
    }

    @Test fun frameSizesDoNotOverflow() {
        assertEquals(30_000L * 30_000 * 3 / 2, frameBytes(30_000, 30_000))
        assertEquals(7680 * 4320 * 3 / 2, sampleBufferSize(listOf(frameBytes(7680, 4320))))
    }
}
