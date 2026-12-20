package com.mudlej.mjgallery.feature.browse

import java.text.SimpleDateFormat
import java.time.LocalDate
import java.util.Locale
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TimelineDateFormatterTest {
    @Test
    fun `labels reuse one formatter and pattern lookup per skeleton`() {
        val lookups = mutableListOf<Pair<Locale, String>>()
        var formatters = 0
        val formatter = TimelineDateFormatter(
            locale = Locale.US,
            bestPattern = { locale, skeleton ->
                lookups += locale to skeleton
                skeleton
            },
            newFormatter = { pattern, locale ->
                formatters++
                SimpleDateFormat(pattern, locale)
            },
        )
        val date = LocalDate.of(2026, 12, 19)

        repeat(20) {
            assertEquals("19", formatter.format(date, "d"))
            assertEquals("Dec", formatter.format(date, "MMM"))
            assertEquals("2026", formatter.format(date, "y"))
            assertEquals("Dec 19 2026", formatter.format(date, "MMM d yyyy"))
        }
        assertEquals(
            listOf("d", "MMM", "y", "MMM d yyyy").map { Locale.US to it },
            lookups,
        )
        assertEquals(4, formatters)
    }
}
