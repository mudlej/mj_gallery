package com.mudlej.mjgallery.domain.memories

import java.time.LocalDate
import java.time.ZoneId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class MemoryCohortTest {
    private val zone = "Europe/Berlin"

    private fun targets(today: LocalDate, earliestYear: Int = today.year) =
        memoryCohorts(today, earliestYear, zone).map { it.milestone to it.targetDate }

    private fun months(amount: Int) = MemoryMilestone(MemoryMilestoneUnit.MONTHS, amount)
    private fun years(amount: Int) = MemoryMilestone(MemoryMilestoneUnit.YEARS, amount)

    @Test
    fun `milestones run nearest first from one month through eleven months, then each year to the earliest`() {
        val today = LocalDate.of(2026, 11, 17)
        assertEquals(
            (1..11).map { months(it) to today.minusMonths(it.toLong()) } + listOf(
                years(1) to LocalDate.of(2025, 11, 17),
                years(2) to LocalDate.of(2024, 11, 17),
                years(3) to LocalDate.of(2023, 11, 17),
            ),
            targets(today, earliestYear = 2023),
        )
        assertEquals(LocalDate.of(2026, 10, 17), targets(today).first().second)
        assertEquals(List(14) { zone }, memoryCohorts(today, 2023, zone).map { it.timeZoneId })
    }

    @Test
    fun `a day without media falls back to the nearest day within three, the earlier one first on a tie`() {
        assertEquals(listOf(100L, 99, 101, 98, 102, 97, 103), memoryDayCandidates(100))
        val cohort = MemoryCohort(months(1), 100, zone)
        assertEquals(MemoryCohort(months(1), 97, zone), cohort.onDay(97))
        assertEquals("M1:97", cohort.onDay(97).id)
    }

    @Test
    fun `no two milestones of one day can reach the same day`() {
        var today = LocalDate.of(2023, 1, 1)
        while (today.year < 2030) {
            val reached = memoryCohorts(today, today.year - 6, zone).map { memoryDayCandidates(it.targetEpochDay).toSet() }
            val all = reached.flatten()
            assertEquals(all.size, all.toSet().size, "$today")
            today = today.plusDays(1)
        }
    }

    @Test
    fun `a missing day clamps to the last valid day of the target month`() {
        assertEquals(
            listOf(LocalDate.of(2025, 4, 30), LocalDate.of(2025, 3, 31), LocalDate.of(2025, 2, 28), LocalDate.of(2025, 1, 31)),
            targets(LocalDate.of(2025, 5, 31)).take(4).map { it.second },
        )
        assertEquals(LocalDate.of(2024, 2, 29), targets(LocalDate.of(2024, 5, 31)).single { it.first == months(3) }.second)
        assertEquals(LocalDate.of(2024, 11, 30), targets(LocalDate.of(2025, 8, 31)).single { it.first == months(9) }.second)
    }

    @Test
    fun `a leap day anniversary clamps in common years and stays in leap years`() {
        val byYears = targets(LocalDate.of(2024, 2, 29), earliestYear = 2020).filter { it.first.unit == MemoryMilestoneUnit.YEARS }
        assertEquals(
            listOf(LocalDate.of(2023, 2, 28), LocalDate.of(2022, 2, 28), LocalDate.of(2021, 2, 28), LocalDate.of(2020, 2, 29)),
            byYears.map { it.second },
        )
        assertEquals(LocalDate.of(2024, 2, 28), targets(LocalDate.of(2025, 2, 28), 2024).last().second)
    }

    @Test
    fun `targets never widen to nearby days at the end of November`() {
        fun threeMonths(today: LocalDate) = targets(today).single { it.first == months(3) }.second
        assertEquals(LocalDate.of(2025, 11, 28), threeMonths(LocalDate.of(2026, 2, 28)))
        assertEquals(LocalDate.of(2023, 11, 29), threeMonths(LocalDate.of(2024, 2, 29)))
        assertEquals(LocalDate.of(2025, 8, 30), threeMonths(LocalDate.of(2025, 11, 30)))
        assertEquals(LocalDate.of(2024, 11, 30), targets(LocalDate.of(2025, 11, 30), 2024).last().second)
        assertEquals(LocalDate.of(2025, 11, 30), targets(LocalDate.of(2026, 5, 31)).single { it.first == months(6) }.second)
    }

    @Test
    fun `the earliest year is inclusive and a library that starts this year has no anniversaries`() {
        val today = LocalDate.of(2026, 1, 1)
        assertEquals(listOf(years(1), years(2)), targets(today, 2024).map { it.first }.drop(11))
        assertEquals((1..11).map(::months), targets(today, 2026).map { it.first })
        assertEquals((1..11).map(::months), targets(today, 2027).map { it.first })
    }

    @Test
    fun `the id round trips and rejects anything else`() {
        for (cohort in memoryCohorts(LocalDate.of(2026, 11, 17), 1969, zone)) {
            assertEquals(cohort, MemoryCohort.parse(cohort.id, zone))
        }
        assertEquals("M3:20682", MemoryCohort(months(3), 20682, zone).id)
        assertEquals("Y2:19950", MemoryCohort(years(2), 19950, zone).id)
        assertEquals(MemoryCohort(years(60), -300, zone), MemoryCohort.parse("Y60:-300", zone))
        for (bad in listOf("", "M3", "M12:10", "M0:10", "Y0:10", "X1:10", "Y1:", "Y1:1.5", "Y01:10", "Y1:10 ", "M3:99999999999999999999")) {
            assertNull(MemoryCohort.parse(bad, zone), bad)
        }
        assertThrows(IllegalArgumentException::class.java) { months(12) }
        assertThrows(IllegalArgumentException::class.java) { months(0) }
        assertThrows(IllegalArgumentException::class.java) { years(0) }
    }

    @Test
    fun `the instant range is the half open local day across daylight saving changes`() {
        val berlin = ZoneId.of(zone)
        fun range(date: LocalDate) = MemoryCohort(years(1), date.toEpochDay(), zone).instantRange()
        fun hours(range: MemoryInstantRange) = (range.endMillisExclusive - range.startMillis) / 3_600_000.0

        val spring = range(LocalDate.of(2025, 3, 30))
        assertEquals(23.0, hours(spring))
        assertEquals(LocalDate.of(2025, 3, 30).atStartOfDay(berlin).toInstant().toEpochMilli(), spring.startMillis)
        assertEquals(LocalDate.of(2025, 3, 31).atStartOfDay(berlin).toInstant().toEpochMilli(), spring.endMillisExclusive)
        assertEquals(25.0, hours(range(LocalDate.of(2025, 10, 26))))
        assertEquals(24.0, hours(range(LocalDate.of(2025, 6, 1))))
        assertEquals(range(LocalDate.of(2025, 10, 26)).endMillisExclusive, range(LocalDate.of(2025, 10, 27)).startMillis)

        val kolkata = MemoryCohort(years(1), LocalDate.of(2025, 6, 1).toEpochDay(), "Asia/Kolkata").instantRange()
        assertEquals(range(LocalDate.of(2025, 6, 1)).startMillis - 12_600_000L, kolkata.startMillis)
    }
}
