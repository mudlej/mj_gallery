package com.mudlej.mjgallery.feature.memories

import androidx.lifecycle.viewModelScope
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.library.MemoryAlbumChoice
import com.mudlej.mjgallery.library.MemorySources
import com.mudlej.mjgallery.library.StorageVolumeLabels
import com.mudlej.mjgallery.library.TimelineReaderFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MemorySourcesViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val sources = FakeSources()
    private val volumes = FakeVolumes()
    private lateinit var model: MemorySourcesViewModel

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        model = MemorySourcesViewModel(sources, volumes)
    }

    @AfterEach
    fun tearDown() {
        model.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun `albums are read only while the chooser is shown`() = runTest(dispatcher) {
        assertEquals(0, sources.subscribers)
        collectState()

        assertEquals(1, sources.subscribers)
        assertEquals(MemorySourcesState.Loading, model.state.value)
        sources.emit(DEFAULTS.right())
        assertEquals(MemorySourcesState.Ready(DEFAULTS), model.state.value)
    }

    @Test
    fun `reset is offered only when the set differs from the suggested one`() = runTest(dispatcher) {
        collectState()
        sources.emit(DEFAULTS.right())
        assertFalse(ready().canReset)

        sources.emit(listOf(CAMERA_CHOICE, SCREENSHOTS_CHOICE, TRAVEL_CHOICE.copy(included = true)).right())
        assertTrue(ready().canReset)

        sources.emit(listOf(CAMERA_CHOICE.copy(included = false), SCREENSHOTS_CHOICE, TRAVEL_CHOICE).right())
        assertTrue(ready().canReset)
    }

    @Test
    fun `a toggle shows at once, writes, and settles on the stored set`() = runTest(dispatcher) {
        collectState()
        sources.emit(DEFAULTS.right())

        model.setIncluded(TRAVEL, true)

        assertEquals(listOf(TRAVEL to true), sources.writes)
        assertTrue(ready().choices.single { it.album == TRAVEL }.included)
        assertTrue(ready().canReset)
        sources.emit(DEFAULTS.right())
        assertTrue(ready().choices.single { it.album == TRAVEL }.included)

        sources.emit(listOf(CAMERA_CHOICE, SCREENSHOTS_CHOICE, TRAVEL_CHOICE.copy(included = true)).right())
        sources.emit(DEFAULTS.right())
        assertFalse(ready().choices.single { it.album == TRAVEL }.included)
    }

    @Test
    fun `a failed write returns the row to the stored state and reports the failure`() = runTest(dispatcher) {
        collectState()
        sources.emit(DEFAULTS.right())
        val failures = mutableListOf<Unit>()
        backgroundScope.launch { model.writeFailed.collect { failures += it } }
        sources.writeResult = TimelineReaderFailure.DATABASE_FULL.left()

        model.setIncluded(CAMERA, false)

        assertTrue(ready().choices.single { it.album == CAMERA }.included)
        assertEquals(listOf(Unit), failures)
    }

    @Test
    fun `a slow write keeps the pending value until it ends`() = runTest(dispatcher) {
        collectState()
        sources.emit(DEFAULTS.right())
        val result = CompletableDeferred<Either<TimelineReaderFailure, Unit>>()
        sources.writeGate = result
        val failures = mutableListOf<Unit>()
        backgroundScope.launch { model.writeFailed.collect { failures += it } }

        model.setIncluded(TRAVEL, true)
        assertTrue(ready().choices.single { it.album == TRAVEL }.included)
        testScheduler.advanceTimeBy(10_000)
        sources.emit(DEFAULTS.right())
        assertTrue(ready().choices.single { it.album == TRAVEL }.included)

        result.complete(Unit.right())
        sources.emit(DEFAULTS.right())
        testScheduler.advanceTimeBy(10_000)
        assertTrue(ready().choices.single { it.album == TRAVEL }.included)

        sources.emit(listOf(CAMERA_CHOICE, SCREENSHOTS_CHOICE, TRAVEL_CHOICE.copy(included = true)).right())
        assertTrue(ready().choices.single { it.album == TRAVEL }.included)
        assertTrue(ready().canReset)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun `a confirmed write stays after the settle window`() = runTest(dispatcher) {
        collectState()
        sources.emit(DEFAULTS.right())

        model.setIncluded(TRAVEL, true)
        sources.emit(listOf(CAMERA_CHOICE, SCREENSHOTS_CHOICE, TRAVEL_CHOICE.copy(included = true)).right())
        testScheduler.advanceTimeBy(2_000)

        assertTrue(ready().choices.single { it.album == TRAVEL }.included)
    }

    @Test
    fun `reset drops unsettled toggles and resets the store`() = runTest(dispatcher) {
        collectState()
        sources.emit(DEFAULTS.right())
        model.setIncluded(TRAVEL, true)

        model.resetToDefault()

        assertEquals(1, sources.resets)
        assertFalse(ready().choices.single { it.album == TRAVEL }.included)
    }

    @Test
    fun `a failed reset reports the failure`() = runTest(dispatcher) {
        collectState()
        sources.emit(DEFAULTS.right())
        val failures = mutableListOf<Unit>()
        backgroundScope.launch { model.writeFailed.collect { failures += it } }
        sources.resetResult = TimelineReaderFailure.DATABASE_IO.left()

        model.resetToDefault()

        assertEquals(1, sources.resets)
        assertEquals(listOf(Unit), failures)
    }

    @Test
    fun `volume labels come from the storage label source once per volume`() = runTest(dispatcher) {
        collectState()
        volumes.labels = mapOf("external_primary" to "Internal shared storage", "card-a" to "SD card")
        val cardCamera = CAMERA_CHOICE.copy(album = AlbumId("card-a", CAMERA.relativePath))
        sources.emit(listOf(CAMERA_CHOICE, cardCamera).right())

        val choices = ready().choices
        assertEquals(choices[0].album.relativePath, choices[1].album.relativePath)
        assertNotEquals(
            ready().volumeLabels.getValue(choices[0].album.volumeName),
            ready().volumeLabels.getValue(choices[1].album.volumeName),
        )
        assertEquals(listOf("external_primary", "card-a"), volumes.requests)

        sources.emit(listOf(CAMERA_CHOICE, cardCamera).right())
        assertEquals(2, volumes.requests.size)
    }

    @Test
    fun `transient failures wait and lasting ones keep shown albums`() = runTest(dispatcher) {
        collectState()
        sources.emit(TimelineReaderFailure.NOT_READY.left())
        assertEquals(MemorySourcesState.Loading, model.state.value)
        sources.emit(TimelineReaderFailure.DATABASE_IO.left())
        assertEquals(MemorySourcesState.Unavailable, model.state.value)

        sources.emit(DEFAULTS.right())
        sources.emit(TimelineReaderFailure.DATABASE_IO.left())
        assertEquals(MemorySourcesState.Ready(DEFAULTS), model.state.value)
    }

    private fun ready() = model.state.value as MemorySourcesState.Ready

    private fun TestScope.collectState() {
        backgroundScope.launch { model.state.collect {} }
    }

    private class FakeSources : MemorySources {
        private val choices = MutableSharedFlow<Either<TimelineReaderFailure, List<MemoryAlbumChoice>>>()
        val writes = mutableListOf<Pair<AlbumId, Boolean>>()
        var resets = 0
        var writeResult: Either<TimelineReaderFailure, Unit> = Unit.right()
        var resetResult: Either<TimelineReaderFailure, Unit> = Unit.right()
        var writeGate: CompletableDeferred<Either<TimelineReaderFailure, Unit>>? = null
        val subscribers get() = choices.subscriptionCount.value

        suspend fun emit(value: Either<TimelineReaderFailure, List<MemoryAlbumChoice>>) = choices.emit(value)

        override fun observeChoices(): Flow<Either<TimelineReaderFailure, List<MemoryAlbumChoice>>> = choices

        override suspend fun setIncluded(album: AlbumId, included: Boolean): Either<TimelineReaderFailure, Unit> {
            writes += album to included
            return writeGate?.await() ?: writeResult
        }

        override suspend fun resetToDefault(): Either<TimelineReaderFailure, Unit> {
            resets++
            return resetResult
        }
    }

    private class FakeVolumes : StorageVolumeLabels {
        var labels: Map<String, String?> = emptyMap()
        val requests = mutableListOf<String>()

        override suspend fun describe(volumeName: String): String? {
            requests += volumeName
            return labels[volumeName]
        }
    }

    private companion object {
        val CAMERA = AlbumId("external_primary", "DCIM/Camera/")
        val SCREENSHOTS = AlbumId("external_primary", "Pictures/Screenshots/")
        val TRAVEL = AlbumId("external_primary", "Pictures/Travel/")
        val CAMERA_CHOICE = MemoryAlbumChoice(CAMERA, 10, null, included = true, suggested = true)
        val SCREENSHOTS_CHOICE = MemoryAlbumChoice(SCREENSHOTS, 4, null, included = false, suggested = false)
        val TRAVEL_CHOICE = MemoryAlbumChoice(TRAVEL, 7, null, included = false, suggested = false)
        val DEFAULTS = listOf(CAMERA_CHOICE, SCREENSHOTS_CHOICE, TRAVEL_CHOICE)
    }
}
