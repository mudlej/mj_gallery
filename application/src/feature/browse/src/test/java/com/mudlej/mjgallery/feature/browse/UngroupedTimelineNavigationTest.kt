package com.mudlej.mjgallery.feature.browse

import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.UNGROUPED_SECTION_DAY
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class UngroupedTimelineNavigationTest {
    private val tile = 100f
    private val gap = 4f

    @Test
    fun linesOffsetsAndTargetsHaveNoHeaderTerm() {
        for (direction in TimelineDirection.entries) {
            val index = TimelineDayIndex.Builder(3, "UTC").apply { append(UNGROUPED_SECTION_DAY, 23) }.build()
            val model = TimelineNavigation(index, direction, 4, tile, 500f, gap, 8f, 40f, gap, grouped = false)
            assertEquals(6, model.lineCount)
            assertEquals(0f, model.headerHeight(0))
            (0 until model.lineCount).forEach { line ->
                assertFalse(model.isHeader(line))
                assertEquals(line * 4, model.ordinalAtLine(line))
                assertEquals(line * (tile + gap).toDouble(), model.lineOffset(line))
            }
            (0 until 23).forEach { ordinal ->
                assertEquals(ordinal / 4, model.lineAt(ordinal))
                assertEquals(ordinal / 4, model.lineAt(ordinal, header = true))
            }
            assertEquals(gap + 6 * (tile + gap) - gap + 8f - 500f, model.scrollRangePx.toFloat())
            val start = model.target(0f)
            assertEquals(TimelineNavigationPosition(UNGROUPED_SECTION_DAY, 0, 0, false), start)
            assertEquals(TimelineNavigationPosition(UNGROUPED_SECTION_DAY, 4, 28, false), model.target(1f))
            val middle = model.target(0.5f)
            assertEquals(0, middle.globalOrdinal % 4)
            assertEquals(model.fractionAtLine(model.lineAt(middle.globalOrdinal), middle.scrollOffset), 0.5f, 0.01f)
            assertEquals(model.viewportFraction(8, header = true, scrollOffset = 0f), model.viewportFraction(8, header = false, scrollOffset = 0f))
        }
    }

    @Test
    fun groupedGeometryIsUnchangedByTheFlag() {
        val index = TimelineDayIndex.Builder(3, "UTC").apply { append(10, 5); append(11, 2) }.build()
        val grouped = TimelineNavigation(index, TimelineDirection.NEWEST_FIRST, 4, tile, 500f, gap, 8f, 40f, gap)
        assertEquals(5, grouped.lineCount)
        assertEquals(listOf(true, false, true, false, false), (0 until 5).map(grouped::isHeader))
        assertEquals(40f + gap + tile + gap, grouped.lineOffset(2).toFloat())
    }
}
