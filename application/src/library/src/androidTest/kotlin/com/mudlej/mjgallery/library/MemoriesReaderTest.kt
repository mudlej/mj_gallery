package com.mudlej.mjgallery.library

import arrow.core.left
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.memories.MemoryMilestone
import com.mudlej.mjgallery.domain.memories.MemoryMilestoneUnit.MONTHS
import com.mudlej.mjgallery.domain.memories.MemoryMilestoneUnit.YEARS
import com.mudlej.mjgallery.library.MemoriesTestLibrary.Companion.CAMERA
import com.mudlej.mjgallery.library.MemoriesTestLibrary.Companion.CARD
import com.mudlej.mjgallery.library.MemoriesTestLibrary.Companion.HOUR
import com.mudlej.mjgallery.library.MemoriesTestLibrary.Companion.PRIMARY
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoriesReaderTest {
    private val today = LocalDate.of(2026, 11, 17)

    @Test fun aCohortIsExactlyTheActiveVisibleItemsOfTheLocalDay(): Unit = runBlocking {
        val library = MemoriesTestLibrary()
        try {
            val day = today.minusYears(1)
            val secret = "Pictures/Secret/Camera/"
            library.publish(listOf(
                library.row(1, library.at(day) - 1),
                library.row(2, library.at(day)),
                library.row(3, library.at(day.plusDays(1)) - 1),
                library.row(4, library.at(day.plusDays(1))),
                library.row(5, library.at(day, 10 * HOUR)),
                library.row(6, library.at(day, 11 * HOUR), path = secret),
                library.row(7, library.at(day, 11 * HOUR + 1), path = secret),
                library.row(8, library.at(day, 12 * HOUR), kind = MediaKind.VIDEO),
                library.row(9, library.at(day, 13 * HOUR), volume = CARD),
            ))
            val cohort = library.cohort(YEARS, 1, today)
            assertEquals(listOf(2L, 5L, 6L, 7L, 8L, 9L, 3L), library.play(cohort).map { it.key.mediaStoreId })
            assertEquals(7, library.cards(today).single().count)

            assertEquals(1, library.hidden.hide(listOf(key(PRIMARY, MediaKind.IMAGE, 5))))
            assertEquals(2, library.hidden.hideAlbum(AlbumId(PRIMARY, secret)))
            library.add(10, library.at(day, 14 * HOUR), path = secret)
            assertEquals(listOf(2L, 8L, 9L, 3L), library.play(cohort).map { it.key.mediaStoreId })

            val raw = library.database.openHelper.writableDatabase
            raw.execSQL("UPDATE volume_checkpoint SET mounted = 0 WHERE volumeName = '$CARD'")
            raw.execSQL("""
                INSERT INTO media_item (volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width, height,
                    durationMillis, timelineInstant, dateAdded, generationModified, size, accessEpoch, timelineSortInstant,
                    dateAddedSortValue, mediaStoreIdSortValue, nameSortKey)
                SELECT volumeName, kind, 900, relativePath, '900', mimeType, width, height, durationMillis, timelineInstant,
                    dateAdded, generationModified, size, accessEpoch - 1, timelineSortInstant, dateAddedSortValue,
                    9223372036854775807 - 900, nameSortKey
                FROM media_item WHERE volumeName = '$PRIMARY' AND kind = 'IMAGE' AND mediaStoreId = 2
            """.trimIndent())
            assertEquals(listOf(2L, 8L, 3L), library.play(cohort).map { it.key.mediaStoreId })
            val card = library.cards(today).single()
            assertEquals(3, card.count)
            assertEquals(2L to 2L, card.cover.key.mediaStoreId to card.start.key.mediaStoreId)

            val utc = ZoneId.of("UTC")
            assertEquals(listOf(2L, 8L, 3L), library.play(library.cohort(YEARS, 1, today, utc)).map { it.key.mediaStoreId })
            assertEquals(3, library.cards(today, utc).single().count)

            library.fixture.publication.beginScopeReplacement(FULL_ACCESS)
            assertEquals(TimelineReaderFailure.NOT_READY.left(), library.reader.observeCards(today, library.zone).first())
            assertEquals(TimelineReaderFailure.NOT_READY.left(), library.reader.observeStory(cohort, null).first())
        } finally { library.close() }
    }

    @Test fun playOrderIsTheTimelineOrderExactlyReversed(): Unit = runBlocking {
        val library = MemoriesTestLibrary()
        try {
            val day = today.minusYears(1)
            val noon = library.at(day, 12 * HOUR)
            library.publish(listOf(
                library.row(1, noon, added = 100),
                library.row(2, noon, added = 100),
                library.row(1, noon, added = 100, kind = MediaKind.VIDEO),
                library.row(3, noon, added = 100, kind = MediaKind.VIDEO),
                library.row(4, noon, added = 100, kind = MediaKind.VIDEO),
                library.row(5, noon, added = 100, volume = CARD),
                library.row(6, noon, added = 200),
                library.row(7, noon + 1, added = 50),
                library.row(8, noon - 1, added = 300, kind = MediaKind.VIDEO),
                library.row(9, library.at(day) - 1, added = 100),
                library.row(10, library.at(day.plusDays(1)), added = 100),
            ))
            val played = library.play(library.cohort(YEARS, 1, today)).map { it.key }
            assertEquals(
                listOf(
                    key(PRIMARY, MediaKind.VIDEO, 8), key(PRIMARY, MediaKind.VIDEO, 1), key(PRIMARY, MediaKind.VIDEO, 3),
                    key(PRIMARY, MediaKind.VIDEO, 4), key(PRIMARY, MediaKind.IMAGE, 1), key(PRIMARY, MediaKind.IMAGE, 2),
                    key(CARD, MediaKind.IMAGE, 5), key(PRIMARY, MediaKind.IMAGE, 6), key(PRIMARY, MediaKind.IMAGE, 7),
                ),
                played,
            )
            val timeline = library.fixture.loadEveryPage(TimelineDirection.NEWEST_FIRST, 50).map { it.media.key }
            assertEquals(11, timeline.size)
            assertEquals(timeline.drop(1).dropLast(1).reversed(), played)
        } finally { library.close() }
    }

    @Test fun cardsFollowMilestoneOrderWithExactCountsAndSpreadCovers(): Unit = runBlocking {
        val library = MemoriesTestLibrary()
        try {
            val sizes = listOf(
                MemoryMilestone(MONTHS, 3) to 1, MemoryMilestone(MONTHS, 9) to 2, MemoryMilestone(YEARS, 1) to 4,
                MemoryMilestone(YEARS, 2) to 5, MemoryMilestone(YEARS, 4) to 10, MemoryMilestone(YEARS, 6) to 1,
            )
            var id = 1_000L
            val members = sizes.associate { (milestone, size) ->
                val date = library.cohort(milestone.unit, milestone.amount, today).targetDate
                milestone to (0 until size).map { minute -> library.row(id--, library.at(date, HOUR + minute * 60_000L)) }
            }
            library.publish(members.values.flatten() + listOf(
                library.row(1, library.at(today.minusMonths(6)) - 1),
                library.row(2, library.at(today.minusYears(3).plusDays(1))),
            ))
            val cards = library.cards(today)
            val sixMonths = library.cohort(MONTHS, 6, today)
            val threeYears = library.cohort(YEARS, 3, today)
            val nearby = mapOf(sixMonths.milestone to sixMonths.targetEpochDay - 1, threeYears.milestone to threeYears.targetEpochDay + 1)
            assertEquals(
                listOf(sizes[0], MemoryMilestone(MONTHS, 6) to 1, sizes[1], sizes[2], sizes[3], MemoryMilestone(YEARS, 3) to 1,
                    sizes[4], sizes[5]),
                cards.map { it.cohort.milestone to it.count },
            )
            val exact = cards.filter { it.cohort.milestone !in nearby }
            assertEquals(sizes.map { members.getValue(it.first).first().mediaStoreId }, exact.map { it.start.key.mediaStoreId })
            assertEquals(exact.map { it.start }, exact.map { it.cover })
            for (card in exact) {
                assertEquals(library.cohort(card.cohort.milestone.unit, card.cohort.milestone.amount, today), card.cohort)
                assertEquals(members.getValue(card.cohort.milestone).map { it.mediaStoreId }, library.play(card.cohort).map { it.key.mediaStoreId })
                assertFalse(card.seen)
                assertNull(card.resume)
            }
            for (card in cards.filter { it.cohort.milestone in nearby }) {
                assertEquals(nearby.getValue(card.cohort.milestone), card.cohort.targetEpochDay)
                assertEquals(library.play(card.cohort).map { it.key }, listOf(card.start.key))
                assertEquals(card.start, card.cover)
            }
            assertTrue(library.cards(LocalDate.of(2020, 11, 18)).isEmpty())
        } finally { library.close() }
    }

    @Test fun theStoryWindowFollowsItsAnchorByKeyOverTheMembersItOpenedWith(): Unit = runBlocking {
        val library = MemoriesTestLibrary()
        try {
            val day = today.minusYears(1)
            library.publish((1L..40L).map { library.row(it, library.at(day, HOUR + it * 1_000L)) })
            val cohort = library.cohort(YEARS, 1, today)
            fun anchor(id: Long) = TimelinePosition(library.at(day, HOUR + id * 1_000L), id, key(PRIMARY, MediaKind.IMAGE, id))
            fun MemoryStoryWindow.ids() = Triple(before.map { it.key.mediaStoreId }, current?.key?.mediaStoreId, after.map { it.key.mediaStoreId })

            val start = library.story(cohort, null)
            assertEquals(Triple(emptyList<Long>(), 1L, (2L..13L).toList()), start.ids())
            assertEquals(0 to 40, start.ordinal to start.count)
            assertEquals(library.fixture.timeline.presentationSnapshot()!!.presentationRevision, start.revision)
            val members = requireNotNull(start.members)
            assertEquals((1L..40L).map { key(PRIMARY, MediaKind.IMAGE, it) }, members.keys)

            val first = CompletableDeferred<MemoryStoryWindow>()
            val updated = async(Dispatchers.Default) {
                library.reader.observeStory(cohort, anchor(20), members).onEach { it.getOrNull()?.let(first::complete) }
                    .first { it.getOrNull()?.count == 39 }.getOrNull()!!
            }
            val middle = withTimeout(10_000) { first.await() }
            assertEquals(Triple((8L..19L).toList(), 20L, (21L..32L).toList()), middle.ids())
            assertEquals(19 to 40, middle.ordinal to middle.count)
            assertEquals(members, middle.members)

            library.add(100, library.at(day, HOUR + 5_500L))
            val kept = library.story(cohort, anchor(20), members)
            assertEquals(Triple(middle.ids(), 19, 40), Triple(kept.ids(), kept.ordinal, kept.count))
            assertEquals(20 to 41, library.story(cohort, anchor(20)).let { it.ordinal to it.count })

            library.remove(20)
            val removed = withTimeout(10_000) { updated.await() }
            assertEquals(Triple((8L..19L).toList(), null, (21L..32L).toList()), removed.ids())
            assertEquals(19 to 39, removed.ordinal to removed.count)

            library.hidden.hide(listOf(key(PRIMARY, MediaKind.IMAGE, 21)))
            val hidden = library.story(cohort, anchor(21), members)
            assertEquals(Triple((8L..19L).toList(), null, (22L..33L).toList()), hidden.ids())
            assertEquals(19 to 38, hidden.ordinal to hidden.count)

            val moved = library.story(cohort, TimelinePosition(library.at(day, 20 * HOUR), 0, key(PRIMARY, MediaKind.IMAGE, 30)), members)
            assertEquals(30L, moved.current?.key?.mediaStoreId)
            assertEquals(27, moved.ordinal)

            val stranger = library.story(cohort, TimelinePosition(library.at(day.plusDays(1)), 0, key(PRIMARY, MediaKind.IMAGE, 999)), members)
            assertEquals(Triple(emptyList<Long>(), 1L, (2L..13L).toList()), stranger.ids())
            assertEquals(0 to 38, stranger.ordinal to stranger.count)

            val empty = library.story(library.cohort(MONTHS, 3, today), null)
            assertEquals(Triple(emptyList<Long>(), null, emptyList<Long>()), empty.ids())
            assertEquals(0 to 0, empty.ordinal to empty.count)
        } finally { library.close() }
    }

    @Test fun aRestoredStoryWhoseSavedItemLeftTheCohortStartsFromTheOldest(): Unit = runBlocking {
        val library = MemoriesTestLibrary()
        try {
            val day = today.minusYears(1)
            library.publish((1L..15L).map { library.row(it, library.at(day, HOUR + it * 1_000L)) })
            val cohort = library.cohort(YEARS, 1, today)
            val saved = TimelinePosition(library.at(day, HOUR + 1_000L), 1, key(PRIMARY, MediaKind.IMAGE, 1))
            library.redate(1, library.at(day.plusDays(1), HOUR))
            val window = library.story(cohort, saved)
            assertEquals(2L, window.current?.key?.mediaStoreId)
            assertTrue(window.before.isEmpty())
            assertEquals((3L..14L).toList(), window.after.map { it.key.mediaStoreId })
            assertEquals(0 to 14, window.ordinal to window.count)
        } finally { library.close() }
    }

    @Test fun aDateCorrectionNeitherAddsNorRemovesItemsOfAnOpenStory(): Unit = runBlocking {
        val library = MemoriesTestLibrary()
        try {
            val day = today.minusYears(1)
            library.publish((1L..5L).map { library.row(it, library.at(day, HOUR + it * 1_000L)) } +
                library.row(6, library.at(day.plusDays(1), HOUR)))
            val cohort = library.cohort(YEARS, 1, today)
            fun MemoryStoryWindow.ids() = Triple(before.map { it.key.mediaStoreId }, current?.key?.mediaStoreId, after.map { it.key.mediaStoreId })
            val opened = library.story(cohort, null)
            val members = requireNotNull(opened.members)
            val third = MemoriesTestLibrary.position(library.story(cohort, null, members).after[1])

            library.redate(3, library.at(day.minusDays(1), 2 * HOUR))
            library.redate(6, library.at(day, HOUR + 3_500L))
            val corrected = library.story(cohort, third, members)
            assertEquals(Triple(listOf(1L, 2L), 3L, listOf(4L, 5L)), corrected.ids())
            assertEquals(2 to 5, corrected.ordinal to corrected.count)
            assertEquals(library.at(day.minusDays(1), 2 * HOUR), corrected.current?.timelineInstant)
            assertEquals(listOf(1L, 2L, 6L, 4L, 5L), library.play(cohort).map { it.key.mediaStoreId })

            library.hidden.hide(listOf(key(PRIMARY, MediaKind.IMAGE, 4)))
            val hidden = library.story(cohort, third, members)
            assertEquals(Triple(listOf(1L, 2L), 3L, listOf(5L)), hidden.ids())
            assertEquals(2 to 4, hidden.ordinal to hidden.count)
            library.hidden.hide(listOf(key(PRIMARY, MediaKind.IMAGE, 3)))
            assertEquals(Triple(listOf(1L, 2L), null, listOf(5L)), library.story(cohort, third, members).ids())
        } finally { library.close() }
    }

    @Test fun aStoryOpenedAtAStartKeepsItsMembersThroughACorrectionAndANewItem(): Unit = runBlocking {
        val library = MemoriesTestLibrary()
        try {
            val day = today.minusYears(1)
            library.publish((1L..5L).map { library.row(it, library.at(day, HOUR + it * 1_000L)) })
            val cohort = library.cohort(YEARS, 1, today)
            fun MemoryStoryWindow.ids() = Triple(before.map { it.key.mediaStoreId }, current?.key?.mediaStoreId, after.map { it.key.mediaStoreId })
            val resume = TimelinePosition(library.at(day, HOUR + 3_000L), 3, key(PRIMARY, MediaKind.IMAGE, 3))
            val moved = library.at(day.minusDays(1), 2 * HOUR)
            val first = CompletableDeferred<MemoryStoryWindow>()
            val corrected = async(Dispatchers.Default) {
                library.reader.observeStory(cohort, resume).onEach { it.getOrNull()?.let(first::complete) }
                    .first { it.getOrNull()?.current?.timelineInstant == moved }.getOrNull()!!
            }
            val opened = withTimeout(10_000) { first.await() }
            assertEquals(Triple(listOf(1L, 2L), 3L, listOf(4L, 5L)), opened.ids())

            library.redate(3, moved)
            library.add(6, library.at(day, HOUR + 3_500L))
            val after = withTimeout(10_000) { corrected.await() }
            assertEquals(Triple(listOf(1L, 2L), 3L, listOf(4L, 5L)), after.ids())
            assertEquals(2 to 5, after.ordinal to after.count)
            assertEquals(opened.members, after.members)
        } finally { library.close() }
    }

    @Test fun aStoryDoesNotReadAgainForItsOwnProgressWrites(): Unit = runBlocking {
        val library = MemoriesTestLibrary()
        try {
            val day = today.minusYears(1)
            library.publish((1L..3L).map { library.row(it, library.at(day, HOUR + it * 1_000L)) })
            val cohort = library.cohort(YEARS, 1, today)
            val reads = AtomicInteger()
            val watching = launch(Dispatchers.Default) { library.reader.storyChanges().collect { reads.incrementAndGet() } }
            withTimeout(10_000) { while (reads.get() < 1) delay(10) }
            library.progress.markSeen(cohort, today, listOf(key(PRIMARY, MediaKind.IMAGE, 1)))
            library.progress.saveResume(cohort, today, key(PRIMARY, MediaKind.IMAGE, 1), 2_000)
            library.progress.markCompleted(cohort, today)
            delay(1_000)
            assertEquals(1, reads.get())
            library.add(4, library.at(day, HOUR + 4_000L))
            withTimeout(10_000) { while (reads.get() < 2) delay(10) }
            watching.cancel()
        } finally { library.close() }
    }
}
