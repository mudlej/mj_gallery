package com.mudlej.mjgallery.media.edit

import kotlin.math.max
import kotlin.math.min

internal object HideStage : PictureStageFactory {
    override val slot = PictureSlot.HIDES

    override fun create(recipe: EditRecipe, picture: PixelSize): PictureStage? = create(recipe, picture, StageInputs.NONE)

    override fun create(recipe: EditRecipe, picture: PixelSize, inputs: StageInputs): PictureStage? {
        if (recipe.hides.isEmpty()) return null
        val layout = HideLayout(recipe.hides, picture, PictureWarp.of(recipe.warp, picture.width, picture.height), inputs.strokes)
        if (layout.places.all { it.empty }) return null
        return if (layout.places.any { !it.empty && it.area.style != HideStyle.REDACT }) Averaged(layout, picture) else Painted(layout)
    }

    override fun key(recipe: EditRecipe): Any = if (recipe.hides.isEmpty()) 0 else recipe.hides to recipe.warp

    private class Painted(private val layout: HideLayout) : PictureStage {
        override val slot = PictureSlot.HIDES
        override fun on(frame: StageFrame): StageRows = HidePainter(layout, frame, null)
    }

    private class Averaged(private val layout: HideLayout, picture: PixelSize) : LateBaseStage {
        override val slot = PictureSlot.HIDES
        private var base: HideBase? = null
        private val grids = layout.places.map { place -> if (place.empty || place.area.style == HideStyle.REDACT) null else HideGrid(place) }

        override val area: EditCrop = grids.filterNotNull().map { it.place.bounds }.let { boxes ->
            val left = boxes.minOf { it.left }.toInt().coerceIn(0, picture.width - 1)
            val top = boxes.minOf { it.top }.toInt().coerceIn(0, picture.height - 1)
            val right = kotlin.math.ceil(boxes.maxOf { it.right }).toInt().coerceIn(left + 1, picture.width)
            val bottom = kotlin.math.ceil(boxes.maxOf { it.bottom }).toInt().coerceIn(top + 1, picture.height)
            EditCrop(left, top, right, bottom)
        }
        override val baseBytes: Long = grids.sumOf { (it?.size ?: 0) * 96L } + 1024
        override val adopted: StageBase? get() = base

        override fun base(area: EditCrop): StageBase = HideBase(layout, grids)

        override fun adopt(base: StageBase) {
            this.base = base as HideBase
        }

        override fun on(frame: StageFrame): StageRows = HidePainter(layout, frame, checkNotNull(base) { "hide areas without their cells" })
    }
}

private class HidePainter(private val layout: HideLayout, private val frame: StageFrame, private val base: HideBase?) : StageRows {
    private val places = layout.places
    private val rows = places.map { layout.rows(it, frame, 0, frame.height) }
    private val columns = places.map { layout.columns(it, frame, 0, frame.width) }

    override fun apply(pixels: IntArray, from: Int, to: Int) {
        val active = IntArray(places.size)
        val blurred = arrayOfNulls<DoubleArray>(places.size)
        val width = frame.width
        for (row in from until to) {
            var count = 0
            var first = Int.MAX_VALUE
            var last = Int.MIN_VALUE
            for (index in places.indices) {
                if (row !in rows[index] || columns[index].isEmpty()) continue
                active[count++] = index
                first = min(first, columns[index].first)
                last = max(last, columns[index].last)
            }
            if (count == 0) continue
            val y = frame.y(row)
            for (at in 0 until count) {
                val index = active[at]
                if (places[index].area.style == HideStyle.BLUR && !places[index].warped) {
                    blurred[index] = checkNotNull(base).blurRow(index, places[index].sourceY(0.0, y), blurred[index])
                }
            }
            val offset = row * width
            for (column in first..last) {
                val x = frame.x(column)
                var top = -1
                for (at in count - 1 downTo 0) {
                    val index = active[at]
                    if (places[index].contains(x, y)) { top = index; break }
                }
                if (top < 0) continue
                val place = places[top]
                pixels[offset + column] = when (place.area.style) {
                    HideStyle.REDACT -> place.color
                    HideStyle.PIXELATE -> checkNotNull(base).cell(top, place.sourceX(x, y), place.sourceY(x, y))
                    HideStyle.BLUR -> blurred[top]?.let { checkNotNull(base).blurAt(top, place.sourceX(x, y), it) }
                        ?: checkNotNull(base).blur(top, place.sourceX(x, y), place.sourceY(x, y))
                }
            }
        }
    }
}

internal class HideBase(private val layout: HideLayout, private val grids: List<HideGrid?>) : StageBase {
    override val key: Any = layout.places.map { it.area }
    private val sums = grids.map { grid -> grid?.let { LongArray(it.size * FIELDS) } }
    private var pixelated: List<IntArray?> = emptyList()
    private var smooth: List<DoubleArray?> = emptyList()

    override fun collect(pixels: IntArray, frame: StageFrame, inner: EditCrop) {
        val count = inner.height
        val workers = if (count.toLong() * inner.width > PARALLEL_PIXELS) min(WORKERS, count) else 1
        if (workers <= 1) return collectRows(pixels, frame, inner, inner.top, inner.bottom, sums)
        val parts = (0 until workers).map { worker -> grids.map { grid -> grid?.let { LongArray(it.size * FIELDS) } } }
        java.util.stream.IntStream.range(0, workers).parallel().forEach { worker ->
            collectRows(pixels, frame, inner, inner.top + count * worker / workers, inner.top + count * (worker + 1) / workers, parts[worker])
        }
        for (part in parts) for (index in sums.indices) {
            val into = sums[index] ?: continue
            val from = checkNotNull(part[index])
            for (i in into.indices) into[i] += from[i]
        }
    }

    private fun collectRows(pixels: IntArray, frame: StageFrame, inner: EditCrop, from: Int, to: Int, sums: List<LongArray?>) {
        val places = layout.places
        val rows = places.map { layout.rows(it, frame, from, to) }
        val columns = places.map { layout.columns(it, frame, inner.left, inner.right) }
        val active = IntArray(places.size)
        for (row in from until to) {
            var count = 0
            var first = Int.MAX_VALUE
            var last = Int.MIN_VALUE
            var averaged = false
            for (index in places.indices) {
                if (row !in rows[index] || columns[index].isEmpty()) continue
                active[count++] = index
                first = min(first, columns[index].first)
                last = max(last, columns[index].last)
                if (grids[index] != null) averaged = true
            }
            if (!averaged) continue
            val y = frame.y(row)
            for (column in first..last) {
                val x = frame.x(column)
                var value = pixels[row * frame.width + column]
                var top = -1
                for (at in 0 until count) {
                    val index = active[at]
                    if (!places[index].contains(x, y)) continue
                    if (top >= 0 && places[top].area.style == HideStyle.REDACT) value = places[top].color
                    top = index
                }
                if (top < 0) continue
                val grid = grids[top] ?: continue
                val place = places[top]
                val cell = grid.index(place.sourceX(x, y), place.sourceY(x, y)) * FIELDS
                val sum = checkNotNull(sums[top])
                val a = (value ushr 24).toLong()
                sum[cell] += a
                sum[cell + 1] += a * ((value shr 16) and 0xff)
                sum[cell + 2] += a * ((value shr 8) and 0xff)
                sum[cell + 3] += a * (value and 0xff)
                sum[cell + 4] += 1
            }
        }
    }

    override fun complete() {
        pixelated = sums.map { sum ->
            sum?.let { s -> IntArray(s.size / FIELDS) { average(s, it * FIELDS) } }
        }
        smooth = sums.map { sum -> sum?.let { s -> DoubleArray(s.size) { s[it].toDouble() } } }
    }

    private fun average(s: LongArray, at: Int): Int {
        val alpha = s[at]
        val count = s[at + 4]
        if (alpha == 0L || count == 0L) return 0
        val a = (alpha + count / 2) / count
        fun channel(sum: Long) = ((sum + alpha / 2) / alpha).toInt()
        return (a.toInt() shl 24) or (channel(s[at + 1]) shl 16) or (channel(s[at + 2]) shl 8) or channel(s[at + 3])
    }

    fun cell(area: Int, x: Double, y: Double): Int = checkNotNull(pixelated[area])[checkNotNull(grids[area]).index(x, y)]

    fun blur(area: Int, x: Double, y: Double): Int = blurAt(area, x, blurRow(area, y, null))

    fun blurRow(area: Int, y: Double, into: DoubleArray?): DoubleArray {
        val grid = checkNotNull(grids[area])
        val values = checkNotNull(smooth[area])
        val columns = grid.columns
        val out = into?.takeIf { it.size == columns * FIELDS } ?: DoubleArray(columns * FIELDS)
        java.util.Arrays.fill(out, 0.0)
        val v = grid.v(y)
        val j = (v + 2).toInt() - 2
        val t = v - j
        for (dy in 0..3) {
            val row = j - 1 + dy
            if (row < 0 || row >= grid.rows) continue
            val w = spline(t, dy)
            var at = row * columns * FIELDS
            for (i in 0 until columns * FIELDS) out[i] += w * values[at++]
        }
        return out
    }

    fun blurAt(area: Int, x: Double, row: DoubleArray): Int {
        val grid = checkNotNull(grids[area])
        val u = grid.u(x)
        val i = (u + 2).toInt() - 2
        val t = u - i
        var n = 0.0
        var a = 0.0
        var r = 0.0
        var g = 0.0
        var b = 0.0
        for (dx in 0..3) {
            val column = i - 1 + dx
            if (column < 0 || column >= grid.columns) continue
            val w = spline(t, dx)
            val at = column * FIELDS
            a += w * row[at]
            r += w * row[at + 1]
            g += w * row[at + 2]
            b += w * row[at + 3]
            n += w * row[at + 4]
        }
        if (a <= 0.0 || n <= 0.0) return 0
        fun level(value: Double) = (value + 0.5).toInt().coerceIn(0, 255)
        return (level(a / n) shl 24) or (level(r / a) shl 16) or (level(g / a) shl 8) or level(b / a)
    }

    private fun spline(t: Double, tap: Int): Double {
        val s = 1 - t
        return when (tap) {
            0 -> s * s * s / 6
            1 -> (3 * t * t * t - 6 * t * t + 4) / 6
            2 -> (-3 * t * t * t + 3 * t * t + 3 * t + 1) / 6
            else -> t * t * t / 6
        }
    }

    private companion object {
        const val FIELDS = 5
        const val WORKERS = 4
        const val PARALLEL_PIXELS = 250_000L
    }
}
