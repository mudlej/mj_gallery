package com.mudlej.mjgallery.feature.browse

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TimelineDayHeaderHeightCacheTest {
    @Test
    fun `a new revision measures only labels it has not seen`() {
        val calls = mutableListOf<String>()
        val cache = TimelineDayHeaderHeightCache { label, _ ->
            calls += label
            when (label) {
                "Monday" -> 70
                "Tuesday" -> 40
                else -> 90
            }
        }

        assertEquals(70, cache.height("Monday", 300, 2f, 1f, 48))
        assertEquals(48, cache.height("Tuesday", 300, 2f, 1f, 48))
        assertEquals(listOf("Monday", "Tuesday"), calls)

        assertEquals(70, cache.height("Monday", 300, 2f, 1f, 48))
        assertEquals(48, cache.height("Tuesday", 300, 2f, 1f, 48))
        assertEquals(90, cache.height("Wednesday", 300, 2f, 1f, 48))
        assertEquals(listOf("Monday", "Tuesday", "Wednesday"), calls)
    }

    @Test
    fun `width density and fontScale changes drop cached heights`() {
        var calls = 0
        val cache = TimelineDayHeaderHeightCache { _, width ->
            calls++
            width
        }

        assertEquals(300, cache.height("Monday", 300, 2f, 1f, 0))
        assertEquals(1, calls)
        assertEquals(300, cache.height("Monday", 300, 2f, 1f, 0))
        assertEquals(1, calls)

        assertEquals(320, cache.height("Monday", 320, 2f, 1f, 0))
        assertEquals(2, calls)
        assertEquals(320, cache.height("Monday", 320, 3f, 1f, 0))
        assertEquals(3, calls)
        assertEquals(320, cache.height("Monday", 320, 3f, 2f, 0))
        assertEquals(4, calls)
        assertEquals(320, cache.height("Monday", 320, 3f, 2f, 0))
        assertEquals(4, calls)
    }
}
