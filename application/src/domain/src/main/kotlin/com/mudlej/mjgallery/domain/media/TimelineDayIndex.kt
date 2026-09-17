package com.mudlej.mjgallery.domain.media

import java.time.LocalDate
import java.time.ZoneId

class TimelineDayIndex private constructor(
    val presentationRevision: Long,
    val timeZoneId: String,
    private val epochDays: LongArray,
    private val counts: IntArray,
    val itemCount: Int,
) {
    val size: Int get() = epochDays.size
    fun epochDay(index: Int): Long = epochDays[index]
    fun count(index: Int): Int = counts[index]
    fun indexOf(epochDay: Long): Int = epochDays.binarySearch(epochDay)

    fun withPresentationRevision(revision: Long): TimelineDayIndex {
        require(revision >= presentationRevision)
        return if (revision == presentationRevision) this else TimelineDayIndex(
            revision,
            timeZoneId,
            epochDays,
            counts,
            itemCount,
        )
    }

    fun lowerBound(epochDay: Long): Int {
        val found = indexOf(epochDay)
        return if (found >= 0) found else -found - 1
    }

    class Builder(val presentationRevision: Long, val timeZoneId: String) {
        private var days = LongArray(32)
        private var counts = IntArray(32)
        private var size = 0
        private var total = 0

        init {
            require(presentationRevision >= 0)
            ZoneId.of(timeZoneId)
        }

        fun append(epochDay: Long, count: Int) {
            LocalDate.ofEpochDay(epochDay)
            require(count > 0)
            require(size == 0 || epochDay >= days[size - 1])
            total = Math.addExact(total, count)
            if (size > 0 && epochDay == days[size - 1]) {
                counts[size - 1] = Math.addExact(counts[size - 1], count)
                return
            }
            if (size == days.size) {
                days = days.copyOf(size * 2)
                counts = counts.copyOf(size * 2)
            }
            days[size] = epochDay
            counts[size++] = count
        }

        fun build(): TimelineDayIndex = TimelineDayIndex(
            presentationRevision, timeZoneId, days.copyOf(size), counts.copyOf(size), total,
        )
    }
}
