package com.mudlej.mjgallery.media.edit

import android.graphics.Gainmap
import androidx.annotation.RequiresApi
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

internal fun interface OutputCover {
    fun spans(row: Int, spans: MutableList<IntRange>)
}

internal object NeutralGainMap {
    @RequiresApi(34)
    fun encoding(gainmap: Gainmap): GainEncoding = GainEncoding(gainmap.ratioMin, gainmap.ratioMax, gainmap.gamma)
}

internal object HideCovers {
    fun of(recipe: EditRecipe, source: PixelSize, strokes: HideStrokes? = null): List<OutputCover> {
        val boxed = recipe.hides.flatMap { area ->
            strokes?.reach(area, source)?.boxes()?.map { HideArea(area.id, EditShape.RECTANGLE, it, area.style) } ?: listOf(area)
        }
        val layout = HideLayout.of(recipe.copy(hides = boxed), source)
        val crop = recipe.crop
        val orientation = recipe.orientation
        val output = EditGeometry.displaySize(crop.width, crop.height, orientation)
        fun picture(x: Double, y: Double): PlanePoint = EditGeometry.toSource(x, y, crop.width, crop.height, orientation)
            .let { PlanePoint(it.x + crop.left, it.y + crop.top) }
        return layout.places.filterNot { it.empty }.map { place ->
            OutputCover { row, spans ->
                val p0 = picture(0.0, row + 0.5)
                val p1 = picture(output.width.toDouble(), row + 0.5)
                val s0 = place.source(p0.x, p0.y)
                val s1 = place.source(p1.x, p1.y)
                if (s0 == null || s1 == null) {
                    spans += 0 until output.width
                    return@OutputCover
                }
                val range = place.crossing(s0, s1) ?: return@OutputCover
                val dx = p1.x - p0.x
                val dy = p1.y - p0.y
                val length = dx * dx + dy * dy
                fun along(u: Double): Double {
                    val bounded = u.coerceIn(-1e6, 1e6)
                    val q = place.picture(s0.x + bounded * (s1.x - s0.x), s0.y + bounded * (s1.y - s0.y))
                    return ((q.x - p0.x) * dx + (q.y - p0.y) * dy) / length
                }
                val a = along(range.start)
                val b = along(range.endInclusive)
                val from = (min(a, b).coerceIn(0.0, 1.0) * output.width).let { floor(it).toInt() - 1 }
                val to = (max(a, b).coerceIn(0.0, 1.0) * output.width).let { ceil(it).toInt() + 1 }
                val first = from.coerceIn(0, output.width - 1)
                val last = to.coerceIn(0, output.width - 1)
                if (max(a, b) >= 0.0 && min(a, b) <= 1.0 && first <= last) spans += first..last
            }
        }
    }
}
