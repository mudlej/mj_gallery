package com.mudlej.mjgallery.media.edit.gif

import arrow.core.getOrElse
import java.io.ByteArrayOutputStream
import java.lang.management.ManagementFactory
import java.lang.management.MemoryType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GifTrimMeasurementTest {
    private val size = 480
    private val grey = IntArray(256) { 0x010101 * it }

    @Test
    fun `full frames are copied without decoding the cut`() {
        val fixture = GifFixture(size, size, grey).loop(0)
        repeat(500) { frame -> fixture.frame(0, 0, size, size, IntArray(size * size) { (it % size + it / size + frame) and 0xff }, 4, 1, lzw = TestLzw.ENGINE) }
        val result = measure("full frames", fixture.bytes(), 100..499)
        assertEquals(emptyList<Int>(), result.rebuilt)
    }

    @Test
    fun `changed boxes over a background rebuild one first frame`() {
        val fixture = GifFixture(size, size, grey).loop(0)
            .frame(0, 0, size, size, IntArray(size * size) { (it % size + it / size) and 0xff }, 4, 1, lzw = TestLzw.ENGINE)
        repeat(499) { frame ->
            val x = (frame * 7) % (size - 120)
            val y = (frame * 3) % (size - 120)
            fixture.frame(x, y, 120, 120, IntArray(120 * 120) { (it * 3 + frame) and 0xff }, 4, 1, lzw = TestLzw.ENGINE)
        }
        val result = measure("changed boxes", fixture.bytes(), 100..499)
        assertEquals(listOf(100), result.rebuilt)
        assertEquals(emptyList<GifTrimLoss>(), result.losses)
    }

    @Test
    fun `sprites restored to previous over a dropped background rebuild every kept frame`() {
        val fixture = GifFixture(size, size, grey).loop(0)
            .frame(0, 0, size, size, IntArray(size * size) { (it % size + it / size) and 0xff }, 4, 1, lzw = TestLzw.ENGINE)
        repeat(499) { frame ->
            val x = (frame * 7) % (size - 120)
            val y = (frame * 3) % (size - 120)
            fixture.frame(x, y, 120, 120, IntArray(120 * 120) { (it * 3 + frame) and 0xff }, 4, 3, lzw = TestLzw.ENGINE)
        }
        val result = measure("restored sprites", fixture.bytes(), 100..499)
        assertEquals(400, result.rebuilt.size)
        assertEquals(emptyList<GifTrimLoss>(), result.losses)
    }

    private fun measure(name: String, bytes: ByteArray, kept: IntRange): GifTrimPlan {
        val pools = ManagementFactory.getMemoryPoolMXBeans().filter { it.type == MemoryType.HEAP }
        System.gc()
        val baseline = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }
        pools.forEach { it.resetPeakUsage() }
        val source = GifBytes.of(bytes)
        val start = System.nanoTime()
        val facts = GifTrim.read(source).getOrElse { throw AssertionError(it) }
        val read = System.nanoTime()
        val plan = GifTrim.plan(source, facts, kept).getOrElse { throw AssertionError(it) }
        val planned = System.nanoTime()
        val out = ByteArrayOutputStream(bytes.size)
        GifTrim.write(source, facts, plan, out).getOrElse { throw AssertionError(it) }
        val written = System.nanoTime()
        GifTrim.verify(source, facts, GifBytes.of(out.toByteArray()), plan).getOrElse { throw AssertionError(it) }
        val verified = System.nanoTime()
        val peak = pools.sumOf { it.peakUsage.used }
        println("GIF trim [$name] source ${bytes.size / 1024} KiB, output ${out.size() / 1024} KiB, rebuilt ${plan.rebuilt.size}: " +
            "read ${(read - start) / 1_000_000} ms, plan ${(planned - read) / 1_000_000} ms, write ${(written - planned) / 1_000_000} ms, " +
            "verify ${(verified - written) / 1_000_000} ms; heap before ${baseline / 1048576} MiB, peak of heap pools ${peak / 1048576} MiB")
        assertTrue(out.size() > 0)
        return plan
    }
}
