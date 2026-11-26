package com.mudlej.mjgallery.feature.memories

import androidx.lifecycle.viewModelScope
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.memories.MemoryCohort
import com.mudlej.mjgallery.domain.memories.MemoryMilestone
import com.mudlej.mjgallery.domain.memories.MemoryMilestoneUnit
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.MemoriesReader
import com.mudlej.mjgallery.library.MemoryCard
import com.mudlej.mjgallery.library.MemoryNeighbourDays
import com.mudlej.mjgallery.library.MemoryProgressStore
import com.mudlej.mjgallery.library.MemoryStoryMembers
import com.mudlej.mjgallery.library.MemoryStoryWindow
import com.mudlej.mjgallery.library.TimelineReaderFailure
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MemoriesViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val library = MutableStateFlow<LibraryState>(READY)
    private val reader = FakeReader()
    private val progress = FakeProgress()
    private var libraryRetries = 0
    private lateinit var model: MemoriesViewModel

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        model = MemoriesViewModel(library, reader, progress, { libraryRetries++ }, {})
    }

    @AfterEach
    fun tearDown() {
        model.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun `nothing is read before the page is collected`() {
        model.updateDay(TODAY, ZONE)

        assertEquals(MemoriesScreenState.Opening, model.state.value)
        assertTrue(reader.subscriptions.isEmpty())
        assertTrue(progress.purges.isEmpty())
    }

    @Test
    fun `cards are shown and no cards is the empty state`() = runTest(dispatcher) {
        collectState()
        model.updateDay(TODAY, ZONE)
        assertEquals(MemoriesScreenState.Loading, model.state.value)

        reader.emit(listOf(card(3)).right())
        assertEquals(MemoriesScreenState.Ready(MemoryDay(TODAY, ZONE), listOf(card(3))), model.state.value)

        reader.emit(emptyList<MemoryCard>().right())
        assertEquals(MemoriesScreenState.Empty, model.state.value)
    }

    @Test
    fun `a new day or zone reads again and purges obsolete progress once`() = runTest(dispatcher) {
        collectState()
        model.updateDay(TODAY, ZONE)
        model.updateDay(TODAY, ZONE)
        reader.emit(listOf(card(3)).right())

        model.updateDay(TODAY.plusDays(1), ZONE)
        assertEquals(MemoriesScreenState.Ready(MemoryDay(TODAY, ZONE), listOf(card(3))), model.state.value)
        reader.emit(listOf(card(6)).right())
        assertEquals(MemoriesScreenState.Ready(MemoryDay(TODAY.plusDays(1), ZONE), listOf(card(6))), model.state.value)

        model.updateDay(TODAY.plusDays(1), OTHER_ZONE)

        val days = listOf(MemoryDay(TODAY, ZONE), MemoryDay(TODAY.plusDays(1), ZONE), MemoryDay(TODAY.plusDays(1), OTHER_ZONE))
        assertEquals(days, reader.subscriptions)
        assertEquals(days.map(MemoryDay::today), progress.purges)
    }

    @Test
    fun `transient failures keep the last cards`() = runTest(dispatcher) {
        collectState()
        model.updateDay(TODAY, ZONE)
        reader.emit(TimelineReaderFailure.NOT_READY.left())
        assertEquals(MemoriesScreenState.Loading, model.state.value)

        reader.emit(listOf(card(3)).right())
        val shown = model.state.value
        reader.emit(TimelineReaderFailure.NOT_READY.left())
        reader.emit(TimelineReaderFailure.STALE_GENERATION.left())
        reader.emit(TimelineReaderFailure.DATABASE_BUSY.left())

        assertEquals(shown, model.state.value)
    }

    @Test
    fun `a failed read without cards is unavailable and retry reads again`() = runTest(dispatcher) {
        collectState()
        model.updateDay(TODAY, ZONE)
        reader.emit(TimelineReaderFailure.DATABASE_IO.left())
        assertEquals(MemoriesScreenState.Unavailable, model.state.value)

        model.retry()
        reader.emit(listOf(card(3)).right())

        assertEquals(1, libraryRetries)
        assertEquals(2, reader.subscriptions.size)
        assertEquals(1, progress.purges.size)
        assertTrue(model.state.value is MemoriesScreenState.Ready)
    }

    @Test
    fun `library access decides whether memories are read`() = runTest(dispatcher) {
        library.value = LibraryState.Denied(DENIED)
        collectState()
        model.updateDay(TODAY, ZONE)
        assertEquals(MemoriesScreenState.PermissionRequired, model.state.value)
        assertTrue(reader.subscriptions.isEmpty())

        library.value = LibraryState.Unavailable(null, null)
        assertEquals(MemoriesScreenState.Unavailable, model.state.value)

        library.value = LibraryState.Bootstrapping
        assertEquals(MemoriesScreenState.Loading, model.state.value)

        library.value = READY.copy(scope = DENIED)
        assertEquals(MemoriesScreenState.PermissionRequired, model.state.value)

        library.value = READY
        reader.emit(listOf(card(3)).right())
        assertTrue(model.state.value is MemoriesScreenState.Ready)

        library.value = READY.copy(presentationRevision = 8, itemCount = 12, refreshing = true)
        assertEquals(1, reader.subscriptions.size)
    }

    @Test
    fun `an empty result after a failed refresh is unavailable`() = runTest(dispatcher) {
        library.value = READY.copy(refreshFailed = true)
        collectState()
        model.updateDay(TODAY, ZONE)
        reader.emit(emptyList<MemoryCard>().right())

        assertEquals(MemoriesScreenState.Unavailable, model.state.value)
    }

    private fun TestScope.collectState() {
        backgroundScope.launch(dispatcher) { model.state.collect { } }
    }

    private class FakeReader : MemoriesReader {
        val subscriptions = mutableListOf<MemoryDay>()
        private var current = MutableSharedFlow<Either<TimelineReaderFailure, List<MemoryCard>>>()

        suspend fun emit(result: Either<TimelineReaderFailure, List<MemoryCard>>) = current.emit(result)

        override fun observeCards(today: LocalDate, zone: ZoneId): Flow<Either<TimelineReaderFailure, List<MemoryCard>>> {
            subscriptions += MemoryDay(today, zone)
            return MutableSharedFlow<Either<TimelineReaderFailure, List<MemoryCard>>>().also { current = it }
        }

        override fun observeStory(
            cohort: MemoryCohort,
            anchor: TimelinePosition?,
            members: MemoryStoryMembers?,
        ): Flow<Either<TimelineReaderFailure, MemoryStoryWindow>> = emptyFlow()

        override suspend fun neighbourDays(cohort: MemoryCohort) = MemoryNeighbourDays(null, null).right()
    }

    private class FakeProgress : MemoryProgressStore {
        val purges = mutableListOf<LocalDate>()

        override suspend fun saveResume(cohort: MemoryCohort, today: LocalDate, key: MediaKey, positionMillis: Long) = Unit.right()
        override suspend fun markCompleted(cohort: MemoryCohort, today: LocalDate) = Unit.right()
        override suspend fun markSeen(cohort: MemoryCohort, today: LocalDate, keys: Collection<MediaKey>) = Unit.right()
        override suspend fun clearResume(cohort: MemoryCohort) = Unit.right()
        override suspend fun purgeObsolete(today: LocalDate): Either<TimelineReaderFailure, Unit> {
            purges += today
            return Unit.right()
        }
    }

    private companion object {
        val TODAY: LocalDate = LocalDate.of(2026, 11, 16)
        val ZONE: ZoneId = ZoneId.of("America/Los_Angeles")
        val OTHER_ZONE: ZoneId = ZoneId.of("Asia/Riyadh")
        val FULL = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
        val DENIED = MediaAccessScope(MediaGrant.DENIED, MediaGrant.DENIED)
        val READY = LibraryState.Ready(FULL, itemCount = 9, presentationRevision = 7)

        fun card(months: Int) = MemoryCard(
            cohort = MemoryCohort(MemoryMilestone(MemoryMilestoneUnit.MONTHS, months), TODAY.minusMonths(months.toLong()).toEpochDay(), ZONE.id),
            count = 2,
            cover = memoryTestTile(months.toLong()),
            start = memoryTestTile(months.toLong()),
            seen = false,
            resume = null,
        )
    }
}
