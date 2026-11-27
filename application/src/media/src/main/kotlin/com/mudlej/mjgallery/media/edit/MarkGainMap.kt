package com.mudlej.mjgallery.media.edit

import kotlin.math.max
import kotlin.math.min

internal object MarkGainMap {
    const val REACH = 2.0

    fun neutralise(map: GainPlane, picture: PixelSize, recipe: EditRecipe, set: MarkSet, neutral: Int) {
        if (recipe.marks.isEmpty()) return
        val sx = map.width.toDouble() / picture.width
        val sy = map.height.toDouble() / picture.height
        val space = MarkSpace { x, y -> PlanePoint(x * sx - 0.5, y * sy - 0.5) }
        val mask = IntArray(map.width * map.height)
        val cover = MarkRaster.Cover()
        for (mark in recipe.marks) {
            if (mark is TextMark) {
                val extent = set.texts[mark.body to mark.font]?.second ?: continue
                val box = TextPlacement.of(mark, extent, picture, space).bounds()
                val grow = REACH.toInt()
                for (y in max(0, box[1] - grow) until min(map.height, box[3] + grow)) {
                    val from = (box[0] - grow).coerceIn(0, map.width)
                    val to = (box[2] + grow).coerceIn(from, map.width)
                    if (from < to) java.util.Arrays.fill(mask, y * map.width + from, y * map.width + to, -1)
                }
                continue
            }
            if (mark is PictureMark) {
                val a = space.map(mark.frame.left.toDouble(), mark.frame.top.toDouble())
                val b = space.map(mark.frame.right.toDouble(), mark.frame.bottom.toDouble())
                val from = (kotlin.math.floor(a.x - REACH).toInt()).coerceIn(0, map.width)
                val to = (kotlin.math.ceil(b.x + REACH).toInt() + 1).coerceIn(from, map.width)
                for (y in max(0, kotlin.math.floor(a.y - REACH).toInt()) until min(map.height, kotlin.math.ceil(b.y + REACH).toInt() + 1)) {
                    if (from < to) java.util.Arrays.fill(mask, y * map.width + from, y * map.width + to, -1)
                }
                continue
            }
            val points = if (mark is StrokeMark) set.points[mark.points] ?: continue else null
            val extent = MarkShapes.extent(mark) ?: continue
            val width = when (mark) {
                is StrokeMark -> mark.width
                is LineMark -> mark.width
                is ShapeMark -> mark.width
                else -> 0f
            }
            val centre = PlanePoint((extent.left + extent.right) / 2.0, (extent.top + extent.bottom) / 2.0)
            val shape = MarkShapes.shape(MarkShapes.lines(mark, picture, points), MarkShapes.widthPixels(width, picture), centre, space,
                -1, MarkRaster.ONE, grow = REACH)
            MarkRaster.paint(shape, mask, map.width, 0, map.height, cover)
        }
        for (i in 0 until map.width * map.height) if (mask[i] != 0) map.pixels[i] = neutral
    }
}
