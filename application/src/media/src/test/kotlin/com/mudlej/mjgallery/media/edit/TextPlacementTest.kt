package com.mudlej.mjgallery.media.edit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TextPlacementTest {
    private val picture = PixelSize(400, 300)
    private val extent = TextExtent(200.0, 50.0)
    private val hash = ContentHash("0123456789abcdef".repeat(4))

    private fun mark(upright: EditOrientation) = TextMark(1, hash, ImagePoint(200f, 150f), 0.1f, -0x1000000, upright = upright)

    private fun orientations(): List<EditOrientation> =
        (0..3).flatMap { turns -> listOf(false, true).map { mirrored -> EditOrientation(turns, mirrored) } }

    @Test fun `a text laid out upright in its own orientation reads upright in display`() {
        for (u in orientations()) {
            val m = mark(u)
            val placement = TextPlacement.of(m, extent, picture, MarkSpace.SOURCE)
            val matrix = placement.matrix
            fun image(lx: Double, ly: Double): PlanePoint {
                val x = matrix[0] * lx + matrix[1] * ly + matrix[2]
                val y = matrix[3] * lx + matrix[4] * ly + matrix[5]
                return EditGeometry.toDisplay(x, y, picture.width, picture.height, u)
            }
            val origin = image(0.0, 0.0)
            val alongX = image(1.0, 0.0)
            val alongY = image(0.0, 1.0)
            val k = alongX.x - origin.x
            assertTrue(k > 0.0, "$u")
            assertEquals(0.0, alongX.y - origin.y, 1e-9, "$u x axis y")
            assertEquals(0.0, alongY.x - origin.x, 1e-9, "$u y axis x")
            assertEquals(k, alongY.y - origin.y, 1e-9, "$u y axis y")
        }
    }

    @Test fun `the text's box swaps its sides with the picture's odd turns`() {
        for (u in orientations()) {
            val box = TextPlacement.box(mark(u), extent, picture)
            val ratio = box.width / box.height
            if (u.swapsAxes) assertEquals(50f / 200f, ratio, 1e-4f, "$u")
            else assertEquals(200f / 50f, ratio, 1e-4f, "$u")
        }
    }

    @Test fun `an upright identity text keeps the old placement matrix`() {
        val m = mark(EditOrientation())
        val s = TextPlacement.scale(m, picture)
        val matrix = TextPlacement.of(m, extent, picture, MarkSpace.SOURCE).matrix
        assertEquals(s, matrix[0], 1e-9, "a")
        assertEquals(s, matrix[4], 1e-9, "e")
        assertEquals(0.0, matrix[1], 1e-9, "b")
        assertEquals(0.0, matrix[3], 1e-9, "d")
    }
}
