package com.mudlej.mjgallery.media.edit

import android.content.ContentResolver
import android.graphics.ImageDecoder
import android.net.Uri
import com.mudlej.mjgallery.media.privacy.ImageContainer
import java.io.File
import java.io.FileInputStream
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

internal data class HideTier(val margin: Int, val level: Int, val mean: Double)

internal data class HideTolerance(val tiers: List<HideTier>) {
    constructor(margin: Int, level: Int) : this(listOf(HideTier(margin, level, level.toDouble())))
}

internal object HideCheck {
    private const val BAND_PIXELS = 16L shl 20

    fun tolerance(output: StillOutput): HideTolerance = when (output) {
        StillOutput.PNG, StillOutput.WEBP_LOSSLESS -> HideTolerance(0, 0)
        StillOutput.JPEG, StillOutput.HEIC, StillOutput.HEIF ->
            HideTolerance(listOf(HideTier(8, 16, 2.0), HideTier(2, 32, 6.0), HideTier(0, 255, 32.0)))
        StillOutput.WEBP_LOSSY -> HideTolerance(listOf(HideTier(8, 12, 2.0), HideTier(2, 32, 6.0), HideTier(0, 255, 32.0)))
        StillOutput.AVIF -> HideTolerance(listOf(HideTier(16, 24, 3.0), HideTier(2, 48, 8.0), HideTier(0, 255, 40.0)))
    }

    fun verify(resolver: ContentResolver, file: File, output: StillOutput, recipe: EditRecipe, source: PixelSize,
        above: List<OutputCover> = emptyList()): HideChecked? {
        if (recipe.hides.none { it.style == HideStyle.REDACT }) return null
        fun fail(): Nothing = throw Refusal(EditFailure.VERIFY_FAILED)
        val targets = HideTargets(recipe, source, tolerance(output), above)
        if (targets.areas.isEmpty()) return null
        val header = StillHeaders.read(ImageDecoder.createSource(file))
        if (header.width != targets.output.width || header.height != targets.output.height) fail()
        val container = FileInputStream(file).channel.use(ImageContainer::sniff) ?: fail()
        val uri = Uri.fromFile(file)
        val tiles: StillTiles = RegionTiles.policy(container)?.let { RegionTiles.open(resolver, uri, container, header, it) ?: fail() }
            ?: WholeTiles(StillDecoder.decode(resolver, uri))
        tiles.use { decoded ->
            val box = targets.box
            val rows = max(1, min(box.height.toLong(), BAND_PIXELS / box.width).toInt())
            val values = IntArray(rows * box.width)
            for (top in box.top until box.bottom step rows) {
                val band = EditCrop(box.left, top, box.right, min(box.bottom, top + rows))
                decoded.region(band).use { it.read(band, values) }
                targets.judge(band, values)
            }
        }
        val result = targets.result()
        if (!result.passed) fail()
        return result
    }
}

internal class HideChecked(val passed: Boolean, val checked: List<Long>, val largest: Int)

internal class HideTargets(recipe: EditRecipe, source: PixelSize, private val tolerance: HideTolerance,
    private val above: List<OutputCover> = emptyList()) {
    private val layout = HideLayout.of(recipe, source)
    private val crop = recipe.crop
    private val orientation = recipe.orientation
    val output: PixelSize = EditGeometry.displaySize(crop.width, crop.height, orientation)

    inner class Area(val index: Int, val box: EditCrop, val tier: HideTier) {
        val place = layout.places[index]
        val margin: Int get() = tier.margin
        var checked = 0L
        var sum = 0L
        var largest = 0
    }

    val areas: List<Area> = layout.places.indices.mapNotNull { index ->
        val place = layout.places[index]
        if (place.empty || place.area.style != HideStyle.REDACT) return@mapNotNull null
        val box = outputBox(place.bounds) ?: return@mapNotNull null
        val tier = tolerance.tiers.firstOrNull { holds(index, box, it.margin) } ?: return@mapNotNull null
        Area(index, box, tier)
    }

    val box: EditCrop = if (areas.isEmpty()) EditCrop(0, 0, 1, 1) else EditCrop(areas.minOf { it.box.left }, areas.minOf { it.box.top },
        areas.maxOf { it.box.right }, areas.maxOf { it.box.bottom })

    private fun picture(x: Int, y: Int): PlanePoint = EditGeometry.toSource(x + 0.5, y + 0.5, crop.width, crop.height, orientation)
        .let { PlanePoint(it.x + crop.left, it.y + crop.top) }

    private fun outputBox(bounds: PlaneBox): EditCrop? {
        val left = max(bounds.left, crop.left.toDouble()) - crop.left
        val top = max(bounds.top, crop.top.toDouble()) - crop.top
        val right = min(bounds.right, crop.right.toDouble()) - crop.left
        val bottom = min(bounds.bottom, crop.bottom.toDouble()) - crop.top
        if (left >= right || top >= bottom) return null
        val a = EditGeometry.toDisplay(left, top, crop.width, crop.height, orientation)
        val b = EditGeometry.toDisplay(right, bottom, crop.width, crop.height, orientation)
        val x0 = floor(min(a.x, b.x)).toInt().coerceIn(0, output.width)
        val y0 = floor(min(a.y, b.y)).toInt().coerceIn(0, output.height)
        val x1 = ceil(max(a.x, b.x)).toInt().coerceIn(0, output.width)
        val y1 = ceil(max(a.y, b.y)).toInt().coerceIn(0, output.height)
        return if (x0 < x1 && y0 < y1) EditCrop(x0, y0, x1, y1) else null
    }

    private fun holds(index: Int, box: EditCrop, margin: Int): Boolean =
        (box.top until box.bottom).any { y -> span(index, box, y, margin).any { x -> clear(index, x, y, margin) } }

    private fun span(index: Int, box: EditCrop, y: Int, margin: Int): IntRange {
        var first = box.left
        while (first < box.right && !inside(index, first, y, margin)) first++
        if (first == box.right) return IntRange.EMPTY
        var last = box.right - 1
        while (last > first && !inside(index, last, y, margin)) last--
        return first..last
    }

    private fun inside(index: Int, x: Int, y: Int, margin: Int): Boolean {
        val (px, py) = picture(x, y)
        val place = layout.places[index]
        if (!place.contains(px, py)) return false
        if (margin == 0) return true
        val m = margin.toDouble()
        return place.contains(px - m, py - m) && place.contains(px + m, py - m) && place.contains(px - m, py + m) &&
            place.contains(px + m, py + m)
    }

    private fun clear(index: Int, x: Int, y: Int, margin: Int): Boolean {
        if (index == layout.places.lastIndex) return true
        val (px, py) = picture(x, y)
        for (later in index + 1 until layout.places.size) {
            val other = layout.places[later]
            if (margin == 0) { if (other.contains(px, py)) return false; continue }
            val b = other.bounds
            if (px >= b.left - margin && px <= b.right + margin && py >= b.top - margin && py <= b.bottom + margin) return false
        }
        return true
    }

    private val rowSpans = HashMap<Int, List<IntRange>>()

    private fun spansOf(row: Int): List<IntRange> = rowSpans.getOrPut(row) {
        val spans = ArrayList<IntRange>()
        for (cover in above) cover.spans(row, spans)
        spans
    }

    fun judge(band: EditCrop, values: IntArray) {
        rowSpans.clear()
        for (area in areas) {
            val color = area.place.color
            val top = max(band.top, area.box.top)
            val bottom = min(band.bottom, area.box.bottom)
            for (y in top until bottom) {
                val near = if (above.isEmpty()) emptyList()
                else (max(0, y - area.margin)..min(output.height - 1, y + area.margin)).flatMap(::spansOf)
                for (x in span(area.index, area.box, y, area.margin)) {
                    if (!clear(area.index, x, y, area.margin) || near.any { x >= it.first - area.margin && x <= it.last + area.margin }) continue
                    val value = values[(y - band.top) * band.width + x - band.left]
                    val difference = if (value ushr 24 != 0xff) 255 else max(max(abs(((value shr 16) and 0xff) - ((color shr 16) and 0xff)),
                        abs(((value shr 8) and 0xff) - ((color shr 8) and 0xff))), abs((value and 0xff) - (color and 0xff)))
                    area.checked++
                    area.sum += difference
                    area.largest = max(area.largest, difference)
                }
            }
        }
    }

    fun result(): HideChecked {
        val passed = areas.all { area ->
            area.checked == 0L || area.largest <= area.tier.level && area.sum <= area.tier.mean * area.checked
        }
        return HideChecked(passed, areas.map { it.checked }, areas.maxOfOrNull { it.largest } ?: 0)
    }
}
