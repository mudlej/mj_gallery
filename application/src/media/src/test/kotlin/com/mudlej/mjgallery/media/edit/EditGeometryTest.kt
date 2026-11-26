package com.mudlej.mjgallery.media.edit

import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class EditGeometryTest {
    private val all = (0..3).flatMap { q -> listOf(EditOrientation(q, false), EditOrientation(q, true)) }

    private class Grid(val width: Int, val height: Int, val pixels: IntArray) {
        operator fun get(x: Int, y: Int) = pixels[y * width + x]
        fun mirrored() = Grid(width, height, IntArray(width * height) { this[width - 1 - it % width, it / width] })
        fun flippedVertically() = Grid(width, height, IntArray(width * height) { this[it % width, height - 1 - it / width] })
        fun rotatedClockwise() = Grid(height, width, IntArray(width * height) { this[it / height, height - 1 - it % height] })
        fun rotatedCounterClockwise() = Grid(height, width, IntArray(width * height) { this[width - 1 - it / height, it % height] })
        fun crop(rect: EditCrop) = Grid(rect.width, rect.height, IntArray(rect.width * rect.height) {
            this[rect.left + it % rect.width, rect.top + it / rect.width]
        })
        fun oriented(o: EditOrientation): Grid {
            var grid = if (o.mirrored) mirrored() else this
            repeat(o.quarterTurns) { grid = grid.rotatedClockwise() }
            return grid
        }
    }

    private fun grid(random: Random, width: Int, height: Int) = Grid(width, height, IntArray(width * height) { random.nextInt() })

    private fun assertGrid(expected: Grid, actual: Grid, message: String) {
        assertEquals(expected.width to expected.height, actual.width to actual.height, message)
        assertArrayEquals(expected.pixels, actual.pixels, message)
    }

    private fun oriented(source: Grid, o: EditOrientation): Grid {
        val size = EditGeometry.displaySize(source.width, source.height, o)
        return Grid(size.width, size.height, EditGeometry.orient(source.pixels, source.width, source.height, o))
    }

    @Test fun `rotate clockwise once maps the top-left pixel to the top-right`() {
        val source = Grid(3, 2, intArrayOf(1, 2, 3, 4, 5, 6))
        assertGrid(Grid(2, 3, intArrayOf(4, 1, 5, 2, 6, 3)), oriented(source, EditOrientation(1)), "cw")
        assertGrid(Grid(3, 2, intArrayOf(3, 2, 1, 6, 5, 4)), oriented(source, EditOrientation(0, true)), "mirror")
        assertGrid(Grid(2, 3, intArrayOf(6, 3, 5, 2, 4, 1)), oriented(source, EditOrientation(1, true)), "mirror then cw")
    }

    @Test fun `orient matches mirror-then-rotate brute force for all orientations and sizes`() {
        val random = Random(7)
        for (width in 1..9) for (height in 1..9) {
            val source = grid(random, width, height)
            all.forEach { assertGrid(source.oriented(it), oriented(source, it), "$width×$height $it") }
        }
    }

    @Test fun `contract rotations and flips equal display-space operations on the oriented image`() {
        val random = Random(11)
        val source = grid(random, 7, 4)
        all.forEach { o ->
            val shown = oriented(source, o)
            assertGrid(shown.rotatedClockwise(), oriented(source, o.rotatedClockwise()), "cw $o")
            assertGrid(shown.rotatedCounterClockwise(), oriented(source, o.rotatedCounterClockwise()), "ccw $o")
            assertGrid(shown.mirrored(), oriented(source, o.flippedHorizontally()), "flip h $o")
            assertGrid(shown.flippedVertically(), oriented(source, o.flippedVertically()), "flip v $o")
        }
    }

    @Test fun `operations compose into a group of eight distinct orientations`() {
        val random = Random(3)
        val source = grid(random, 5, 3)
        assertEquals(8, all.map { oriented(source, it).pixels.toList() }.toSet().size)
        all.forEach { o ->
            assertEquals(o, o.rotatedClockwise().rotatedCounterClockwise())
            assertEquals(o, o.flippedHorizontally().flippedHorizontally())
            assertEquals(o, o.flippedVertically().flippedVertically())
            assertEquals(o, o.rotatedClockwise().rotatedClockwise().rotatedClockwise().rotatedClockwise())
        }
    }

    @Test fun `display size swaps only for quarter turns`() {
        all.forEach { o ->
            val size = EditGeometry.displaySize(40, 30, o)
            assertEquals(if (o.quarterTurns % 2 == 1) PixelSize(30, 40) else PixelSize(40, 30), size)
        }
    }

    @Test fun `display and source rectangles are exact inverses`() {
        val random = Random(19)
        repeat(4000) {
            val width = random.nextInt(1, 300)
            val height = random.nextInt(1, 300)
            val left = random.nextInt(0, width)
            val top = random.nextInt(0, height)
            val crop = EditCrop(left, top, random.nextInt(left + 1, width + 1), random.nextInt(top + 1, height + 1))
            all.forEach { o ->
                val shown = EditGeometry.toDisplay(crop, width, height, o)
                val size = EditGeometry.displaySize(width, height, o)
                check(shown.left >= 0 && shown.top >= 0 && shown.right <= size.width && shown.bottom <= size.height) { "$shown $o" }
                assertEquals(crop, EditGeometry.toSource(shown, width, height, o), "$o")
                assertEquals(if (o.swapsAxes) crop.height to crop.width else crop.width to crop.height, shown.width to shown.height)
                assertEquals(shown, EditGeometry.toDisplay(EditGeometry.toSource(shown, width, height, o), width, height, o))
            }
        }
    }

    @Test fun `cropping then orienting equals orienting then cropping the display rectangle`() {
        val random = Random(23)
        repeat(300) {
            val width = random.nextInt(1, 24)
            val height = random.nextInt(1, 24)
            val source = grid(random, width, height)
            val left = random.nextInt(0, width)
            val top = random.nextInt(0, height)
            val crop = EditCrop(left, top, random.nextInt(left + 1, width + 1), random.nextInt(top + 1, height + 1))
            all.forEach { o ->
                val expected = oriented(source, o).crop(EditGeometry.toDisplay(crop, width, height, o))
                assertGrid(expected, oriented(source.crop(crop), o), "$width×$height $crop $o")
                assertGrid(source.crop(crop).oriented(o), expected, "reference $o")
            }
        }
    }

    @Test fun `a full crop maps to the full display rectangle`() {
        all.forEach { o ->
            val size = EditGeometry.displaySize(257, 131, o)
            assertEquals(EditCrop(0, 0, size.width, size.height), EditGeometry.toDisplay(EditCrop(0, 0, 257, 131), 257, 131, o))
        }
    }
}
