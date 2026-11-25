package com.mudlej.mjgallery.media.webp

import kotlin.math.ceil

fun isKeyFrame(frame: WebpFrameInfo, previous: WebpFrameInfo?, previousKey: Boolean, width: Int, height: Int): Boolean =
    previous == null || ((!frame.hasAlpha || frame.noBlend) && frame.covers(width, height)) ||
        (previous.disposeToBackground && (previous.covers(width, height) || previousKey))

class WebpCanvas(val width: Int, val height: Int) {
    val picture = IntArray(width * height)
    val disposed = IntArray(width * height)
    private var dirty: WebpFrameInfo? = null

    fun step(frame: WebpFrameInfo, key: Boolean, previous: WebpFrameInfo?, decode: (IntArray) -> Boolean): Boolean {
        if (key) picture.fill(0) else dirty?.let { copyRect(disposed, picture, it) }
        dirty = null
        if (!decode(picture)) {
            System.arraycopy(disposed, 0, picture, 0, picture.size)
            return false
        }
        if (!key && !frame.noBlend && previous != null) blend(frame, previous)
        if (key) System.arraycopy(picture, 0, disposed, 0, picture.size) else copyRect(picture, disposed, frame)
        if (frame.disposeToBackground) {
            clearRect(disposed, frame)
            dirty = frame
        }
        return true
    }

    fun restore(state: IntArray) {
        System.arraycopy(state, 0, disposed, 0, state.size)
        System.arraycopy(state, 0, picture, 0, state.size)
        dirty = null
    }

    private fun blend(frame: WebpFrameInfo, previous: WebpFrameInfo) {
        val previousEnd = previous.x + previous.width
        for (row in 0 until frame.height) {
            val y = frame.y + row
            val start = y * width
            if (!previous.disposeToBackground || y < previous.y || y >= previous.y + previous.height ||
                frame.x >= previousEnd || frame.x + frame.width <= previous.x) {
                blendRow(start + frame.x, frame.width)
                continue
            }
            if (frame.x < previous.x) blendRow(start + frame.x, previous.x - frame.x)
            if (frame.x + frame.width > previousEnd) blendRow(start + previousEnd, frame.x + frame.width - previousEnd)
        }
    }

    private fun blendRow(from: Int, length: Int) {
        for (at in from until from + length) {
            val src = picture[at]
            if (src ushr 24 != 0xff) picture[at] = blendPixel(src, disposed[at])
        }
    }

    private fun copyRect(from: IntArray, to: IntArray, frame: WebpFrameInfo) {
        for (row in frame.y until frame.y + frame.height) {
            System.arraycopy(from, row * width + frame.x, to, row * width + frame.x, frame.width)
        }
    }

    private fun clearRect(target: IntArray, frame: WebpFrameInfo) {
        for (row in frame.y until frame.y + frame.height) target.fill(0, row * width + frame.x, row * width + frame.x + frame.width)
    }
}

class WebpCompositor(private val source: WebpFrames, snapshotBytes: Long = 0) {
    private val facts = source.facts
    val width: Int = facts.width
    val height: Int = facts.height
    private val count = facts.frames.size
    private val canvas = WebpCanvas(width, height)
    private var shown = -1
    private val lastKey = IntArray(count).also { keys ->
        for (index in 0 until count) keys[index] = if (facts.keyFrames[index]) index else keys[index - 1]
    }
    private val snapshots = HashMap<Int, IntArray>()
    private val maxSnapshots = (snapshotBytes / (4L * width * height)).coerceIn(0, count.toLong()).toInt()
    private val interval = if (maxSnapshots == 0) Int.MAX_VALUE else ceil(count.toDouble() / (maxSnapshots + 1)).toInt().coerceAtLeast(1)

    val snapshotCount: Int get() = snapshots.size

    fun picture(index: Int): IntArray? {
        require(index in 0 until count)
        if (index == shown) return canvas.picture
        var start = if (shown >= 0 && shown < index) shown + 1 else -1
        val key = lastKey[index]
        if (key > start) start = key
        snapshots.keys.filter { it in (start + 1)..index }.maxOrNull()?.let { snapshot ->
            canvas.restore(snapshots.getValue(snapshot))
            start = snapshot
        }
        for (frame in start..index) {
            val info = facts.frames[frame]
            if (!canvas.step(info, facts.keyFrames[frame], facts.frames.getOrNull(frame - 1)) { source.decode(frame, it) }) {
                shown = -1
                return null
            }
            shown = frame
            remember(frame + 1)
        }
        return canvas.picture
    }

    fun disposedAfter(index: Int): IntArray? = picture(index)?.let { canvas.disposed }

    private fun remember(index: Int) {
        if (index >= count || index % interval != 0 || facts.keyFrames[index] || snapshots.size >= maxSnapshots ||
            index in snapshots) return
        snapshots[index] = canvas.disposed.copyOf()
    }
}

internal fun blendPixel(src: Int, dst: Int): Int {
    val srcA = src ushr 24
    if (srcA == 0) return dst
    val dstA = dst ushr 24
    val dstFactorA = (dstA * (256 - srcA)) ushr 8
    val blendA = srcA + dstFactorA
    val scale = (1 shl 24) / blendA
    val red = ((((src ushr 16) and 0xff) * srcA + ((dst ushr 16) and 0xff) * dstFactorA) * scale ushr 24) and 0xff
    val green = ((((src ushr 8) and 0xff) * srcA + ((dst ushr 8) and 0xff) * dstFactorA) * scale ushr 24) and 0xff
    val blue = (((src and 0xff) * srcA + (dst and 0xff) * dstFactorA) * scale ushr 24) and 0xff
    return (blendA shl 24) or (red shl 16) or (green shl 8) or blue
}

fun samePicture(left: IntArray, right: IntArray): Boolean {
    if (left.size != right.size) return false
    for (index in left.indices) {
        val a = left[index]
        val b = right[index]
        if (a != b && (a ushr 24 != 0 || b ushr 24 != 0)) return false
    }
    return true
}

fun differenceBounds(left: IntArray, right: IntArray, width: Int, height: Int): IntArray? {
    var minX = width
    var minY = height
    var maxX = -1
    var maxY = -1
    for (y in 0 until height) {
        val row = y * width
        for (x in 0 until width) {
            val a = left[row + x]
            val b = right[row + x]
            if (a == b || (a ushr 24 == 0 && b ushr 24 == 0)) continue
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            maxY = y
        }
    }
    return if (maxX < 0) null else intArrayOf(minX, minY, maxX + 1, maxY + 1)
}
