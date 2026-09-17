package com.mudlej.mjgallery.media

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import java.io.IOException
import java.io.InputStream

enum class GifFailure { UNAVAILABLE, UNSUPPORTED, TOO_LARGE }

internal data class GifTimeline(
    val width: Int,
    val height: Int,
    val durationsMs: List<Long>,
    val totalPlays: Long?,
    val maxFramePixels: Long,
) {
    private val frameEnds = LongArray(durationsMs.size).also { ends ->
        require(durationsMs.isNotEmpty())
        var elapsed = 0L
        durationsMs.forEachIndexed { index, duration ->
            require(duration in 0L..(MAX_CYCLE_MS - elapsed))
            elapsed += duration
            ends[index] = elapsed
        }
        require(durationsMs.size == 1 || elapsed > 0)
    }

    val durationMs: Long = frameEnds.last()
    val animated: Boolean = durationsMs.size > 1

    fun frameEndMs(index: Int): Long = frameEnds[index]

    fun frameAt(positionMs: Long): Int {
        if (positionMs >= durationMs) return durationsMs.lastIndex
        val position = positionMs.coerceAtLeast(0)
        var low = 0
        var high = frameEnds.lastIndex
        while (low < high) {
            val middle = low + (high - low) / 2
            if (frameEnds[middle] <= position) low = middle + 1 else high = middle
        }
        return low
    }

    companion object {
        fun read(input: InputStream): Either<GifFailure, GifTimeline> = try {
            GifTimelineReader(input).read().right()
        } catch (failure: GifParseFailure) {
            failure.reason.left()
        } catch (_: IOException) {
            GifFailure.UNAVAILABLE.left()
        }
    }
}

private const val MAX_ENCODED_BYTES = 32L * 1024 * 1024
private const val MAX_FRAMES = 10_000
private const val MAX_FRAME_PIXELS = 16_000_000L
private const val MAX_LOGICAL_DIMENSION = 16_384
private const val MAX_CYCLE_MS = Int.MAX_VALUE.toLong()

private class GifParseFailure(val reason: GifFailure) : RuntimeException()

private class GifTimelineReader(private val input: InputStream) {
    private var scannedBytes = 0L
    private val scratch = ByteArray(256)

    fun read(): GifTimeline {
        val signature = buildString { repeat(6) { append(byte().toChar()) } }
        supported(signature == "GIF87a" || signature == "GIF89a")
        val width = word()
        val height = word()
        supported(width > 0 && height > 0)
        withinLimit(width <= MAX_LOGICAL_DIMENSION && height <= MAX_LOGICAL_DIMENSION)
        val screenFlags = byte()
        val backgroundIndex = byte()
        byte()
        val globalColors = paletteSize(screenFlags)
        if (globalColors > 0) {
            supported(backgroundIndex < globalColors)
            skip(globalColors * 3)
        }

        val durations = ArrayList<Long>()
        var cycleMs = 0L
        var maxFramePixels = 0L
        var totalPlays: Long? = 1L
        var hasLoop = false
        var hasControl = false
        var delayMs = 0L
        var transparentIndex: Int? = null
        while (true) {
            when (byte()) {
                0x2c -> {
                    withinLimit(durations.size < MAX_FRAMES)
                    val left = word()
                    val top = word()
                    val frameWidth = word()
                    val frameHeight = word()
                    supported(frameWidth > 0 && frameHeight > 0)
                    supported(left.toLong() + frameWidth <= width && top.toLong() + frameHeight <= height)
                    val pixels = frameWidth.toLong() * frameHeight
                    withinLimit(pixels <= MAX_FRAME_PIXELS)
                    maxFramePixels = maxOf(maxFramePixels, pixels)
                    val flags = byte()
                    supported(flags and 0x18 == 0)
                    val localColors = paletteSize(flags)
                    val colors = if (localColors > 0) localColors else globalColors
                    supported(colors > 0 && (transparentIndex == null || transparentIndex < colors))
                    skip(localColors * 3)
                    supported(byte() in 2..8)
                    supported(skipSubBlocks())
                    cycleMs += delayMs
                    withinLimit(cycleMs <= MAX_CYCLE_MS)
                    durations.add(delayMs)
                    hasControl = false
                    delayMs = 0L
                    transparentIndex = null
                }
                0x21 -> when (byte()) {
                    0xf9 -> {
                        supported(!hasControl && byte() == 4)
                        val flags = byte()
                        supported(flags and 0xe2 == 0 && ((flags shr 2) and 7) <= 3)
                        delayMs = word().toLong() * 10
                        val index = byte()
                        transparentIndex = index.takeIf { flags and 1 != 0 }
                        supported(byte() == 0)
                        hasControl = true
                    }
                    0xff -> {
                        supported(byte() == 11)
                        val application = buildString { repeat(11) { append(byte().toChar()) } }
                        if (application == "NETSCAPE2.0" || application == "ANIMEXTS1.0") {
                            supported(byte() == 3 && byte() == 1)
                            val repeats = word()
                            val plays = if (repeats == 0) null else repeats.toLong() + 1
                            supported(byte() == 0 && (!hasLoop || totalPlays == plays))
                            totalPlays = plays
                            hasLoop = true
                        } else {
                            skipSubBlocks()
                        }
                    }
                    0x01 -> unsupported()
                    else -> skipSubBlocks()
                }
                0x3b -> {
                    supported(durations.isNotEmpty() && !hasControl)
                    supported(durations.size == 1 || cycleMs > 0)
                    return GifTimeline(width, height, durations.toList(), totalPlays, maxFramePixels)
                }
                else -> unsupported()
            }
        }
    }

    private fun paletteSize(flags: Int): Int = if (flags and 0x80 != 0) 1 shl ((flags and 7) + 1) else 0

    private fun word(): Int = byte() or (byte() shl 8)

    private fun byte(): Int {
        withinLimit(scannedBytes < MAX_ENCODED_BYTES)
        val value = input.read()
        supported(value >= 0)
        scannedBytes++
        return value
    }

    private fun skip(count: Int) {
        withinLimit(count <= MAX_ENCODED_BYTES - scannedBytes)
        var remaining = count
        while (remaining > 0) {
            val read = input.read(scratch, 0, minOf(remaining, scratch.size))
            supported(read >= 0)
            if (read == 0) {
                byte()
                remaining--
            } else {
                scannedBytes += read
                remaining -= read
            }
        }
    }

    private fun skipSubBlocks(): Boolean {
        var hasData = false
        while (true) {
            val size = byte()
            if (size == 0) return hasData
            skip(size)
            hasData = true
        }
    }

    private fun supported(condition: Boolean) {
        if (!condition) unsupported()
    }

    private fun withinLimit(condition: Boolean) {
        if (!condition) throw GifParseFailure(GifFailure.TOO_LARGE)
    }

    private fun unsupported(): Nothing = throw GifParseFailure(GifFailure.UNSUPPORTED)
}
