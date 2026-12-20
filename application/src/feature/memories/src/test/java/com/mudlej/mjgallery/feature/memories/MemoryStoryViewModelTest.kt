package com.mudlej.mjgallery.feature.memories

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.memories.MemoryCohort
import com.mudlej.mjgallery.domain.memories.MemoryMilestone
import com.mudlej.mjgallery.domain.memories.MemoryMilestoneUnit
import com.mudlej.mjgallery.library.MemoryStoryMembers
import com.mudlej.mjgallery.library.TimelineReaderFailure
import com.mudlej.mjgallery.media.AnimatedMediaEngineFactory
import com.mudlej.mjgallery.media.VideoResumePolicy
import com.mudlej.mjgallery.media.VideoSessionEngineFactory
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
class MemoryStoryViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val scheduler get() = dispatcher.scheduler
    private val photos = (1L..3L).map { storyTile(it) }
    private val firstVideo = storyTile(10, MediaKind.VIDEO, "video/mp4", 6_000)
    private val secondVideo = storyTile(11, MediaKind.VIDEO, "video/mp4", 4_000)
    private val gif = storyTile(12, mime = "image/gif")
    private val reader = FakeStoryReader()
    private val store = FakeStoryStore(COHORT, TODAY)
    private val images = FakeStoryImages()
    private val video = FakeStoryVideo()
    private val animation = FakeStoryAnimation()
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
    fun `a story of stills advances every five displayed seconds then completes and holds on its end`() {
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
        assertFalse(model.state.value.closed)
        assertTrue(model.state.value.ended)
        assertFalse(model.state.value.advancing)
        assertEquals(photos[2], model.state.value.item)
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
    fun `completing after skipping items before they drew records them all as seen`() {
        val model = open(photos)
        model.next()
        model.next()
        assertEquals(listOf(photos[0].key), store.seen)
        model.next()
        scheduler.runCurrent()
        assertTrue(model.state.value.ended)
        assertEquals(photos.map { it.key }, store.seen)
        assertEquals(listOf("completed"), store.calls)
    }

    @Test
    fun `closing before the end still records only items that drew`() {
        val model = open(photos)
        model.next()
        model.next()
        model.close()
        scheduler.runCurrent()
        assertTrue(model.state.value.closed)
        assertEquals(listOf(photos[0].key), store.seen)
    }

    @Test
    fun `closing before the first frame discards the opening handoff`() {
        reader.failure.value = TimelineReaderFailure.DATABASE_UNAVAILABLE
        open(photos, mapOf(STORY_HANDOFF to "opening"))
        owner.clear()
        assertEquals(listOf<String?>("opening"), images.discarded)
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
        assertTrue(model.state.value.ended)
        assertFalse(model.state.value.closed)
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
    fun `the stored choices set the still time its progress and whether videos start with sound`() {
        val model = open(listOf(photos[0], firstVideo))
        model.settings(photoSeconds = 8, videosMuted = false)
        scheduler.advanceTimeBy(4_000)
        scheduler.runCurrent()
        assertEquals(0.5f, model.progress())
        scheduler.advanceTimeBy(3_999)
        scheduler.runCurrent()
        assertEquals(photos[0], model.state.value.item)
        scheduler.advanceTimeBy(1)
        show(model)
        assertEquals(firstVideo, model.state.value.item)
        assertFalse(video.state.value.muted)
        assertFalse(model.state.value.muted)
        model.toggleMute()
        assertTrue(video.state.value.muted)
        assertTrue(model.state.value.muted)
    }

    @Test
    fun `the story video engine does not store resume positions`() {
        val model = open(listOf(photos[0], firstVideo))
        model.next()
        show(model)
        assertEquals(listOf(VideoResumePolicy.DISABLED), video.policies)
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
    fun `rotating a video seeks back to the position it had when the surface detached`() {
        val model = open(listOf(firstVideo, secondVideo), resume(firstVideo, 1_200))
        assertEquals(listOf(1_200L), video.seeks)
        video.state.value = video.state.value.copy(positionMs = 2_500)
        model.hostStopped(changingConfigurations = true)
        model.videoSurface(firstVideo.key, false)
        scheduler.runCurrent()
        model.hostStarted(2400, 1080)
        model.videoSurface(firstVideo.key, true)
        scheduler.runCurrent()
        assertEquals(listOf(1_200L, 2_500L), video.seeks)
        assertTrue(model.state.value.advancing)
        assertTrue(video.state.value.playWhenReady)
        model.previous()
        scheduler.runCurrent()
        assertEquals(0L, video.seeks.last())
    }

    @Test
    fun `a rewritten video is selected again and displayed fires again`() {
        val model = open(listOf(firstVideo, photos[0]))
        assertTrue(model.state.value.advancing)
        val rewritten = firstVideo.copy(generationModified = 2, size = 9_000)
        assertTrue(StoryVideoIdentity(firstVideo) != StoryVideoIdentity(rewritten))
        assertTrue(StoryVideoIdentity(firstVideo) != StoryVideoIdentity(firstVideo.copy(size = 9_000)))
        reader.items.value = listOf(rewritten, photos[0])
        scheduler.runCurrent()
        assertEquals(rewritten, video.selected)
        assertEquals(rewritten, model.state.value.item)
        assertFalse(model.state.value.advancing)
        model.displayed(rewritten.key)
        scheduler.runCurrent()
        assertTrue(model.state.value.advancing)
        assertTrue(video.state.value.playWhenReady)
        val resized = rewritten.copy(size = 7_000)
        reader.items.value = listOf(resized, photos[0])
        scheduler.runCurrent()
        assertEquals(resized, video.selected)
        assertFalse(model.state.value.advancing)
        model.displayed(resized.key)
        scheduler.runCurrent()
        assertTrue(model.state.value.advancing)
    }

    @Test
    fun `an engine pause pauses the story so reconcile does not resume it`() {
        val model = open(listOf(firstVideo, photos[0]))
        assertTrue(model.state.value.advancing)
        assertTrue(video.state.value.playWhenReady)
        video.state.value = video.state.value.copy(playing = false, playWhenReady = false)
        scheduler.runCurrent()
        assertFalse(model.state.value.playing)
        assertFalse(model.state.value.advancing)
        model.settings(photoSeconds = 5, videosMuted = true)
        model.hostStarted(1080, 2400)
        scheduler.runCurrent()
        assertFalse(model.state.value.advancing)
        assertFalse(video.state.value.playWhenReady)
        model.togglePlay()
        scheduler.runCurrent()
        assertTrue(video.state.value.playWhenReady)
        assertTrue(model.state.value.advancing)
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
    fun `opening the menu pauses the story and closing it resumes`() {
        val model = open(photos)
        assertTrue(model.state.value.advancing)
        model.menuShown(true)
        assertTrue(model.state.value.playing)
        assertFalse(model.state.value.advancing)
        scheduler.advanceTimeBy(60_000)
        scheduler.runCurrent()
        assertEquals(photos[0], model.state.value.item)
        model.menuShown(false)
        assertTrue(model.state.value.advancing)
        scheduler.advanceTimeBy(5_000)
        show(model)
        assertEquals(photos[1], model.state.value.item)
    }

    @Test
    fun `closing the menu while an overlay is open keeps the story paused`() {
        val model = open(photos)
        model.menuShown(true)
        model.overlayShown(true)
        model.menuShown(false)
        assertTrue(model.state.value.playing)
        assertFalse(model.state.value.advancing)
        scheduler.advanceTimeBy(60_000)
        scheduler.runCurrent()
        assertEquals(photos[0], model.state.value.item)
        model.overlayShown(false)
        assertTrue(model.state.value.advancing)
        scheduler.advanceTimeBy(5_000)
        show(model)
        assertEquals(photos[1], model.state.value.item)
    }

    @Test
    fun `leaving the current item moves to the next and another key does nothing`() {
        val model = open(photos)
        model.leave(photos[1].key)
        assertEquals(photos[0], model.state.value.item)
        model.leave(photos[0].key)
        show(model)
        assertEquals(photos[1], model.state.value.item)
    }

    @Test
    fun `zoom pauses advancing and unzoom resumes it`() {
        val model = open(photos)
        assertTrue(model.state.value.advancing)
        model.zoomChanged(photos[0].key, true)
        assertFalse(model.state.value.advancing)
        scheduler.advanceTimeBy(60_000)
        scheduler.runCurrent()
        assertEquals(photos[0], model.state.value.item)
        assertEquals(0f, model.progress())
        model.zoomChanged(photos[0].key, false)
        assertTrue(model.state.value.advancing)
        scheduler.advanceTimeBy(5_000)
        show(model)
        assertEquals(photos[1], model.state.value.item)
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

    private companion object {
        val TODAY: LocalDate = LocalDate.of(2026, 11, 16)
        val COHORT = MemoryCohort(MemoryMilestone(MemoryMilestoneUnit.MONTHS, 3), TODAY.minusMonths(3).toEpochDay(), "UTC")
    }
}
