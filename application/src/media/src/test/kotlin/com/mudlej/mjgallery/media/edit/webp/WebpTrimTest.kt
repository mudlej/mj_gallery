package com.mudlej.mjgallery.media.edit.webp

import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.media.privacy.readFully
import com.mudlej.mjgallery.media.webp.WebpCompositor
import com.mudlej.mjgallery.media.webp.WebpProblem
import java.io.File
import java.io.RandomAccessFile
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class WebpTrimTest {
    @TempDir lateinit var directory: File

    private val opaque = { color: Int -> { _: Int, _: Int -> color } }

    private fun full(color: Int, noBlend: Boolean = false) = FakeFrame(0, 0, 8, 6, noBlend = noBlend, pixels = opaque(color))

    private class Result(val source: WebpSource, val output: File, val written: WebpWritten) {
        val outputSource: WebpSource get() = FakeFrames.source(output)
    }

    private fun trim(webp: FakeWebp, kept: IntRange, metadata: EditMetadataPolicy = EditMetadataPolicy.KEEP): Result {
        val source = FakeFrames.source(webp.file(directory))
        val output = File(directory, "out-${kept.first}-${kept.last}-$metadata.webp")
        val written = RandomAccessFile(output, "rw").use { WebpTrim.write(source, kept, metadata, it.channel, FakeWebp.encoder) }
            .fold({ throw AssertionError("write failed: $it") }, { it })
        val result = Result(source, output, written)
        assertEquals(Unit, WebpTrim.verify(source, kept, metadata, result.outputSource).getOrNull(), "verify")
        return result
    }

    private fun frameBytes(source: WebpSource, index: Int): ByteArray =
        source.layout.frames[index].let { source.channel.readFully(it.start, it.length.toInt()) }

    @Test
    fun `keeping every frame writes the source again byte for byte`() {
        val webp = FakeWebp(8, 6, listOf(full(0xff112233.toInt()), FakeFrame(2, 2, 3, 3, pixels = opaque(0x80ffffff.toInt())),
            FakeFrame(4, 0, 2, 2, dispose = true, pixels = opaque(0xff00ff00.toInt()))), loop = 3)
        val result = trim(webp, 0..2)
        assertArrayEquals(webp.bytes(), result.output.readBytes())
        assertEquals(0, result.written.rebuilt)
    }

    @Test
    fun `a cut at a key frame copies every kept frame`() {
        val webp = FakeWebp(8, 6, listOf(full(0xff112233.toInt()), FakeFrame(2, 2, 3, 3, pixels = opaque(0x80ffffff.toInt())),
            full(0xff445566.toInt()), FakeFrame(0, 0, 2, 2, pixels = opaque(0x40000000))))
        val result = trim(webp, 2..3)
        assertEquals(0, result.written.rebuilt)
        val out = result.outputSource
        assertArrayEquals(frameBytes(result.source, 2), frameBytes(out, 0))
        assertArrayEquals(frameBytes(result.source, 3), frameBytes(out, 1))
    }

    @Test
    fun `a first kept frame that depends on dropped frames becomes one full frame and the rest is copied`() {
        val webp = FakeWebp(8, 6, listOf(full(0xff112233.toInt()), FakeFrame(2, 2, 3, 3, pixels = opaque(0x80ffffff.toInt())),
            FakeFrame(4, 0, 4, 2, pixels = opaque(0xff00ff00.toInt())), FakeFrame(0, 4, 8, 2, pixels = opaque(0x20ff0000))))
        val result = trim(webp, 1..3)
        assertEquals(1, result.written.rebuilt)
        val out = result.outputSource
        val first = out.facts.frames[0]
        assertEquals(listOf(0, 0, 8, 6, 1), listOf(first.x, first.y, first.width, first.height, if (first.noBlend) 1 else 0))
        assertArrayEquals(frameBytes(result.source, 2), frameBytes(out, 1))
        assertArrayEquals(frameBytes(result.source, 3), frameBytes(out, 2))
        assertEquals(result.source.facts.frames.drop(1).map { it.durationMs }, out.facts.frames.map { it.durationMs })
    }

    @Test
    fun `frames drawn over a dropped frame's cleared rectangle are rewritten until the canvases agree`() {
        val webp = FakeWebp(8, 6, listOf(
            full(0xff112233.toInt(), noBlend = true),
            FakeFrame(0, 0, 4, 4, dispose = true, pixels = opaque(0xffaa0000.toInt())),
            FakeFrame(2, 2, 4, 2, pixels = opaque(0x80ffffff.toInt())),
            FakeFrame(6, 4, 2, 2, pixels = opaque(0xff00ff00.toInt())),
            FakeFrame(0, 0, 8, 6, noBlend = true, pixels = { x, _ -> 0xff000000.toInt() or x }),
            FakeFrame(2, 2, 2, 2, pixels = opaque(0x40ffff00)),
        ))
        for (start in 1..5) trim(webp, start..5)
    }

    @Test
    fun `random animations trim to the source's pictures for every cut`() {
        val random = Random(11)
        repeat(12) { round ->
            val frames = List(10) { index ->
                if (index == 0) full(0xff000000.toInt() or random.nextInt(0x1000000)) else {
                    val x = random.nextInt(0, 4) * 2
                    val y = random.nextInt(0, 3) * 2
                    val w = random.nextInt(1, 8 - x + 1)
                    val h = random.nextInt(1, 6 - y + 1)
                    val colors = IntArray(w * h) { (random.nextInt(0, 4) * 85 shl 24) or random.nextInt(0x1000000) }
                    FakeFrame(x, y, w, h, durationMs = random.nextInt(0, 200), dispose = random.nextBoolean(), noBlend = random.nextInt(3) == 0,
                        pixels = { px, py -> colors[py * w + px] })
                }
            }
            val webp = FakeWebp(8, 6, frames, loop = round)
            val first = random.nextInt(0, 9)
            trim(webp, first..random.nextInt(first, 10))
        }
    }

    @Test
    fun `metadata is kept or removed as asked and the colour profile always stays`() {
        val webp = FakeWebp(8, 6, listOf(full(0xff112233.toInt()), FakeFrame(0, 0, 2, 2, pixels = opaque(0xffffffff.toInt()), extra = byteArrayOf(9))),
            before = listOf("ICCP" to ByteArray(13) { it.toByte() }, "ABCD" to byteArrayOf(1, 2)),
            after = listOf("EXIF" to ByteArray(20) { 7 }, "XMP " to "<x/>".toByteArray()))
        val kept = trim(webp, 0..1, EditMetadataPolicy.KEEP).outputSource
        assertEquals(listOf("ICCP", "ABCD", "ANIM", "EXIF", "XMP "), kept.layout.metadata.map { it.id })
        val removed = trim(webp, 0..1, EditMetadataPolicy.REMOVE).outputSource
        assertEquals(listOf("ICCP", "ANIM"), removed.layout.metadata.map { it.id })
        val frame = removed.layout.frames[1]
        assertEquals(listOf("VP8L"), WebpLayout.walk(removed.channel, frame.dataStart + 16, frame.dataStart + frame.size).map { it.id })
        val flags = removed.channel.readFully(removed.layout.vp8x.dataStart, 1)[0].toInt()
        assertEquals(0x20 or 0x02, flags and 0x3e)
    }

    @Test
    fun `an output that differs from the source fails the check`() {
        val webp = FakeWebp(8, 6, listOf(full(0xff112233.toInt()), FakeFrame(2, 2, 2, 2, pixels = opaque(0xffffffff.toInt())),
            FakeFrame(0, 0, 2, 2, pixels = opaque(0xff000000.toInt()))))
        val result = trim(webp, 1..2)
        val bytes = result.output.readBytes()
        val last = result.outputSource.layout.frames.last()
        bytes[(last.end - 2).toInt()] = 0x7f
        val broken = File(directory, "broken.webp").apply { writeBytes(bytes) }
        assertEquals(WebpProblem.MISMATCH, WebpTrim.verify(result.source, 1..2, EditMetadataPolicy.KEEP, FakeFrames.source(broken)).leftOrNull()?.problem)
        assertEquals(WebpProblem.MISMATCH, WebpTrim.verify(result.source, 0..1, EditMetadataPolicy.KEEP, result.outputSource).leftOrNull()?.problem)
    }

    @Test
    fun `the pictures of the trimmed file are the source's kept pictures`() {
        val webp = FakeWebp(8, 6, listOf(full(0xff112233.toInt()), FakeFrame(2, 2, 3, 3, dispose = true, pixels = opaque(0x80ffffff.toInt())),
            FakeFrame(0, 0, 4, 4, pixels = opaque(0x40ff0000))))
        val result = trim(webp, 2..2)
        val source = WebpCompositor(result.source.frames).picture(2)!!.copyOf()
        val output = WebpCompositor(result.outputSource.frames).picture(0)!!
        assertTrue(com.mudlej.mjgallery.media.webp.samePicture(source, output))
    }
}
