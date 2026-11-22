package com.mudlej.mjgallery.media.edit.gif

import arrow.core.getOrElse
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GifTrimTest {
    private val colors = palette(0x000000, 0xff0000, 0x00ff00, 0x0000ff)

    private fun background(w: Int = 6, h: Int = 4) = GifFixture(w, h, colors).frame(0, 0, w, h, IntArray(w * h) { it % 3 }, 10, 1)

    @Test
    fun `keeping every frame writes the source again byte for byte`() {
        val bytes = GifFixture(6, 4, colors).loop(0).frame(0, 0, 6, 4, IntArray(24) { it % 3 }, 10, 1)
            .frame(1, 1, 2, 2, intArrayOf(3, 3, 3, 0), 20, 3, transparent = 0)
            .frame(2, 0, 3, 3, IntArray(9) { it % 4 }, 30, 2, interlaced = true, lzw = TestLzw.NO_CLEAR).bytes()
        val result = trim(bytes, 0..2)
        assertEquals(emptyList<Int>(), result.plan.rebuilt)
        assertEquals(emptyList<GifTrimLoss>(), result.plan.losses)
        assertArrayEquals(bytes, result.output)
    }

    @Test
    fun `a first kept frame that does not cover the canvas is rebuilt as one full frame and the rest is copied`() {
        val bytes = background().frame(1, 1, 2, 2, intArrayOf(3, 3, 3, 3), 20, 1).frame(3, 0, 2, 2, intArrayOf(2, 2, 2, 2), 30, 1)
            .frame(0, 3, 6, 1, IntArray(6) { 3 }, 40, 2).bytes()
        val result = trim(bytes, 1..3)
        assertEquals(listOf(1), result.plan.rebuilt)
        val first = result.plan.steps.first() as GifFrameStep.Rebuilt
        assertEquals(listOf(0, 0, 6, 4), listOf(first.left, first.top, first.width, first.height))
        assertEquals(GifDisposal.KEEP, first.disposal)
        assertEquals(emptyList<GifTrimLoss>(), result.plan.losses)
        assertCopied(bytes, result, 2..3)
        assertEquals(listOf(20, 30, 40), facts(result.output).frames.map { it.delayCs })
    }

    @Test
    fun `a first kept frame that covers the canvas opaquely is copied`() {
        val bytes = background().frame(1, 1, 2, 2, intArrayOf(3, 3, 3, 3), 20, 1).frame(0, 0, 6, 4, IntArray(24) { 2 }, 30, 1)
            .frame(1, 1, 1, 1, intArrayOf(1), 40).bytes()
        val result = trim(bytes, 2..3)
        assertEquals(emptyList<Int>(), result.plan.rebuilt)
        assertCopied(bytes, result, 2..3)
    }

    @Test
    fun `after frames that leave nothing behind a partial first frame is still rebuilt to cover the canvas`() {
        val bytes = GifFixture(6, 4, colors).frame(0, 0, 6, 4, IntArray(24) { 1 }, 10, 2)
            .frame(1, 1, 2, 2, intArrayOf(3, 3, 3, 0), 20, 1, transparent = 0).frame(0, 0, 1, 1, intArrayOf(2), 20).bytes()
        val result = trim(bytes, 1..2)
        assertEquals(listOf(1), result.plan.rebuilt)
        val first = result.plan.steps.first() as GifFrameStep.Rebuilt
        assertEquals(listOf(0, 0, 6, 4, 1), listOf(first.left, first.top, first.width, first.height, first.colors))
        assertCopied(bytes, result, 2..2)
        val opaque = GifFixture(6, 4, colors).frame(0, 0, 6, 4, IntArray(24) { 1 }, 10, 2).frame(0, 0, 6, 4, IntArray(24) { 3 }, 20, 1)
            .frame(0, 0, 1, 1, intArrayOf(2), 20).bytes()
        assertEquals(emptyList<Int>(), trim(opaque, 1..2).plan.rebuilt)
        val holed = GifFixture(6, 4, colors).frame(0, 0, 6, 4, IntArray(24) { 1 }, 10, 2)
            .frame(0, 0, 6, 4, IntArray(24) { if (it == 5) 0 else 3 }, 20, 1, transparent = 0).frame(0, 0, 1, 1, intArrayOf(2), 20).bytes()
        assertEquals(listOf(1), trim(holed, 1..2).plan.rebuilt)
    }

    @Test
    fun `restore to previous chains across the cut are re-expressed while they depend on the dropped background`() {
        val fixture = background()
        repeat(5) { fixture.frame(it, it % 3, 1, 1, intArrayOf(3), 10 + it, 3) }
        fixture.frame(0, 0, 6, 4, IntArray(24) { (it + 1) % 3 }, 50, 1).frame(2, 2, 2, 1, intArrayOf(0, 1), 60, 3)
        val bytes = fixture.bytes()
        val result = trim(bytes, 2..7)
        assertEquals(listOf(2, 3, 4, 5), result.plan.rebuilt)
        assertCopied(bytes, result, 6..7)
        assertEquals((2..7).map { facts(bytes).frames[it].delayCs }, facts(result.output).frames.map { it.delayCs })
    }

    @Test
    fun `a first kept frame shown with a restore to previous over a full frame is copied and the next is rebuilt`() {
        val bytes = background().frame(0, 0, 6, 4, IntArray(24) { 3 }, 20, 3).frame(1, 1, 1, 1, intArrayOf(2), 30, 1)
            .frame(0, 0, 6, 4, IntArray(24) { 1 }, 40, 1).bytes()
        val result = trim(bytes, 1..3)
        assertEquals(listOf(2), result.plan.rebuilt)
        assertCopied(bytes, result, 1..1)
        assertCopied(bytes, result, 3..3)
    }

    @Test
    fun `restore to background holes and transparent areas survive the rebuild`() {
        val bytes = GifFixture(6, 4, colors).frame(1, 0, 4, 4, IntArray(16) { 1 }, 10, 1).frame(2, 1, 2, 2, intArrayOf(2, 2, 2, 2), 20, 2)
            .frame(0, 0, 1, 1, intArrayOf(3), 30, 1).frame(5, 3, 1, 1, intArrayOf(3), 40).bytes()
        val result = trim(bytes, 2..3)
        val first = result.plan.steps.first() as GifFrameStep.Rebuilt
        assertEquals(2, first.colors)
        assertEquals(0, pictures(result.output)[0][0 * 6 + 5])
        assertEquals(0, pictures(result.output)[0][1 * 6 + 2])
    }

    @Test
    fun `more colours than one table holds are reduced, named before writing, and checked against the reduction`() {
        val w = 32
        val h = 16
        val left = IntArray(200) { 0x010000 * it + 0x30 }
        val right = IntArray(200) { 0x000100 * it + 0x3000 }
        val bytes = GifFixture(w, h).frame(0, 0, 16, 16, IntArray(256) { it % 200 }, 10, 1, local = left)
            .frame(16, 0, 16, 16, IntArray(256) { it % 200 }, 20, 1, local = right).frame(0, 0, 1, 1, intArrayOf(5), 30, local = left).bytes()
        val result = trim(bytes, 1..2)
        assertEquals(listOf(GifTrimLoss.ColourReduction(listOf(1), GifQuantizer.NAME)), result.plan.losses)
        val first = result.plan.steps.first() as GifFrameStep.Rebuilt
        assertTrue(first.reduced)
        assertEquals(256, first.colors)
        val tampered = result.output.copyOf()
        val at = tampered.size - 6
        tampered[at] = (tampered[at] + 1).toByte()
        assertEquals(GifProblem.MISMATCH, verify(bytes, tampered, result.plan).problem)
    }

    @Test
    fun `exactly one table of colours is not reduced, with or without transparency`() {
        val all = IntArray(256) { 0x010101 * it }
        fun gif(left: Int, colours: Int) = GifFixture(40, 8).frame(0, 0, 20, 8, IntArray(160) { it }, 10, 1, local = all)
            .frame(left, 0, 40 - left, 8, IntArray((40 - left) * 8) { 160 + it % colours }, 20, 1, local = all)
            .frame(0, 0, 1, 1, intArrayOf(0), 30, local = all).bytes()
        assertEquals(emptyList<GifTrimLoss>(), trim(gif(20, 96), 1..2).plan.losses)
        assertEquals(256, (trim(gif(20, 96), 1..2).plan.steps.first() as GifFrameStep.Rebuilt).colors)
        assertEquals(emptyList<GifTrimLoss>(), trim(gif(21, 95), 1..2).plan.losses)
        assertTrue(trim(gif(21, 96), 1..2).plan.losses.single() is GifTrimLoss.ColourReduction)
    }

    @Test
    fun `pixels that already show their colour are painted again rather than reducing colours`() {
        val grey = IntArray(256) { 0x010101 * it }
        val bytes = GifFixture(64, 16, grey).frame(0, 0, 64, 16, IntArray(1024) { it % 256 }, 10, 1)
            .frame(0, 0, 32, 8, IntArray(256) { 0 }, 10, 3).frame(0, 0, 32, 8, IntArray(256) { it * 3 % 256 }, 10, 3)
            .frame(32, 8, 32, 8, IntArray(256) { (it * 7 + 5) % 256 }, 10, 3).bytes()
        val result = trim(bytes, 2..3)
        assertEquals(listOf(2, 3), result.plan.rebuilt)
        assertEquals(emptyList<GifTrimLoss>(), result.plan.losses)
        val second = result.plan.steps[1] as GifFrameStep.Rebuilt
        assertEquals(listOf(0, 0, 64, 16, 256), listOf(second.left, second.top, second.width, second.height, second.colors))
    }

    @Test
    fun `loop counts are kept whether absent, forever or a number`() {
        for (loop in listOf(null, 0, 5)) {
            val fixture = GifFixture(6, 4, colors)
            if (loop != null) fixture.loop(loop)
            fixture.frame(0, 0, 6, 4, IntArray(24) { 1 }, 10, 1).frame(1, 1, 1, 1, intArrayOf(2), 20).frame(2, 2, 1, 1, intArrayOf(3), 30)
            assertEquals(loop, facts(trim(fixture.bytes(), 1..2).output).loopRepeats)
        }
    }

    @Test
    fun `comments and application data are named as dropped`() {
        val bytes = GifFixture(6, 4, colors).comment("hello").application("XMP DataXMP", byteArrayOf(1)).frame(0, 0, 6, 4, IntArray(24) { 1 })
            .comment("again").frame(0, 0, 6, 4, IntArray(24) { 2 }).frame(0, 0, 6, 4, IntArray(24) { 3 }).bytes()
        val result = trim(bytes, 0..2)
        assertEquals(listOf(GifTrimLoss.DroppedBlocks(GifExtras(comments = 2, applications = listOf("XMP DataXMP")))), result.plan.losses)
        assertEquals(GifExtras(), facts(result.output).extras)
    }

    @Test
    fun `a single shown picture is refused and ranges must lie inside the source`() {
        val bytes = GifFixture(6, 4, colors).frame(0, 0, 6, 4, IntArray(24) { 1 }, 10).frame(1, 1, 1, 1, intArrayOf(2), 0)
            .frame(2, 2, 1, 1, intArrayOf(3), 30).frame(0, 0, 1, 1, intArrayOf(0), 0).bytes()
        assertEquals(GifProblem.NOT_ANIMATED, planError(bytes, 0..0).problem)
        assertEquals(GifProblem.NOT_ANIMATED, planError(bytes, 1..2).problem)
        assertEquals(GifProblem.NOT_ANIMATED, planError(bytes, 2..3).problem)
        assertEquals(GifProblem.OUT_OF_RANGE, planError(bytes, 2..4).problem)
        assertEquals(GifProblem.OUT_OF_RANGE, planError(bytes, -1..2).problem)
        assertEquals(GifProblem.OUT_OF_RANGE, planError(bytes, 2..1).problem)
        trim(bytes, 0..2)
        val zero = GifFixture(6, 4, colors).frame(0, 0, 6, 4, IntArray(24) { 1 }, 0).frame(1, 1, 1, 1, intArrayOf(2), 0).bytes()
        trim(zero, 0..1)
    }

    @Test
    fun `an older GIF that needs a control extension is written as GIF89a`() {
        val bytes = GifFixture(6, 4, colors, version = "GIF87a").image(0, 0, 6, 4, IntArray(24) { 1 }).image(1, 1, 1, 1, intArrayOf(2))
            .image(2, 2, 1, 1, intArrayOf(3)).bytes()
        val result = trim(bytes, 1..2)
        assertEquals("GIF89a", result.plan.version)
        assertEquals("GIF89a", String(result.output, 0, 6, Charsets.US_ASCII))
        assertEquals("GIF87a", trim(bytes, 0..2).plan.version)
    }

    @Test
    fun `the check catches changed pixels, delays, loops and sizes`() {
        val bytes = background().loop(2).frame(1, 1, 2, 2, intArrayOf(3, 3, 3, 3), 20, 1).frame(3, 0, 2, 2, intArrayOf(2, 2, 2, 2), 30, 1).bytes()
        val result = trim(bytes, 1..2)
        val pixels = result.output.copyOf().also { it[it.size - 4] = (it[it.size - 4].toInt() xor 0x01).toByte() }
        assertEquals(GifProblem.MISMATCH, verify(bytes, pixels, result.plan).problem)
        val delay = indexOf(result.output, byteArrayOf(0x21, 0xf9.toByte(), 4), 2)
        val slow = result.output.copyOf().also { it[delay + 4] = 31 }
        assertEquals(GifProblem.MISMATCH, verify(bytes, slow, result.plan).problem)
        val loop = result.output.copyOf().also { it[indexOf(it, "NETSCAPE2.0".toByteArray(), 1) + 13] = 3 }
        assertEquals(GifProblem.MISMATCH, verify(bytes, loop, result.plan).problem)
        assertEquals(GifProblem.MISMATCH, verify(bytes, result.output + 0x3b.toByte(), result.plan).problem)
        assertEquals(GifProblem.MISMATCH, verify(bytes, result.output.copyOf(result.output.size - 1), result.plan).problem)
    }

    @Test
    fun `a failing output stream is reported and the source is never changed`() {
        val bytes = background().frame(1, 1, 2, 2, intArrayOf(3, 3, 3, 3), 20, 1).frame(3, 0, 2, 2, intArrayOf(2, 2, 2, 2), 30, 1).bytes()
        val original = bytes.copyOf()
        val source = GifBytes.of(bytes)
        val facts = GifTrim.read(source).getOrElse { throw AssertionError(it) }
        val plan = GifTrim.plan(source, facts, 1..2).getOrElse { throw AssertionError(it) }
        val broken = object : OutputStream() {
            override fun write(b: Int) = throw IOException("disk full")
            override fun write(b: ByteArray, off: Int, len: Int) = throw IOException("disk full")
        }
        assertEquals(GifProblem.UNWRITABLE, GifTrim.write(source, facts, plan, broken).leftOrNull()?.problem)
        trim(bytes, 1..2)
        assertArrayEquals(original, bytes)
    }

    @Test
    fun `random animations trim to exactly the kept pictures for every range`() {
        val random = Random(42)
        var rebuilt = 0
        var copied = 0
        repeat(150) { round ->
            val bytes = randomGif(random)
            val source = facts(bytes)
            val all = pictures(bytes)
            for (first in source.frames.indices) for (last in first + 1..source.frames.lastIndex) {
                if ((first..last).count { source.delaysMs[it] > 0 } < 2) continue
                val result = trim(bytes, first..last)
                assertEquals(emptyList<GifTrimLoss>(), result.plan.losses.filterIsInstance<GifTrimLoss.ColourReduction>())
                val shown = pictures(result.output)
                for (k in shown.indices) assertArrayEquals(all[first + k], shown[k], "round $round range $first..$last frame $k")
                rebuilt += result.plan.rebuilt.size
                copied += result.plan.steps.size - result.plan.rebuilt.size
            }
        }
        assertTrue(rebuilt > 100 && copied > 1_000, "rebuilt $rebuilt, copied $copied")
    }

    private fun randomGif(random: Random): ByteArray {
        val w = 1 + random.nextInt(7)
        val h = 1 + random.nextInt(6)
        val fixture = GifFixture(w, h, IntArray(4) { random.nextInt(0x1000000) })
        if (random.nextBoolean()) fixture.loop(random.nextInt(3))
        repeat(2 + random.nextInt(6)) {
            val fw = 1 + random.nextInt(w)
            val fh = 1 + random.nextInt(h)
            val local = if (random.nextInt(3) == 0) IntArray(4) { random.nextInt(0x1000000) } else null
            fixture.frame(random.nextInt(w - fw + 1), random.nextInt(h - fh + 1), fw, fh, IntArray(fw * fh) { random.nextInt(4) },
                listOf(0, 1, 5, 10)[random.nextInt(4)], random.nextInt(4), if (random.nextBoolean()) random.nextInt(4) else -1,
                local, random.nextBoolean(), TestLzw.entries[random.nextInt(3)])
        }
        return fixture.bytes()
    }

    private class Trimmed(val plan: GifTrimPlan, val output: ByteArray)

    private fun trim(bytes: ByteArray, kept: IntRange): Trimmed {
        val source = GifBytes.of(bytes)
        val facts = GifTrim.read(source).getOrElse { throw AssertionError(it.toString()) }
        val plan = GifTrim.plan(source, facts, kept).getOrElse { throw AssertionError(it.toString()) }
        val out = ByteArrayOutputStream()
        assertEquals(plan.outputBytes, GifTrim.write(source, facts, plan, out).getOrElse { throw AssertionError(it.toString()) })
        val output = out.toByteArray()
        GifTrim.verify(source, facts, GifBytes.of(output), plan).onLeft { throw AssertionError(it.toString()) }
        return Trimmed(plan, output)
    }

    private fun verify(bytes: ByteArray, output: ByteArray, plan: GifTrimPlan): GifError {
        val source = GifBytes.of(bytes)
        val facts = GifTrim.read(source).getOrElse { throw AssertionError(it.toString()) }
        return GifTrim.verify(source, facts, GifBytes.of(output), plan).leftOrNull() ?: throw AssertionError("verified")
    }

    private fun planError(bytes: ByteArray, kept: IntRange): GifError {
        val source = GifBytes.of(bytes)
        return GifTrim.plan(source, facts(bytes), kept).leftOrNull() ?: throw AssertionError("planned")
    }

    private fun facts(bytes: ByteArray): GifFacts = GifTrim.read(GifBytes.of(bytes)).getOrElse { throw AssertionError(it.toString()) }

    private fun assertCopied(bytes: ByteArray, result: Trimmed, frames: IntRange) {
        val source = facts(bytes)
        for (index in frames) {
            val frame = source.frames[index]
            val start = if (frame.hasControl) frame.controlStart else frame.imageStart
            val piece = bytes.copyOfRange(start.toInt(), frame.imageEnd.toInt())
            assertTrue(indexOf(result.output, piece, 1) >= 0, "frame $index is copied byte for byte")
            assertTrue(result.plan.steps.single { it.source == index } is GifFrameStep.Copied)
        }
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray, occurrence: Int): Int {
        var seen = 0
        for (at in 0..haystack.size - needle.size) {
            if ((needle.indices).all { haystack[at + it] == needle[it] } && ++seen == occurrence) return at
        }
        return -1
    }
}
