package com.mudlej.mjgallery.media.edit

import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.media.edit.gif.GifFixture
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class InboxCopyTest {
    @TempDir lateinit var root: File
    private var name = "part"
    private val target get() = File(root, name)
    private val limits = InboxLimits(photoBytes = 1_000, videoBytes = 20L shl 20, reserveBytes = 0, headBytes = 16,
        openMillis = 600, stallMillis = 400)

    private fun sniff(file: File): MediaKind? = when (String(file.readBytes().copyOf(3), Charsets.US_ASCII)) {
        "IMG" -> MediaKind.IMAGE
        "VID" -> MediaKind.VIDEO
        "GIF" -> MediaKind.IMAGE
        else -> null
    }

    private class Source(private val stream: () -> InputStream) : ImportSource {
        val aborted = AtomicInteger()
        val opened = AtomicInteger()
        override fun open(): InputStream = stream().also { opened.incrementAndGet() }
        override fun abort() { aborted.incrementAndGet() }
    }

    private class Endless(head: String) : InputStream() {
        private val start = head.toByteArray()
        private var at = 0
        override fun read(): Int = if (at < start.size) start[at++].toInt() else 0.also { at++ }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            for (i in 0 until len) b[off + i] = read().toByte()
            return len
        }
        override fun available() = 10
    }

    private class Fixed(head: String, private val size: Int) : InputStream() {
        private val start = head.toByteArray()
        private var at = 0
        override fun read(): Int {
            if (at >= size) return -1
            val value = if (at < start.size) start[at].toInt() else 0
            at++
            return value
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (at >= size) return -1
            val count = minOf(len, size - at)
            for (index in 0 until count) b[off + index] = if (at + index < start.size) start[at + index] else 0
            at += count
            return count
        }
    }

    private class Stalling(head: String, private val wakes: Boolean) : InputStream() {
        private val start = ByteArrayInputStream(head.toByteArray())
        val released = CountDownLatch(1)
        override fun read(): Int = throw UnsupportedOperationException()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val read = start.read(b, off, len)
            if (read > 0) return read
            released.await(30, TimeUnit.SECONDS)
            throw IOException("closed")
        }
        override fun close() { if (wakes) released.countDown() }
    }

    private fun copy(source: ImportSource, free: () -> Long = { Long.MAX_VALUE }, progress: MutableList<Long> = mutableListOf(),
        limits: InboxLimits = this.limits) = runBlocking { InboxCopy(limits, free, ::sniff).copy(source, target) { progress += it } }

    @Test fun `a photo and a video are copied byte for byte and their kind comes from their bytes`() {
        val photo = "IMG".toByteArray() + ByteArray(900) { it.toByte() }
        assertEquals(CopyResult.Copied(903, MediaKind.IMAGE), copy(Source { ByteArrayInputStream(photo) }))
        assertArrayEquals(photo, target.readBytes())
        val clip = "VID".toByteArray() + ByteArray(5_000) { (it * 3).toByte() }
        assertEquals(CopyResult.Copied(5_003, MediaKind.VIDEO), copy(Source { ByteArrayInputStream(clip) }))
        assertArrayEquals(clip, target.readBytes())
    }

    @Test fun `a file shorter than the sniffed head is sniffed at its end`() {
        assertEquals(CopyResult.Copied(5, MediaKind.IMAGE), copy(Source { ByteArrayInputStream("IMG12".toByteArray()) }))
    }

    @Test fun `bytes no editor reads are refused at the head and nothing stays behind`() {
        val source = Source { Endless("ZIP") }
        assertEquals(CopyResult.Refused(ImportRefusal.FORMAT), copy(source))
        assertFalse(target.exists())
        assertEquals(CopyResult.Refused(ImportRefusal.FORMAT), copy(Source { ByteArrayInputStream(ByteArray(0)) }))
        assertFalse(target.exists())
    }

    @Test fun `the cap counts the bytes read, whatever the stream claims, and names the cap`() {
        assertEquals(CopyResult.Refused(ImportRefusal.TOO_LARGE, 1_000), copy(Source { Endless("IMG") }))
        assertFalse(target.exists())
        val exactly = "IMG".toByteArray() + ByteArray(997)
        assertEquals(CopyResult.Copied(1_000, MediaKind.IMAGE), copy(Source { ByteArrayInputStream(exactly) }))
        val small = limits.copy(videoBytes = 4_000)
        assertEquals(CopyResult.Refused(ImportRefusal.TOO_LARGE, 4_000), copy(Source { Endless("VID") }, limits = small))
        assertFalse(target.exists())
    }

    @Test fun `a truncated or throwing stream fails and leaves nothing`() {
        val truncated = object : InputStream() {
            var sent = 0
            override fun read(): Int = throw UnsupportedOperationException()
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (sent > 0) throw IOException("connection reset")
                "VID0123456789abcdefgh".toByteArray().copyInto(b, off)
                sent = 21
                return 21
            }
        }
        assertEquals(CopyResult.Refused(ImportRefusal.FAILED), copy(Source { truncated }))
        assertFalse(target.exists())
        listOf(SecurityException("no grant"), IOException("no provider"), IllegalArgumentException("bad uri"),
            IllegalStateException("dead")).forEach { failure ->
            assertEquals(CopyResult.Refused(ImportRefusal.FAILED), copy(Source { throw failure }), "$failure")
        }
        assertEquals(CopyResult.Refused(ImportRefusal.FAILED), copy(Source { object : InputStream() {
            override fun read(): Int = throw RuntimeException("bug in the other app")
            override fun read(b: ByteArray, off: Int, len: Int): Int = throw RuntimeException("bug in the other app")
        } }))
    }

    @Test fun `a stream that stops sending is closed and reported within the stall time`() {
        for (wakes in listOf(true, false)) {
            name = "part-$wakes"
            val stream = Stalling("VID0123456789abcdef", wakes)
            val source = Source { stream }
            val started = System.nanoTime()
            assertEquals(CopyResult.Refused(ImportRefusal.STALLED), copy(source), "wakes $wakes")
            val tookMillis = (System.nanoTime() - started) / 1_000_000
            assertTrue(tookMillis in 400..3_000, "$tookMillis ms")
            assertEquals(1, source.aborted.get())
            assertFalse(target.exists())
            stream.released.countDown()
        }
    }

    @Test fun `an open that never returns is given up after the open time`() {
        val gate = CountDownLatch(1)
        val source = Source { gate.await(30, TimeUnit.SECONDS); ByteArrayInputStream("IMG".toByteArray()) }
        val started = System.nanoTime()
        assertEquals(CopyResult.Refused(ImportRefusal.STALLED), copy(source))
        assertTrue((System.nanoTime() - started) / 1_000_000 in 600..3_000)
        assertEquals(1, source.aborted.get())
        gate.countDown()
        Thread.sleep(100)
        assertFalse(target.exists())
    }

    @Test fun `a stream that returns no bytes forever is a stall too`() {
        val source = Source { object : InputStream() {
            override fun read(): Int = 0
            override fun read(b: ByteArray, off: Int, len: Int): Int = 0
        } }
        assertEquals(CopyResult.Refused(ImportRefusal.STALLED), copy(source))
    }

    @Test fun `free space is checked before opening and while copying`() {
        val source = Source { Endless("VID") }
        assertEquals(CopyResult.Refused(ImportRefusal.NO_SPACE), copy(source, free = { 0 }, limits = limits.copy(reserveBytes = 1)))
        assertEquals(0, source.opened.get())
        val tight = limits.copy(reserveBytes = 1L shl 20, videoBytes = 1L shl 40)
        assertEquals(CopyResult.Refused(ImportRefusal.NO_SPACE),
            copy(Source { Endless("VID") }, free = { (5L shl 20) - target.length() }, limits = tight))
        assertFalse(target.exists())
    }

    @Test fun `free space already excludes the bytes written and is checked once more before finishing`() {
        val total = 16 * 1024 * 1024
        val limits = limits.copy(videoBytes = 20L shl 20, reserveBytes = 4L shl 20)
        val initial = 24L shl 20
        assertEquals(CopyResult.Copied(total.toLong(), MediaKind.VIDEO),
            copy(Source { Fixed("VID", total) }, free = { initial - target.length() }, limits = limits))
        name = "part-small"
        val small = 2 * 1024 * 1024
        assertEquals(CopyResult.Refused(ImportRefusal.NO_SPACE),
            copy(Source { Fixed("VID", small) }, free = { (5L shl 20) - target.length() }, limits = limits))
        assertFalse(target.exists())
    }

    @Test fun `an animated GIF is copied within the GIF engine limit and a still GIF is refused`() {
        val animated = GifFixture(2, 1, intArrayOf(0, 0xff0000)).frame(0, 0, 2, 1, intArrayOf(0, 1))
            .frame(0, 0, 2, 1, intArrayOf(1, 0), 20).bytes()
        assertEquals(CopyResult.Copied(animated.size.toLong(), MediaKind.IMAGE),
            copy(Source { ByteArrayInputStream(animated) }))
        assertArrayEquals(animated, target.readBytes())
        val still = GifFixture(2, 1, intArrayOf(0, 0xff0000)).frame(0, 0, 2, 1, intArrayOf(0, 1)).bytes()
        assertEquals(CopyResult.Refused(ImportRefusal.FORMAT), copy(Source { ByteArrayInputStream(still) }))
        assertFalse(target.exists())
    }

    @Test fun `a GIF stream stops at the GIF engine limit and reports that cap`() {
        val outcome = copy(Source { Endless("GIF89a") }, limits = limits.copy(photoBytes = 1L shl 40))
        assertEquals(CopyResult.Refused(ImportRefusal.TOO_LARGE, 32L shl 20), outcome)
        assertFalse(target.exists())
    }

    @Test fun `cancelling stops the copy, aborts the other app and removes the partial file`() = runBlocking {
        val source = Source { Endless("VID") }
        val unbounded = limits.copy(videoBytes = Long.MAX_VALUE)
        val job = async(start = CoroutineStart.UNDISPATCHED) { InboxCopy(unbounded, { Long.MAX_VALUE }, ::sniff).copy(source, target) {} }
        delay(300)
        job.cancel()
        runCatching { job.await() }
        assertEquals(1, source.aborted.get())
        delay(100)
        assertFalse(target.exists())
    }

    @Test fun `progress reports the bytes copied so far`() {
        val progress = mutableListOf<Long>()
        val slow = object : InputStream() {
            var sent = 0
            override fun read(): Int = throw UnsupportedOperationException()
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (sent >= 4) return -1
                Thread.sleep(150)
                "VID12345".toByteArray().copyInto(b, off)
                sent++
                return 8
            }
        }
        assertEquals(CopyResult.Copied(32, MediaKind.VIDEO), copy(Source { slow }, progress = progress))
        assertTrue(progress.isNotEmpty() && progress.zipWithNext().all { (a, b) -> a <= b } && progress.last() <= 32, "$progress")
    }
}
