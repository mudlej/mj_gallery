package com.mudlej.mjgallery.feature.browse

import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelineDirection
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TimelineNavigationTest {
    @Test
    fun hierarchyMatchesOriginalSubstituteClampAndAbsoluteNearestInDisplayOrder() {
        val dates = listOf("2026-08-20", "2026-08-12", "2026-06-29", "2026-06-14", "2026-02-28",
            "2025-12-31", "2025-07-31", "2025-07-28", "2025-07-11", "2025-02-28", "2024-02-29")
            .map(LocalDate::parse)
        for (direction in TimelineDirection.entries) {
            val display = if (direction == TimelineDirection.NEWEST_FIRST) dates else dates.reversed()
            val model = model(dates, direction)
            for (mode in listOf(TimelineScrollInteractionMode.YEAR, TimelineScrollInteractionMode.MONTH, TimelineScrollInteractionMode.DAY)) {
                for (index in display.indices) for (delta in -12..12) {
                    val current = display[index]
                    val periods = when (mode) {
                        TimelineScrollInteractionMode.YEAR -> display.groupBy { it.year }.values.toList()
                        TimelineScrollInteractionMode.MONTH -> display.filter { it.year == current.year }.groupBy { it.month }.values.toList()
                        else -> display.filter { it.year == current.year && it.month == current.month }.map { listOf(it) }
                    }
                    val from = periods.indexOfFirst { current in it }
                    val to = (from + delta).coerceIn(periods.indices)
                    val bucket = periods[to]
                    val preferred = when (mode) {
                        TimelineScrollInteractionMode.YEAR -> current.withYear(bucket.first().year)
                        TimelineScrollInteractionMode.MONTH -> current.withMonth(bucket.first().monthValue)
                        else -> bucket.first()
                    }
                    val expected = bucket.minBy { abs(it.toEpochDay() - preferred.toEpochDay()) }
                    val (actual, applied) = model.move(mode, index, delta)
                    assertEquals(expected, model.date(actual), "$direction $current $mode $delta")
                    assertEquals(to - from, applied)
                }
            }
        }
    }

    @Test
    fun tiesRetainFirstInDisplayOrderAndLeapYearClamps() {
        val dates = listOf("2024-02-29", "2023-03-01", "2023-02-27").map(LocalDate::parse)
        val newest = model(dates)
        assertEquals(LocalDate.parse("2023-03-01"), newest.date(newest.move(TimelineScrollInteractionMode.YEAR, 0, 1).first))
        val oldest = model(dates, TimelineDirection.OLDEST_FIRST)
        assertEquals(LocalDate.parse("2023-02-27"), oldest.date(oldest.move(TimelineScrollInteractionMode.YEAR, 2, -1).first))
    }

    @Test
    fun pixelAndDetentMappingMatchesOriginalLinearModelForEveryThousandth() {
        val dates = listOf("2026-08-31", "2026-08-28", "2026-08-23", "2026-08-17", "2026-08-12", "2026-08-06", "2026-08-02").map(LocalDate::parse)
        val model = model(dates)
        val tile = 344f / 3
        val dayHeight = 40f + 4 + ceil(12f / 3) * (tile + 4)
        val maxScroll = 4 + dayHeight * 7 - 4 + 4 - 436
        val fractions = dates.indices.map { (it * dayHeight / maxScroll).coerceIn(0f, 1f) }
        val detents = fractions.filter { it > 0.0001f && it < 0.9999f }.distinct()
        for (i in 0..1000) {
            val handle = i / 1000f
            val expected = originalDetent(handle, detents, 376f, 12f)
            assertEquals(expected, model.contentFraction(handle, 376f, 12f), 0.00001f)
            val offset = expected * maxScroll
            val day = dates.indices.last { it * dayHeight <= offset }
            val afterHeader = offset - day * dayHeight - 44f
            val header = afterHeader < 0
            val row = if (header) 0 else (afterHeader / (tile + 4)).toInt().coerceIn(0, 3)
            val scroll = if (header) offset - day * dayHeight else afterHeader - row * (tile + 4)
            assertEquals(TimelineNavigationPosition(dates[day].toEpochDay(), day * 12 + row * 3, scroll.roundToInt(), header), model.target(expected))
        }
        val old75 = originalDetent(0.75f, detents, 376f, 12f)
        assertEquals(LocalDate.parse("2026-08-12").toEpochDay(), model.target(old75).epochDay)
        assertEquals(54, model.target(old75).globalOrdinal)
    }

    private fun originalDetent(handle: Float, stops: List<Float>, track: Float, size: Float): Float {
        val width = minOf(size, track / (stops.size * 2f))
        val continuous = track - width * stops.size
        val pointer = handle * track
        var cursor = 0f
        var previous = 0f
        for (stop in stops) {
            val segment = (stop - previous) * continuous
            if (pointer < cursor + segment) return previous + (pointer - cursor) / continuous
            cursor += segment
            if (pointer <= cursor + width) return stop
            cursor += width
            previous = stop
        }
        return (previous + (pointer - cursor) / continuous).coerceIn(0f, 1f)
    }

    private fun model(dates: List<LocalDate>, direction: TimelineDirection = TimelineDirection.NEWEST_FIRST): TimelineNavigation {
        val index = TimelineDayIndex.Builder(7, "UTC").apply { dates.sorted().forEach { append(it.toEpochDay(), 12) } }.build()
        return TimelineNavigation(index, direction, 3, 344f / 3, 436f, 4f, 4f, 40f, 4f)
    }
}
