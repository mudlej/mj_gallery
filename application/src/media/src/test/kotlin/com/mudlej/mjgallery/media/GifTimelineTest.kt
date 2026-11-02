package com.mudlej.mjgallery.media

import arrow.core.Either
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import java.util.Collections
import java.util.concurrent.CancellationException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GifTimelineTest {
    @Test
    fun `both signatures support a static zero duration image without a control extension`() {
        for (version in listOf("GIF87a", "GIF89a")) {
            val timeline = timeline(GifFixture(version = version).frame().bytes())
            assertEquals(1, timeline.width)
            assertEquals(1, timeline.height)
            assertEquals(listOf(0L), timeline.durationsMs)
            assertEquals(0L, timeline.durationMs)
            assertEquals(1L, timeline.totalPlays)
            assertEquals(1L, timeline.maxFramePixels)
            assertFalse(timeline.animated)
            for (position in listOf(Long.MIN_VALUE, -1L, 0L, 1L, Long.MAX_VALUE)) {
                assertEquals(0, timeline.frameAt(position))
            }
        }
    }

    @Test
    fun `loop metadata distinguishes absent infinite and unsigned finite repeats`() {
        assertEquals(1L, timeline(GifFixture().frame(1).frame(2).bytes()).totalPlays)
        for (application in listOf("NETSCAPE2.0", "ANIMEXTS1.0")) {
            for ((raw, plays) in listOf(0 to null, 1 to 2L, 7 to 8L, 65535 to 65536L)) {
                val timeline = timeline(GifFixture().loop(raw, application).frame(1).frame(2).bytes())
                assertEquals(plays, timeline.totalPlays)
                assertEquals(30L, timeline.durationMs)
                assertTrue(timeline.animated)
            }
        }
    }

    @Test
    fun `matching loop extensions are accepted but conflicting counts are not guessed`() {
        val fixture = GifFixture().loop(0).frame(1).loop(0).frame(2)
        assertNull(timeline(fixture.bytes()).totalPlays)
        unsupported(fixture.loop(1).bytes())
    }

    @Test
    fun `raw zero ten and twenty millisecond delays are never clamped or inherited`() {
        val timeline = timeline(GifFixture().frame(0).frame(1).frame(2).frame().bytes())
        assertEquals(listOf(0L, 10L, 20L, 0L), timeline.durationsMs)
        assertEquals(30L, timeline.durationMs)
    }

    @Test
    fun `seeking uses half open intervals skips zero delays and holds the final frame`() {
        val parsed = timeline(GifFixture().frame(0).frame(1).frame(0).frame(2).frame(0).bytes())
        val expected = listOf(
            Long.MIN_VALUE to 1, -1L to 1, 0L to 1, 9L to 1,
            10L to 3, 11L to 3, 29L to 3, 30L to 4, 31L to 4, Long.MAX_VALUE to 4,
        )
        for ((position, frame) in expected) assertEquals(frame, parsed.frameAt(position), "position=$position")
        val ordinary = timeline(GifFixture().frame(1).frame(2).bytes())
        assertEquals(0, ordinary.frameAt(9))
        assertEquals(1, ordinary.frameAt(10))
        assertEquals(1, ordinary.frameAt(30))
    }

    @Test
    fun `every millisecond maps correctly around multiple adjacent zero duration frames`() {
        val fixture = GifFixture().apply { listOf(0, 0, 1, 0, 0, 2, 3, 0, 0).forEach { frame(it) } }
        val parsed = timeline(fixture.bytes())
        val expected = List(10) { 2 } + List(20) { 5 } + List(30) { 6 }
        expected.forEachIndexed { position, frame -> assertEquals(frame, parsed.frameAt(position.toLong())) }
        assertEquals(8, parsed.frameAt(60))
    }

    @Test
    fun `one frame may have zero or nonzero delay and a zero duration cycle plays like a browser`() {
        assertEquals(0L, timeline(GifFixture().frame(0).bytes()).durationMs)
        assertEquals(655350L, timeline(GifFixture().frame(65535).bytes()).durationMs)
        assertEquals(listOf(100L, 100L), timeline(GifFixture().frame(0).frame(0).bytes()).durationsMs)
        assertEquals(listOf(100L, 100L), timeline(GifFixture().loop(0).frame().frame().bytes()).durationsMs)
    }

    @Test
    fun `disposal transparency interlace and local palette flags are accepted`() {
        for (disposal in 0..3) {
            val fixture = GifFixture().control(2, flags = (disposal shl 2) or 1, transparent = 1)
                .frame(imageFlags = 0x40).control(1, flags = 1, transparent = 3)
                .frame(localColors = 4, imageFlags = 0x60)
            assertEquals(listOf(20L, 10L), timeline(fixture.bytes()).durationsMs)
        }
    }

    @Test
    fun `bounded non rendering extensions do not consume the pending frame control`() {
        val fixture = GifFixture().control(1)
            .extension(0xfe, byteArrayOf(1, 2), byteArrayOf(3))
            .application("TESTAPP_1.0", byteArrayOf(8, 9))
            .extension(0xce, byteArrayOf(7)).frame().frame(2)
        assertEquals(listOf(10L, 20L), timeline(fixture.bytes()).durationsMs)
    }

    @Test
    fun `largest source frame raster is distinct from logical canvas size`() {
        val fixture = GifFixture(width = 16384, height = 16384)
            .frame(1, width = 20, height = 10, left = 16364, top = 16374)
            .frame(2, width = 10, height = 30)
        val timeline = timeline(fixture.bytes())
        assertEquals(16384, timeline.width)
        assertEquals(16384, timeline.height)
        assertEquals(300L, timeline.maxFramePixels)
    }

    @Test
    fun `local only palettes are supported and transparency uses the active palette`() {
        val local = GifFixture(globalColors = 0, background = 255)
            .control(1, flags = 1, transparent = 3).frame(localColors = 4)
        assertEquals(10L, timeline(local.bytes()).durationMs)
        unsupported(GifFixture(globalColors = 0).frame().bytes())
        unsupported(GifFixture(background = 2).frame().bytes())
        unsupported(GifFixture().control(1, flags = 1, transparent = 2).frame().bytes())
        unsupported(GifFixture(globalColors = 4).control(1, flags = 1, transparent = 2)
            .frame(localColors = 2).bytes())
        assertEquals(10L, timeline(GifFixture().control(1, transparent = 255).frame().bytes()).durationMs)
    }

    @Test
    fun `control delay and transparent index apply only to the following image`() {
        val fixture = GifFixture().control(1, flags = 1, transparent = 3).frame(localColors = 4).frame()
        assertEquals(listOf(10L, 0L), timeline(fixture.bytes()).durationsMs)
    }

    @Test
    fun `every truncation through palettes extensions data blocks and trailer is rejected`() {
        val bytes = GifFixture().loop(65535).extension(0xfe, byteArrayOf(1, 2, 3))
            .control(1, flags = 1, transparent = 1).frame(localColors = 4)
            .application("TESTAPP_1.0", byteArrayOf(4, 5)).frame(2).bytes()
        for (length in bytes.indices) {
            assertEquals(Either.Left(GifFailure.UNSUPPORTED), GifTimeline.read(bytes.copyOf(length).inputStream()),
                "truncated length=$length")
        }
        assertEquals(listOf(10L, 20L), timeline(bytes).durationsMs)
    }

    @Test
    fun `invalid signatures empty streams missing frames and unknown top level blocks are rejected`() {
        unsupported(byteArrayOf())
        unsupported(GifFixture(version = "GIF90a").frame().bytes())
        unsupported(GifFixture(version = "PNG89a").frame().bytes())
        unsupported(GifFixture().bytes())
        unsupported(GifFixture().raw(0x55).frame().bytes())
    }

    @Test
    fun `zero dimensions and frames outside the logical screen are malformed`() {
        for ((width, height) in listOf(0 to 1, 1 to 0)) {
            unsupported(GifFixture(width = width, height = height).frame().bytes())
            unsupported(GifFixture().frame(width = width, height = height).bytes())
        }
        for ((left, top) in listOf(1 to 0, 0 to 1, 65535 to 65535)) {
            unsupported(GifFixture().frame(left = left, top = top).bytes())
        }
        unsupported(GifFixture().frame(width = 2).bytes())
        unsupported(GifFixture().frame(height = 2).bytes())
    }

    @Test
    fun `logical dimension and source raster ceilings have inclusive boundaries`() {
        for ((width, height) in listOf(16385 to 1, 1 to 16385, 65535 to 65535)) {
            tooLarge(GifFixture(width = width, height = height).frame().bytes())
        }
        val allowed = GifFixture(width = 4000, height = 4000).frame(width = 4000, height = 4000)
        assertEquals(16_000_000L, timeline(allowed.bytes()).maxFramePixels)
        tooLarge(GifFixture(width = 4001, height = 4000).frame(width = 4001, height = 4000).bytes())
        tooLarge(GifFixture(width = 16384, height = 16384).frame(width = 16384, height = 16384).bytes())
    }

    @Test
    fun `frame count is bounded at ten thousand frames`() {
        val fixture = GifFixture().apply { repeat(10000) { frame(1) } }
        assertEquals(10000, timeline(fixture.bytes()).durationsMs.size)
        tooLarge(fixture.frame(1).bytes())
    }

    @Test
    fun `cycle accumulation uses long arithmetic and cannot overflow native signed milliseconds`() {
        val fixture = GifFixture().apply { repeat(3276) { frame(65535) } }.frame(55704)
        assertEquals(2_147_483_640L, timeline(fixture.bytes()).durationMs)
        tooLarge(fixture.frame(1).bytes())
        tooLarge(GifFixture().apply { repeat(10000) { frame(65535) } }.bytes())
    }

    @Test
    fun `user input and reserved controls are unsupported but duplicate and dangling controls are tolerated`() {
        for (flags in listOf(2, 3, 0x10, 0x14, 0x18, 0x1c, 0x20, 0x80)) {
            unsupported(GifFixture().control(1, flags).frame().bytes())
        }
        assertEquals(listOf(20L), timeline(GifFixture().control(1).control(2).frame().bytes()).durationsMs)
        assertEquals(1, timeline(GifFixture().frame().control(1).bytes()).durationsMs.size)
        unsupported(GifFixture().raw(0x21, 0xf9, 3, 0, 1, 0, 0, 0).frame().bytes())
        unsupported(GifFixture().raw(0x21, 0xf9, 4, 0, 1, 0, 0, 1).frame().bytes())
        unsupported(GifFixture().extension(0x01, ByteArray(12)).frame().bytes())
    }

    @Test
    fun `invalid code sizes and empty image data are rejected but reserved image flags are ignored`() {
        for (flags in listOf(0x08, 0x10, 0x18)) assertEquals(1, timeline(GifFixture().frame(imageFlags = flags).bytes()).durationsMs.size)
        for (codeSize in listOf(0, 1, 9, 255)) unsupported(GifFixture().frame(codeSize = codeSize).bytes())
        unsupported(GifFixture().frame(data = byteArrayOf()).bytes())
    }

    @Test
    fun `recognized loop extensions require their exact payload rather than partial metadata`() {
        for (payload in listOf(byteArrayOf(), byteArrayOf(1, 0), byteArrayOf(2, 0, 0), byteArrayOf(1, 0, 0, 0))) {
            unsupported(GifFixture().application("NETSCAPE2.0", payload).frame().bytes())
        }
        unsupported(GifFixture().application("SHORT", byteArrayOf(1, 0, 0)).frame().bytes())
        unsupported(GifFixture().application("NETSCAPE2.0", byteArrayOf(1, 0, 0), byteArrayOf(1)).frame().bytes())
    }

    @Test
    fun `encoded scan accepts exactly thirty two MiB and refuses larger images or extensions`() {
        val limit = 32L * 1024 * 1024
        for (imageData in listOf(false, true)) {
            val exact = paddedGif(limit, imageData)
            assertTrue(GifTimeline.read(exact).isRight())
            assertEquals(limit, exact.bytesRead)
            assertFalse(exact.closed)
            val oversized = paddedGif(limit + 1, imageData)
            assertEquals(Either.Left(GifFailure.TOO_LARGE), GifTimeline.read(oversized))
            assertTrue(oversized.bytesRead <= limit)
            assertFalse(oversized.closed)
        }
    }

    @Test
    fun `short reads zero bulk reads and unsupported skip do not corrupt the scan`() {
        val bytes = GifFixture().loop(1).frame(1).frame(2).bytes()
        val stream = object : ByteArrayInputStream(bytes) {
            private var stall = false
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                stall = !stall
                return if (stall) 0 else super.read(buffer, offset, minOf(length, 2))
            }
            override fun skip(count: Long): Long = throw AssertionError("InputStream.skip cannot validate truncation")
        }
        assertEquals(listOf(10L, 20L), requireNotNull(GifTimeline.read(stream).getOrNull()).durationsMs)
    }

    @Test
    fun `caller stream stays open on success or failure and bytes after trailer are untouched`() {
        val bytes = GifFixture().frame().bytes()
        val success = CountingInputStream((bytes + byteArrayOf(0x7f)).inputStream())
        assertTrue(GifTimeline.read(success).isRight())
        assertEquals(bytes.size.toLong(), success.bytesRead)
        assertFalse(success.closed)
        assertEquals(0x7f, success.read())
        val failure = CountingInputStream(bytes.copyOf(bytes.size - 1).inputStream())
        assertEquals(Either.Left(GifFailure.UNSUPPORTED), GifTimeline.read(failure))
        assertFalse(failure.closed)
    }

    @Test
    fun `IO failures map to unavailable in headers and skipped payloads`() {
        val header = CountingInputStream(object : InputStream() {
            override fun read(): Int = throw IOException("read failed")
        })
        assertEquals(Either.Left(GifFailure.UNAVAILABLE), GifTimeline.read(header))
        assertFalse(header.closed)
        val payload = object : ByteArrayInputStream(GifFixture().frame().bytes()) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = throw IOException("read failed")
        }
        assertEquals(Either.Left(GifFailure.UNAVAILABLE), GifTimeline.read(payload))
    }

    @Test
    fun `cancellation programmer errors and fatal errors propagate unchanged`() {
        for (failure in listOf(CancellationException("cancelled"), IllegalStateException("defect"), AssertionError("fatal"))) {
            val stream = CountingInputStream(object : InputStream() {
                override fun read(): Int = throw failure
            })
            val thrown = assertThrows(failure.javaClass) { GifTimeline.read(stream) }
            assertSame(failure, thrown)
            assertFalse(stream.closed)
        }
    }

    private fun timeline(bytes: ByteArray): GifTimeline =
        requireNotNull(GifTimeline.read(bytes.inputStream()).getOrNull()) { "Expected a supported GIF" }

    private fun unsupported(bytes: ByteArray) {
        assertEquals(Either.Left(GifFailure.UNSUPPORTED), GifTimeline.read(bytes.inputStream()))
    }

    private fun tooLarge(bytes: ByteArray) {
        assertEquals(Either.Left(GifFailure.TOO_LARGE), GifTimeline.read(bytes.inputStream()))
    }

    private fun paddedGif(size: Long, imageData: Boolean): CountingInputStream {
        val fixture = GifFixture()
        if (imageData) fixture.raw(0x2c, 0, 0, 0, 0, 1, 0, 1, 0, 0, 2)
        else fixture.frame().raw(0x21, 0xfe)
        val prefix = fixture.bytes(trailer = false)
        val suffix = byteArrayOf(0, 0x3b)
        val streams = listOf(prefix.inputStream(), PaddingBlocks(size - prefix.size - suffix.size), suffix.inputStream())
        return CountingInputStream(SequenceInputStream(Collections.enumeration(streams)))
    }
}

private class GifFixture(
    width: Int = 1,
    height: Int = 1,
    version: String = "GIF89a",
    globalColors: Int = 2,
    background: Int = 0,
) {
    private val output = ByteArrayOutputStream()

    init {
        output.write(version.toByteArray(Charsets.US_ASCII))
        word(width)
        word(height)
        raw(paletteFlags(globalColors), background, 0)
        palette(globalColors)
    }

    fun control(delay: Int, flags: Int = 0, transparent: Int = 0) = apply {
        raw(0x21, 0xf9, 4, flags)
        word(delay)
        raw(transparent, 0)
    }

    fun frame(
        delay: Int? = null,
        width: Int = 1,
        height: Int = 1,
        left: Int = 0,
        top: Int = 0,
        localColors: Int = 0,
        imageFlags: Int = 0,
        codeSize: Int = 2,
        data: ByteArray = byteArrayOf(0x44, 0x01),
    ) = apply {
        if (delay != null) control(delay)
        raw(0x2c)
        word(left)
        word(top)
        word(width)
        word(height)
        raw(paletteFlags(localColors) or imageFlags)
        palette(localColors)
        raw(codeSize)
        blocks(arrayOf(data))
    }

    fun loop(repeats: Int, name: String = "NETSCAPE2.0") =
        application(name, byteArrayOf(1, repeats.toByte(), (repeats shr 8).toByte()))

    fun application(name: String, vararg data: ByteArray) = apply {
        raw(0x21, 0xff, name.length)
        output.write(name.toByteArray(Charsets.US_ASCII))
        blocks(data)
    }

    fun extension(label: Int, vararg data: ByteArray) = apply {
        raw(0x21, label)
        blocks(data)
    }

    fun raw(vararg values: Int) = apply { values.forEach(output::write) }

    fun bytes(trailer: Boolean = true): ByteArray =
        if (trailer) output.toByteArray() + byteArrayOf(0x3b) else output.toByteArray()

    private fun word(value: Int) {
        raw(value and 255, (value shr 8) and 255)
    }

    private fun paletteFlags(colors: Int): Int = when (colors) {
        0 -> 0
        2 -> 0x80
        4 -> 0x81
        else -> error("Fixture palette must contain zero, two or four colors")
    }

    private fun palette(colors: Int) {
        repeat(colors) { index -> raw(index * 60, index * 60, index * 60) }
    }

    private fun blocks(blocks: Array<out ByteArray>) {
        for (block in blocks) {
            require(block.size <= 255)
            if (block.isNotEmpty()) {
                raw(block.size)
                output.write(block)
            }
        }
        raw(0)
    }
}

private class CountingInputStream(private val source: InputStream) : InputStream() {
    var bytesRead = 0L
        private set
    var closed = false
        private set

    override fun read(): Int = source.read().also { if (it >= 0) bytesRead++ }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        source.read(buffer, offset, length).also { if (it > 0) bytesRead += it }

    override fun close() {
        closed = true
        source.close()
    }
}

private class PaddingBlocks(private var remaining: Long) : InputStream() {
    private var dataRemaining = 0

    override fun read(): Int {
        if (remaining == 0L) return -1
        if (dataRemaining > 0) {
            dataRemaining--
            remaining--
            return 0
        }
        var blockSize = minOf(256L, remaining).toInt()
        if (remaining - blockSize == 1L) blockSize--
        require(blockSize >= 2)
        dataRemaining = blockSize - 1
        remaining--
        return dataRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return -1
        if (dataRemaining == 0) {
            buffer[offset] = read().toByte()
            return 1
        }
        val count = minOf(length, dataRemaining)
        buffer.fill(0, offset, offset + count)
        dataRemaining -= count
        remaining -= count
        return count
    }
}
