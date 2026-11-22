package com.mudlej.mjgallery.media.edit.gif

import arrow.core.Either

internal class GifCanvas(private val bytes: GifBytes, private val facts: GifFacts) {
    val width = facts.width
    val pixels = IntArray(facts.canvasPixels)
    private val maxFrame = facts.frames.maxOf { it.pixels }
    private val indices = ByteArray(maxFrame)
    private val saved = IntArray(if (facts.frames.any { it.disposal == GifDisposal.PREVIOUS }) maxFrame else 0)
    private val decoder = GifLzwDecoder()
    private val global = palette(GifCursor(bytes, 13, 13L + 3 * facts.globalColors), facts.globalColors)
    private var decodedFrame = -1

    var next = 0
        private set

    fun reset() {
        pixels.fill(0)
        next = 0
    }

    fun paint() {
        val frame = facts.frames[next]
        if (frame.disposal == GifDisposal.PREVIOUS) copyRect(frame, pixels, saved, toRect = true)
        paintOnto(frame.index, pixels)
    }

    fun dispose() {
        val frame = facts.frames[next]
        when (frame.disposal) {
            GifDisposal.BACKGROUND -> clearRect(frame, pixels)
            GifDisposal.PREVIOUS -> copyRect(frame, saved, pixels, toRect = false)
            else -> Unit
        }
        next++
    }

    fun advanceTo(frame: Int) {
        if (frame < next) reset()
        while (next < frame) {
            paint()
            dispose()
        }
    }

    fun paintOnto(index: Int, target: IntArray) {
        val frame = facts.frames[index]
        if (decodedFrame != index) {
            decoder.decode(GifCursor(bytes, frame.dataStart, frame.imageEnd), frame.minCodeSize, indices, frame.pixels, index)
            decodedFrame = index
        }
        val colors = if (frame.localColors > 0) {
            palette(GifCursor(bytes, frame.localTableStart, frame.localTableStart + 3 * frame.localColors), frame.localColors)
        } else global
        val transparent = frame.transparentIndex
        var source = 0
        for (pass in 0 until frame.height) {
            val row = if (frame.interlaced) interlacedRow(pass, frame.height) else pass
            var at = (frame.top + row) * width + frame.left
            for (column in 0 until frame.width) {
                val value = indices[source++].toInt() and 0xff
                if (value != transparent) {
                    if (value >= colors.size) fault(GifProblem.MALFORMED, "Frame $index uses colour $value of ${colors.size}")
                    target[at] = colors[value]
                }
                at++
            }
        }
    }

    fun clearRect(frame: GifFrame, target: IntArray) {
        for (row in frame.top until frame.top + frame.height) target.fill(0, row * width + frame.left, row * width + frame.left + frame.width)
    }

    private fun copyRect(frame: GifFrame, from: IntArray, to: IntArray, toRect: Boolean) {
        for (row in 0 until frame.height) {
            val canvasAt = (frame.top + row) * width + frame.left
            val rectAt = row * frame.width
            if (toRect) System.arraycopy(from, canvasAt, to, rectAt, frame.width)
            else System.arraycopy(from, rectAt, to, canvasAt, frame.width)
        }
    }

    companion object {
        fun palette(cursor: GifCursor, colors: Int): IntArray = IntArray(colors) {
            (0xff shl 24) or (cursor.byte() shl 16) or (cursor.byte() shl 8) or cursor.byte()
        }

        fun interlacedRow(pass: Int, height: Int): Int {
            var index = pass
            for ((start, step) in INTERLACE) {
                val rows = (height - start + step - 1) / step
                if (index < rows) return start + index * step
                index -= rows
            }
            return pass
        }

        private val INTERLACE = arrayOf(0 to 8, 4 to 8, 2 to 4, 1 to 2)
    }
}

class GifPictures(bytes: GifBytes, private val facts: GifFacts) {
    private val canvas = GifCanvas(bytes, facts)
    private var painted = false

    val width: Int get() = facts.width
    val height: Int get() = facts.height

    fun picture(frame: Int): Either<GifError, IntArray> = guarded {
        if (frame !in facts.frames.indices) fault(GifProblem.OUT_OF_RANGE, "No frame $frame")
        if (!(painted && canvas.next == frame)) {
            try {
                if (painted) canvas.dispose()
                painted = false
                canvas.advanceTo(frame)
                canvas.paint()
                painted = true
            } catch (failure: Exception) {
                canvas.reset()
                painted = false
                throw failure
            }
        }
        canvas.pixels
    }
}
