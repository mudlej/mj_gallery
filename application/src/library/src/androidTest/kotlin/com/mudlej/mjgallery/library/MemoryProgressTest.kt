package com.mudlej.mjgallery.library

import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.memories.MemoryCohort
import com.mudlej.mjgallery.domain.memories.MemoryMilestoneUnit.MONTHS
import com.mudlej.mjgallery.library.MemoriesTestLibrary.Companion.HOUR
import com.mudlej.mjgallery.library.MemoriesTestLibrary.Companion.PRIMARY
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryProgressTest {
    private val today = LocalDate.of(2025, 5, 30)
    private val tomorrow = today.plusDays(1)
    private val target = LocalDate.of(2025, 2, 28)

    private fun MemoriesTestLibrary.instant(id: Long) = at(target, 10 * HOUR + id * 1_000L)
    private fun MemoriesTestLibrary.rows(ids: LongRange = 1L..6L) = ids.map { row(it, instant(it)) }
    private fun image(id: Long) = key(PRIMARY, MediaKind.IMAGE, id)

    private suspend fun MemoriesTestLibrary.complete(cohort: MemoryCohort, ids: LongRange = 1L..6L) {
        assertEquals(Unit.right(), progress.markSeen(cohort, today, ids.map(::image)))
        assertEquals(Unit.right(), progress.markCompleted(cohort, today))
    }

    private fun assertResume(key: MediaKey, ordinal: Int, positionMillis: Long, actual: MemoryResume?) {
        assertEquals(Triple(key, ordinal, positionMillis), actual?.let { Triple(it.key, it.ordinal, it.positionMillis) })
        assertEquals(key, actual?.media?.key)
    }

    @Test fun resumeAndSeenFollowTheCohortMembership(): Unit = runBlocking {
        val library = MemoriesTestLibrary()
        try {
            library.publish(library.rows())
            val cohort = library.cohort(MONTHS, 3, today)
            assertEquals(target, cohort.targetDate)

            assertEquals(Unit.right(), library.progress.saveResume(cohort, today, image(5), 1_234))
            assertResume(image(5), 4, 1_234, library.cards(today).single().resume)
            assertFalse(library.cards(today).single().seen)
            library.remove(5)
            assertNull(library.cards(today).single().resume)
            library.add(5, library.instant(5))
            assertResume(image(5), 4, 1_234, library.cards(today).single().resume)

            library.complete(cohort)
            library.cards(today).single().let { card ->
                assertTrue(card.seen)
                assertNull(card.resume)
            }
            library.progress.saveResume(cohort, today, image(2), 77)
            library.cards(today).single().let { card ->
                assertTrue(card.seen)
                assertResume(image(2), 1, 77, card.resume)
            }
            assertEquals(Unit.right(), library.progress.clearResume(cohort))
            library.cards(today).single().let { card ->
                assertTrue(card.seen)
                assertNull(card.resume)
            }

            library.add(7, library.instant(7))
            assertFalse(library.cards(today).single().seen)
            library.progress.markCompleted(cohort, today)
            assertFalse(library.cards(today).single().seen)
            library.progress.markSeen(cohort, today, listOf(image(7)))
            assertTrue(library.cards(today).single().seen)

            library.remove(3)
            library.hidden.hide(listOf(image(4)))
            library.cards(today).single().let { card ->
                assertEquals(5, card.count)
                assertTrue(card.seen)
            }
        } finally { library.close() }
    }

    @Test fun stateBelongsToOneLocalDayWhateverTheZone(): Unit = runBlocking {
        val library = MemoriesTestLibrary()
        try {
            library.publish(library.rows())
            val cohort = library.cohort(MONTHS, 3, today)
            val dubai = ZoneId.of("Asia/Dubai")
            assertEquals(cohort.id, library.cohort(MONTHS, 3, tomorrow).id)
            assertEquals(cohort.id, library.cohort(MONTHS, 3, today, dubai).id)

            suspend fun complete() {
                library.complete(cohort)
                library.progress.saveResume(cohort, today, image(2), 5)
                library.cards(today).single().let { card ->
                    assertTrue(card.seen)
                    assertResume(image(2), 1, 5, card.resume)
                }
            }
            fun stored() = library.rowCount("memory_progress") to library.rowCount("memory_seen_item")

            complete()
            library.cards(tomorrow).single().let { card ->
                assertEquals(6, card.count)
                assertFalse(card.seen)
                assertNull(card.resume)
            }
            library.cards(today, dubai).single().let { card ->
                assertTrue(card.seen)
                assertResume(image(2), 1, 5, card.resume)
            }
            assertEquals(Unit.right(), library.progress.purgeObsolete(today))
            assertEquals(1 to 6, stored())
            assertTrue(library.cards(today).single().seen)

            val inDubai = library.cohort(MONTHS, 3, today, dubai)
            library.progress.saveResume(inDubai, today, image(3), 9)
            assertEquals(1 to 6, stored())
            library.cards(today, dubai).single().let { card ->
                assertTrue(card.seen)
                assertResume(image(3), 2, 9, card.resume)
            }

            library.progress.purgeObsolete(tomorrow)
            assertEquals(0 to 0, stored())
            assertFalse(library.cards(today).single().seen)

            complete()
            library.progress.saveResume(library.cohort(MONTHS, 3, tomorrow), tomorrow, image(3), 9)
            assertEquals(1 to 0, stored())
            library.cards(tomorrow).single().let { card ->
                assertFalse(card.seen)
                assertResume(image(3), 2, 9, card.resume)
            }
            library.cards(today).single().let { card ->
                assertFalse(card.seen)
                assertNull(card.resume)
            }
        } finally { library.close() }
    }

    @Test fun progressSurvivesAFullProjectionReplacement(): Unit = runBlocking {
        val library = MemoriesTestLibrary()
        try {
            library.publish(library.rows())
            val cohort = library.cohort(MONTHS, 3, today)
            library.complete(cohort)
            library.progress.saveResume(cohort, today, image(4), 300)

            library.publish(library.rows())
            assertEquals(1, library.rowCount("memory_progress"))
            assertEquals(6, library.rowCount("memory_seen_item"))
            library.cards(today).single().let { card ->
                assertTrue(card.seen)
                assertResume(image(4), 3, 300, card.resume)
            }

            library.publish(library.rows(1L..7L))
            library.cards(today).single().let { card ->
                assertEquals(7, card.count)
                assertFalse(card.seen)
                assertResume(image(4), 3, 300, card.resume)
            }
        } finally { library.close() }
    }

    @Test fun cardsAreEmittedAgainWhenProgressChanges(): Unit = runBlocking {
        val library = MemoriesTestLibrary()
        try {
            library.publish(library.rows())
            val cohort = library.cohort(MONTHS, 3, today)
            val first = CompletableDeferred<MemoryCard>()
            val seen = async(Dispatchers.Default) {
                library.reader.observeCards(today, library.zone).onEach { it.getOrNull()?.singleOrNull()?.let(first::complete) }
                    .first { it.getOrNull()?.singleOrNull()?.seen == true }
            }
            assertFalse(withTimeout(10_000) { first.await() }.seen)
            library.complete(cohort)
            assertTrue(withTimeout(10_000) { seen.await() }.isRight())
        } finally { library.close() }
    }
}
