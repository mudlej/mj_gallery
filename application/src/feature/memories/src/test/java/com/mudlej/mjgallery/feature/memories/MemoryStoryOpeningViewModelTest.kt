package com.mudlej.mjgallery.feature.memories

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.memories.MemoryCohort
import com.mudlej.mjgallery.domain.memories.MemoryMilestone
import com.mudlej.mjgallery.domain.memories.MemoryMilestoneUnit
import com.mudlej.mjgallery.library.MemoryCard
import com.mudlej.mjgallery.media.PreviewLoader
import com.mudlej.mjgallery.media.ViewerFrame
import com.mudlej.mjgallery.media.ViewerMediaFailure
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MemoryStoryOpeningViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val scheduler get() = dispatcher.scheduler
    private val tile = storyTile(1)
    private val frame = FakeStoryFrame(tile, 100, 100)
    private val images = OpeningStoryImages()
    private val owners = mutableListOf<ViewModelStore>()

    @BeforeEach
    fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterEach
    fun tearDown() {
        owners.forEach { it.clear() }
        Dispatchers.resetMain()
    }

    @Test
    fun `a cached open offers a handoff and abandoning before launch discards it`() {
        images.cachedFrame = frame
        val model = model()
        assertTrue(model.open(card(), TODAY, 100, 100))
        assertFalse(model.open(card(), TODAY, 100, 100))
        val launch = model.launch.value
        assertEquals("handoff-1", launch?.handoffId)
        assertEquals("handoff-1", images.opening?.first)
        assertTrue(model.abandoned())
        assertNull(model.launch.value)
        assertNull(images.opening)
        assertEquals(listOf("handoff-1"), images.discarded)
        assertFalse(model.abandoned())
    }

    @Test
    fun `launching keeps the handoff and the story takes it`() {
        images.cachedFrame = frame
        val model = model()
        model.open(card(), TODAY, 100, 100)
        val id = model.launch.value?.handoffId
        model.launched()
        assertNull(model.launch.value)
        assertFalse(model.abandoned())
        assertEquals(frame, images.takeOpening(id, tile))
        assertNull(images.opening)
        model.finished()
        assertNull(images.opening)
    }

    @Test
    fun `finished releases a launched handoff the story never took`() {
        images.cachedFrame = frame
        val model = model()
        model.open(card(), TODAY, 100, 100)
        val id = model.launch.value?.handoffId
        model.launched()
        model.finished()
        assertNull(images.opening)
        assertEquals(listOf(id), images.discarded)
    }

    @Test
    fun `an uncached open publishes a prepared frame and times out without a handoff`() {
        images.prepareFrame = frame
        val model = model()
        assertTrue(model.open(card(), TODAY, 100, 100))
        scheduler.runCurrent()
        assertEquals("handoff-1", model.launch.value?.handoffId)
        model.finished()
        assertNull(images.opening)

        images.prepareDelay = 1_000
        val timedOut = model()
        timedOut.open(card(), TODAY, 100, 100)
        scheduler.advanceTimeBy(300)
        scheduler.runCurrent()
        assertNotNull(timedOut.launch.value)
        assertNull(timedOut.launch.value?.handoffId)
    }

    private fun card() = MemoryCard(COHORT, 1, tile, tile, seen = false, resume = null)

    private fun model(): MemoryStoryOpeningViewModel {
        val owner = ViewModelStore().also(owners::add)
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                MemoryStoryOpeningViewModel(images, NoFavoritesStory) as T
        }
        return ViewModelProvider(owner, factory)[MemoryStoryOpeningViewModel::class.java]
    }

    private class OpeningStoryImages : PreviewLoader {
        var cachedFrame: ViewerFrame? = null
        var prepareFrame: ViewerFrame? = null
        var prepareDelay = 0L
        var opening: Pair<String, ViewerFrame>? = null
        val discarded = mutableListOf<String?>()
        private var offers = 0

        override fun offerOpening(frame: ViewerFrame): String {
            offers++
            val id = "handoff-$offers"
            opening = id to frame
            return id
        }

        override fun takeOpening(id: String?, source: MediaTile): ViewerFrame? {
            val pending = opening?.takeIf { it.first == id } ?: return null
            opening = null
            return pending.second.takeIf { it.matches(source) }
        }

        override fun discardOpening(id: String?) {
            if (id == null) return
            discarded += id
            if (opening?.first == id) opening = null
        }

        override fun cached(source: MediaTile, width: Int, height: Int): ViewerFrame? =
            cachedFrame?.takeIf { it.matches(source) }

        override suspend fun prepare(source: MediaTile, width: Int, height: Int): Either<ViewerMediaFailure, ViewerFrame> {
            if (prepareDelay > 0) delay(prepareDelay)
            return prepareFrame?.takeIf { it.matches(source) }?.right() ?: ViewerMediaFailure.UNAVAILABLE.left()
        }

        @Composable override fun Fit(frame: ViewerFrame, modifier: Modifier) = Unit
    }

    private companion object {
        val TODAY: LocalDate = LocalDate.of(2026, 11, 16)
        val COHORT = MemoryCohort(MemoryMilestone(MemoryMilestoneUnit.MONTHS, 3), TODAY.minusMonths(3).toEpochDay(), "UTC")
    }
}
