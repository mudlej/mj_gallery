package com.mudlej.mjgallery.media.edit.gif

import java.io.ByteArrayOutputStream

sealed class GifTrimLoss {
    data class ColourReduction(val frames: List<Int>, val method: String) : GifTrimLoss()

    data class DroppedBlocks(val extras: GifExtras) : GifTrimLoss()
}

sealed class GifFrameStep {
    abstract val source: Int
    abstract val byteCount: Long

    class Copied internal constructor(override val source: Int, override val byteCount: Long) : GifFrameStep()

    class Rebuilt internal constructor(
        override val source: Int,
        val left: Int,
        val top: Int,
        val width: Int,
        val height: Int,
        val disposal: GifDisposal,
        val colors: Int,
        val reduced: Boolean,
        internal val encoded: ByteArray,
    ) : GifFrameStep() {
        override val byteCount: Long get() = encoded.size.toLong()
    }
}

class GifTrimPlan internal constructor(
    val kept: IntRange,
    val steps: List<GifFrameStep>,
    val losses: List<GifTrimLoss>,
    val version: String,
    val outputBytes: Long,
    internal val palettes: List<IntArray>,
) {
    val rebuilt: List<Int> get() = steps.filterIsInstance<GifFrameStep.Rebuilt>().map { it.source }
}

private class Rect(val left: Int, val top: Int, val width: Int, val height: Int) {
    fun contains(x: Int, y: Int) = x >= left && x < left + width && y >= top && y < top + height
}

internal class GifTrimPlanner(private val bytes: GifBytes, private val facts: GifFacts) {
    private val width = facts.width
    private val size = facts.canvasPixels
    private val canvas = GifCanvas(bytes, facts)
    private var output = IntArray(size)
    private var drawn = IntArray(size)
    private val picture = IntArray(size)
    private val upcoming = IntArray(size)
    private val tolerance = GifTolerance()

    fun plan(kept: IntRange): GifTrimPlan {
        if (kept.isEmpty() || kept.first < 0 || kept.last >= facts.frames.size) {
            fault(GifProblem.OUT_OF_RANGE, "Frames $kept of ${facts.frames.size}")
        }
        if (kept.count() < 2 || kept.count { facts.delaysMs[it] > 0 } < 2) fault(GifProblem.NOT_ANIMATED, "Fewer than two shown frames")
        canvas.advanceTo(kept.first)
        val steps = ArrayList<GifFrameStep>()
        var index = kept.first
        while (index <= kept.last) {
            if ((index > kept.first || index == 0) && tolerance.same(output, canvas.pixels)) {
                for (rest in index..kept.last) steps += copied(rest)
                break
            }
            steps += step(index, first = index == kept.first, last = index == kept.last)
            index++
        }
        val reduced = steps.filterIsInstance<GifFrameStep.Rebuilt>().filter { it.reduced }.map { it.source }
        val losses = buildList {
            if (reduced.isNotEmpty()) add(GifTrimLoss.ColourReduction(reduced, GifQuantizer.NAME))
            if (facts.extras.any) add(GifTrimLoss.DroppedBlocks(facts.extras))
        }
        val version = if (facts.version == "GIF87a" && steps.any { it is GifFrameStep.Rebuilt }) "GIF89a" else facts.version
        val loop = if (facts.loopStart >= 0) facts.loopEnd - facts.loopStart else 0
        val total = facts.headerEnd + loop + steps.sumOf { it.byteCount } + 1
        return GifTrimPlan(kept, steps, losses, version, total, tolerance.palettes)
    }

    private fun copied(index: Int): GifFrameStep.Copied {
        val frame = facts.frames[index]
        val control = if (frame.hasControl) frame.controlEnd - frame.controlStart else 0
        return GifFrameStep.Copied(index, control + frame.imageEnd - frame.imageStart)
    }

    private fun step(index: Int, first: Boolean, last: Boolean): GifFrameStep {
        val frame = facts.frames[index]
        canvas.paint()
        canvas.pixels.copyInto(picture)
        output.copyInto(drawn)
        canvas.paintOnto(index, drawn)
        canvas.dispose()
        val next = if (last) null else upcoming.also { canvas.pixels.copyInto(it); canvas.paintOnto(index + 1, it) }
        val rect = Rect(frame.left, frame.top, frame.width, frame.height)
        if (tolerance.same(drawn, picture) && !(first && drawn.any { it ushr 24 == 0 })) {
            val accepted = when (frame.disposal) {
                GifDisposal.BACKGROUND -> last || aligned(drawn, rect, next) || feasible(drawn, rect, next)
                GifDisposal.PREVIOUS -> last || aligned(output, null, next) || feasible(output, null, next)
                else -> last || aligned(drawn, null, next) || feasible(drawn, null, next)
            }
            if (accepted) {
                when (frame.disposal) {
                    GifDisposal.BACKGROUND -> settle(drawn, rect)
                    GifDisposal.PREVIOUS -> Unit
                    else -> settle(drawn, null)
                }
                return copied(index)
            }
        }
        var built = rebuild(frame, if (first) Rect(0, 0, width, facts.height) else changed())
        built.palette?.let(tolerance::add)
        val disposal = when {
            last -> GifDisposal.KEEP
            aligned(drawn, null, next) -> GifDisposal.KEEP
            aligned(drawn, built.rect, next) -> GifDisposal.BACKGROUND
            aligned(output, null, next) -> GifDisposal.PREVIOUS
            feasible(drawn, null, next) -> GifDisposal.KEEP
            feasible(drawn, built.rect, next) -> GifDisposal.BACKGROUND
            feasible(output, null, next) -> GifDisposal.PREVIOUS
            else -> {
                if (built.reduced) tolerance.removeLast()
                built = rebuild(frame, Rect(0, 0, width, facts.height))
                built.palette?.let(tolerance::add)
                GifDisposal.BACKGROUND
            }
        }
        when (disposal) {
            GifDisposal.BACKGROUND -> settle(drawn, built.rect)
            GifDisposal.PREVIOUS -> Unit
            else -> settle(drawn, null)
        }
        return GifFrameStep.Rebuilt(index, built.rect.left, built.rect.top, built.rect.width, built.rect.height, disposal,
            built.colors, built.reduced, control(disposal, frame.delayCs, built.transparent) + built.image)
    }

    private fun settle(state: IntArray, cleared: Rect?) {
        if (cleared != null) for (row in cleared.top until cleared.top + cleared.height) {
            state.fill(0, row * width + cleared.left, row * width + cleared.left + cleared.width)
        }
        val previous = output
        output = state
        drawn = previous
    }

    private fun aligned(state: IntArray, cleared: Rect?, next: IntArray?): Boolean {
        if (next == null) return true
        val target = canvas.pixels
        for (p in 0 until size) {
            val value = if (cleared != null && cleared.contains(p % width, p / width)) 0 else state[p]
            if (!tolerance.same(value, target[p])) return false
        }
        return true
    }

    private fun feasible(state: IntArray, cleared: Rect?, next: IntArray?): Boolean {
        if (next == null) return true
        for (p in 0 until size) {
            if (next[p] ushr 24 != 0) continue
            if (state[p] ushr 24 != 0 && !(cleared != null && cleared.contains(p % width, p / width))) return false
        }
        return true
    }

    private fun changed(): Rect {
        var left = width
        var top = facts.height
        var right = -1
        var bottom = -1
        for (p in 0 until size) {
            if (tolerance.same(output[p], picture[p])) continue
            val x = p % width
            val y = p / width
            if (x < left) left = x
            if (x > right) right = x
            if (y < top) top = y
            if (y > bottom) bottom = y
        }
        return if (right < 0) Rect(0, 0, 1, 1) else Rect(left, top, right - left + 1, bottom - top + 1)
    }

    private class Built(val rect: Rect, val image: ByteArray, val colors: Int, val palette: IntArray?, val transparent: Int) {
        val reduced: Boolean get() = palette != null
    }

    private fun rebuild(frame: GifFrame, rect: Rect): Built {
        val counts = HashMap<Int, Int>()
        val unchanged = HashSet<Int>()
        var skipped = false
        var hidden = false
        forEachIn(rect) { p ->
            if (tolerance.same(output[p], picture[p])) {
                skipped = true
                if (output[p] != picture[p] || picture[p] ushr 24 == 0) hidden = true else unchanged += picture[p]
            } else {
                if (picture[p] ushr 24 == 0) fault(GifProblem.UNSUPPORTED, "Frame ${frame.index} cannot be painted over the output")
                counts.merge(picture[p], 1, Int::plus)
            }
        }
        val repaint = skipped && counts.size + 1 > MAX_ENTRIES &&
            (counts.keys + unchanged).size + (if (hidden) 1 else 0) <= MAX_ENTRIES
        if (repaint) unchanged.forEach { counts.putIfAbsent(it, 0) }
        val clear = if (repaint) hidden else skipped
        val room = MAX_ENTRIES - if (clear) 1 else 0
        val colors = counts.keys.toIntArray().apply { sort() }
        val reduced = colors.size > room
        val palette = if (reduced) {
            GifQuantizer.palette(colors, IntArray(colors.size) { counts.getValue(colors[it]) }, room)
        } else colors
        val transparent = if (clear) palette.size else -1
        val entries = palette.size + if (clear) 1 else 0
        var bits = 1
        while ((1 shl bits) < entries) bits++
        val lookup = HashMap<Int, Int>(colors.size * 2)
        colors.forEach { lookup[it] = if (reduced) GifQuantizer.nearest(palette, it) else palette.binarySearch(it) }
        val indices = ByteArray(rect.width * rect.height)
        output.copyInto(drawn)
        var at = 0
        forEachIn(rect) { p ->
            val keep = tolerance.same(output[p], picture[p])
            if (keep && !(repaint && output[p] == picture[p] && picture[p] ushr 24 != 0)) {
                indices[at++] = transparent.toByte()
            } else {
                val entry = lookup.getValue(picture[p])
                indices[at++] = entry.toByte()
                if (!keep) drawn[p] = palette[entry]
            }
        }
        val image = ByteArrayOutputStream(64 + rect.width * rect.height / 2)
        image.write(0x2c)
        word(image, rect.left); word(image, rect.top); word(image, rect.width); word(image, rect.height)
        image.write(0x80 or (bits - 1))
        for (entry in 0 until (1 shl bits)) {
            val color = if (entry < palette.size) palette[entry] else 0
            image.write((color shr 16) and 0xff); image.write((color shr 8) and 0xff); image.write(color and 0xff)
        }
        GifLzwEncoder.encode(indices, indices.size, maxOf(2, bits), image)
        return Built(rect, image.toByteArray(), palette.size, palette.takeIf { reduced }, transparent)
    }

    private inline fun forEachIn(rect: Rect, action: (Int) -> Unit) {
        for (y in rect.top until rect.top + rect.height) {
            val row = y * width
            for (x in rect.left until rect.left + rect.width) action(row + x)
        }
    }

    private fun control(disposal: GifDisposal, delayCs: Int, transparent: Int): ByteArray = byteArrayOf(
        0x21, 0xf9.toByte(), 4, ((disposal.ordinal shl 2) or if (transparent >= 0) 1 else 0).toByte(),
        (delayCs and 0xff).toByte(), (delayCs shr 8).toByte(), maxOf(transparent, 0).toByte(), 0,
    )

    private companion object {
        const val MAX_ENTRIES = 256
    }

    private fun word(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xff)
        out.write(value shr 8)
    }
}
