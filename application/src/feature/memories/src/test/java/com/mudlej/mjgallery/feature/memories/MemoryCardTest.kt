package com.mudlej.mjgallery.feature.memories

import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class MemoryCardTest {
    @Test
    fun `memory cohort cannot be empty`() {
        assertThrows(IllegalArgumentException::class.java) {
            MemoryCard<String>(
                cohortId = "three-months",
                milestone = "3 months ago",
                exactDate = "May 17, 2026",
                localizedItemCount = "0 items",
                orderedMediaKeys = emptyList(),
                mosaicPreviews = emptyList(),
                seen = false,
            )
        }
    }
}
