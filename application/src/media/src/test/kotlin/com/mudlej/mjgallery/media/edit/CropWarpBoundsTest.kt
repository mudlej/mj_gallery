package com.mudlej.mjgallery.media.edit

import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CropWarpBoundsTest {
    private val orientations = (0..3).flatMap { turns -> listOf(false, true).map { EditOrientation(turns, it) } }
    private val aspects = listOf(null, CropAspect(1, 1), CropAspect(4, 3), CropAspect(9, 16))

    private fun randomWarp(random: Random) = EditWarp(random.nextInt(-450, 451), random.nextInt(-100, 101), random.nextInt(-100, 101))

    private fun frame(width: Int, height: Int, warp: EditWarp, orientation: EditOrientation, rect: EditCrop, aspect: CropAspect?): CropFrame {
        val display = EditGeometry.displaySize(width, height, orientation)
        val bounds = PictureWarp.of(warp, width, height)?.edges.orEmpty().map { EditGeometry.toDisplay(it, width, height, orientation) }
        return CropFrame(display.width, display.height, EditGeometry.toDisplay(rect, width, height, orientation), aspect, 1, bounds)
    }

    private fun assertInside(frame: CropFrame, warp: PictureWarp?, width: Int, height: Int, orientation: EditOrientation, context: String) {
        assertTrue(frame.inside, "display $context $frame")
        val picture = EditGeometry.toSource(frame.rect, width, height, orientation)
        assertTrue(warp?.contains(picture) ?: true, "picture $context $picture")
        assertTrue(picture.left >= 0 && picture.top >= 0 && picture.right <= width && picture.bottom <= height, "box $context")
    }

    @Test fun `half-planes keep the same points under every orientation`() {
        val random = Random(4)
        repeat(200) {
            val width = random.nextInt(40, 900)
            val height = random.nextInt(40, 900)
            val warp = checkNotNull(PictureWarp.of(randomWarp(random).copy(straighten = random.nextInt(1, 451)), width, height))
            for (orientation in orientations) {
                val x = random.nextDouble(-50.0, width + 50.0)
                val y = random.nextDouble(-50.0, height + 50.0)
                val shown = EditGeometry.toDisplay(x, y, width, height, orientation)
                val back = EditGeometry.toSource(shown.x, shown.y, width, height, orientation)
                assertEquals(x, back.x, 1e-9)
                assertEquals(y, back.y, 1e-9)
                for (plane in warp.edges) {
                    val turned = EditGeometry.toDisplay(plane, width, height, orientation)
                    assertEquals(plane.slack(x, y), turned.slack(shown.x, shown.y), 1e-7)
                }
            }
        }
    }

    @Test fun `every edit keeps the corners inside the quad`() {
        val random = Random(16)
        repeat(300) { round ->
            val width = random.nextInt(64, 3000)
            val height = random.nextInt(64, 3000)
            val warp = randomWarp(random)
            val picture = PictureWarp.of(warp, width, height)
            val orientation = orientations[round % 8]
            val aspect = aspects[random.nextInt(aspects.size)]
            var frame = frame(width, height, warp, orientation, EditCrop(0, 0, width, height), aspect).constrained()
            assertInside(frame, picture, width, height, orientation, "start $warp")
            repeat(25) {
                val r = frame.rect
                frame = when (random.nextInt(6)) {
                    0 -> frame.moveEdge(CropEdge.entries.random(random), random.nextInt(-200, frame.width + 200))
                    1 -> frame.moveCorner(CropCorner.entries.random(random), random.nextInt(-100, frame.width + 100),
                        random.nextInt(-100, frame.height + 100))
                    2 -> frame.moveBy(random.nextInt(-r.width, r.width), random.nextInt(-r.height, r.height))
                    3 -> frame.full()
                    4 -> frame.withAspect(aspects[random.nextInt(aspects.size)])
                    else -> frame.moveEdge(CropEdge.entries.random(random), CropEdge.entries.random(random).let { r.left + random.nextInt(-5, 6) })
                }
                assertInside(frame, picture, width, height, orientation, "$warp $orientation")
            }
        }
    }

    @Test fun `shrinking about the centre is minimal and keeps the centre`() {
        val random = Random(23)
        repeat(400) { round ->
            val width = random.nextInt(200, 4000)
            val height = random.nextInt(200, 4000)
            val warp = randomWarp(random)
            val orientation = orientations[round % 8]
            val frame = frame(width, height, warp, orientation, EditCrop(0, 0, width, height), null)
            val display = frame.rect
            val fitted = frame.fitted()
            assertTrue(fitted.inside)
            if (warp.isIdentity) return@repeat
            val r = fitted.rect
            assertTrue(kotlin.math.abs((r.left + r.right) - (display.left + display.right)) <= 2, "centre x $warp")
            assertTrue(kotlin.math.abs((r.top + r.bottom) - (display.top + display.bottom)) <= 2, "centre y $warp")
            val scale = r.width.toDouble() / display.width
            val bigger = (scale + 2.0 / display.width + 2.0 / display.height)
            val hw = display.width / 2.0 * bigger
            val hh = display.height / 2.0 * bigger
            val cx = (display.left + display.right) / 2.0
            val cy = (display.top + display.bottom) / 2.0
            val grown = EditCrop(kotlin.math.floor(cx - hw).toInt(), kotlin.math.floor(cy - hh).toInt(), kotlin.math.ceil(cx + hw).toInt(),
                kotlin.math.ceil(cy + hh).toInt())
            assertFalse(CropBounds.fits(frame.bounds, grown), "not minimal $warp $r")
        }
    }

    @Test fun `the four corners of a fitted frame map back inside the source rectangle`() {
        val random = Random(31)
        repeat(300) { round ->
            val width = random.nextInt(64, 3000)
            val height = random.nextInt(64, 3000)
            val warp = randomWarp(random)
            val picture = PictureWarp.of(warp, width, height)
            val orientation = orientations[round % 8]
            val aspect = aspects[random.nextInt(aspects.size)]
            val fitted = frame(width, height, warp, orientation, EditCrop(0, 0, width, height), aspect).fitted()
            assertTrue(fitted.inside, "inside $warp $orientation")
            val r = fitted.rect
            for ((x, y) in listOf(r.left to r.top, r.right to r.top, r.left to r.bottom, r.right to r.bottom)) {
                val shown = EditGeometry.toSource(x.toDouble(), y.toDouble(), width, height, orientation)
                val source = picture?.let { checkNotNull(it.toSource(shown.x, shown.y)) { "outside $warp $orientation at $x, $y" } } ?: shown
                assertTrue(source.x >= -0.01 && source.x <= width + 0.01, "x $warp $orientation at $x, $y is $source")
                assertTrue(source.y >= -0.01 && source.y <= height + 0.01, "y $warp $orientation at $x, $y is $source")
            }
        }
    }

    @Test fun `no warp leaves the frame as before`() {
        val plain = CropFrame(400, 300, EditCrop(10, 20, 390, 280))
        assertEquals(plain.moveEdge(CropEdge.LEFT, -40), plain.copy(bounds = emptyList()).moveEdge(CropEdge.LEFT, -40))
        assertEquals(EditCrop(0, 20, 390, 280), plain.moveEdge(CropEdge.LEFT, -40).rect)
    }

    @Test fun `the screen's warp converts back to the picture's for every orientation`() {
        val random = Random(9)
        repeat(100) {
            val warp = randomWarp(random)
            for (orientation in orientations) {
                assertEquals(warp, PictureWarp.unshown(PictureWarp.shown(warp, orientation), orientation))
            }
        }
        assertEquals(EditWarp(-50, 0, 0), PictureWarp.shown(EditWarp(50, 0, 0), EditOrientation(0, true)))
        assertEquals(EditWarp(0, 0, 30), PictureWarp.shown(EditWarp(0, 30, 0), EditOrientation(1)))
    }
}
