package com.mudlej.mjgallery.media.edit.gif

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import java.io.IOException

internal class GifFault(val error: GifError) : RuntimeException(error.detail, null, false, false)

internal fun fault(problem: GifProblem, detail: String): Nothing = throw GifFault(GifError(problem, detail))

internal inline fun <T> guarded(block: () -> T): Either<GifError, T> = try {
    block().right()
} catch (failure: GifFault) {
    failure.error.left()
} catch (failure: IOException) {
    GifError(GifProblem.UNREADABLE, failure.message ?: "Read failed").left()
}

internal class GifCursor(private val bytes: GifBytes, start: Long, private val limit: Long = bytes.size, private val capped: Boolean = false) {
    private val window = ByteArray(minOf(WINDOW.toLong(), limit - start).coerceIn(1, WINDOW.toLong()).toInt())
    private var windowStart = 0L
    private var windowLength = 0
    var position: Long = start
        private set

    fun byte(): Int {
        val offset = position - windowStart
        if (offset < 0 || offset >= windowLength) fill()
        val value = window[(position - windowStart).toInt()].toInt() and 0xff
        position++
        return value
    }

    fun word(): Int = byte() or (byte() shl 8)

    fun skip(count: Int) {
        if (count < 0 || count > limit - position) truncated()
        position += count
    }

    fun text(length: Int): String = buildString { repeat(length) { append(byte().toChar()) } }

    private fun fill() {
        if (position >= limit) truncated()
        val length = minOf(window.size.toLong(), limit - position).toInt()
        bytes.read(position, window, 0, length)
        windowStart = position
        windowLength = length
    }

    private fun truncated(): Nothing =
        if (capped) fault(GifProblem.TOO_LARGE, "Larger than $limit bytes")
        else fault(GifProblem.MALFORMED, "The file ends at $position before the GIF does")

    private companion object {
        const val WINDOW = 64 * 1024
    }
}

internal class GifReader(private val bytes: GifBytes, private val limits: GifLimits) {
    private val cursor = GifCursor(bytes, 0, minOf(bytes.size, limits.maxBytes), bytes.size > limits.maxBytes)

    fun read(): GifFacts {
        val version = cursor.text(6)
        supported(version == "GIF87a" || version == "GIF89a", "Not a GIF")
        val width = cursor.word()
        val height = cursor.word()
        malformed(width > 0 && height > 0, "Empty logical screen")
        tooLarge(width <= limits.maxDimension && height <= limits.maxDimension, "Canvas $width×$height")
        tooLarge(width.toLong() * height <= limits.maxCanvasPixels, "Canvas $width×$height")
        val screenFlags = cursor.byte()
        val background = cursor.byte()
        cursor.byte()
        val globalColors = tableSize(screenFlags)
        if (globalColors > 0) supported(background < globalColors, "Background index outside the colour table")
        skip(globalColors * 3)
        val headerEnd = cursor.position
        val frames = ArrayList<GifFrame>()
        var control: Control? = null
        var loop: Loop? = null
        var comments = 0
        var plainTexts = 0
        var others = 0
        val applications = ArrayList<String>()
        var cycleMs = 0L
        var decoded = 0L
        while (true) {
            val start = cursor.position
            when (cursor.byte()) {
                IMAGE -> {
                    tooLarge(frames.size < limits.maxFrames, "More than ${limits.maxFrames} frames")
                    val frame = image(frames.size, start, width, height, globalColors, control)
                    decoded += frame.pixels
                    tooLarge(decoded <= limits.maxDecodedPixels, "More than ${limits.maxDecodedPixels} decoded pixels")
                    cycleMs += frame.delayCs * 10L
                    tooLarge(cycleMs <= Int.MAX_VALUE, "Cycle longer than ${Int.MAX_VALUE} ms")
                    frames += frame
                    control = null
                }
                EXTENSION -> when (cursor.byte()) {
                    CONTROL -> control = control(start)
                    APPLICATION -> {
                        supported(cursor.byte() == 11, "Application extension of the wrong size")
                        val name = cursor.text(11)
                        if (name == "NETSCAPE2.0" || name == "ANIMEXTS1.0") {
                            supported(cursor.byte() == 3 && cursor.byte() == 1, "Loop extension without a loop count")
                            val repeats = cursor.word()
                            supported(cursor.byte() == 0, "Loop extension with extra data")
                            supported(loop == null || loop.repeats == repeats, "Two different loop counts")
                            if (loop == null) loop = Loop(repeats, start, cursor.position)
                        } else {
                            subBlocks()
                            applications += name
                        }
                    }
                    COMMENT -> { subBlocks(); comments++ }
                    PLAIN_TEXT -> { subBlocks(); plainTexts++ }
                    else -> { subBlocks(); others++ }
                }
                TRAILER -> {
                    malformed(frames.isNotEmpty(), "No image")
                    return GifFacts(version, width, height, globalColors, frames, loop?.repeats,
                        GifExtras(comments, plainTexts, applications, others), headerEnd, loop?.start ?: -1, loop?.end ?: -1, decoded)
                }
                else -> malformed(false, "Unknown block at $start")
            }
        }
    }

    private class Control(val start: Long, val end: Long, val disposal: GifDisposal, val delayCs: Int, val transparent: Int)

    private class Loop(val repeats: Int, val start: Long, val end: Long)

    private fun control(start: Long): Control {
        supported(cursor.byte() == 4, "Graphic control of the wrong size")
        val flags = cursor.byte()
        supported(flags and 0xe2 == 0, "Graphic control asks for user input or reserved bits")
        val disposal = (flags shr 2) and 7
        supported(disposal <= 3, "Reserved disposal method $disposal")
        val delay = cursor.word()
        val transparent = cursor.byte()
        supported(cursor.byte() == 0, "Graphic control with extra data")
        return Control(start, cursor.position, GifDisposal.entries[disposal], delay, if (flags and 1 != 0) transparent else -1)
    }

    private fun image(index: Int, start: Long, canvasWidth: Int, canvasHeight: Int, globalColors: Int, control: Control?): GifFrame {
        val left = cursor.word()
        val top = cursor.word()
        val width = cursor.word()
        val height = cursor.word()
        malformed(width > 0 && height > 0, "Empty frame $index")
        supported(left + width <= canvasWidth && top + height <= canvasHeight, "Frame $index outside the canvas")
        val flags = cursor.byte()
        val localColors = tableSize(flags)
        val colors = if (localColors > 0) localColors else globalColors
        supported(colors > 0, "Frame $index without a colour table")
        val transparent = control?.transparent ?: -1
        supported(transparent < colors, "Frame $index transparent index outside its colour table")
        skip(localColors * 3)
        val minCodeSize = cursor.byte()
        supported(minCodeSize in 2..8, "Frame $index code size $minCodeSize")
        val dataStart = cursor.position
        malformed(subBlocks(), "Frame $index without image data")
        return GifFrame(index, left, top, width, height, flags and 0x40 != 0, localColors,
            control?.disposal ?: GifDisposal.UNSPECIFIED, control?.delayCs ?: 0, transparent,
            control?.start ?: -1, control?.end ?: -1, start, cursor.position, minCodeSize, dataStart)
    }

    private fun subBlocks(): Boolean {
        var data = false
        while (true) {
            val size = cursor.byte()
            if (size == 0) return data
            skip(size)
            data = true
        }
    }

    private fun skip(count: Int) = cursor.skip(count)

    private fun tableSize(flags: Int): Int = if (flags and 0x80 != 0) 1 shl ((flags and 7) + 1) else 0

    private fun supported(condition: Boolean, detail: String) {
        if (!condition) fault(GifProblem.UNSUPPORTED, detail)
    }

    private fun malformed(condition: Boolean, detail: String) {
        if (!condition) fault(GifProblem.MALFORMED, detail)
    }

    private fun tooLarge(condition: Boolean, detail: String) {
        if (!condition) fault(GifProblem.TOO_LARGE, detail)
    }

    private companion object {
        const val IMAGE = 0x2c
        const val EXTENSION = 0x21
        const val TRAILER = 0x3b
        const val CONTROL = 0xf9
        const val APPLICATION = 0xff
        const val COMMENT = 0xfe
        const val PLAIN_TEXT = 0x01
    }
}
