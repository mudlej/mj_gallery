package com.mudlej.mjgallery.media

import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import java.io.File
import java.nio.file.Path
import java.util.concurrent.Executor
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class VideoPositionsTest {
    @TempDir lateinit var directory: Path
    private val inline = Executor { it.run() }
    private val file get() = File(directory.toFile(), "positions")

    private fun key(id: Long) = MediaKey.create("external_primary", MediaKind.VIDEO, id).getOrNull()!!
    private fun durable(io: Executor = inline, limit: Int = 200) = DurableVideoPositions({ file }, io, limit)
    private fun positions(io: Executor = inline) = VideoPositions(durable(io))

    @Test fun `until exit remembers in the process only`() {
        val positions = positions()
        positions.choose(VideoResumePolicy.UNTIL_EXIT)
        assertEquals(0, positions.start(VideoResumePolicy.UNTIL_EXIT, key(1), 60_000))
        positions.record(VideoResumePolicy.UNTIL_EXIT, key(1), 12_000)
        assertEquals(12_000, positions.start(VideoResumePolicy.UNTIL_EXIT, key(1), 60_000))
        assertFalse(file.exists())
        assertEquals(0, positions().start(VideoResumePolicy.UNTIL_EXIT, key(1), 60_000))
    }

    @Test fun `restart always starts at zero and leaves nothing to resume later`() {
        val positions = positions()
        positions.record(VideoResumePolicy.UNTIL_EXIT, key(1), 12_000)
        assertEquals(0, positions.start(VideoResumePolicy.RESTART, key(1), 60_000))
        positions.record(VideoResumePolicy.RESTART, key(1), 30_000)
        assertEquals(0, positions.start(VideoResumePolicy.RESTART, key(1), 60_000))
        assertEquals(0, positions.start(VideoResumePolicy.UNTIL_EXIT, key(1), 60_000))
    }

    @Test fun `remember survives a new process`() {
        val first = positions()
        first.choose(VideoResumePolicy.REMEMBER)
        first.record(VideoResumePolicy.REMEMBER, key(1), 12_000)
        first.record(VideoResumePolicy.REMEMBER, key(2), 7_000)
        first.record(VideoResumePolicy.REMEMBER, key(1), 15_000)

        val second = positions()
        second.choose(VideoResumePolicy.REMEMBER)
        assertTrue(second.durableReady)
        assertEquals(15_000, second.start(VideoResumePolicy.REMEMBER, key(1), 60_000))
        assertEquals(7_000, second.start(VideoResumePolicy.REMEMBER, key(2), 60_000))
        assertEquals(0, second.start(VideoResumePolicy.REMEMBER, key(3), 60_000))
    }

    @Test fun `a finished video restarts at zero in every mode`() {
        val positions = positions()
        positions.choose(VideoResumePolicy.REMEMBER)
        positions.record(VideoResumePolicy.REMEMBER, key(1), 12_000)
        positions.record(VideoResumePolicy.REMEMBER, key(1), 0)
        assertEquals(0, positions.start(VideoResumePolicy.REMEMBER, key(1), 60_000))
        assertFalse(file.exists())
        val later = positions()
        later.choose(VideoResumePolicy.REMEMBER)
        assertEquals(0, later.start(VideoResumePolicy.REMEMBER, key(1), 60_000))

        positions.record(VideoResumePolicy.UNTIL_EXIT, key(2), 9_000)
        positions.record(VideoResumePolicy.UNTIL_EXIT, key(2), 0)
        assertEquals(0, positions.start(VideoResumePolicy.UNTIL_EXIT, key(2), 60_000))
    }

    @Test fun `a stored position at or past the end of the video is not used`() {
        val positions = positions()
        positions.choose(VideoResumePolicy.REMEMBER)
        positions.record(VideoResumePolicy.REMEMBER, key(1), 50_000)
        assertEquals(0, positions.start(VideoResumePolicy.REMEMBER, key(1), 40_000))
        assertEquals(50_000, positions.start(VideoResumePolicy.REMEMBER, key(1), 0))
    }

    @Test fun `the store keeps the newest entries and drops the oldest`() {
        val store = durable(limit = 3)
        store.load()
        for (id in 1L..3L) store.put(key(id), id * 1_000)
        store.put(key(1), 9_000)
        store.put(key(4), 4_000)
        assertNull(store[key(2)])
        assertEquals(9_000L, store[key(1)])
        assertEquals(3, file.readLines().size)

        val reloaded = durable(limit = 3)
        reloaded.load()
        assertNull(reloaded[key(2)])
        assertEquals(listOf(3_000L, 9_000L, 4_000L), listOf(key(3), key(1), key(4)).map { reloaded[it] })
        reloaded.put(key(5), 5_000)
        assertNull(reloaded[key(3)])
        assertEquals(9_000L, reloaded[key(1)])
    }

    @Test fun `the default limit is two hundred videos`() {
        val store = durable()
        store.load()
        for (id in 1L..205L) store.put(key(id), id)
        assertEquals(200, file.readLines().size)
        assertNull(store[key(5)])
        assertEquals(6L, store[key(6)])
    }

    @Test fun `nothing is read or written on the calling thread`() {
        val queued = ArrayList<Runnable>()
        durable().apply { load(); put(key(1), 12_000) }
        val store = durable(io = { queued += it })
        store.load()
        assertFalse(store.ready)
        assertNull(store[key(1)])
        var told = 0
        store.whenReady(inline) { told++ }
        store.put(key(2), 5_000)
        store.put(key(1), 0)
        assertEquals(0, told)
        queued.removeAt(0).run()
        assertTrue(store.ready)
        assertEquals(1, told)
        assertEquals(12_000L, store[key(1)])
        assertEquals(5_000L, store[key(2)])
        assertEquals(2, file.readLines().size)

        store.put(key(3), 3_000)
        store.put(key(4), 4_000)
        assertEquals(2, file.readLines().size)
        assertEquals(1, queued.size)
        queued.removeAt(0).run()
        assertEquals(4, file.readLines().size)
    }

    @Test fun `unreadable lines are skipped and a missing file is empty`() {
        val empty = durable()
        empty.load()
        assertTrue(empty.ready)
        durable().apply { load(); put(key(1), 12_000) }
        file.appendText("not-a-key 5\n\nAAAA\n${file.readLines().first().substringBefore(' ')} -4\n")
        val store = durable()
        store.load()
        assertEquals(12_000L, store[key(1)])
    }

    @Test fun `choosing another policy forgets what remember stored`() {
        val remembered = positions()
        remembered.choose(VideoResumePolicy.REMEMBER)
        remembered.record(VideoResumePolicy.REMEMBER, key(1), 12_000)
        assertTrue(file.exists())
        val next = positions()
        next.choose(VideoResumePolicy.UNTIL_EXIT)
        assertFalse(file.exists())
        next.choose(VideoResumePolicy.REMEMBER)
        assertEquals(0, next.start(VideoResumePolicy.REMEMBER, key(1), 60_000))
    }

    @Test fun `a story playback does not change what the viewer resumes`() {
        val shared = positions()
        shared.choose(VideoResumePolicy.UNTIL_EXIT)
        shared.record(VideoResumePolicy.UNTIL_EXIT, key(1), 12_000)
        shared.choose(VideoResumePolicy.DISABLED)
        assertEquals(0, shared.start(VideoResumePolicy.DISABLED, key(1), 60_000))
        shared.record(VideoResumePolicy.DISABLED, key(1), 30_000)
        assertEquals(12_000, shared.start(VideoResumePolicy.UNTIL_EXIT, key(1), 60_000))

        val remembered = positions()
        remembered.choose(VideoResumePolicy.REMEMBER)
        remembered.record(VideoResumePolicy.REMEMBER, key(2), 15_000)
        val story = positions()
        story.choose(VideoResumePolicy.DISABLED)
        story.record(VideoResumePolicy.DISABLED, key(2), 30_000)
        val viewer = positions()
        viewer.choose(VideoResumePolicy.REMEMBER)
        assertEquals(15_000, viewer.start(VideoResumePolicy.REMEMBER, key(2), 60_000))
    }
}
