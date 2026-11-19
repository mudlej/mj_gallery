package com.mudlej.mjgallery.feature.browse

import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelineDirection
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.roundToInt

internal class TimelineNavigation(
    val days: TimelineDayIndex,
    val direction: TimelineDirection,
    val columns: Int,
    val tileEdgePx: Float,
    val viewportHeightPx: Float,
    val topPaddingPx: Float,
    val bottomPaddingPx: Float,
    val headerHeightPx: Float,
    val gapPx: Float,
    val firstOrdinal: Int = 0,
    private val headerHeightsPx: IntArray? = null,
    val grouped: Boolean = true,
) {
    private val headerLines = if (grouped) 1 else 0
    private val ordinals = IntArray(days.size + 1)
    private val offsets = DoubleArray(days.size + 1)
    private val lines = IntArray(days.size + 1)
    private val years: IntArray
    private val months: IntArray
    val scrollRangePx: Double
    val maxScrollOffset: Float get() = scrollRangePx.toFloat()
    val lineCount: Int get() = lines.last()

    init {
        require(days.size > 0 && columns > 0)
        require(headerHeightsPx == null || headerHeightsPx.size == days.size)
        ordinals[0] = firstOrdinal
        val yearStarts = IntArray(days.size)
        val monthStarts = IntArray(days.size)
        var yearCount = 0
        var monthCount = 0
        var previous: LocalDate? = null
        for (i in 0 until days.size) {
            val date = date(i)
            if (previous?.year != date.year) yearStarts[yearCount++] = i
            if (previous?.year != date.year || previous.monthValue != date.monthValue) {
                monthStarts[monthCount++] = i
            }
            previous = date
            ordinals[i + 1] = ordinals[i] + count(i)
            val rows = (count(i) + columns - 1) / columns
            lines[i + 1] = lines[i] + headerLines + rows
            offsets[i + 1] = offsets[i] + headerSpan(i) + rows.toDouble() * (tileEdgePx + gapPx)
        }
        years = yearStarts.copyOf(yearCount)
        months = monthStarts.copyOf(monthCount)
        scrollRangePx = (topPaddingPx + offsets.last() - gapPx + bottomPaddingPx - viewportHeightPx)
            .coerceAtLeast(0.0)
    }

    private fun canonical(index: Int): Int = if (direction == TimelineDirection.NEWEST_FIRST) days.size - 1 - index else index
    fun epochDay(index: Int): Long = days.epochDay(canonical(index))
    fun date(index: Int): LocalDate = LocalDate.ofEpochDay(epochDay(index))
    fun count(index: Int): Int = days.count(canonical(index))
    fun ordinal(index: Int): Int = ordinals[index]
    fun indexOf(epochDay: Long): Int = days.indexOf(epochDay).let { if (it < 0) -1 else canonical(it) }
    fun dayAtOrdinal(ordinal: Int): Int = floorIndex(ordinals, ordinal).coerceAtMost(days.size - 1)
    fun fraction(index: Int): Float = if (scrollRangePx == 0.0) 0f else (offsets[index] / scrollRangePx).toFloat().coerceIn(0f, 1f)
    fun headerHeight(day: Int): Float = if (!grouped) 0f else headerHeightsPx?.get(day)?.toFloat() ?: headerHeightPx
    private fun headerSpan(day: Int): Double = if (grouped) headerHeight(day) + gapPx.toDouble() else 0.0
    fun dayAtLine(line: Int): Int = floorIndex(lines, line).coerceAtMost(days.size - 1)
    fun isHeader(line: Int): Boolean = grouped && lines[dayAtLine(line)] == line
    fun ordinalAtLine(line: Int): Int {
        val day = dayAtLine(line)
        return ordinals[day] + (line - lines[day] - headerLines).coerceAtLeast(0) * columns
    }
    fun lineAt(ordinal: Int, header: Boolean = false): Int {
        val day = dayAtOrdinal(ordinal)
        return lines[day] + if (header && grouped) 0 else headerLines + (ordinal - ordinals[day]) / columns
    }
    fun lineOffset(line: Int): Double {
        val day = dayAtLine(line)
        val row = line - lines[day] - headerLines
        return offsets[day] + if (row < 0) 0.0 else headerSpan(day) + row.toDouble() * (tileEdgePx + gapPx)
    }
    fun fractionAtLine(line: Int, offset: Int): Float = if (scrollRangePx == 0.0) 0f else
        ((lineOffset(line) + offset) / scrollRangePx).toFloat().coerceIn(0f, 1f)

    fun column(mode: TimelineScrollInteractionMode, index: Int): TimelineNavigationColumn {
        val starts = when (mode) {
            TimelineScrollInteractionMode.YEAR -> years
            TimelineScrollInteractionMode.MONTH -> months
            TimelineScrollInteractionMode.DAY -> null
            TimelineScrollInteractionMode.HANDLE -> error("Handle has no column")
        }
        val parent = when (mode) {
            TimelineScrollInteractionMode.YEAR -> 0 until days.size
            TimelineScrollInteractionMode.MONTH -> bucket(years, floorIndex(years, index))
            TimelineScrollInteractionMode.DAY -> bucket(months, floorIndex(months, index))
            else -> error("Handle has no column")
        }
        val first = starts?.let { floorIndex(it, parent.first) } ?: parent.first
        val last = starts?.let { floorIndex(it, parent.last) } ?: parent.last
        val selected = starts?.let { floorIndex(it, index) } ?: index
        return TimelineNavigationColumn(this, starts, first, last, selected - first)
    }

    fun move(mode: TimelineScrollInteractionMode, index: Int, delta: Int): Pair<Int, Int> {
        val column = column(mode, index)
        val target = (column.selectedIndex.toLong() + delta).coerceIn(0, column.size - 1L).toInt()
        val applied = target - column.selectedIndex
        if (applied == 0) return index to 0
        val first = column.dayIndex(target)
        if (mode == TimelineScrollInteractionMode.DAY) return first to applied
        val last = if (target + 1 < column.size) column.dayIndex(target + 1) - 1 else {
            val starts = if (mode == TimelineScrollInteractionMode.YEAR) years else months
            bucket(starts, floorIndex(starts, first)).last
        }
        val current = date(index)
        val destination = date(first)
        val preferred = if (mode == TimelineScrollInteractionMode.YEAR) current.withYear(destination.year)
            else current.withMonth(destination.monthValue)
        val insertion = days.lowerBound(preferred.toEpochDay())
        val low = minOf(canonical(first), canonical(last))
        val high = maxOf(canonical(first), canonical(last))
        val a = insertion.coerceIn(low, high)
        val b = (insertion - 1).coerceIn(low, high)
        val distanceA = abs(days.epochDay(a) - preferred.toEpochDay())
        val distanceB = abs(days.epochDay(b) - preferred.toEpochDay())
        val selected = when {
            distanceA < distanceB -> canonical(a)
            distanceB < distanceA -> canonical(b)
            else -> minOf(canonical(a), canonical(b))
        }
        return selected to applied
    }

    private fun bucket(starts: IntArray, index: Int): IntRange = starts[index] until
        (starts.getOrNull(index + 1) ?: days.size)

    fun target(contentFraction: Float): TimelineNavigationPosition {
        val offset = contentFraction.coerceIn(0f, 1f).toDouble() * scrollRangePx
        val day = (upperBound(offsets, offset) - 1).coerceIn(0, days.size - 1)
        val tileOffset = offsets[day] + headerSpan(day)
        if (offset < tileOffset) return TimelineNavigationPosition(
            epochDay(day), ordinals[day], (offset - offsets[day]).coerceAtLeast(0.0).roundToInt(), true,
        )
        val row = ((offset - tileOffset) / (tileEdgePx + gapPx)).toInt()
            .coerceIn(0, (count(day) - 1) / columns)
        return TimelineNavigationPosition(epochDay(day), ordinals[day] + row * columns,
            (offset - tileOffset - row.toDouble() * (tileEdgePx + gapPx)).coerceAtLeast(0.0).roundToInt(), false)
    }

    fun dateTarget(index: Int) = TimelineNavigationPosition(epochDay(index), ordinal(index), 0, true)

    fun viewportFraction(ordinal: Int, header: Boolean, scrollOffset: Float): Float {
        if (maxScrollOffset == 0f) return 0f
        val day = dayAtOrdinal(ordinal)
        val line = if (header && grouped) offsets[day] else offsets[day] + headerSpan(day) +
            ((ordinal - ordinals[day]) / columns).toDouble() * (tileEdgePx + gapPx)
        return ((line + scrollOffset) / scrollRangePx).toFloat().coerceIn(0f, 1f)
    }

    private companion object {
        fun floorIndex(values: IntArray, value: Int): Int {
            val result = values.binarySearch(value)
            return if (result >= 0) result else (-result - 2).coerceAtLeast(0)
        }
        fun upperBound(values: DoubleArray, value: Double): Int {
            var low = 0
            var high = values.size
            while (low < high) {
                val mid = (low + high) ushr 1
                if (values[mid] <= value) low = mid + 1 else high = mid
            }
            return low
        }
    }
}

internal class TimelineNavigationColumn(
    private val navigation: TimelineNavigation,
    private val starts: IntArray?,
    private val first: Int,
    private val last: Int,
    val selectedIndex: Int,
) {
    val size: Int get() = last - first + 1
    val identity: Long get() = navigation.epochDay(dayIndex(0))
    fun dayIndex(index: Int): Int = starts?.get(first + index) ?: (first + index)
    fun date(index: Int): LocalDate = navigation.date(dayIndex(index))
}

data class TimelineNavigationPosition(
    val epochDay: Long,
    val globalOrdinal: Int,
    val scrollOffset: Int,
    val header: Boolean,
) {
    init {
        LocalDate.ofEpochDay(epochDay)
        require(globalOrdinal >= 0 && scrollOffset >= 0)
    }
}

enum class TimelineNavigationStatus { PENDING, PLACED, FAILED }

data class TimelineNavigationRequest(
    val requestId: Long,
    val generationIdentity: TimelineGenerationIdentity,
    val presentationRevision: Long,
    val position: TimelineNavigationPosition,
    val localAnchor: TimelineViewportAnchor? = null,
    val contentFraction: Float? = null,
    val handleFraction: Float? = null,
    val status: TimelineNavigationStatus = TimelineNavigationStatus.PENDING,
) {
    init {
        require(requestId > 0 && presentationRevision >= 0)
        require(contentFraction == null || contentFraction in 0f..1f)
        require(handleFraction == null || handleFraction in 0f..1f)
    }
}

internal fun TimelineViewportAnchor.matches(placement: TimelinePlacementTarget): Boolean =
    position.key == placement.position.key && globalOrdinal == placement.globalOrdinal

internal fun TimelineNavigationRequest.matchesLocalPlacement(
    expectedRequestId: Long,
    measuredAnchor: TimelineViewportAnchor,
): Boolean = requestId == expectedRequestId && status == TimelineNavigationStatus.PENDING &&
    handleFraction != null && localAnchor?.let { local ->
        measuredAnchor.matches(TimelinePlacementTarget(
            local.position,
            position.globalOrdinal,
            presentationRevision,
        ))
    } == true

internal fun TimelineNavigationRequest.recreatedLocalPlacement(
    placementId: Long,
): TimelineSettledPlacement? = takeIf {
    status == TimelineNavigationStatus.PENDING && handleFraction != null
}?.localAnchor?.let { local ->
    TimelineSettledPlacement(
        placementId = placementId,
        position = TimelinePlacementTarget(local.position, position.globalOrdinal, presentationRevision),
        pixelOffset = -position.scrollOffset,
        navigationRequestId = requestId,
        header = position.header,
    )
}
