package com.mudlej.mjgallery.library

import arrow.core.right
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.memories.MemoryMilestone
import com.mudlej.mjgallery.domain.memories.MemoryMilestoneUnit.HALF_YEARS
import com.mudlej.mjgallery.domain.memories.MemoryMilestoneUnit.MONTHS
import com.mudlej.mjgallery.domain.memories.MemoryMilestoneUnit.YEARS
import com.mudlej.mjgallery.domain.memories.onDay
import com.mudlej.mjgallery.library.MemoriesTestLibrary.Companion.CARD
import com.mudlej.mjgallery.library.MemoriesTestLibrary.Companion.HOUR
import com.mudlej.mjgallery.library.MemoriesTestLibrary.Companion.PRIMARY
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class MemoriesDaysTest {
    private val today = LocalDate.of(2026, 11, 22)

    @Test fun everyYearAndHalfYearBackGetsACardWhenASourceAlbumHasAnItemWithinThreeDays(): Unit = runBlocking {
        val library = MemoriesTestLibrary()
        try {
            fun on(date: LocalDate, id: Long, path: String = MemoriesTestLibrary.CAMERA) = library.row(id, library.at(date, 12 * HOUR), path = path)
            library.publish(listOf(
                on(today.minusYears(1), 1),
                on(today.minusMonths(18), 2),
                on(today.minusYears(2).plusDays(2), 3),
                on(today.minusMonths(30), 4),
                on(today.minusYears(3), 5),
                on(today.minusMonths(42), 6, path = RESTORED),
                on(today.minusYears(4).minusDays(3), 7),
                on(today.minusYears(5), 8, path = RESTORED),
                on(today.minusYears(6).plusDays(4), 9),
                on(today.minusYears(7), 10, path = RESTORED),
            ))
            assertEquals(
                listOf(YEARS to 1, HALF_YEARS to 1, YEARS to 2, HALF_YEARS to 2, YEARS to 3, YEARS to 4),
                library.cards(today).map { it.cohort.milestone.unit to it.cohort.milestone.amount },
            )
            val twoYears = library.cohort(YEARS, 2, today)
            assertEquals(twoYears.onDay(twoYears.targetEpochDay + 2), library.cards(today)[2].cohort)
            assertEquals(LocalDate.of(2025, 5, 22), library.cards(today)[1].cohort.targetDate)

            library.sources.setIncluded(AlbumId(PRIMARY, RESTORED), true)
            assertEquals(
                listOf(YEARS to 1, HALF_YEARS to 1, YEARS to 2, HALF_YEARS to 2, YEARS to 3, HALF_YEARS to 3, YEARS to 4, YEARS to 5, YEARS to 7),
                library.cards(today).map { it.cohort.milestone.unit to it.cohort.milestone.amount },
            )
            assertEquals(listOf(6L), library.play(library.cohort(HALF_YEARS, 3, today)).map { it.key.mediaStoreId })
        } finally { library.close() }
    }

    @Test fun theNeighbouringDaysAreTheNearestSourceDaysEitherWayAtAnyDistance(): Unit = runBlocking {
        val library = MemoriesTestLibrary()
        try {
            val cohort = library.cohort(MONTHS, 3, today)
            val day = cohort.targetDate
            library.publish(listOf(
                library.row(1, library.at(day, 9 * HOUR)),
                library.row(2, library.at(day, 23 * HOUR)),
                library.row(3, library.at(day.minusDays(400), 8 * HOUR)),
                library.row(4, library.at(day.minusDays(2), 10 * HOUR)),
                library.row(5, library.at(day.minusDays(1), 22 * HOUR), path = WHATSAPP),
                library.row(6, library.at(day.plusDays(1)), path = WHATSAPP),
                library.row(7, library.at(day.plusDays(9)) - 1, volume = CARD, path = "DCIM/Camera/"),
                library.row(8, library.at(day.plusDays(30), HOUR), kind = MediaKind.VIDEO),
            ))
            suspend fun days() = library.reader.neighbourDays(cohort)
            assertEquals(MemoryNeighbourDays(day.minusDays(2), day.plusDays(8)).right(), days())

            assertEquals(1, library.hidden.hide(listOf(key(PRIMARY, MediaKind.IMAGE, 4))))
            library.fixture.database.openHelper.writableDatabase.execSQL("UPDATE volume_checkpoint SET mounted = 0 WHERE volumeName = '$CARD'")
            assertEquals(MemoryNeighbourDays(day.minusDays(400), day.plusDays(30)).right(), days())

            library.sources.setIncluded(AlbumId(PRIMARY, WHATSAPP), true)
            assertEquals(MemoryNeighbourDays(day.minusDays(1), day.plusDays(1)).right(), days())
            library.hidden.hideAlbum(AlbumId(PRIMARY, WHATSAPP))
            assertEquals(MemoryNeighbourDays(day.minusDays(400), day.plusDays(30)).right(), days())

            assertEquals(MemoryNeighbourDays(null, day).right(), library.reader.neighbourDays(cohort.onDay(day.minusDays(400).toEpochDay())))
            assertEquals(MemoryNeighbourDays(day, null).right(), library.reader.neighbourDays(cohort.onDay(day.plusDays(30).toEpochDay())))
            assertEquals(MemoryNeighbourDays(null, day.minusDays(400)).right(), library.reader.neighbourDays(cohort.onDay(day.minusDays(500).toEpochDay())))
            assertEquals(MemoryNeighbourDays(day.plusDays(30), null).right(), library.reader.neighbourDays(cohort.onDay(day.plusDays(31).toEpochDay())))
        } finally { library.close() }
    }

    @Test fun aStoryOfANeighbouringDayIsThatWholeDayOldestFirst(): Unit = runBlocking {
        val library = MemoriesTestLibrary()
        try {
            val cohort = library.cohort(MONTHS, 3, today)
            val next = cohort.targetDate.plusDays(12)
            library.publish(listOf(
                library.row(1, library.at(cohort.targetDate, HOUR)),
                library.row(2, library.at(next, 20 * HOUR)),
                library.row(3, library.at(next, 6 * HOUR)),
                library.row(4, library.at(next, 7 * HOUR), path = WHATSAPP),
            ))
            val later = requireNotNull(library.reader.neighbourDays(cohort).getOrNull()?.later)
            assertEquals(next, later)
            assertEquals(listOf(3L, 2L), library.play(cohort.onDay(later.toEpochDay())).map { it.key.mediaStoreId })
            assertEquals(MemoryMilestone(MONTHS, 3), library.cards(today).single().cohort.milestone)
        } finally { library.close() }
    }

    private companion object {
        const val RESTORED = "Pictures/Restored/"
        const val WHATSAPP = "Pictures/WhatsApp/"
    }
}
