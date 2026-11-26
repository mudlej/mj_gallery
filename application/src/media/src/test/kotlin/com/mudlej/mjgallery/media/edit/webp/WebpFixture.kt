package com.mudlej.mjgallery.media.edit.webp

import com.mudlej.mjgallery.media.privacy.readFully
import com.mudlej.mjgallery.media.webp.WebpFacts
import com.mudlej.mjgallery.media.webp.WebpFrameInfo
import com.mudlej.mjgallery.media.webp.WebpFrames
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

internal class FakeFrame(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val durationMs: Int = 100,
    val dispose: Boolean = false,
    val noBlend: Boolean = false,
    val pixels: (Int, Int) -> Int,
    val extra: ByteArray? = null,
)

internal class FakeWebp(
    val width: Int,
    val height: Int,
    val frames: List<FakeFrame>,
    val loop: Int = 0,
    val background: Int = 0xff336699.toInt(),
    val before: List<Pair<String, ByteArray>> = emptyList(),
    val after: List<Pair<String, ByteArray>> = emptyList(),
) {
    fun bytes(): ByteArray {
        val body = ByteArrayOutputStream()
        val alpha = frames.any { frame -> (0 until frame.width * frame.height).any { frame.pixels(it % frame.width, it / frame.width) ushr 24 != 0xff } }
        var flags = WebpFacts.ANIMATION_FLAG or (if (alpha) WebpFacts.ALPHA_FLAG else 0)
        (before + after).forEach { (id, _) ->
            flags = flags or when (id) {
                "ICCP" -> WebpFacts.ICC_FLAG
                "EXIF" -> WebpFacts.EXIF_FLAG
                "XMP " -> WebpFacts.XMP_FLAG
                else -> 0
            }
        }
        body.write(chunk("VP8X", byteArrayOf(flags.toByte(), 0, 0, 0) + u24(width - 1) + u24(height - 1)))
        before.forEach { (id, data) -> body.write(chunk(id, data)) }
        body.write(chunk("ANIM", le32(background.toLong()) + byteArrayOf(loop.toByte(), (loop ushr 8).toByte())))
        frames.forEach { frame ->
            val header = AnmfHeader.of(WebpFrameInfo(frame.x, frame.y, frame.width, frame.height, frame.durationMs, frame.dispose,
                frame.noBlend, false, 0, 0)).bytes
            val pixels = IntArray(frame.width * frame.height) { frame.pixels(it % frame.width, it / frame.width) }
            body.write(chunk("ANMF", header + fakeLossless(pixels, frame.width, frame.height) + (frame.extra?.let { chunk("ABCD", it) } ?: ByteArray(0))))
        }
        after.forEach { (id, data) -> body.write(chunk(id, data)) }
        val payload = body.toByteArray()
        return "RIFF".ascii() + le32(payload.size + 4L) + "WEBP".ascii() + payload
    }

    fun file(directory: File, name: String = "source.webp"): File = File(directory, name).apply { writeBytes(bytes()) }

    companion object {
        fun chunk(id: String, data: ByteArray): ByteArray = id.ascii() + le32(data.size.toLong()) + data + (if (data.size % 2 == 1) ByteArray(1) else ByteArray(0))

        fun fakeLossless(pixels: IntArray, width: Int, height: Int): ByteArray {
            val buffer = ByteBuffer.allocate(8 + pixels.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            buffer.putInt(width).putInt(height)
            pixels.forEach(buffer::putInt)
            return chunk("VP8L", buffer.array())
        }

        val encoder: (IntArray, Int, Int) -> ByteArray? = { pixels, width, height ->
            val bitstream = fakeLossless(pixels, width, height)
            "RIFF".ascii() + le32(bitstream.size + 4L) + "WEBP".ascii() + bitstream
        }

        private fun String.ascii() = toByteArray(Charsets.US_ASCII)
        private fun u24(value: Int) = byteArrayOf(value.toByte(), (value ushr 8).toByte(), (value ushr 16).toByte())
        private fun le32(value: Long) = byteArrayOf(value.toByte(), (value ushr 8).toByte(), (value ushr 16).toByte(), (value ushr 24).toByte())
    }
}

internal class FakeFrames(private val channel: FileChannel, layout: WebpLayout) : WebpFrames {
    private val payloads = layout.frames.map { frame ->
        val data = WebpLayout.walk(channel, frame.dataStart + WebpLayout.FRAME_HEADER, frame.dataStart + frame.size).first { it.id == "VP8L" }
        ByteBuffer.wrap(channel.readFully(data.dataStart, data.size.toInt())).order(ByteOrder.LITTLE_ENDIAN)
    }

    override val facts: WebpFacts = run {
        val vp8x = channel.readFully(layout.vp8x.dataStart, 10)
        val anim = layout.chunks.first { it.id == "ANIM" }.let { channel.readFully(it.dataStart, 6) }
        val frames = layout.frames.mapIndexed { index, chunk ->
            val header = AnmfHeader.read(channel, chunk)
            val payload = payloads[index]
            val pixels = (0 until header.width * header.height).map { payload.getInt(8 + it * 4) }
            WebpFrameInfo(header.x, header.y, header.width, header.height, header.durationMs, header.disposeToBackground, header.noBlend,
                pixels.any { it ushr 24 != 0xff }, chunk.dataStart + WebpLayout.FRAME_HEADER, 0)
        }
        WebpFacts(WebpLayout.u24(vp8x, 4) + 1, WebpLayout.u24(vp8x, 7) + 1, (anim[4].toInt() and 0xff) or ((anim[5].toInt() and 0xff) shl 8),
            WebpLayout.u32(anim, 0).toInt(), vp8x[0].toInt() and 0xff, frames)
    }

    var decodes = 0
        private set

    override fun decode(index: Int, canvas: IntArray): Boolean {
        decodes++
        val frame = facts.frames[index]
        val payload = payloads[index]
        if (payload.getInt(0) != frame.width || payload.getInt(4) != frame.height) return false
        for (row in 0 until frame.height) for (column in 0 until frame.width) {
            canvas[(frame.y + row) * facts.width + frame.x + column] = payload.getInt(8 + (row * frame.width + column) * 4)
        }
        return true
    }

    companion object {
        fun source(file: File): WebpSource {
            val channel = RandomAccessFile(file, "r").channel
            val layout = WebpLayout.read(channel)
            return WebpSource(channel, layout, FakeFrames(channel, layout))
        }
    }
}
