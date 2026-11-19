package com.mudlej.mjgallery.feature.memories

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.memories.MemoryCohort
import com.mudlej.mjgallery.domain.memories.MemoryMilestone
import com.mudlej.mjgallery.domain.memories.MemoryMilestoneUnit
import com.mudlej.mjgallery.library.MemoriesReader
import com.mudlej.mjgallery.library.MemoryCard
import com.mudlej.mjgallery.library.MemoryProgressStore
import com.mudlej.mjgallery.library.MemoryStoryMembers
import com.mudlej.mjgallery.library.MemoryStoryWindow
import com.mudlej.mjgallery.library.TimelineReaderFailure
import com.mudlej.mjgallery.media.AnimatedMediaEngine
import com.mudlej.mjgallery.media.AnimatedMediaEngineFactory
import com.mudlej.mjgallery.media.PreviewLoader
import com.mudlej.mjgallery.media.VideoSessionEngine
import com.mudlej.mjgallery.media.VideoSessionEngineFactory
import com.mudlej.mjgallery.media.ViewerFrame
import com.mudlej.mjgallery.media.ViewerGifState
import com.mudlej.mjgallery.media.ViewerMediaFailure
import com.mudlej.mjgallery.media.ViewerVideoState
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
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
class MemoryStoryViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val scheduler get() = dispatcher.scheduler
    private val photos = (1L..3L).map { storyTile(it) }
    private val firstVideo = storyTile(10, MediaKind.VIDEO, "video/mp4", 6_000)
    private val secondVideo = storyTile(11, MediaKind.VIDEO, "video/mp4", 4_000)
    private val gif = storyTile(12, mime = "image/gif")
    private val reader = FakeReader()
    private val store = FakeStore()
    private val images = FakeImages()
    private val video = FakeVideo()
    private val animation = FakeAnimation()
    private var videoCreations = 0
    private var animationCreations = 0
    private val owner = ViewModelStore()

    @BeforeEach
    fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterEach
    fun tearDown() {
        owner.clear()
        Dispatchers.resetMain()
    }

    private fun open(items: List<MediaTile>, extras: Map<String, Any?> = emptyMap()): MemoryStoryViewModel {
        reader.items.value = items
        val saved = SavedStateHandle(
            mapOf(STORY_COHORT to COHORT.id, STORY_ZONE to COHORT.timeZoneId, STORY_TODAY to TODAY.toEpochDay()) + extras,
        )
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = MemoryStoryViewModel(
                saved, reader, store,
                VideoSessionEngineFactory { videoCreations++; video },
                AnimatedMediaEngineFactory { animationCreations++; animation },
                images,
            ) { scheduler.currentTime } as T
        }
        return ViewModelProvider(owner, factory)[MemoryStoryViewModel::class.java].also {
            it.hostStarted(1080, 2400)
            it.windowEntered()
            show(it)
        }
    }

    private fun show(model: MemoryStoryViewModel) {
        scheduler.runCurrent()
        val state = model.state.value
        if (state.kind == StoryMediaKind.VIDEO) state.item?.let { model.videoSurface(it.key, true) }
        if (state.frame != null) state.item?.let { model.displayed(it.key) }
        scheduler.runCurrent()
    }

    private fun resume(item: MediaTile, positionMillis: Long, prefix: String = "memories.story.resume") = mapOf(
        "$prefix.volume" to item.key.volumeName, "$prefix.kind" to item.key.kind.name, "$prefix.id" to item.key.mediaStoreId,
        "$prefix.instant" to item.timelineInstant, "$prefix.added" to item.dateAdded, "$prefix.position" to positionMillis,
    )

    @Test
    fun `a story of stills advances every five displayed seconds then completes and closes`() {
        val model = open(photos)
        assertEquals(photos[0], model.state.value.item)
        assertEquals(0 to 3, model.state.value.ordinal to model.state.value.count)
        assertTrue(model.state.value.advancing)
        assertEquals(listOf(photos[0].key, photos[1].key), images.prepared)
        scheduler.advanceTimeBy(4_999)
        scheduler.runCurrent()
        assertEquals(photos[0], model.state.value.item)
        assertEquals(0.9998f, model.progress(), 0.0001f)
        scheduler.advanceTimeBy(1)
        show(model)
        assertEquals(photos[1], model.state.value.item)
        assertEquals(0f, model.progress())
        scheduler.advanceTimeBy(5_000)
        show(model)
        assertEquals(photos[2], model.state.value.item)
        assertFalse(model.state.value.closed)
        scheduler.advanceTimeBy(5_000)
        scheduler.runCurrent()
        assertTrue(model.state.value.closed)
        assertEquals(listOf("completed"), store.calls)
        assertEquals(photos.map { it.key }, store.seen)
        assertEquals(0, videoCreations + animationCreations)
    }

    @Test
    fun `loading time does not count toward a still`() {
        images.delays[photos[0].key] = 700
        val model = open(photos)
        assertTrue(model.state.value.loading)
        assertFalse(model.state.value.advancing)
        scheduler.advanceTimeBy(700)
        show(model)
        assertFalse(model.state.value.loading)
        scheduler.advanceTimeBy(4_999)
        scheduler.runCurrent()
        assertEquals(photos[0], model.state.value.item)
        scheduler.advanceTimeBy(1)
        scheduler.runCurrent()
        assertEquals(photos[1], model.state.value.item)
    }

    @Test
    fun `leaving unfinished stores the item and exact position`() {
        val model = open(photos)
        scheduler.advanceTimeBy(5_000)
        show(model)
        scheduler.advanceTimeBy(1_250)
        model.close()
        scheduler.runCurrent()
        assertEquals(listOf("resume ${photos[1].key} 1250"), store.calls)
        assertTrue(model.state.value.closed)
        model.hostStopped(false)
        assertEquals(1, store.calls.size)
    }

    @Test
    fun `next on the last item completes and previous on the first restarts`() {
        val model = open(photos)
        scheduler.advanceTimeBy(2_000)
        model.previous()
        assertEquals(photos[0], model.state.value.item)
        assertEquals(0f, model.progress())
        model.next()
        show(model)
        model.next()
        show(model)
        assertEquals(photos[2], model.state.value.item)
        model.next()
        scheduler.runCurrent()
        assertEquals(listOf("completed"), store.calls)
        assertTrue(model.state.value.closed)
    }

    @Test
    fun `backgrounding stores progress and waits for play while a configuration change keeps playing`() {
        val model = open(photos)
        scheduler.advanceTimeBy(1_000)
        model.hostStopped(changingConfigurations = true)
        model.hostStarted(2400, 1080)
        show(model)
        assertTrue(model.state.value.advancing)
        assertTrue(store.calls.isEmpty())
        scheduler.advanceTimeBy(500)
        model.hostStopped(changingConfigurations = false)
        scheduler.runCurrent()
        assertEquals(listOf("resume ${photos[0].key} 1500"), store.calls)
        scheduler.advanceTimeBy(60_000)
        model.hostStarted(2400, 1080)
        scheduler.runCurrent()
        assertEquals(photos[0], model.state.value.item)
        assertFalse(model.state.value.playing)
        assertFalse(model.state.value.advancing)
        model.togglePlay()
        scheduler.advanceTimeBy(3_500)
        scheduler.runCurrent()
        assertEquals(photos[1], model.state.value.item)
    }

    @Test
    fun `share or the viewer pauses and stores progress`() {
        val model = open(photos)
        scheduler.advanceTimeBy(800)
        model.interrupted()
        model.hostStopped(false)
        model.hostStarted(1080, 2400)
        scheduler.advanceTimeBy(30_000)
        scheduler.runCurrent()
        assertEquals(listOf("resume ${photos[0].key} 800"), store.calls)
        assertEquals(photos[0], model.state.value.item)
        assertFalse(model.state.value.playing)
    }

    @Test
    fun `a video engine is created for the first video starts at zero muted and its end advances`() {
        val model = open(listOf(photos[0], firstVideo, secondVideo))
        assertEquals(0, videoCreations)
        video.remembered = 3_000
        model.next()
        show(model)
        assertEquals(1, videoCreations)
        assertEquals(firstVideo, video.selected)
        assertEquals(listOf(0L), video.seeks)
        assertTrue(video.state.value.muted)
        assertTrue(video.state.value.playWhenReady)
        model.toggleMute()
        assertFalse(video.state.value.muted)
        assertFalse(model.state.value.muted)
        video.state.value = video.state.value.copy(positionMs = 3_000, durationMs = 6_000)
        assertEquals(0.5f, model.progress())
        scheduler.advanceTimeBy(60_000)
        scheduler.runCurrent()
        assertEquals(firstVideo, model.state.value.item)
        video.state.value = video.state.value.copy(ended = true, playing = false, playWhenReady = false, positionMs = 6_000)
        show(model)
        assertEquals(secondVideo, model.state.value.item)
        assertEquals(secondVideo, video.selected)
        assertFalse(video.state.value.muted)
        assertEquals(listOf(0L, 0L), video.seeks)
        assertEquals(1, videoCreations)
        video.state.value = video.state.value.copy(positionMs = 1_700)
        scheduler.runCurrent()
        model.close()
        scheduler.runCurrent()
        assertEquals(listOf("resume ${secondVideo.key} 1700"), store.calls)
        assertNull(video.selected)
        owner.clear()
        assertEquals(1, video.closes)
        assertEquals(0, animation.closes)
    }

    @Test
    fun `hold pauses the video and release resumes it`() {
        val model = open(listOf(firstVideo, photos[0]))
        assertTrue(video.state.value.playWhenReady)
        model.holdStarted()
        assertFalse(video.state.value.playWhenReady)
        model.holdEnded()
        assertTrue(video.state.value.playWhenReady)
        model.togglePlay()
        model.holdStarted()
        model.holdEnded()
        assertFalse(video.state.value.playWhenReady)
    }

    @Test
    fun `a video that fails shows unavailable and pauses`() {
        val model = open(listOf(firstVideo, photos[0]))
        video.state.value = video.state.value.copy(failed = true, playing = false, playWhenReady = false)
        scheduler.runCurrent()
        assertTrue(model.state.value.unavailable)
        assertFalse(model.state.value.playing)
        scheduler.advanceTimeBy(60_000)
        scheduler.runCurrent()
        assertEquals(firstVideo, model.state.value.item)
        assertTrue(store.calls.isEmpty())
        model.next()
        show(model)
        assertEquals(photos[0], model.state.value.item)
        assertTrue(model.state.value.advancing)
    }

    @Test
    fun `an animation plays one loop and one that is not animated lasts five seconds`() {
        val still = storyTile(13, mime = "image/gif")
        val model = open(listOf(gif, still, photos[0]))
        assertEquals(1, animationCreations)
        assertEquals(gif, animation.selected)
        assertEquals(1080 to 2400, animation.viewport)
        assertTrue(animation.playIntent)
        animation.state.value = animation.state.value.copy(animated = true, playing = true, positionMs = 900, durationMs = 2_250)
        scheduler.advanceTimeBy(60_000)
        scheduler.runCurrent()
        assertEquals(gif, model.state.value.item)
        assertEquals(0.4f, model.progress())
        animation.state.value = animation.state.value.copy(completedLoops = 1, positionMs = 0)
        show(model)
        assertEquals(still, model.state.value.item)
        assertEquals(StoryMediaKind.GIF, model.state.value.kind)
        animation.state.value = animation.state.value.copy(animated = false)
        scheduler.runCurrent()
        assertEquals(StoryMediaKind.STILL, model.state.value.kind)
        assertNull(animation.selected)
        scheduler.advanceTimeBy(4_999)
        scheduler.runCurrent()
        assertEquals(still, model.state.value.item)
        scheduler.advanceTimeBy(1)
        scheduler.runCurrent()
        assertEquals(photos[0], model.state.value.item)
        owner.clear()
        assertEquals(1, animation.closes)
        assertEquals(0, videoCreations)
    }

    @Test
    fun `an item that cannot load is unavailable pauses and can be stepped past`() {
        images.failing += photos[1].key
        val model = open(photos)
        scheduler.advanceTimeBy(5_000)
        scheduler.runCurrent()
        assertEquals(photos[1], model.state.value.item)
        assertTrue(model.state.value.unavailable)
        assertNull(model.state.value.frame)
        assertEquals(0f, model.progress())
        assertFalse(model.state.value.removed)
        scheduler.advanceTimeBy(60_000)
        scheduler.runCurrent()
        assertEquals(photos[1], model.state.value.item)
        assertFalse(model.state.value.closed)
        model.next()
        show(model)
        assertEquals(photos[2], model.state.value.item)
        assertTrue(model.state.value.advancing)
    }

    @Test
    fun `the story keeps the members it opened with and the counter follows removals`() {
        val model = open(photos)
        scheduler.advanceTimeBy(5_000)
        show(model)
        scheduler.advanceTimeBy(1_000)
        reader.items.value = listOf(storyTile(0)) + photos
        scheduler.runCurrent()
        assertEquals(photos[1], model.state.value.item)
        assertEquals(1 to 3, model.state.value.ordinal to model.state.value.count)
        assertEquals(0.2f, model.progress(), 0.0001f)
        val opened = MemoryStoryMembers(photos.map { it.key })
        assertNull(reader.requested.first())
        assertEquals(listOf(opened), reader.requested.drop(1).distinct())
        reader.items.value = listOf(photos[0], photos[2])
        scheduler.runCurrent()
        assertEquals(photos[1], model.state.value.item)
        assertTrue(model.state.value.unavailable)
        assertTrue(model.state.value.removed)
        assertNull(model.state.value.frame)
        assertEquals(1 to 3, model.state.value.ordinal to model.state.value.count)
        reader.failure.value = TimelineReaderFailure.NOT_READY
        scheduler.runCurrent()
        assertEquals(photos[1], model.state.value.item)
        reader.failure.value = null
        reader.items.value = emptyList()
        scheduler.runCurrent()
        assertTrue(model.state.value.closed)
        assertTrue(store.calls.isEmpty())
    }

    @Test
    fun `a card resume starts at its item and position and plays`() {
        val model = open(photos, resume(photos[1], 3_000))
        assertEquals(photos[1], model.state.value.item)
        assertTrue(model.state.value.advancing)
        assertEquals(0.6f, model.progress(), 0.0001f)
        scheduler.advanceTimeBy(2_000)
        scheduler.runCurrent()
        assertEquals(photos[2], model.state.value.item)
    }

    @Test
    fun `a restored story shows its saved item and position paused`() {
        val model = open(
            listOf(photos[0], firstVideo),
            resume(photos[0], 100) + resume(firstVideo, 2_400, prefix = "memories.story.saved"),
        )
        assertEquals(firstVideo, model.state.value.item)
        assertFalse(model.state.value.playing)
        assertEquals(listOf(2_400L), video.seeks)
        assertFalse(video.state.value.playWhenReady)
        scheduler.advanceTimeBy(60_000)
        scheduler.runCurrent()
        assertEquals(firstVideo, model.state.value.item)
        model.togglePlay()
        assertTrue(video.state.value.playWhenReady)
    }

    @Test
    fun `touch exploration opens paused`() {
        reader.items.value = photos
        val saved = SavedStateHandle(mapOf(STORY_COHORT to COHORT.id, STORY_ZONE to COHORT.timeZoneId, STORY_TODAY to TODAY.toEpochDay()))
        val paused = MemoryStoryViewModel(saved, reader, store, { video }, { animation }, images) { scheduler.currentTime }
        paused.startPaused()
        paused.hostStarted(1080, 2400)
        paused.windowEntered()
        show(paused)
        assertEquals(photos[0], paused.state.value.item)
        assertFalse(paused.state.value.playing)
        scheduler.advanceTimeBy(60_000)
        scheduler.runCurrent()
        assertEquals(photos[0], paused.state.value.item)
    }

    private class FakeReader : MemoriesReader {
        val items = MutableStateFlow<List<MediaTile>>(emptyList())
        val failure = MutableStateFlow<TimelineReaderFailure?>(null)
        val requested = mutableListOf<MemoryStoryMembers?>()

        override fun observeCards(today: LocalDate, zone: ZoneId): Flow<Either<TimelineReaderFailure, List<MemoryCard>>> = emptyFlow()

        override fun observeStory(
            cohort: MemoryCohort,
            anchor: TimelinePosition?,
            members: MemoryStoryMembers?,
        ): Flow<Either<TimelineReaderFailure, MemoryStoryWindow>> {
            requested += members
            return kotlinx.coroutines.flow.combine(items, failure) { list, failed ->
                failed?.left() ?: window(list, anchor, members ?: MemoryStoryMembers(list.map { it.key })).right()
            }
        }

        private fun window(active: List<MediaTile>, anchor: TimelinePosition?, members: MemoryStoryMembers): MemoryStoryWindow {
            val tiles = active.associateBy { it.key }
            val list = members.keys.mapNotNull(tiles::get)
            val index = if (anchor == null) 0 else list.indexOfFirst { it.key == anchor.key }
            if (list.isEmpty()) return MemoryStoryWindow(emptyList(), null, emptyList(), 0, 0, 1, members)
            if (index >= 0) return storyWindow(list, index).copy(members = members)
            val before = list.filter { it.timelineInstant < anchor!!.timelineInstant }
            return MemoryStoryWindow(before, null, list - before.toSet(), before.size, list.size, 1, members)
        }
    }

    private class FakeStore : MemoryProgressStore {
        val calls = mutableListOf<String>()
        override suspend fun saveResume(cohort: MemoryCohort, today: LocalDate, key: MediaKey, positionMillis: Long): Either<TimelineReaderFailure, Unit> {
            check(cohort == COHORT && today == TODAY)
            calls += "resume $key $positionMillis"
            return Unit.right()
        }
        override suspend fun markCompleted(cohort: MemoryCohort, today: LocalDate): Either<TimelineReaderFailure, Unit> {
            check(cohort == COHORT && today == TODAY)
            calls += "completed"
            return Unit.right()
        }
        val seen = mutableListOf<MediaKey>()
        override suspend fun markSeen(cohort: MemoryCohort, today: LocalDate, keys: Collection<MediaKey>): Either<TimelineReaderFailure, Unit> {
            check(cohort == COHORT && today == TODAY)
            seen += keys
            return Unit.right()
        }
        override suspend fun clearResume(cohort: MemoryCohort) = Unit.right()
        override suspend fun purgeObsolete(today: LocalDate) = Unit.right()
    }

    private class FakeFrame(override val source: MediaTile, val width: Int, val height: Int) : ViewerFrame {
        override fun fits(width: Int, height: Int) = this.width == width && this.height == height
    }

    private class FakeImages : PreviewLoader {
        val prepared = mutableListOf<MediaKey>()
        val delays = mutableMapOf<MediaKey, Long>()
        val failing = mutableSetOf<MediaKey>()
        override fun offerOpening(frame: ViewerFrame): String = error("The story never offers")
        override fun takeOpening(id: String?, source: MediaTile): ViewerFrame? = null
        override fun discardOpening(id: String?) = Unit
        override fun cached(source: MediaTile, width: Int, height: Int): ViewerFrame? = null
        override suspend fun prepare(source: MediaTile, width: Int, height: Int): Either<ViewerMediaFailure, ViewerFrame> {
            prepared += source.key
            delays[source.key]?.let { delay(it) }
            return if (source.key in failing) ViewerMediaFailure.UNAVAILABLE.left() else FakeFrame(source, width, height).right()
        }
        @Composable override fun Fit(frame: ViewerFrame, modifier: Modifier) = Unit
    }

    private class FakeVideo : VideoSessionEngine {
        override val state = MutableStateFlow(ViewerVideoState())
        var selected: MediaTile? = null
        var remembered = 0L
        val seeks = mutableListOf<Long>()
        var closes = 0
        private var foreground = false
        override fun select(source: MediaTile?) {
            if (source == selected) return
            selected = source
            state.value = ViewerVideoState(key = source?.key, muted = state.value.muted, positionMs = if (source == null) 0 else remembered)
        }
        override fun setForeground(active: Boolean) {
            foreground = active
            if (!active) pause()
        }
        override fun togglePlayback() {
            if (!foreground || selected == null) return
            state.value = state.value.copy(playWhenReady = !state.value.playWhenReady, playing = !state.value.playWhenReady)
        }
        override fun toggleMute() { state.value = state.value.copy(muted = !state.value.muted) }
        override fun seek(position: Long) {
            seeks += position
            state.value = state.value.copy(positionMs = position)
        }
        override fun sample() = Unit
        override fun pause() { state.value = state.value.copy(playWhenReady = false, playing = false) }
        override fun close() { closes++ }
        override fun trimMemory() = Unit
        @Composable override fun Surface(modifier: Modifier, shutter: @Composable () -> Unit) = Unit
    }

    private class FakeAnimation : AnimatedMediaEngine {
        override val state = MutableStateFlow(ViewerGifState())
        var selected: MediaTile? = null
        var viewport: Pair<Int, Int>? = null
        var playIntent = false
        var closes = 0
        override fun select(source: MediaTile?) {
            if (source == selected) return
            selected = source
            playIntent = true
            state.value = ViewerGifState(key = source?.key)
        }
        override fun setViewport(width: Int, height: Int) { viewport = width to height }
        override fun setForeground(active: Boolean) = Unit
        override fun togglePlayback() { playIntent = !playIntent }
        override fun setPlaying(playing: Boolean) { playIntent = playing }
        override fun seek(positionMs: Long) { state.value = state.value.copy(positionMs = positionMs) }
        override fun pause() { playIntent = false }
        override fun close(): Job {
            closes++
            return Job().apply { complete() }
        }
        override fun trimMemory() = Unit
        @Composable override fun Frame(
            source: MediaTile, width: Int, height: Int, onClickLabel: String, description: String, modifier: Modifier, onClick: () -> Unit,
        ) = Unit
    }

    private companion object {
        val TODAY: LocalDate = LocalDate.of(2026, 11, 16)
        val COHORT = MemoryCohort(MemoryMilestone(MemoryMilestoneUnit.MONTHS, 3), TODAY.minusMonths(3).toEpochDay(), "UTC")
    }
}
