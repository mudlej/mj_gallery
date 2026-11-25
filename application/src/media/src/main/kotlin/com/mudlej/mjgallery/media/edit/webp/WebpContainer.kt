package com.mudlej.mjgallery.media.edit.webp

import com.mudlej.mjgallery.media.privacy.readFully
import com.mudlej.mjgallery.media.webp.WebpFacts
import com.mudlej.mjgallery.media.webp.WebpFrameInfo
import java.io.IOException
import java.nio.channels.FileChannel

internal class RiffChunk(val id: String, val start: Long, val size: Long) {
    val dataStart: Long get() = start + 8
    val end: Long get() = dataStart + size + (size and 1)
    val length: Long get() = end - start
}

internal class WebpMalformed(message: String) : IOException(message)

internal class WebpLayout(val chunks: List<RiffChunk>) {
    val vp8x: RiffChunk = chunks.first()
    val frames: List<RiffChunk> = chunks.filter { it.id == ANMF }
    private val firstFrame = chunks.indexOfFirst { it.id == ANMF }
    val before: List<RiffChunk> = chunks.subList(1, firstFrame).filter { it.id != ANMF }
    val after: List<RiffChunk> = chunks.drop(firstFrame).filter { it.id != ANMF }
    val metadata: List<RiffChunk> get() = before + after

    companion object {
        const val ANMF = "ANMF"
        const val ANIM = "ANIM"
        const val ICCP = "ICCP"
        const val EXIF = "EXIF"
        const val XMP = "XMP "
        const val VP8L = "VP8L"
        val FRAME_DATA = setOf("ALPH", "VP8 ", VP8L)
        const val FRAME_HEADER = 16

        fun read(channel: FileChannel): WebpLayout {
            val size = channel.size()
            if (size < 12) throw WebpMalformed("Not a WebP")
            val head = channel.readFully(0, 12)
            if (fourCc(head, 0) != "RIFF" || fourCc(head, 8) != "WEBP") throw WebpMalformed("Not a WebP")
            if (u32(head, 4) + 8 != size) throw WebpMalformed("RIFF size differs from the file")
            val chunks = walk(channel, 12, size)
            val first = chunks.firstOrNull() ?: throw WebpMalformed("Empty")
            if (first.id != "VP8X" || first.size != 10L) throw WebpMalformed("No VP8X")
            if (chunks.count { it.id == ANIM } != 1 || chunks.none { it.id == ANMF }) throw WebpMalformed("Not animated")
            if (chunks.drop(1).any { it.id == "VP8X" || it.id == "VP8 " || it.id == VP8L || it.id == "ALPH" }) {
                throw WebpMalformed("Still image data in an animation")
            }
            if (chunks.indexOfFirst { it.id == ANIM } > chunks.indexOfFirst { it.id == ANMF }) throw WebpMalformed("ANIM after frames")
            chunks.filter { it.id == ANMF }.forEach { frame ->
                if (frame.size < FRAME_HEADER) throw WebpMalformed("Short ANMF")
                walk(channel, frame.dataStart + FRAME_HEADER, frame.dataStart + frame.size)
            }
            return WebpLayout(chunks)
        }

        fun walk(channel: FileChannel, from: Long, to: Long): List<RiffChunk> {
            val chunks = ArrayList<RiffChunk>()
            var at = from
            while (at < to) {
                if (to - at < 8) throw WebpMalformed("Truncated chunk at $at")
                val header = channel.readFully(at, 8)
                val chunk = RiffChunk(fourCc(header, 0), at, u32(header, 4))
                if (chunk.end > to) throw WebpMalformed("Truncated ${chunk.id}")
                chunks += chunk
                at = chunk.end
            }
            return chunks
        }

        fun fourCc(bytes: ByteArray, at: Int) = String(bytes, at, 4, Charsets.US_ASCII)

        fun u24(bytes: ByteArray, at: Int): Int =
            (bytes[at].toInt() and 0xff) or ((bytes[at + 1].toInt() and 0xff) shl 8) or ((bytes[at + 2].toInt() and 0xff) shl 16)

        fun u32(bytes: ByteArray, at: Int): Long = u24(bytes, at).toLong() or ((bytes[at + 3].toLong() and 0xff) shl 24)
    }
}

internal class AnmfHeader(val bytes: ByteArray) {
    val x: Int get() = WebpLayout.u24(bytes, 0) * 2
    val y: Int get() = WebpLayout.u24(bytes, 3) * 2
    val width: Int get() = WebpLayout.u24(bytes, 6) + 1
    val height: Int get() = WebpLayout.u24(bytes, 9) + 1
    val durationMs: Int get() = WebpLayout.u24(bytes, 12)
    val disposeToBackground: Boolean get() = bytes[15].toInt() and 1 != 0
    val noBlend: Boolean get() = bytes[15].toInt() and 2 != 0

    fun matches(frame: WebpFrameInfo): Boolean = x == frame.x && y == frame.y && width == frame.width &&
        height == frame.height && durationMs == frame.durationMs && disposeToBackground == frame.disposeToBackground &&
        noBlend == frame.noBlend

    companion object {
        fun read(channel: FileChannel, frame: RiffChunk) = AnmfHeader(channel.readFully(frame.dataStart, WebpLayout.FRAME_HEADER))

        fun of(frame: WebpFrameInfo): AnmfHeader {
            val bytes = ByteArray(WebpLayout.FRAME_HEADER)
            fun put(at: Int, value: Int) {
                bytes[at] = value.toByte()
                bytes[at + 1] = (value ushr 8).toByte()
                bytes[at + 2] = (value ushr 16).toByte()
            }
            put(0, frame.x / 2)
            put(3, frame.y / 2)
            put(6, frame.width - 1)
            put(9, frame.height - 1)
            put(12, frame.durationMs)
            bytes[15] = ((if (frame.noBlend) 2 else 0) or (if (frame.disposeToBackground) 1 else 0)).toByte()
            return AnmfHeader(bytes)
        }
    }
}

internal fun WebpLayout.agrees(channel: FileChannel, facts: WebpFacts): Boolean {
    if (frames.size != facts.frames.size || !facts.animated) return false
    if (WebpLayout.u24(channel.readFully(vp8x.dataStart + 4, 6), 0) + 1 != facts.width) return false
    if (WebpLayout.u24(channel.readFully(vp8x.dataStart + 7, 3), 0) + 1 != facts.height) return false
    return frames.zip(facts.frames).all { (chunk, frame) ->
        AnmfHeader.read(channel, chunk).matches(frame) && frame.fragmentOffset == chunk.dataStart + WebpLayout.FRAME_HEADER
    }
}
