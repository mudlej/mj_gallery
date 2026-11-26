package com.mudlej.mjgallery.media.edit.gif

import arrow.core.getOrElse
import com.mudlej.mjgallery.media.GifTimeline
import java.io.ByteArrayInputStream
import java.io.File
import java.io.RandomAccessFile
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class GifReaderTest {
    private val colors = palette(0x000000, 0xff0000, 0x00ff00, 0x0000ff)

    private fun twoFrames() = GifFixture(4, 4, colors).frame(0, 0, 4, 4, filled(4, 4, 1)).frame(1, 1, 2, 2, filled(2, 2, 2), 20, 2)

    @Test
    fun `header, frames, controls and loop counts are read as written`() {
        val facts = read(GifFixture(4, 4, colors).loop(3).frame(0, 0, 4, 4, filled(4, 4, 1), 7, 1)
            .frame(1, 1, 2, 3, filled(6, 1, 2), 0, 3, transparent = 0, local = palette(1, 2, 3), interlaced = true).bytes())
        assertEquals("GIF89a", facts.version)
        assertEquals(4, facts.width)
        assertEquals(4, facts.globalColors)
        assertEquals(3, facts.loopRepeats)
        assertEquals(2, facts.frames.size)
        val second = facts.frames[1]
        assertEquals(listOf(1, 1, 2, 3), listOf(second.left, second.top, second.width, second.height))
        assertEquals(GifDisposal.PREVIOUS, second.disposal)
        assertEquals(0, second.transparentIndex)
        assertEquals(4, second.localColors)
        assertTrue(second.interlaced)
        assertEquals(GifDisposal.KEEP, facts.frames[0].disposal)
        assertEquals(7, facts.frames[0].delayCs)
        assertArrayEquals(longArrayOf(70, 0), facts.delaysMs)
        assertFalse(facts.extras.any)
    }

    @Test
    fun `loop count is absent, forever or a number, under either name, and conflicting counts are refused`() {
        assertNull(read(twoFrames().bytes()).loopRepeats)
        assertEquals(0, read(GifFixture(4, 4, colors).loop(0).frame(0, 0, 4, 4, filled(4, 4, 1)).bytes()).loopRepeats)
        assertEquals(65535, read(GifFixture(4, 4, colors).loop(65535, "ANIMEXTS1.0").frame(0, 0, 4, 4, filled(4, 4, 1)).bytes()).loopRepeats)
        assertEquals(2, read(GifFixture(4, 4, colors).loop(2).frame(0, 0, 4, 4, filled(4, 4, 1)).loop(2).bytes()).loopRepeats)
        assertEquals(GifProblem.UNSUPPORTED, error(GifFixture(4, 4, colors).loop(2).frame(0, 0, 4, 4, filled(4, 4, 1)).loop(1).bytes()).problem)
    }

    @Test
    fun `comments, plain text and other application blocks are skipped and reported`() {
        val facts = read(GifFixture(4, 4, colors).comment("made by hand").application("XMP DataXMP", "<x/>".toByteArray())
            .control(30).plainText().comment("again").image(0, 0, 4, 4, filled(4, 4, 1)).extension(0x42, byteArrayOf(9))
            .frame(0, 0, 4, 4, filled(4, 4, 2)).bytes())
        assertEquals(GifExtras(comments = 2, plainTexts = 1, applications = listOf("XMP DataXMP"), otherExtensions = 1), facts.extras)
        assertEquals(30, facts.frames[0].delayCs)
    }

    @Test
    fun `the last control before an image applies to it and to no later image`() {
        val facts = read(GifFixture(4, 4, colors).control(5, 2).control(9, 1, transparent = 3).image(0, 0, 4, 4, filled(4, 4, 1))
            .image(0, 0, 4, 4, filled(4, 4, 2)).bytes())
        assertEquals(9, facts.frames[0].delayCs)
        assertEquals(GifDisposal.KEEP, facts.frames[0].disposal)
        assertEquals(3, facts.frames[0].transparentIndex)
        assertFalse(facts.frames[1].hasControl)
        assertEquals(GifDisposal.UNSPECIFIED, facts.frames[1].disposal)
        assertEquals(-1, facts.frames[1].transparentIndex)
    }

    @Test
    fun `display times follow the viewer`() {
        val zeros = read(GifFixture(4, 4, colors).frame(0, 0, 4, 4, filled(4, 4, 1), 0).frame(0, 0, 4, 4, filled(4, 4, 2), 0).bytes())
        assertArrayEquals(longArrayOf(100, 100), zeros.delaysMs)
        val mixed = GifFixture(4, 4, colors).frame(0, 0, 4, 4, filled(4, 4, 1), 0).frame(0, 0, 4, 4, filled(4, 4, 2), 1)
            .frame(0, 0, 4, 4, filled(4, 4, 3), 25).bytes()
        assertArrayEquals(longArrayOf(0, 10, 250), read(mixed).delaysMs)
        val viewer = GifTimeline.read(ByteArrayInputStream(mixed)).getOrElse { throw AssertionError(it) }
        assertEquals(viewer.durationsMs, read(mixed).delaysMs.toList())
        val zeroViewer = GifTimeline.read(ByteArrayInputStream(GifFixture(4, 4, colors).frame(0, 0, 4, 4, filled(4, 4, 1), 0)
            .frame(0, 0, 4, 4, filled(4, 4, 2), 0).bytes())).getOrElse { throw AssertionError(it) }
        assertEquals(zeroViewer.durationsMs, zeros.delaysMs.toList())
        assertEquals(2, zeros.timeline!!.steps)
        assertEquals(2, read(mixed).timeline!!.steps)
        assertNull(read(GifFixture(4, 4, colors).frame(0, 0, 4, 4, filled(4, 4, 1), 0).bytes()).timeline)
    }

    @Test
    fun `what the viewer refuses is refused`() {
        val base = GifFixture(4, 4, colors)
        assertEquals(GifProblem.UNSUPPORTED, error("GIF90a".toByteArray() + twoFrames().bytes().copyOfRange(6, 60)).problem)
        assertEquals(GifProblem.UNSUPPORTED, error(base.control(1, 4).image(0, 0, 4, 4, filled(4, 4, 1)).bytes()).problem)
        assertEquals(GifProblem.UNSUPPORTED, error(GifFixture(4, 4, colors).control(1, 0, flags = 2).image(0, 0, 4, 4, filled(4, 4, 1)).bytes()).problem)
        assertEquals(GifProblem.UNSUPPORTED, error(GifFixture(4, 4, colors).frame(2, 2, 3, 3, filled(3, 3, 1)).bytes()).problem)
        assertEquals(GifProblem.UNSUPPORTED, error(GifFixture(4, 4).frame(0, 0, 4, 4, filled(4, 4, 1)).bytes()).problem)
        assertEquals(GifProblem.UNSUPPORTED, error(GifFixture(4, 4, palette(0, 1)).frame(0, 0, 4, 4, filled(4, 4, 1), transparent = 3).bytes()).problem)
        assertEquals(GifProblem.UNSUPPORTED, error(GifFixture(4, 4, colors).control().image(0, 0, 4, 4, filled(4, 4, 1), minCodeSize = 9).bytes()).problem)
        assertEquals(GifProblem.MALFORMED, error(GifFixture(4, 4, colors).raw(0x2c, 0, 0, 0, 0, 4, 0, 4, 0, 0, 2, 0).bytes()).problem)
        assertEquals(GifProblem.MALFORMED, error(GifFixture(4, 4, colors).raw(0x99).bytes()).problem)
        assertEquals(GifProblem.MALFORMED, error(GifFixture(4, 4, colors).bytes()).problem)
        assertEquals(GifProblem.MALFORMED, error(twoFrames().bytes(trailer = false)).problem)
    }

    @Test
    fun `every truncation is an error value and bytes after the trailer are ignored`() {
        val bytes = GifFixture(6, 5, colors).loop(0).comment("c").frame(0, 0, 6, 5, IntArray(30) { it % 4 }, local = colors)
            .frame(1, 1, 3, 3, IntArray(9) { it % 3 }, 3, 3, 0, interlaced = true).bytes()
        for (length in 0 until bytes.size) {
            val result = GifTrim.read(GifBytes.of(bytes.copyOf(length)))
            assertTrue(result.isLeft(), "length $length")
        }
        assertEquals(2, read(bytes + byteArrayOf(1, 2, 3)).frames.size)
    }

    @Test
    fun `random damage never escapes as an exception`() {
        val random = Random(3)
        val base = GifFixture(8, 8, colors).loop(1).frame(0, 0, 8, 8, IntArray(64) { it % 4 }, disposal = 1)
            .frame(2, 2, 4, 4, IntArray(16) { (it + 1) % 4 }, 5, 3, 1, local = colors, interlaced = true)
            .frame(0, 0, 8, 8, IntArray(64) { it % 3 }, 5, 2, lzw = TestLzw.ENGINE).bytes()
        var accepted = 0
        repeat(4_000) {
            val damaged = base.copyOf()
            repeat(1 + random.nextInt(4)) { damaged[random.nextInt(damaged.size)] = random.nextInt(256).toByte() }
            val source = GifBytes.of(damaged)
            GifTrim.read(source).onRight { facts ->
                accepted++
                val pictures = GifPictures(source, facts)
                facts.frames.indices.forEach { pictures.picture(it) }
                if (facts.frames.size >= 2) GifTrim.plan(source, facts, 0..facts.frames.lastIndex).onRight { plan ->
                    val out = java.io.ByteArrayOutputStream()
                    GifTrim.write(source, facts, plan, out)
                    GifTrim.verify(source, facts, GifBytes.of(out.toByteArray()), plan)
                }
            }
        }
        assertTrue(accepted > 0)
    }

    @Test
    fun `limits refuse large canvases, many frames, long files and too much decoding`() {
        assertEquals(GifProblem.TOO_LARGE, error(GifFixture(2049, 2049, colors).frame(0, 0, 1, 1, intArrayOf(1)).bytes()).problem)
        val small = GifLimits(maxFrames = 2)
        assertEquals(GifProblem.TOO_LARGE, GifTrim.read(GifBytes.of(twoFrames().frame(0, 0, 1, 1, intArrayOf(1)).bytes()), small)
            .leftOrNull()?.problem)
        assertTrue(GifTrim.read(GifBytes.of(twoFrames().bytes()), small).isRight())
        val bytes = twoFrames().bytes()
        assertEquals(GifProblem.TOO_LARGE, GifTrim.read(GifBytes.of(bytes), GifLimits(maxBytes = bytes.size - 1L)).leftOrNull()?.problem)
        assertTrue(GifTrim.read(GifBytes.of(bytes), GifLimits(maxBytes = bytes.size.toLong())).isRight())
        assertEquals(GifProblem.TOO_LARGE, GifTrim.read(GifBytes.of(bytes), GifLimits(maxDecodedPixels = 19)).leftOrNull()?.problem)
        assertEquals(GifProblem.TOO_LARGE, GifTrim.read(GifBytes.of(bytes), GifLimits(maxDimension = 3)).leftOrNull()?.problem)
        val long = GifFixture(1, 1, colors).apply { repeat(2) { frame(0, 0, 1, 1, intArrayOf(1), 65535) } }.bytes()
        assertTrue(GifTrim.read(GifBytes.of(long)).isRight())
        val tooLong = GifFixture(1, 1, colors).apply { repeat(3_400) { frame(0, 0, 1, 1, intArrayOf(1), 65535) } }.bytes()
        assertEquals(GifProblem.TOO_LARGE, GifTrim.read(GifBytes.of(tooLong)).leftOrNull()?.problem)
    }

    @Test
    fun `a file channel reads the same facts as bytes`(@TempDir directory: File) {
        val bytes = twoFrames().loop(0).bytes()
        val file = File(directory, "a.gif").apply { writeBytes(bytes) }
        RandomAccessFile(file, "r").use { access ->
            val facts = GifTrim.read(GifBytes.of(access.channel)).getOrElse { throw AssertionError(it) }
            assertEquals(read(bytes).frames.map { it.delayCs }, facts.frames.map { it.delayCs })
            val pictures = GifPictures(GifBytes.of(access.channel), facts)
            assertArrayEquals(GifPictures(GifBytes.of(bytes), read(bytes)).picture(1).getOrNull()!!.copyOf(),
                pictures.picture(1).getOrNull())
        }
        assertArrayEquals(bytes, file.readBytes())
    }

    private fun read(bytes: ByteArray): GifFacts = GifTrim.read(GifBytes.of(bytes)).getOrElse { throw AssertionError(it.toString()) }

    private fun error(bytes: ByteArray): GifError = GifTrim.read(GifBytes.of(bytes)).leftOrNull() ?: throw AssertionError("accepted")
}
