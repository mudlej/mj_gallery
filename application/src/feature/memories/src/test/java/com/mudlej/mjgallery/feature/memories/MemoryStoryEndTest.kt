package com.mudlej.mjgallery.feature.memories

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.memories.MemoryCohort
import com.mudlej.mjgallery.domain.memories.MemoryMilestone
import com.mudlej.mjgallery.domain.memories.MemoryMilestoneUnit
import com.mudlej.mjgallery.domain.memories.onDay
import com.mudlej.mjgallery.library.MemoryNeighbourDays
import com.mudlej.mjgallery.library.TimelineReaderFailure
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MemoryStoryEndTest {
    private val dispatcher = StandardTestDispatcher()
    private val scheduler get() = dispatcher.scheduler
    private val photos = (1L..3L).map { storyTile(it) }
    private val reader = FakeStoryReader()
    private val store = FakeStoryStore(COHORT, TODAY)
    private val images = FakeStoryImages()
    private val owners = mutableListOf<ViewModelStore>()
    private val earlier = LocalDate.of(2026, 8, 2)
    private val later = LocalDate.of(2026, 8, 30)

    @BeforeEach
    fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterEach
    fun tearDown() {
        owners.forEach { it.clear() }
        Dispatchers.resetMain()
    }

    private fun open(saved: SavedStateHandle): MemoryStoryViewModel {
        val owner = ViewModelStore().also(owners::add)
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = MemoryStoryViewModel(
                saved, reader, store, { FakeStoryVideo() }, { FakeStoryAnimation() }, images,
            ) { scheduler.currentTime } as T
        }
        return ViewModelProvider(owner, factory)[MemoryStoryViewModel::class.java].also {
            it.hostStarted(1080, 2400)
            it.windowEntered()
            show(it)
        }
    }

    private fun handle(cohort: MemoryCohort = COHORT, plain: Boolean = false) = SavedStateHandle(
        mapOf(STORY_COHORT to cohort.id, STORY_ZONE to cohort.timeZoneId, STORY_TODAY to TODAY.toEpochDay(), STORY_PLAIN_DAY to plain),
    )

    private fun show(model: MemoryStoryViewModel) {
        scheduler.runCurrent()
        val state = model.state.value
        if (state.frame != null) state.item?.let { model.displayed(it.key) }
        scheduler.runCurrent()
    }

    private fun playToTheEnd(model: MemoryStoryViewModel, items: List<MediaTile>) {
        repeat(items.size) {
            scheduler.advanceTimeBy(STORY_STILL_MILLIS)
            show(model)
        }
    }

    @Test
    fun `the last item marks the memory completed and holds an end screen with the days around it`() {
        reader.items.value = photos
        reader.neighbours += MemoryNeighbourDays(earlier, later).right()
        val model = open(handle())
        playToTheEnd(model, photos)

        val state = model.state.value
        assertTrue(state.ended)
        assertFalse(state.closed)
        assertFalse(state.plainDay)
        assertEquals(earlier to later, state.earlierDay to state.laterDay)
        assertEquals(photos[2], state.item)
        assertEquals(listOf(COHORT), reader.neighbourRequests)
        assertEquals(listOf("completed"), store.calls)
        scheduler.advanceTimeBy(60_000)
        scheduler.runCurrent()
        assertTrue(model.state.value.ended)
        assertFalse(model.state.value.advancing)
        assertNull(model.dayLaunch.value)

        model.previousDay()
        assertEquals(MemoryStoryLaunch(COHORT.onDay(earlier.toEpochDay()), TODAY, null, 0L, null, plainDay = true), model.dayLaunch.value)
        model.dayLaunched()
        model.nextDay()
        assertNull(model.dayLaunch.value)
        model.hostStopped(false)
        model.close()
        scheduler.runCurrent()
        assertTrue(model.state.value.closed)
        assertEquals(listOf("completed"), store.calls)
        assertEquals(1, reader.neighbourRequests.size)
    }

    @Test
    fun `a missing day offers no button and a busy library is asked again`() {
        reader.items.value = photos
        reader.neighbours += TimelineReaderFailure.STALE_GENERATION.left()
        reader.neighbours += MemoryNeighbourDays(null, later).right()
        val model = open(handle())
        playToTheEnd(model, photos)
        assertFalse(model.state.value.ended)
        scheduler.advanceTimeBy(250)
        scheduler.runCurrent()
        assertTrue(model.state.value.ended)
        assertEquals(null to later, model.state.value.earlierDay to model.state.value.laterDay)
        model.previousDay()
        assertNull(model.dayLaunch.value)
        model.nextDay()
        assertEquals(COHORT.onDay(later.toEpochDay()), model.dayLaunch.value?.cohort)
        assertEquals(2, reader.neighbourRequests.size)
    }

    @Test
    fun `a failed day lookup is not cached and is asked again on the next reconcile`() {
        reader.items.value = photos
        reader.neighbours += TimelineReaderFailure.STALE_GENERATION.left()
        reader.neighbours += TimelineReaderFailure.STALE_GENERATION.left()
        reader.neighbours += TimelineReaderFailure.STALE_GENERATION.left()
        val model = open(handle())
        playToTheEnd(model, photos)
        scheduler.advanceTimeBy(500)
        scheduler.runCurrent()
        assertTrue(model.state.value.ended)
        assertEquals(3, reader.neighbourRequests.size)
        assertEquals(null to null, model.state.value.earlierDay to model.state.value.laterDay)
        reader.neighbours += MemoryNeighbourDays(earlier, later).right()
        model.settings(photoSeconds = 5, videosMuted = true)
        scheduler.runCurrent()
        assertEquals(4, reader.neighbourRequests.size)
        assertEquals(earlier to later, model.state.value.earlierDay to model.state.value.laterDay)
        model.nextDay()
        assertEquals(COHORT.onDay(later.toEpochDay()), model.dayLaunch.value?.cohort)
    }

    @Test
    fun `a library that cannot answer still ends with only close`() {
        reader.items.value = photos.take(1)
        reader.neighbours += TimelineReaderFailure.DATABASE_UNAVAILABLE.left()
        val model = open(handle())
        model.next()
        scheduler.runCurrent()
        assertTrue(model.state.value.ended)
        assertEquals(null to null, model.state.value.earlierDay to model.state.value.laterDay)
        model.nextDay()
        model.previousDay()
        assertNull(model.dayLaunch.value)
    }

    @Test
    fun `a plain day plays the same way and records no progress resume or seen state`() {
        val day = COHORT.onDay(later.toEpochDay())
        reader.items.value = photos
        reader.neighbours += MemoryNeighbourDays(COHORT.targetDate, null).right()
        val model = open(handle(day, plain = true))
        assertTrue(model.state.value.plainDay)
        assertEquals(day, model.state.value.cohort)
        assertTrue(model.state.value.advancing)
        scheduler.advanceTimeBy(1_200)
        model.interrupted()
        model.togglePlay()
        playToTheEnd(model, photos)
        assertTrue(model.state.value.ended)
        assertEquals(listOf(day), reader.neighbourRequests)
        model.previousDay()
        assertEquals(MemoryStoryLaunch(COHORT, TODAY, null, 0L, null, plainDay = true), model.dayLaunch.value)
        model.close()
        scheduler.runCurrent()
        assertTrue(store.calls.isEmpty())
        assertTrue(store.seen.isEmpty())

        val unfinished = open(handle(day, plain = true))
        scheduler.advanceTimeBy(2_000)
        unfinished.hostStopped(false)
        unfinished.close()
        scheduler.runCurrent()
        assertTrue(store.calls.isEmpty())
        assertTrue(store.seen.isEmpty())
    }

    @Test
    fun `the end screen and a plain day survive process death`() {
        reader.items.value = photos
        reader.neighbours += MemoryNeighbourDays(earlier, later).right()
        val saved = handle(COHORT.onDay(earlier.toEpochDay()), plain = true)
        val model = open(saved)
        playToTheEnd(model, photos)
        assertTrue(model.state.value.ended)

        reader.neighbours += MemoryNeighbourDays(earlier.minusDays(4), COHORT.targetDate).right()
        val restored = open(SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }))
        assertTrue(restored.state.value.ended)
        assertTrue(restored.state.value.plainDay)
        assertEquals(photos[2], restored.state.value.item)
        assertFalse(restored.state.value.playing)
        assertEquals(earlier.minusDays(4) to COHORT.targetDate, restored.state.value.earlierDay to restored.state.value.laterDay)
        scheduler.advanceTimeBy(60_000)
        scheduler.runCurrent()
        assertEquals(photos[2], restored.state.value.item)
        assertTrue(store.calls.isEmpty())
    }

    private companion object {
        val TODAY: LocalDate = LocalDate.of(2026, 11, 16)
        val COHORT = MemoryCohort(MemoryMilestone(MemoryMilestoneUnit.MONTHS, 3), TODAY.minusMonths(3).toEpochDay(), "UTC")
    }
}
