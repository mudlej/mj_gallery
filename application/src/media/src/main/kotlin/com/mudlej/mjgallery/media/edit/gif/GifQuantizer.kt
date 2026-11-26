package com.mudlej.mjgallery.media.edit.gif

internal object GifQuantizer {
    const val NAME = "median cut, population weighted, nearest colour, no dithering"

    fun palette(colors: IntArray, counts: IntArray, size: Int): IntArray {
        require(colors.size == counts.size && size > 0)
        val order = colors.indices.sortedBy { colors[it] and 0xffffff }
        val sortedColors = IntArray(order.size) { colors[order[it]] }
        val sortedCounts = LongArray(order.size) { counts[order[it]].toLong() }
        if (sortedColors.size <= size) return sortedColors
        val boxes = mutableListOf(Box(sortedColors, sortedCounts))
        while (boxes.size < size) {
            val index = boxes.indices.filter { boxes[it].range > 0 }
                .maxWithOrNull(compareBy<Int>({ boxes[it].range }, { boxes[it].population }).thenByDescending { it }) ?: break
            val (low, high) = boxes[index].split()
            boxes[index] = low
            boxes.add(index + 1, high)
        }
        return IntArray(boxes.size) { boxes[it].mean() }
    }

    fun nearest(palette: IntArray, color: Int): Int {
        var best = 0
        var bestDistance = Int.MAX_VALUE
        for (index in palette.indices) {
            val distance = distance(palette[index], color)
            if (distance < bestDistance) {
                best = index
                bestDistance = distance
                if (distance == 0) break
            }
        }
        return best
    }

    private fun distance(a: Int, b: Int): Int {
        val r = ((a shr 16) and 0xff) - ((b shr 16) and 0xff)
        val g = ((a shr 8) and 0xff) - ((b shr 8) and 0xff)
        val c = (a and 0xff) - (b and 0xff)
        return r * r + g * g + c * c
    }

    private class Box(val colors: IntArray, val counts: LongArray) {
        val population = counts.sum()
        private val channel: Int
        val range: Int

        init {
            var widest = 0
            var width = -1
            for (shift in intArrayOf(16, 8, 0)) {
                var low = 255
                var high = 0
                for (color in colors) {
                    val value = (color shr shift) and 0xff
                    if (value < low) low = value
                    if (value > high) high = value
                }
                if (high - low > width) {
                    width = high - low
                    widest = shift
                }
            }
            channel = widest
            range = width
        }

        fun split(): Pair<Box, Box> {
            val order = colors.indices.sortedWith(compareBy({ (colors[it] shr channel) and 0xff }, { colors[it] and 0xffffff }))
            val sorted = IntArray(colors.size) { colors[order[it]] }
            val weights = LongArray(colors.size) { counts[order[it]] }
            var running = 0L
            var cut = 1
            for (index in sorted.indices) {
                running += weights[index]
                if (running * 2 >= population) {
                    cut = index + 1
                    break
                }
            }
            cut = cut.coerceIn(1, sorted.size - 1)
            return Box(sorted.copyOfRange(0, cut), weights.copyOfRange(0, cut)) to
                Box(sorted.copyOfRange(cut, sorted.size), weights.copyOfRange(cut, sorted.size))
        }

        fun mean(): Int {
            var r = 0L
            var g = 0L
            var b = 0L
            for (index in colors.indices) {
                r += ((colors[index] shr 16) and 0xff) * counts[index]
                g += ((colors[index] shr 8) and 0xff) * counts[index]
                b += (colors[index] and 0xff) * counts[index]
            }
            val half = population / 2
            return (0xff shl 24) or (((r + half) / population).toInt() shl 16) or (((g + half) / population).toInt() shl 8) or
                ((b + half) / population).toInt()
        }
    }
}

internal class GifTolerance(initial: List<IntArray> = emptyList()) {
    private val reductions = ArrayList<IntArray>(initial)
    private val mapped = HashMap<Int, IntArray>()

    val palettes: List<IntArray> get() = reductions.toList()

    fun add(palette: IntArray) {
        reductions += palette
    }

    fun removeLast() {
        reductions.removeAt(reductions.lastIndex)
        mapped.clear()
    }

    fun same(output: Int, source: Int): Boolean {
        if (output == source) return true
        if (reductions.isEmpty() || (source ushr 24) == 0 || (output ushr 24) == 0) return false
        var entry = mapped[source]
        if (entry == null || entry[0] < reductions.size) {
            val known = entry?.let { it.copyOfRange(1, it.size).toMutableList() } ?: mutableListOf()
            for (index in (entry?.get(0) ?: 0) until reductions.size) {
                val color = reductions[index][GifQuantizer.nearest(reductions[index], source)]
                if (color !in known) known += color
            }
            entry = (listOf(reductions.size) + known).toIntArray()
            mapped[source] = entry
        }
        for (index in 1 until entry.size) if (entry[index] == output) return true
        return false
    }

    fun same(output: IntArray, source: IntArray): Boolean {
        if (reductions.isEmpty()) return output.contentEquals(source)
        for (index in output.indices) if (!same(output[index], source[index])) return false
        return true
    }
}
