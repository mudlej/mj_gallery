package com.mudlej.mjgallery.library

import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.memories.MemoryMilestoneUnit.MONTHS
import com.mudlej.mjgallery.domain.memories.MemoryMilestoneUnit.YEARS
import com.mudlej.mjgallery.domain.memories.onDay
import com.mudlej.mjgallery.library.MemoriesTestLibrary.Companion.CAMERA
import com.mudlej.mjgallery.library.MemoriesTestLibrary.Companion.CARD
import com.mudlej.mjgallery.library.MemoriesTestLibrary.Companion.HOUR
import com.mudlej.mjgallery.library.MemoriesTestLibrary.Companion.PRIMARY
import com.mudlej.mjgallery.library.MemoriesTestLibrary.Companion.position
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MemorySourcesTest {
    private val today = LocalDate.of(2026, 11, 17)

    private suspend fun MemoriesTestLibrary.seed() {
        val day = today.minusYears(1)
        val months = today.minusMonths(3)
        publish(listOf(
            row(1, at(day, 1 * HOUR), path = SCREENSHOTS),
            row(2, at(day, 2 * HOUR), path = WHATSAPP),
            row(3, at(day, 3 * HOUR)),
            row(4, at(day, 4 * HOUR), path = "DCIM/OldCamera/"),
            row(5, at(day, 5 * HOUR), volume = CARD, path = "DCIM/camera/"),
            row(6, at(day, 6 * HOUR), path = null),
            row(7, at(day, 7 * HOUR), path = "Screenshots/"),
            row(20, at(months, HOUR), path = SCREENSHOTS),
            row(21, at(months, 2 * HOUR), path = WHATSAPP),
            row(30, at(today.minusMonths(6), HOUR), path = WHATSAPP),
        ))
    }

    private suspend fun MemoriesTestLibrary.played() = play(cohort(YEARS, 1, today)).map { it.key.mediaStoreId }

    @Test fun theDefaultSourcesAreCameraAndScreenshotsOnEveryVolumeAndACameraItemLeadsTheCovers(): Unit = runBlocking {
        val library = MemoriesTestLibrary()
        try {
            library.seed()
            assertEquals(listOf(1L, 3L, 5L, 7L), library.played())
            val cards = library.cards(today)
            assertEquals(listOf(library.cohort(MONTHS, 3, today), library.cohort(YEARS, 1, today)), cards.map { it.cohort })
            assertEquals(listOf(20L, 3L), cards.map { it.cover.key.mediaStoreId })
            assertEquals(listOf(20L, 1L), cards.map { it.start.key.mediaStoreId })
            assertEquals(listOf(1, 4), cards.map { it.count })
            val window = library.story(cards.last().cohort, position(library.play(cards.last().cohort)[2]))
            assertEquals(2 to 4, window.ordinal to window.count)

            val choices = library.choices()
            assertEquals(
                listOf(AlbumId(PRIMARY, CAMERA), AlbumId(CARD, "DCIM/camera/"), AlbumId(PRIMARY, SCREENSHOTS), AlbumId(PRIMARY, "Screenshots/"),
                    AlbumId(PRIMARY, "DCIM/OldCamera/"), AlbumId(PRIMARY, WHATSAPP)),
                choices.map { it.album },
            )
            assertEquals(listOf(true, true, true, true, false, false), choices.map { it.included })
            assertEquals(choices.map { it.included }, choices.map { it.suggested })
            assertEquals(listOf(1, 1, 2, 1, 1, 3), choices.map { it.itemCount })
            assertTrue(choices.all { it.cover != null })
        } finally { library.close() }
    }

    @Test fun aCustomizedSetReplacesTheDefaultAndAnEmptyOneShowsNothing(): Unit = runBlocking {
        val library = MemoriesTestLibrary()
        try {
            library.seed()
            val more = async(Dispatchers.Default) {
                library.reader.observeCards(today, library.zone).first { it.getOrNull()?.lastOrNull()?.count == 5 }.getOrNull()!!
            }
            library.cards(today)
            library.sources.setIncluded(AlbumId(PRIMARY, WHATSAPP), true)
            assertEquals(5, withTimeout(10_000) { more.await() }.last().count)
            assertEquals(listOf(1L, 2L, 3L, 5L, 7L), library.played())
            assertEquals(listOf(true, true, true, true, false, true), library.choices().map { it.included })
            assertEquals(listOf(MONTHS to 3, MONTHS to 6, YEARS to 1), library.cards(today).map { it.cohort.milestone.unit to it.cohort.milestone.amount })

            library.sources.setIncluded(AlbumId(PRIMARY, CAMERA), false)
            assertEquals(listOf(1L, 2L, 5L, 7L), library.played())
            assertEquals(5L to 1L, library.cards(today).last().let { it.cover.key.mediaStoreId to it.start.key.mediaStoreId })

            for (choice in library.choices().filter { it.included }) library.sources.setIncluded(choice.album, false)
            assertEquals(listOf(false, false, false, false, false, false), library.choices().map { it.included })
            assertTrue(library.cards(today).isEmpty())
            assertEquals(0, library.story(library.cohort(YEARS, 1, today), null).count)

            library.sources.resetToDefault()
            assertEquals(listOf(1L, 3L, 5L, 7L), library.played())
            assertEquals(listOf(0, 0), listOf(library.rowCount("memory_source_state"), library.rowCount("memory_source_album")))
        } finally { library.close() }
    }

    @Test fun hiddenItemsAndAlbumsStayOutOfACustomizedSet(): Unit = runBlocking {
        val library = MemoriesTestLibrary()
        try {
            library.seed()
            library.sources.setIncluded(AlbumId(PRIMARY, WHATSAPP), true)
            assertEquals(1, library.hidden.hide(listOf(key(PRIMARY, MediaKind.IMAGE, 3))))
            assertEquals(listOf(1L, 2L, 5L, 7L), library.played())
            library.hidden.hideAlbum(AlbumId(PRIMARY, WHATSAPP))
            assertEquals(listOf(1L, 5L, 7L), library.played())
            assertTrue(library.choices().none { it.album == AlbumId(PRIMARY, WHATSAPP) })
            assertEquals(listOf(MONTHS to 3, YEARS to 1), library.cards(today).map { it.cohort.milestone.unit to it.cohort.milestone.amount })
            assertEquals(5L to 1L, library.cards(today).last().let { it.cover.key.mediaStoreId to it.start.key.mediaStoreId })
        } finally { library.close() }
    }

    @Test fun aDayWithoutMediaUsesTheNearestDayWithinThreeAndTheEarlierOneOnATie(): Unit = runBlocking {
        val library = MemoriesTestLibrary()
        try {
            val year = library.cohort(YEARS, 1, today)
            val three = library.cohort(MONTHS, 3, today)
            val six = library.cohort(MONTHS, 6, today)
            val nine = library.cohort(MONTHS, 9, today)
            fun on(epochDay: Long) = library.at(LocalDate.ofEpochDay(epochDay), 12 * HOUR)
            library.publish(listOf(
                library.row(1, on(year.targetEpochDay - 2)),
                library.row(2, on(year.targetEpochDay + 2)),
                library.row(7, on(year.targetEpochDay - 1), path = WHATSAPP),
                library.row(3, on(three.targetEpochDay + 1)),
                library.row(4, on(three.targetEpochDay - 2)),
                library.row(5, on(six.targetEpochDay + 4)),
                library.row(8, on(six.targetEpochDay - 4)),
                library.row(6, on(nine.targetEpochDay + 3)),
            ))
            val cards = library.cards(today)
            assertEquals(listOf(three.onDay(three.targetEpochDay + 1), nine.onDay(nine.targetEpochDay + 3), year.onDay(year.targetEpochDay - 2)),
                cards.map { it.cohort })
            assertEquals(listOf(3L, 6L, 1L), cards.map { it.cover.key.mediaStoreId })
            assertEquals(cards.map { it.cover }, cards.map { it.start })
            assertEquals(listOf(1L), library.play(cards.last().cohort).map { it.key.mediaStoreId })
            assertEquals("Y1:${year.targetEpochDay - 2}", cards.last().cohort.id)
        } finally { library.close() }
    }

    private companion object {
        const val SCREENSHOTS = "Pictures/Screenshots/"
        const val WHATSAPP = "Pictures/WhatsApp/"
    }
}
