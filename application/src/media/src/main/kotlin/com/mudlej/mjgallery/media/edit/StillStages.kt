package com.mudlej.mjgallery.media.edit

import kotlin.math.max
import kotlin.math.min

internal class StageFrame(
    val left: Double,
    val top: Double,
    val stepX: Double,
    val stepY: Double,
    val width: Int,
    val height: Int,
    val picture: PixelSize,
    val crop: EditCrop,
    val cache: StageCache? = null,
) {
    val key: List<Any> get() = listOf(left, top, stepX, stepY, width, height, picture)

    fun x(column: Int): Double = left + (column + 0.5) * stepX

    fun y(row: Int): Double = top + (row + 0.5) * stepY

    val atLeft: Boolean get() = left <= 0.0
    val atTop: Boolean get() = top <= 0.0
    val atRight: Boolean get() = left + width * stepX >= picture.width
    val atBottom: Boolean get() = top + height * stepY >= picture.height

    companion object {
        fun exact(rect: EditCrop, picture: PixelSize, crop: EditCrop) =
            StageFrame(rect.left.toDouble(), rect.top.toDouble(), 1.0, 1.0, rect.width, rect.height, picture, crop)

        fun of(area: EditCrop, width: Int, height: Int, picture: PixelSize, crop: EditCrop, cache: StageCache? = null) =
            StageFrame(area.left.toDouble(), area.top.toDouble(), area.width.toDouble() / width, area.height.toDouble() / height,
                width, height, picture, crop, cache)
    }
}

internal class StageCache {
    private val kept = HashMap<PictureSlot, Pair<Any, Any>>()

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> get(slot: PictureSlot, key: Any, make: () -> T): T = synchronized(kept) {
        kept[slot]?.takeIf { it.first == key }?.second as T? ?: make().also { kept[slot] = key to it }
    }

    fun clear() = synchronized(kept) { kept.clear() }
}

internal enum class PictureSlot(val finishing: Boolean = false) {
    NOISE, SHARPNESS, CLARITY, TABLES, VIGNETTE(true), GRAIN(true), HIDES, MARKS;

    val preColour: Boolean get() = this < TABLES
}

internal fun interface StageRows {
    fun apply(pixels: IntArray, from: Int, to: Int)
}

internal interface PictureStage {
    val slot: PictureSlot

    fun on(frame: StageFrame): StageRows
}

internal interface NeighbourStage : PictureStage {
    fun halo(step: Double): Int

    suspend fun filter(input: IntArray, output: IntArray, frame: StageFrame, inner: EditCrop)

    override fun on(frame: StageFrame): StageRows = error("a neighbour stage filters")
}

internal interface BaseStage : PictureStage {
    val area: EditCrop
    val baseBytes: Long
    fun collect(pixels: IntArray, frame: StageFrame, inner: EditCrop)
    fun complete()
}

internal interface PictureStageFactory {
    val slot: PictureSlot

    fun create(recipe: EditRecipe, picture: PixelSize): PictureStage?

    fun key(recipe: EditRecipe): Any?

    fun tiles(recipe: EditRecipe, width: Int): Long = 0
}

internal interface PictureGeometry {
    val warp: PictureWarp?

    fun picture(sourceWidth: Int, sourceHeight: Int): PixelSize = PixelSize(sourceWidth, sourceHeight)

    fun sourceArea(rect: EditCrop): EditCrop

    object Exact : PictureGeometry {
        override val warp: PictureWarp? = null
        override fun sourceArea(rect: EditCrop) = rect
    }

    class Warped(override val warp: PictureWarp) : PictureGeometry {
        override fun sourceArea(rect: EditCrop) = warp.sourceArea(rect)
    }

    companion object {
        fun of(recipe: EditRecipe, sourceWidth: Int, sourceHeight: Int): PictureGeometry =
            PictureWarp.of(recipe.warp, sourceWidth, sourceHeight)?.let(::Warped) ?: Exact
    }
}

internal val PICTURE_STAGES: List<PictureStageFactory> = listOf(ToneTablesStage, VignetteStage, GrainStage).sortedBy { it.slot }

internal class StillPipeline(val picture: PixelSize, val stages: List<PictureStage>, tiles: Long = 0) {
    constructor(recipe: EditRecipe, picture: PixelSize, finish: Boolean = true) : this(picture, factories(finish).mapNotNull {
        it.create(recipe, picture)
    }, factories(finish).sumOf { it.tiles(recipe, picture.width) })

    val preColour: List<PictureStage> = stages.filter { it.slot.preColour }
    val colour: List<PictureStage> = stages.filter { !it.slot.preColour }
    val bases: List<BaseStage> = stages.filterIsInstance<BaseStage>()

    val perPixel: Boolean get() = stages.none { it is NeighbourStage } && bases.isEmpty()

    val isEmpty: Boolean get() = stages.isEmpty()

    fun halo(step: Double = 1.0): Int = halo(stages, step)

    val memory: StageMemory = StageMemory(halo(), bases.sumOf { it.baseBytes }, tiles)

    companion object {
        private fun factories(finish: Boolean) = PICTURE_STAGES.filter { finish || !it.slot.finishing }

        fun halo(stages: List<PictureStage>, step: Double): Int = stages.sumOf { (it as? NeighbourStage)?.halo(step) ?: 0 }

        fun key(recipe: EditRecipe, finish: Boolean): List<Any?> {
            val shown = if (finish) recipe else recipe.copy(finish = EditFinish.NONE)
            return PICTURE_STAGES.map { it.key(shown) } + recipe.warp
        }

        fun preColourKey(recipe: EditRecipe): List<Any?> = PICTURE_STAGES.filter { it.slot.preColour }.map { it.key(recipe) } + recipe.warp
    }
}

internal suspend fun runStages(stages: List<PictureStage>, pixels: IntArray, frame: StageFrame, spare: IntArray? = null,
    copyFrom: IntArray? = null): IntArray {
    val width = frame.width
    var current = pixels
    var other = spare
    var copy = copyFrom
    var inner = EditCrop(0, 0, width, frame.height)
    var index = 0
    if (copyFrom != null && (stages.isEmpty() || stages.first() is NeighbourStage)) {
        parallelRows(frame.height, width) { from, to -> System.arraycopy(copyFrom, from * width, pixels, from * width, (to - from) * width) }
        copy = null
    }
    while (index < stages.size) {
        val stage = stages[index]
        if (stage is NeighbourStage) {
            val halo = stage.halo(frame.stepX)
            inner = EditCrop(if (frame.atLeft) inner.left else inner.left + halo, if (frame.atTop) inner.top else inner.top + halo,
                if (frame.atRight) inner.right else inner.right - halo, if (frame.atBottom) inner.bottom else inner.bottom - halo)
            val target = other ?: IntArray(current.size)
            stage.filter(current, target, frame, inner)
            other = current
            current = target
            index++
            continue
        }
        var end = index
        while (end < stages.size && stages[end] !is NeighbourStage) end++
        val rows = stages.subList(index, end).map { it.on(frame) }
        val source = copy
        val target = current
        val top = inner.top
        parallelRows(inner.height, width) { from, to ->
            var row = top + from
            val last = top + to
            while (row < last) {
                val next = min(last, row + max(1, BLOCK_PIXELS / width))
                if (source != null) System.arraycopy(source, row * width, target, row * width, (next - row) * width)
                for (work in rows) work.apply(target, row, next)
                row = next
            }
        }
        copy = null
        index = end
    }
    return current
}

private const val BLOCK_PIXELS = 1 shl 14

internal suspend fun prepareBases(pipeline: StillPipeline, source: IntArray, frame: StageFrame, work: IntArray, spare: IntArray) {
    for (base in pipeline.bases) {
        val before = pipeline.stages.takeWhile { it !== base }
        val pixels = runStages(before, work, frame, spare, source)
        val area = base.area
        val inner = EditCrop(((area.left - frame.left) / frame.stepX).toInt().coerceIn(0, frame.width),
            ((area.top - frame.top) / frame.stepY).toInt().coerceIn(0, frame.height),
            kotlin.math.ceil((area.right - frame.left) / frame.stepX).toInt().coerceIn(0, frame.width),
            kotlin.math.ceil((area.bottom - frame.top) / frame.stepY).toInt().coerceIn(0, frame.height))
        base.collect(pixels, frame, inner)
        base.complete()
    }
}

internal data class StageMemory(val halo: Int = 0, val base: Long = 0, val tiles: Long = 0) {
    fun bytes(outputWidth: Int): Long {
        val haloBytes = if (halo == 0) 0L else {
            val width = min(outputWidth.toLong(), StillTilePlanner.CHUNK_PIXELS.toLong())
            val chunk = StillTilePlanner.CHUNK_PIXELS + 2L * halo * (width + StillTilePlanner.CHUNK_PIXELS / max(1L, width)) + 4L * halo * halo
            4L * 2 * halo * (outputWidth + 2L * halo) + 4L * (3 * chunk - 2L * StillTilePlanner.CHUNK_PIXELS)
        }
        return haloBytes + base + tiles
    }

    companion object {
        val NONE = StageMemory()
    }
}
