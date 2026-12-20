package com.mudlej.mjgallery.feature.memories

import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.MemoryStoryWindow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal fun storyTile(id: Long, kind: MediaKind = MediaKind.IMAGE, mime: String = "image/jpeg", duration: Long = 0) = MediaTile(
    requireNotNull(MediaKey.create("external_primary", kind, id).getOrNull()),
    "$id", mime, 4000, 3000, duration, 1_000 + id, 2_000 + id, 1, 1,
)

internal fun storyWindow(items: List<MediaTile>, index: Int, revision: Long = 1) =
    MemoryStoryWindow(items.take(index), items[index], items.drop(index + 1), index, items.size, revision)

class MemoryStoryMachineTest {
    private var now = 0L
    private val photos = (1L..4L).map { storyTile(it) }
    private val video = storyTile(10, MediaKind.VIDEO, "video/mp4", 6_000)
    private val gif = storyTile(11, mime = "image/gif")

    private fun machine(start: StoryStart? = null, paused: Boolean = false) =
        MemoryStoryMachine({ now }, start, paused).also { it.hostStarted() }

    private fun MemoryStoryMachine.show(items: List<MediaTile>, index: Int = 0): List<StoryEffect> {
        val effects = window(anchor?.key, storyWindow(items, index))
        state.item?.let { displayed(it.key) }
        return effects
    }

    private fun MemoryStoryMachine.follow(items: List<MediaTile>) {
        val index = items.indexOfFirst { it.key == state.item?.key }
        window(anchor?.key, storyWindow(items, index))
        displayed(items[index].key)
    }

    @Test
    fun `opening starts the oldest item playing and muted`() {
        val story = machine()
        assertNull(story.anchor)
        story.window(null, storyWindow(photos, 0))
        assertEquals(photos[0], story.state.item)
        assertTrue(story.state.playing)
        assertTrue(story.state.muted)
        assertFalse(story.state.advancing)
        assertEquals(photos[0].key, story.anchor?.key)
    }

    @Test
    fun `a still lasts exactly five seconds of displayed playing time`() {
        val story = machine()
        story.window(null, storyWindow(photos, 0))
        now = 700
        assertEquals(0, story.positionMillis())
        assertNull(story.stillRemainingMillis())
        story.displayed(photos[0].key)
        assertEquals(5_000L, story.stillRemainingMillis())
        now = 5_699
        assertEquals(4_999, story.positionMillis())
        assertEquals(emptyList<StoryEffect>(), story.tick())
        now = 5_700
        assertEquals(emptyList<StoryEffect>(), story.tick())
        assertEquals(photos[1], story.state.item)
        assertEquals(1, story.state.ordinal)
        assertEquals(0, story.positionMillis())
    }

    @Test
    fun `pause and hold stop the timer to the millisecond and hold resumes only what was playing`() {
        val story = machine()
        story.show(photos)
        now = 1_234
        story.togglePlay()
        now = 9_000
        assertEquals(1_234, story.positionMillis())
        story.holdStarted()
        story.holdEnded()
        assertFalse(story.state.advancing)
        story.togglePlay()
        now = 9_500
        story.holdStarted()
        assertTrue(story.state.playing)
        assertFalse(story.state.advancing)
        now = 20_000
        assertEquals(1_734, story.positionMillis())
        story.holdEnded()
        assertTrue(story.state.advancing)
        assertEquals(3_266L, story.stillRemainingMillis())
        now = 23_265
        assertEquals(emptyList<StoryEffect>(), story.tick())
        assertEquals(photos[0], story.state.item)
        now = 23_266
        story.tick()
        assertEquals(photos[1], story.state.item)
    }

    @Test
    fun `dragging pauses and a cancelled drag resumes`() {
        val story = machine()
        story.show(photos)
        now = 100
        story.dragStarted()
        now = 5_000
        assertEquals(100, story.positionMillis())
        story.dragEnded()
        assertTrue(story.state.advancing)
    }

    @Test
    fun `zoom stops the still timer to the millisecond and unzoom resumes with the time left`() {
        val story = machine()
        story.show(photos)
        now = 1_234
        story.zoomChanged(photos[0].key, true)
        assertFalse(story.state.advancing)
        now = 9_000
        assertEquals(1_234, story.positionMillis())
        assertNull(story.stillRemainingMillis())
        story.zoomChanged(photos[0].key, false)
        assertTrue(story.state.advancing)
        assertEquals(3_766L, story.stillRemainingMillis())
        now = 12_765
        assertEquals(emptyList<StoryEffect>(), story.tick())
        assertEquals(photos[0], story.state.item)
        now = 12_766
        story.tick()
        assertEquals(photos[1], story.state.item)
    }

    @Test
    fun `zoomChanged for another key does nothing`() {
        val story = machine()
        story.show(photos)
        now = 1_000
        story.zoomChanged(photos[1].key, true)
        assertTrue(story.state.advancing)
        assertEquals(4_000L, story.stillRemainingMillis())
        story.zoomChanged(photos[0].key, true)
        assertFalse(story.state.advancing)
        now = 2_000
        story.zoomChanged(photos[1].key, false)
        assertFalse(story.state.advancing)
        assertEquals(1_000, story.positionMillis())
    }

    @Test
    fun `zoom on a video or GIF is ignored while it plays`() {
        val videoStory = machine()
        videoStory.show(listOf(video, photos[0]))
        assertTrue(videoStory.state.advancing)
        videoStory.zoomChanged(video.key, true)
        assertTrue(videoStory.state.advancing)
        val gifStory = machine()
        gifStory.show(listOf(gif, photos[0]))
        assertEquals(StoryMediaKind.GIF, gifStory.state.kind)
        assertTrue(gifStory.state.advancing)
        gifStory.zoomChanged(gif.key, true)
        assertTrue(gifStory.state.advancing)
    }

    @Test
    fun `moving to the next item clears zoom`() {
        val story = machine()
        story.show(photos)
        story.zoomChanged(photos[0].key, true)
        assertFalse(story.state.advancing)
        story.next()
        story.follow(photos)
        assertEquals(photos[1], story.state.item)
        assertTrue(story.state.advancing)
        assertEquals(5_000L, story.stillRemainingMillis())
    }

    @Test
    fun `releasing hold while zoomed stays paused until unzoomed`() {
        val story = machine()
        story.show(photos)
        story.holdStarted()
        story.zoomChanged(photos[0].key, true)
        now = 3_000
        story.holdEnded()
        assertFalse(story.state.advancing)
        assertNull(story.stillRemainingMillis())
        now = 6_000
        assertEquals(0, story.positionMillis())
        story.zoomChanged(photos[0].key, false)
        assertTrue(story.state.advancing)
        assertEquals(5_000L, story.stillRemainingMillis())
    }

    @Test
    fun `previous on the first item restarts it and otherwise steps back to the start`() {
        val story = machine()
        story.show(photos)
        now = 3_000
        val visit = story.state.visit
        story.previous()
        assertEquals(photos[0], story.state.item)
        assertEquals(0, story.positionMillis())
        assertEquals(visit + 1, story.state.visit)
        assertTrue(story.state.advancing)
        story.next()
        story.follow(photos)
        now = 4_000
        story.next()
        story.follow(photos)
        story.previous()
        assertEquals(photos[1], story.state.item)
        assertEquals(1, story.state.ordinal)
        assertEquals(0, story.positionMillis())
    }

    @Test
    fun `the last item completing or next on it completes the story and holds on its end`() {
        val natural = machine()
        natural.show(photos, 3)
        now = 5_000
        assertEquals(listOf(StoryEffect.MarkCompleted, StoryEffect.Ended(photos[3])), natural.tick())
        assertTrue(natural.state.ended)
        assertFalse(natural.state.closing)
        assertFalse(natural.state.advancing)
        assertNull(natural.stillRemainingMillis())
        now = 60_000
        assertEquals(emptyList<StoryEffect>(), natural.tick())
        assertEquals(emptyList<StoryEffect>(), natural.hostStopped(false))
        natural.hostStarted()
        assertEquals(emptyList<StoryEffect>(), natural.interrupted())
        assertEquals(listOf(StoryEffect.Close), natural.close())
        assertTrue(natural.state.closing)
        assertEquals(emptyList<StoryEffect>(), natural.close())

        val manual = machine()
        manual.show(photos, 3)
        assertEquals(listOf(StoryEffect.MarkCompleted, StoryEffect.Ended(photos[3])), manual.next())
        assertEquals(emptyList<StoryEffect>(), manual.next())
        manual.previous()
        manual.togglePlay()
        assertEquals(photos[3], manual.state.item)
        assertTrue(manual.state.ended)
        assertFalse(manual.state.advancing)
    }

    @Test
    fun `a video or animation ending last holds on the end and a restored end stays there`() {
        val story = machine()
        story.show(listOf(photos[0], video), 1)
        story.mediaPosition(video.key, 6_000)
        assertEquals(listOf(StoryEffect.MarkCompleted, StoryEffect.Ended(video)), story.mediaEnded(video.key))
        assertEquals(emptyList<StoryEffect>(), story.mediaEnded(video.key))

        val restored = MemoryStoryMachine({ now }, StoryStart(gif.storyPosition(), 0), startPaused = true, ended = true)
        restored.hostStarted()
        restored.show(listOf(photos[0], gif), 1)
        assertEquals(gif, restored.state.item)
        assertTrue(restored.state.ended)
        assertEquals(emptyList<StoryEffect>(), restored.mediaEnded(gif.key))
        assertEquals(emptyList<StoryEffect>(), restored.next())
        assertEquals(listOf(StoryEffect.Close), restored.close())
    }

    @Test
    fun `previous on the first item still restarts it`() {
        val story = machine()
        story.show(photos, 0)
        now = 3_000
        assertEquals(3_000, story.positionMillis())
        val visit = story.state.visit
        story.previous()
        assertEquals(photos[0], story.state.item)
        assertEquals(visit + 1, story.state.visit)
        assertEquals(0, story.positionMillis())
        assertFalse(story.state.ended)
    }

    @Test
    fun `next before the window catches up neither skips nor completes`() {
        val story = machine()
        story.window(null, MemoryStoryWindow(emptyList(), photos[0], listOf(photos[1]), 0, 4, 1))
        story.next()
        assertEquals(photos[1], story.state.item)
        assertEquals(emptyList<StoryEffect>(), story.next())
        assertEquals(photos[1], story.state.item)
        story.follow(photos)
        story.next()
        assertEquals(photos[2], story.state.item)
    }

    @Test
    fun `closing unfinished stores the exact position once`() {
        val story = machine()
        story.show(photos, 1)
        now = 2_345
        assertEquals(listOf(StoryEffect.SaveResume(photos[1], 2_345), StoryEffect.Close), story.close())
        assertEquals(emptyList<StoryEffect>(), story.close())
    }

    @Test
    fun `backgrounding stores progress and needs an explicit play`() {
        val story = machine()
        story.show(photos)
        now = 1_500
        assertEquals(listOf(StoryEffect.SaveResume(photos[0], 1_500)), story.hostStopped(false))
        now = 60_000
        story.hostStarted()
        assertFalse(story.state.playing)
        assertFalse(story.state.advancing)
        assertEquals(1_500, story.positionMillis())
        story.togglePlay()
        assertTrue(story.state.advancing)
        assertEquals(3_500L, story.stillRemainingMillis())
    }

    @Test
    fun `share or the viewer pauses and stores once`() {
        val story = machine()
        story.show(photos)
        now = 900
        assertEquals(listOf(StoryEffect.SaveResume(photos[0], 900)), story.interrupted())
        assertFalse(story.state.playing)
        now = 5_000
        assertEquals(emptyList<StoryEffect>(), story.hostStopped(false))
        story.hostStarted()
        assertFalse(story.state.advancing)
        assertEquals(listOf(StoryEffect.Close), story.close())
    }

    @Test
    fun `a configuration change keeps playing`() {
        val story = machine()
        story.show(photos)
        now = 1_000
        assertEquals(emptyList<StoryEffect>(), story.hostStopped(true))
        now = 1_400
        story.hostStarted()
        assertTrue(story.state.advancing)
        assertEquals(1_400, story.positionMillis())
    }

    @Test
    fun `unmuting lasts for later videos of this visit and a new visit is muted`() {
        val items = listOf(video, photos[0], storyTile(12, MediaKind.VIDEO, "video/mp4", 4_000))
        val story = machine()
        story.show(items)
        assertEquals(StoryMediaKind.VIDEO, story.state.kind)
        story.toggleMute()
        story.mediaEnded(video.key)
        story.follow(items)
        story.next()
        story.follow(items)
        assertEquals(items[2], story.state.item)
        assertFalse(story.state.muted)
        assertTrue(machine().state.muted)
    }

    @Test
    fun `the chosen time per photo sets how long a still lasts`() {
        listOf(3_000L, 5_000L, 8_000L).forEach { millis ->
            now = 0
            val story = machine()
            story.configure(millis, videosMuted = true)
            story.show(photos)
            assertEquals(millis, story.stillRemainingMillis())
            now = millis / 2
            assertEquals(0.5f, story.stillFraction())
            now = millis - 1
            assertEquals(emptyList<StoryEffect>(), story.tick())
            assertEquals(photos[0], story.state.item)
            now = millis
            story.tick()
            assertEquals(photos[1], story.state.item)
            story.follow(photos)
            assertEquals(millis, story.stillRemainingMillis())
        }
    }

    @Test
    fun `an untouched story keeps five seconds and a second choice is ignored`() {
        val story = machine()
        story.show(photos)
        assertEquals(5_000L, story.stillRemainingMillis())
        story.configure(0, videosMuted = false)
        assertEquals(5_000L, story.stillRemainingMillis())
        assertTrue(story.state.muted)
        story.configure(8_000, videosMuted = false)
        story.configure(3_000, videosMuted = true)
        assertEquals(8_000L, story.stillRemainingMillis())
        assertFalse(story.state.muted)
    }

    @Test
    fun `a choice arriving after the story began keeps the elapsed and resumed time`() {
        val story = machine()
        story.show(photos)
        now = 2_000
        story.configure(8_000, videosMuted = true)
        assertEquals(2_000, story.positionMillis())
        assertEquals(6_000L, story.stillRemainingMillis())
        now = 0
        val shorter = machine()
        shorter.show(photos)
        now = 4_000
        shorter.configure(3_000, videosMuted = true)
        shorter.tick()
        assertEquals(photos[1], shorter.state.item)
        now = 0
        val resumed = machine(StoryStart(photos[1].storyPosition(), 7_000))
        resumed.window(photos[1].key, storyWindow(photos, 1))
        resumed.configure(8_000, videosMuted = true)
        resumed.displayed(photos[1].key)
        assertEquals(7_000, resumed.positionMillis())
        assertEquals(1_000L, resumed.stillRemainingMillis())
    }

    @Test
    fun `videos start with sound when chosen and a manual mute still wins`() {
        val items = listOf(video, storyTile(12, MediaKind.VIDEO, "video/mp4", 4_000))
        val loud = machine()
        loud.configure(5_000, videosMuted = false)
        loud.show(items)
        assertFalse(loud.state.muted)
        loud.toggleMute()
        assertTrue(loud.state.muted)
        loud.mediaEnded(video.key)
        loud.follow(items)
        assertEquals(items[1], loud.state.item)
        assertTrue(loud.state.muted)
        val quiet = machine()
        quiet.configure(5_000, videosMuted = true)
        quiet.show(items)
        assertTrue(quiet.state.muted)
        val chosen = machine()
        chosen.show(items)
        chosen.toggleMute()
        chosen.toggleMute()
        chosen.configure(5_000, videosMuted = false)
        assertTrue(chosen.state.muted)
    }

    @Test
    fun `a video or animation ends only by its own report and reports its position`() {
        val items = listOf(video, gif, photos[0])
        val story = machine()
        story.show(items)
        now = 60_000
        assertEquals(emptyList<StoryEffect>(), story.tick())
        assertNull(story.stillRemainingMillis())
        story.mediaPosition(video.key, 3_210)
        assertEquals(3_210, story.positionMillis())
        assertEquals(emptyList<StoryEffect>(), story.mediaEnded(photos[0].key))
        assertEquals(video, story.state.item)
        story.mediaEnded(video.key)
        assertEquals(gif, story.state.item)
        assertEquals(StoryMediaKind.GIF, story.state.kind)
        assertEquals(0, story.positionMillis())
        story.follow(items)
        story.mediaPosition(gif.key, 450)
        assertEquals(listOf(StoryEffect.SaveResume(gif, 450)), story.interrupted())
    }

    @Test
    fun `an animation that is not animated counts as a still`() {
        val story = machine()
        story.show(listOf(gif, photos[0]))
        now = 2_000
        story.staticAnimation(gif.key)
        assertEquals(StoryMediaKind.STILL, story.state.kind)
        assertEquals(5_000L, story.stillRemainingMillis())
        now = 7_000
        story.tick()
        assertEquals(photos[0], story.state.item)
    }

    @Test
    fun `an unavailable item pauses never completes and stepping resumes`() {
        val story = machine()
        story.show(photos, 3)
        now = 1_000
        story.failed(photos[3].key)
        assertFalse(story.state.available)
        assertFalse(story.state.playing)
        now = 60_000
        assertEquals(emptyList<StoryEffect>(), story.tick())
        assertEquals(emptyList<StoryEffect>(), story.mediaEnded(photos[3].key))
        story.togglePlay()
        assertFalse(story.state.playing)
        story.previous()
        assertEquals(photos[2], story.state.item)
        assertTrue(story.state.playing)
        assertTrue(story.state.available)
    }

    @Test
    fun `a removed current item keeps its place as unavailable`() {
        val story = machine()
        story.show(photos, 1)
        now = 800
        story.window(photos[1].key, MemoryStoryWindow(listOf(photos[0]), null, listOf(photos[2], photos[3]), 1, 3, 2))
        assertEquals(photos[1], story.state.item)
        assertFalse(story.state.available)
        assertFalse(story.state.advancing)
        assertEquals(1, story.state.ordinal)
        assertEquals(4, story.state.count)
        assertEquals(emptyList<StoryEffect>(), story.next())
        assertEquals(photos[2], story.state.item)
        assertEquals(1, story.state.ordinal)
        assertTrue(story.state.playing)
    }

    @Test
    fun `changes elsewhere move the counter but never the item or its position`() {
        val story = machine()
        story.show(photos, 1)
        now = 2_000
        val added = storyTile(20)
        story.window(photos[1].key, storyWindow(listOf(added) + photos, 2, revision = 2))
        assertEquals(photos[1], story.state.item)
        assertEquals(2, story.state.ordinal)
        assertEquals(5, story.state.count)
        assertEquals(2_000, story.positionMillis())
        assertTrue(story.state.advancing)
        story.window(photos[1].key, storyWindow(listOf(added, photos[0], photos[1], photos[2]), 2, revision = 3))
        assertEquals(4, story.state.count)
        assertEquals(2_000, story.positionMillis())
        story.window(photos[0].key, storyWindow(photos, 0, revision = 4))
        assertEquals(photos[1], story.state.item)
        assertEquals(4, story.state.count)
    }

    @Test
    fun `an empty cohort closes without storing`() {
        val story = machine()
        story.show(photos)
        assertEquals(
            listOf(StoryEffect.Close),
            story.window(photos[0].key, MemoryStoryWindow(emptyList(), null, emptyList(), 0, 0, 2)),
        )
    }

    @Test
    fun `a stored position resumes that item there and plays`() {
        val story = machine(StoryStart(photos[2].storyPosition(), 3_200))
        assertEquals(photos[2].key, story.anchor?.key)
        story.window(photos[2].key, storyWindow(photos, 2))
        story.displayed(photos[2].key)
        assertEquals(photos[2], story.state.item)
        assertEquals(3_200, story.state.startMillis)
        assertEquals(1_800L, story.stillRemainingMillis())
        now = 1_800
        story.tick()
        assertEquals(photos[3], story.state.item)
        assertEquals(0, story.state.startMillis)
    }

    @Test
    fun `a restored story shows its item paused`() {
        val story = machine(StoryStart(video.storyPosition(), 2_500), paused = true)
        story.window(video.key, storyWindow(listOf(photos[0], video), 1))
        story.displayed(video.key)
        assertEquals(2_500, story.state.startMillis)
        assertEquals(2_500, story.positionMillis())
        assertFalse(story.state.playing)
        assertFalse(story.state.advancing)
    }

    @Test
    fun `a still ending before the next window arrives waits without a timer`() {
        val story = machine()
        story.window(null, MemoryStoryWindow(emptyList(), photos[0], emptyList(), 0, 4, 1))
        story.displayed(photos[0].key)
        now = 5_000
        assertEquals(emptyList<StoryEffect>(), story.tick())
        assertTrue(story.state.advancing)
        assertNull(story.stillRemainingMillis())
        story.window(photos[0].key, MemoryStoryWindow(emptyList(), photos[0], listOf(photos[1]), 0, 4, 2))
        assertEquals(photos[1], story.state.item)
        assertEquals(1, story.state.ordinal)
        assertEquals(0, story.positionMillis())
    }

    @Test
    fun `a stored item that is gone starts from the oldest`() {
        val story = machine(StoryStart(storyTile(99).storyPosition(), 3_000))
        story.window(storyTile(99).key, MemoryStoryWindow(photos, null, emptyList(), 4, 4, 1))
        assertNull(story.state.item)
        assertNull(story.anchor)
        story.window(null, storyWindow(photos, 0))
        assertEquals(photos[0], story.state.item)
        assertEquals(0, story.state.startMillis)
    }
}
