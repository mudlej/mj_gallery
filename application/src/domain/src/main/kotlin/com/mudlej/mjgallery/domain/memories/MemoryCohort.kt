package com.mudlej.mjgallery.domain.memories

import com.mudlej.mjgallery.domain.media.LOCAL_CAPTURE_ZONE
import java.time.LocalDate
import java.time.ZoneId

enum class MemoryMilestoneUnit(internal val tag: Char) { MONTHS('M'), YEARS('Y'), HALF_YEARS('H') }

data class MemoryMilestone(val unit: MemoryMilestoneUnit, val amount: Int) {
    init {
        require(
            when (unit) {
                MemoryMilestoneUnit.MONTHS -> amount in MONTH_MILESTONES
                MemoryMilestoneUnit.YEARS, MemoryMilestoneUnit.HALF_YEARS -> amount >= 1
            },
        )
    }
}

data class MemoryInstantRange(val startMillis: Long, val endMillisExclusive: Long)

data class MemoryCohort(val milestone: MemoryMilestone, val targetEpochDay: Long, val timeZoneId: String) {
    init {
        ZoneId.of(timeZoneId)
    }

    val id: String
        get() = "${milestone.unit.tag}${milestone.amount}:$targetEpochDay"

    val targetDate: LocalDate get() = LocalDate.ofEpochDay(targetEpochDay)

    fun instantRange(): MemoryInstantRange = MemoryInstantRange(
        startMillis = targetDate.atStartOfDay(LOCAL_CAPTURE_ZONE).toInstant().toEpochMilli(),
        endMillisExclusive = targetDate.plusDays(1).atStartOfDay(LOCAL_CAPTURE_ZONE).toInstant().toEpochMilli(),
    )

    companion object {
        fun parse(id: String, timeZoneId: String): MemoryCohort? {
            val match = ID.matchEntire(id) ?: return null
            val unit = MemoryMilestoneUnit.entries.first { it.tag == match.groupValues[1].single() }
            val amount = match.groupValues[2].toIntOrNull() ?: return null
            val day = match.groupValues[3].toLongOrNull() ?: return null
            return try {
                MemoryCohort(MemoryMilestone(unit, amount), day, timeZoneId).also { it.instantRange() }
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: ArithmeticException) {
                null
            } catch (_: java.time.DateTimeException) {
                null
            }
        }

        private val ID = Regex("([MYH])([1-9][0-9]*):(0|-?[1-9][0-9]*)")
    }
}

fun memoryCohorts(today: LocalDate, earliestYear: Int, timeZoneId: String): List<MemoryCohort> = buildList {
    for (months in MONTH_MILESTONES) {
        add(MemoryCohort(MemoryMilestone(MemoryMilestoneUnit.MONTHS, months), today.minusMonths(months.toLong()).toEpochDay(), timeZoneId))
    }
    for (years in 1..today.year - earliestYear) {
        add(MemoryCohort(MemoryMilestone(MemoryMilestoneUnit.YEARS, years), today.minusYears(years.toLong()).toEpochDay(), timeZoneId))
        val half = today.minusMonths(12L * years + 6)
        if (half.year >= earliestYear) add(MemoryCohort(MemoryMilestone(MemoryMilestoneUnit.HALF_YEARS, years), half.toEpochDay(), timeZoneId))
    }
}

fun memoryDayCandidates(targetEpochDay: Long): List<Long> =
    listOf(targetEpochDay) + (1..MEMORY_DAY_REACH).flatMap { listOf(targetEpochDay - it, targetEpochDay + it) }

fun MemoryCohort.onDay(epochDay: Long): MemoryCohort = copy(targetEpochDay = epochDay)

const val MEMORY_DAY_REACH = 3

private val MONTH_MILESTONES = 1..11
