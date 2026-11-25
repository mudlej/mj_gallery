package com.mudlej.mjgallery.media.webp

import android.os.ParcelFileDescriptor
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.media.edit.ListedFrames
import java.io.Closeable

enum class WebpProblem { UNREADABLE, MALFORMED, UNSUPPORTED, TOO_LARGE, NOT_ANIMATED, NO_MEMORY, MISMATCH }

data class WebpError(val problem: WebpProblem, val detail: String)

data class WebpLimits(
    val maxBytes: Long = 32L * 1024 * 1024,
    val maxFrames: Int = 10_000,
    val maxDimension: Int = 16_384,
    val maxCanvasPixels: Int = 2_073_600,
    val maxDecodedPixels: Long = 500_000_000L,
)

class WebpFrameInfo(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val durationMs: Int,
    val disposeToBackground: Boolean,
    val noBlend: Boolean,
    val hasAlpha: Boolean,
    val fragmentOffset: Long,
    val fragmentSize: Int,
) {
    fun covers(canvasWidth: Int, canvasHeight: Int): Boolean = x == 0 && y == 0 && width == canvasWidth && height == canvasHeight
}

class WebpFacts(
    val width: Int,
    val height: Int,
    val loopCount: Int,
    val background: Int,
    val flags: Int,
    val frames: List<WebpFrameInfo>,
) {
    val animated: Boolean get() = flags and ANIMATION_FLAG != 0
    val canvasPixels: Int get() = width * height
    val maxFramePixels: Long = frames.maxOf { it.width.toLong() * it.height }
    val decodedPixels: Long = frames.sumOf { it.width.toLong() * it.height }

    val keyFrames: BooleanArray = BooleanArray(frames.size).also { keys ->
        frames.forEachIndexed { index, frame ->
            keys[index] = isKeyFrame(frame, frames.getOrNull(index - 1), index > 0 && keys[index - 1], width, height)
        }
    }

    val delaysMs: LongArray = frames.map { it.durationMs.toLong() }.toLongArray().let { raw ->
        if (raw.size > 1 && raw.all { it == 0L }) LongArray(raw.size) { DEFAULT_FRAME_MS } else raw
    }

    val timeline: ListedFrames? get() = ListedFrames.fromDelays(delaysMs)

    val totalPlays: Long? get() = if (loopCount == 0) null else loopCount.toLong()

    companion object {
        const val ANIMATION_FLAG = 0x02
        const val XMP_FLAG = 0x04
        const val EXIF_FLAG = 0x08
        const val ALPHA_FLAG = 0x10
        const val ICC_FLAG = 0x20
        private const val DEFAULT_FRAME_MS = 100L
    }
}

interface WebpFrames {
    val facts: WebpFacts

    fun decode(index: Int, canvas: IntArray): Boolean
}

class WebpAnimation private constructor(private var handle: Long, override val facts: WebpFacts) : WebpFrames, Closeable {
    @Synchronized
    override fun decode(index: Int, canvas: IntArray): Boolean {
        check(handle != 0L) { "Closed" }
        return WebpNative.decode(handle, index, canvas, facts.width, facts.height)
    }

    @Synchronized
    override fun close() {
        if (handle == 0L) return
        WebpNative.close(handle)
        handle = 0
    }

    companion object {
        fun open(descriptor: ParcelFileDescriptor, limits: WebpLimits = WebpLimits()): Either<WebpError, WebpAnimation> {
            val length = descriptor.statSize
            if (length <= 0) return WebpError(WebpProblem.UNREADABLE, "No size").left()
            if (length > limits.maxBytes) return WebpError(WebpProblem.TOO_LARGE, "$length bytes").left()
            val info = IntArray(WebpNative.INFO_FIELDS)
            val handle = try {
                WebpNative.open(descriptor.fd, length, info)
            } catch (_: LinkageError) {
                return WebpError(WebpProblem.UNSUPPORTED, "No native decoder").left()
            }
            if (handle == 0L) {
                val problem = when (info[0]) {
                    WebpNative.MALFORMED -> WebpProblem.MALFORMED
                    WebpNative.NO_MEMORY -> WebpProblem.NO_MEMORY
                    else -> WebpProblem.UNREADABLE
                }
                return WebpError(problem, "Native open ${info[0]}").left()
            }
            var accepted = false
            try {
                val width = info[1]
                val height = info[2]
                val count = info[3]
                if (width > limits.maxDimension || height > limits.maxDimension || width.toLong() * height > limits.maxCanvasPixels) {
                    return WebpError(WebpProblem.TOO_LARGE, "Canvas ${width}x$height").left()
                }
                if (count <= 0) return WebpError(WebpProblem.MALFORMED, "No frames").left()
                if (count > limits.maxFrames) return WebpError(WebpProblem.TOO_LARGE, "$count frames").left()
                val fields = IntArray(count * WebpNative.FRAME_FIELDS)
                if (!WebpNative.frames(handle, fields)) return WebpError(WebpProblem.MALFORMED, "Frames").left()
                val frames = List(count) { index ->
                    val at = index * WebpNative.FRAME_FIELDS
                    WebpFrameInfo(fields[at], fields[at + 1], fields[at + 2], fields[at + 3], fields[at + 4], fields[at + 5] != 0,
                        fields[at + 6] != 0, fields[at + 7] != 0, fields[at + 8].toLong() and 0xffffffffL, fields[at + 9])
                }
                val facts = WebpFacts(width, height, info[4], info[5], info[6], frames)
                if (facts.decodedPixels > limits.maxDecodedPixels) {
                    return WebpError(WebpProblem.TOO_LARGE, "${facts.decodedPixels} decoded pixels").left()
                }
                accepted = true
                return WebpAnimation(handle, facts).right()
            } finally {
                if (!accepted) WebpNative.close(handle)
            }
        }
    }
}
