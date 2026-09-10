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
) {
    private val ordinals = IntArray(days.size + 1)
    private val offsets = FloatArray(days.size + 1)
    private val years: IntArray
    private val months: IntArray
    private val detents: FloatArray
    val maxScrollOffset: Float

    init {
        require(days.size > 0 && columns > 0)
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
            offsets[i + 1] = offsets[i] + headerHeightPx + gapPx +
                ((count(i) + columns - 1) / columns) * (tileEdgePx + gapPx)
        }
        years = yearStarts.copyOf(yearCount)
        months = monthStarts.copyOf(monthCount)
        maxScrollOffset = (topPaddingPx + offsets.last() - gapPx + bottomPaddingPx - viewportHeightPx)
            .coerceAtLeast(0f)
        val internal = FloatArray(days.size)
        var used = 0
        var previousFraction = -1f
        for (i in 0 until days.size) {
            val fraction = fraction(i)
            if (fraction > EPSILON && fraction < 1f - EPSILON && abs(fraction - previousFraction) > EPSILON) {
                internal[used++] = fraction
                previousFraction = fraction
            }
        }
        detents = internal.copyOf(used)
    }

    private fun canonical(index: Int): Int = if (direction == TimelineDirection.NEWEST_FIRST) days.size - 1 - index else index
    fun epochDay(index: Int): Long = days.epochDay(canonical(index))
    fun date(index: Int): LocalDate = LocalDate.ofEpochDay(epochDay(index))
    fun count(index: Int): Int = days.count(canonical(index))
    fun ordinal(index: Int): Int = ordinals[index]
    fun indexOf(epochDay: Long): Int = days.indexOf(epochDay).let { if (it < 0) -1 else canonical(it) }
    fun dayAtOrdinal(ordinal: Int): Int = floorIndex(ordinals, ordinal).coerceAtMost(days.size - 1)
    fun fraction(index: Int): Float = if (maxScrollOffset == 0f) 0f else (offsets[index] / maxScrollOffset).coerceIn(0f, 1f)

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
        val offset = contentFraction.coerceIn(0f, 1f) * maxScrollOffset
        val day = (upperBound(offsets, offset) - 1).coerceIn(0, days.size - 1)
        val tileOffset = offsets[day] + headerHeightPx + gapPx
        if (offset < tileOffset) return TimelineNavigationPosition(
            epochDay(day), ordinals[day], (offset - offsets[day]).coerceAtLeast(0f).roundToInt(), true,
        )
        val row = ((offset - tileOffset) / (tileEdgePx + gapPx)).toInt()
            .coerceIn(0, (count(day) - 1) / columns)
        return TimelineNavigationPosition(epochDay(day), ordinals[day] + row * columns,
            (offset - tileOffset - row * (tileEdgePx + gapPx)).coerceAtLeast(0f).roundToInt(), false)
    }

    fun dateTarget(index: Int) = TimelineNavigationPosition(epochDay(index), ordinal(index), 0, true)

    fun viewportFraction(ordinal: Int, header: Boolean, scrollOffset: Float): Float {
        if (maxScrollOffset == 0f) return 0f
        val day = dayAtOrdinal(ordinal)
        val line = if (header) offsets[day] else offsets[day] + headerHeightPx + gapPx +
            ((ordinal - ordinals[day]) / columns) * (tileEdgePx + gapPx)
        return ((line + scrollOffset) / maxScrollOffset).coerceIn(0f, 1f)
    }

    fun contentFraction(handleFraction: Float, trackPx: Float, detentPx: Float): Float {
        if (trackPx <= 0 || detents.isEmpty()) return handleFraction.coerceIn(0f, 1f)
        val width = minOf(detentPx.coerceAtLeast(0f), trackPx / (detents.size * 2f))
        val continuous = trackPx - width * detents.size
        val pointer = handleFraction.coerceIn(0f, 1f) * trackPx
        var low = 0
        var high = detents.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (detents[mid] * continuous + mid * width <= pointer) low = mid + 1 else high = mid
        }
        val passed = low
        if (passed > 0 && pointer <= detents[passed - 1] * continuous + passed * width) return detents[passed - 1]
        return ((pointer - passed * width) / continuous).coerceIn(0f, 1f)
    }

    fun handleFraction(contentFraction: Float, trackPx: Float, detentPx: Float): Float {
        val content = contentFraction.coerceIn(0f, 1f)
        if (trackPx <= 0 || detents.isEmpty()) return content
        val width = minOf(detentPx.coerceAtLeast(0f), trackPx / (detents.size * 2f))
        val continuous = trackPx - width * detents.size
        val passed = upperBound(detents, content - EPSILON)
        val centered = passed < detents.size && abs(content - detents[passed]) <= EPSILON
        return ((content * continuous + passed * width + if (centered) width / 2 else 0f) / trackPx).coerceIn(0f, 1f)
    }

    private companion object {
        const val EPSILON = 0.0001f
        fun floorIndex(values: IntArray, value: Int): Int {
            val result = values.binarySearch(value)
            return if (result >= 0) result else (-result - 2).coerceAtLeast(0)
        }
        fun upperBound(values: FloatArray, value: Float): Int {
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
