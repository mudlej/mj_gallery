package com.mudlej.mjgallery.media.edit.gif

import com.mudlej.mjgallery.media.edit.ListedFrames
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

interface GifBytes {
    val size: Long

    fun read(position: Long, target: ByteArray, offset: Int, length: Int)

    companion object {
        fun of(bytes: ByteArray): GifBytes = ArrayBytes(bytes)

        fun of(channel: FileChannel): GifBytes = ChannelBytes(channel)
    }
}

private class ArrayBytes(private val bytes: ByteArray) : GifBytes {
    override val size: Long get() = bytes.size.toLong()

    override fun read(position: Long, target: ByteArray, offset: Int, length: Int) {
        if (position < 0 || length < 0 || position + length > bytes.size) throw IOException("Read past the end")
        System.arraycopy(bytes, position.toInt(), target, offset, length)
    }
}

private class ChannelBytes(private val channel: FileChannel) : GifBytes {
    override val size: Long = channel.size()

    override fun read(position: Long, target: ByteArray, offset: Int, length: Int) {
        if (position < 0 || length < 0 || position + length > size) throw IOException("Read past the end")
        val buffer = ByteBuffer.wrap(target, offset, length)
        var at = position
        while (buffer.hasRemaining()) {
            val read = channel.read(buffer, at)
            if (read < 0) throw IOException("Read past the end")
            at += read
        }
    }
}

data class GifLimits(
    val maxBytes: Long = 32L * 1024 * 1024,
    val maxFrames: Int = 10_000,
    val maxDimension: Int = 16_384,
    val maxCanvasPixels: Int = 2_073_600,
    val maxDecodedPixels: Long = 500_000_000L,
)

enum class GifProblem { UNREADABLE, MALFORMED, UNSUPPORTED, TOO_LARGE, NOT_ANIMATED, OUT_OF_RANGE, UNWRITABLE, MISMATCH }

data class GifError(val problem: GifProblem, val detail: String)

enum class GifDisposal { UNSPECIFIED, KEEP, BACKGROUND, PREVIOUS }

class GifFrame internal constructor(
    val index: Int,
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
    val interlaced: Boolean,
    val localColors: Int,
    val disposal: GifDisposal,
    val delayCs: Int,
    val transparentIndex: Int,
    internal val controlStart: Long,
    internal val controlEnd: Long,
    internal val imageStart: Long,
    internal val imageEnd: Long,
    internal val minCodeSize: Int,
    internal val dataStart: Long,
) {
    val pixels: Int get() = width * height
    val hasControl: Boolean get() = controlStart >= 0
    internal val localTableStart: Long get() = imageStart + 10
}

data class GifExtras(
    val comments: Int = 0,
    val plainTexts: Int = 0,
    val applications: List<String> = emptyList(),
    val otherExtensions: Int = 0,
) {
    val any: Boolean get() = comments + plainTexts + otherExtensions > 0 || applications.isNotEmpty()
}

class GifFacts internal constructor(
    val version: String,
    val width: Int,
    val height: Int,
    val globalColors: Int,
    val frames: List<GifFrame>,
    val loopRepeats: Int?,
    val extras: GifExtras,
    internal val headerEnd: Long,
    internal val loopStart: Long,
    internal val loopEnd: Long,
    internal val decodedPixels: Long,
) {
    val canvasPixels: Int get() = width * height

    val delaysMs: LongArray = frames.map { it.delayCs * 10L }.toLongArray().let { raw ->
        if (raw.size > 1 && raw.all { it == 0L }) LongArray(raw.size) { DEFAULT_FRAME_MS } else raw
    }

    val timeline: ListedFrames? get() = ListedFrames.fromDelays(delaysMs)

    private companion object {
        const val DEFAULT_FRAME_MS = 100L
    }
}
