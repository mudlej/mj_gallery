package com.mudlej.mjgallery.domain.memories

import java.time.LocalDate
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
    private fun halfYears(amount: Int) = MemoryMilestone(MemoryMilestoneUnit.HALF_YEARS, amount)

    @Test
    fun `milestones run nearest first from one month through eleven months, then each half year to the earliest`() {
        val today = LocalDate.of(2026, 11, 17)
        assertEquals(
            (1..11).map { months(it) to today.minusMonths(it.toLong()) } + listOf(
                years(1) to LocalDate.of(2025, 11, 17),
                halfYears(1) to LocalDate.of(2025, 5, 17),
                years(2) to LocalDate.of(2024, 11, 17),
                halfYears(2) to LocalDate.of(2024, 5, 17),
                years(3) to LocalDate.of(2023, 11, 17),
                halfYears(3) to LocalDate.of(2023, 5, 17),
            ),
            targets(today, earliestYear = 2023),
        )
        assertEquals(LocalDate.of(2026, 10, 17), targets(today).first().second)
        assertEquals(List(17) { zone }, memoryCohorts(today, 2023, zone).map { it.timeZoneId })
    }

    @Test
    fun `a library of ten years gets a card for every half year back to its earliest year`() {
        val milestones = targets(LocalDate.of(2026, 11, 22), earliestYear = 2016).drop(11)
        assertEquals((1..10).flatMap { listOf(years(it), halfYears(it)) }, milestones.map { it.first })
        assertEquals(LocalDate.of(2016, 5, 22), milestones.last().second)
        assertEquals(listOf(years(1), halfYears(1), years(2)), targets(LocalDate.of(2026, 3, 10), earliestYear = 2024).drop(11).map { it.first })
    }

    @Test
    fun `a half year clamps to the end of a shorter month and keeps a real leap day`() {
        fun half(today: LocalDate, amount: Int = 1) = targets(today, today.year - amount - 1).single { it.first == halfYears(amount) }.second
        assertEquals(LocalDate.of(2025, 2, 28), half(LocalDate.of(2026, 8, 31)))
        assertEquals(LocalDate.of(2024, 2, 29), half(LocalDate.of(2025, 8, 31)))
        assertEquals(LocalDate.of(2024, 2, 29), half(LocalDate.of(2025, 8, 29)))
        assertEquals(LocalDate.of(2023, 2, 28), half(LocalDate.of(2024, 8, 29)))
        assertEquals(LocalDate.of(2022, 4, 30), half(LocalDate.of(2025, 10, 31), amount = 3))
        assertEquals(LocalDate.of(2023, 8, 28), half(LocalDate.of(2025, 2, 28)))
        assertEquals(LocalDate.of(2022, 8, 29), half(LocalDate.of(2024, 2, 29)))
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
        assertEquals(LocalDate.of(2024, 11, 30), targets(LocalDate.of(2025, 11, 30), 2024).single { it.first == years(1) }.second)
        assertEquals(LocalDate.of(2025, 11, 30), targets(LocalDate.of(2026, 5, 31)).single { it.first == months(6) }.second)
    }

    @Test
    fun `the earliest year is inclusive and a library that starts this year has no anniversaries`() {
        val today = LocalDate.of(2026, 1, 1)
        assertEquals(listOf(years(1), halfYears(1), years(2)), targets(today, 2024).map { it.first }.drop(11))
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
        assertEquals("H2:19768", MemoryCohort(halfYears(2), 19768, zone).id)
        assertEquals(MemoryCohort(halfYears(1), 20224, zone), MemoryCohort.parse("H1:20224", zone))
        assertEquals(MemoryCohort(years(60), -300, zone), MemoryCohort.parse("Y60:-300", zone))
        for (bad in listOf("", "M3", "M12:10", "M0:10", "Y0:10", "H0:10", "H01:10", "h1:10", "X1:10", "Y1:", "Y1:1.5", "Y01:10", "Y1:10 ", "M3:99999999999999999999")) {
            assertNull(MemoryCohort.parse(bad, zone), bad)
        }
        assertThrows(IllegalArgumentException::class.java) { months(12) }
        assertThrows(IllegalArgumentException::class.java) { months(0) }
        assertThrows(IllegalArgumentException::class.java) { years(0) }
        assertThrows(IllegalArgumentException::class.java) { halfYears(0) }
    }

    @Test
    fun `an epoch day whose range overflows is rejected`() {
        assertEquals(MemoryCohort(years(1), 106_751_991_166L, zone), MemoryCohort.parse("Y1:106751991166", zone))
        assertNull(MemoryCohort.parse("Y1:106751991167", zone))
        assertEquals(MemoryCohort(years(1), -106_751_991_167L, zone), MemoryCohort.parse("Y1:-106751991167", zone))
        assertNull(MemoryCohort.parse("Y1:-106751991168", zone))
    }

    @Test
    fun `the range is the local capture day whatever the device zone`() {
        fun range(date: LocalDate, zone: String = this.zone) = MemoryCohort(years(1), date.toEpochDay(), zone).instantRange()
        val utc = java.time.ZoneOffset.UTC
        for (date in listOf(LocalDate.of(2025, 3, 30), LocalDate.of(2025, 10, 26), LocalDate.of(2026, 7, 4))) {
            assertEquals(date.atStartOfDay(utc).toInstant().toEpochMilli(), range(date).startMillis)
            assertEquals(date.plusDays(1).atStartOfDay(utc).toInstant().toEpochMilli(), range(date).endMillisExclusive)
            assertEquals(range(date), range(date, "Asia/Kolkata"))
            assertEquals(range(date), range(date, "America/Los_Angeles"))
        }
        assertEquals(range(LocalDate.of(2025, 10, 26)).endMillisExclusive, range(LocalDate.of(2025, 10, 27)).startMillis)
    }
}
