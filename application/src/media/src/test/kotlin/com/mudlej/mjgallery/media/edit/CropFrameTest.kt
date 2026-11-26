package com.mudlej.mjgallery.media.edit

import kotlin.math.abs
import kotlin.math.min
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CropFrameTest {
    private val presets = listOf(CropAspect(1, 1), CropAspect(4, 3), CropAspect(3, 4), CropAspect(16, 9), CropAspect(9, 16),
        CropAspect(3, 2), CropAspect(2, 3), CropAspect(5, 4))

    private fun frame(width: Int, height: Int, aspect: CropAspect? = null, multiple: Int = 1) =
        CropFrame(width, height, EditCrop(0, 0, width, height), multiple = multiple).withAspect(aspect)

    private fun nearestMultiple(numerator: Long, denominator: Long, multiple: Int): Long {
        val steps = (2 * numerator + denominator * multiple) / (2 * denominator * multiple)
        return steps * multiple
    }

    private fun lockedHeight(width: Int, aspect: CropAspect, multiple: Int) =
        nearestMultiple(width.toLong() * aspect.height, aspect.width.toLong(), multiple).toInt()

    private fun feasible(frame: CropFrame): Boolean {
        val aspect = frame.aspect ?: return true
        var w = frame.minWidth
        while (w <= frame.width) {
            val h = lockedHeight(w, aspect, frame.multiple)
            if (h >= frame.minHeight && h <= frame.height) return true
            w += frame.multiple
        }
        return false
    }

    private fun assertValid(frame: CropFrame, context: String) {
        val r = frame.rect
        assertTrue(r.left >= 0 && r.top >= 0 && r.right <= frame.width && r.bottom <= frame.height, "inside $context $frame")
        assertEquals(0, r.width % frame.multiple, "width multiple $context $frame")
        assertEquals(0, r.height % frame.multiple, "height multiple $context $frame")
        val aspect = frame.aspect
        if (aspect == null || feasible(frame)) {
            assertTrue(r.width >= frame.minWidth && r.height >= frame.minHeight, "minimum $context $frame")
        }
        if (aspect != null && feasible(frame)) {
            assertEquals(lockedHeight(r.width, aspect, frame.multiple), r.height, "ratio $context $frame")
            assertTrue(2 * abs(r.height.toLong() * aspect.width - r.width.toLong() * aspect.height) <= aspect.width.toLong() * frame.multiple,
                "nearest $context $frame")
        }
    }

    @Test fun `minimum size is 32 or the whole dimension`() {
        assertEquals(32, frame(4000, 3000).minWidth)
        assertEquals(20, frame(20, 3000).minWidth)
        assertEquals(32, frame(4000, 3000, multiple = 2).minHeight)
        assertEquals(30, frame(31, 100, multiple = 2).minWidth)
        assertEquals(30, frame(31, 100, multiple = 2).full().rect.width)
    }

    @Test fun `dragging the left edge past the right edge clamps at the minimum width`() {
        val dragged = frame(4000, 3000).moveEdge(CropEdge.LEFT, 5000)
        assertEquals(EditCrop(3968, 0, 4000, 3000), dragged.rect)
        assertEquals(EditCrop(0, 0, 4000, 3000), dragged.moveEdge(CropEdge.LEFT, -50).rect)
        assertEquals(EditCrop(0, 0, 32, 3000), frame(4000, 3000).moveEdge(CropEdge.RIGHT, -10).rect)
        assertEquals(EditCrop(0, 2968, 4000, 3000), frame(4000, 3000).moveEdge(CropEdge.TOP, 3500).rect)
        assertEquals(EditCrop(0, 0, 4000, 32), frame(4000, 3000).moveEdge(CropEdge.BOTTOM, 3).rect)
    }

    @Test fun `free edges land exactly on the requested value and leave the other edges alone`() {
        val start = frame(4000, 3000).moveEdge(CropEdge.LEFT, 100).moveEdge(CropEdge.TOP, 200)
        assertEquals(EditCrop(100, 200, 4000, 3000), start.rect)
        assertEquals(EditCrop(100, 200, 1234, 3000), start.moveEdge(CropEdge.RIGHT, 1234).rect)
        assertEquals(EditCrop(100, 200, 4000, 2999), start.moveEdge(CropEdge.BOTTOM, 2999).rect)
        assertEquals(EditCrop(1000, 2000, 4000, 3000), start.moveCorner(CropCorner.TOP_LEFT, 1000, 2000).rect)
        assertEquals(EditCrop(100, 200, 4000, 3000), start.moveBy(-10, 0).moveBy(10, 0).rect)
        assertEquals(EditCrop(0, 0, 3900, 2800), start.moveBy(-500, -500).rect)
    }

    @Test fun `even multiple rounds edges to the nearest even span`() {
        val video = frame(1920, 1081, multiple = 2)
        assertEquals(EditCrop(0, 0, 1920, 1080), video.full().rect)
        assertEquals(EditCrop(100, 0, 1920, 1080), video.full().moveEdge(CropEdge.LEFT, 101).rect)
        assertEquals(EditCrop(0, 0, 1920, 1034), video.moveEdge(CropEdge.BOTTOM, 1033).rect)
    }

    @Test fun `square aspect on a 4000 by 3000 image centres a 3000 square`() {
        assertEquals(EditCrop(500, 0, 3500, 3000), frame(4000, 3000, CropAspect(1, 1)).rect)
        assertEquals(EditCrop(500, 0, 3500, 3000), frame(4000, 3000).withAspect(CropAspect(1, 1)).full().rect)
        assertEquals(EditCrop(0, 375, 4000, 2625), frame(4000, 3000, CropAspect(16, 9)).rect)
        assertEquals(EditCrop(0, 0, 4000, 3000), frame(4000, 3000, CropAspect(4000, 3000)).rect)
    }

    @Test fun `aspect lock next to a border shifts inside instead of escaping`() {
        val corner = CropFrame(4000, 3000, EditCrop(3800, 2900, 4000, 3000)).withAspect(CropAspect(1, 1))
        assertEquals(EditCrop(3800, 2800, 4000, 3000), corner.rect)
        val wide = CropFrame(4000, 3000, EditCrop(3000, 0, 4000, 100)).withAspect(CropAspect(9, 16))
        assertEquals(EditCrop(3000, 0, 4000, 1778), wide.rect)
        val grown = corner.moveEdge(CropEdge.LEFT, 0)
        assertEquals(EditCrop(1000, 0, 4000, 3000), grown.rect)
        val cornered = corner.moveCorner(CropCorner.TOP_LEFT, -100, -100)
        assertEquals(EditCrop(1000, 0, 4000, 3000), cornered.rect)
        assertEquals(EditCrop(0, 2968, 32, 3000), CropFrame(4000, 3000, EditCrop(0, 2900, 100, 3000), CropAspect(1, 1))
            .moveCorner(CropCorner.TOP_RIGHT, 0, 5000).rect)
    }

    @Test fun `aspect edge drags keep the opposite edge and the cross-axis centre`() {
        val start = CropFrame(4000, 3000, EditCrop(1000, 1000, 2000, 2000), CropAspect(1, 1))
        assertEquals(EditCrop(900, 950, 2000, 2050), start.moveEdge(CropEdge.LEFT, 900).rect)
        assertEquals(EditCrop(950, 900, 2050, 2000), start.moveEdge(CropEdge.TOP, 900).rect)
        assertEquals(EditCrop(1000, 1000, 1500, 1500), start.moveCorner(CropCorner.BOTTOM_RIGHT, 1500, 1200).rect)
        assertEquals(EditCrop(1000, 1000, 1800, 1800), start.moveCorner(CropCorner.BOTTOM_RIGHT, 1200, 1800).rect)
    }

    @Test fun `random edits always satisfy every invariant`() {
        val random = Random(42)
        repeat(3000) { round ->
            val multiple = if (random.nextInt(4) == 0) 2 else 1
            val width = random.nextInt(multiple, if (random.nextBoolean()) 80 else 6000)
            val height = random.nextInt(multiple, if (random.nextBoolean()) 80 else 6000)
            val aspect = when (random.nextInt(4)) {
                0 -> null
                1 -> presets.random(random)
                2 -> CropAspect(width, height)
                else -> CropAspect(random.nextInt(1, 12), random.nextInt(1, 12))
            }
            val left = random.nextInt(0, width)
            val top = random.nextInt(0, height)
            var frame = CropFrame(width, height, EditCrop(left, top, random.nextInt(left + 1, width + 1), random.nextInt(top + 1, height + 1)),
                multiple = multiple).withAspect(aspect)
            assertValid(frame, "start $round")
            repeat(25) { step ->
                val x = random.nextInt(-width / 2 - 10, width * 3 / 2 + 10)
                val y = random.nextInt(-height / 2 - 10, height * 3 / 2 + 10)
                val before = frame
                frame = when (random.nextInt(7)) {
                    0 -> frame.moveEdge(CropEdge.entries.random(random), if (random.nextBoolean()) x else y)
                    1 -> frame.moveCorner(CropCorner.entries.random(random), x, y)
                    2 -> frame.moveBy(x - width / 2, y - height / 2)
                    3 -> frame.withAspect(if (random.nextBoolean()) null else presets.random(random))
                    4 -> frame.full()
                    5 -> frame.withAspect(frame.aspect)
                    else -> frame.moveEdge(CropEdge.entries.random(random), random.nextInt(-5, 5) + before.rect.left)
                }
                assertValid(frame, "round $round step $step from $before")
                if (frame.aspect == before.aspect) assertEquals(frame, frame.constrained(), "stable $round $step")
            }
        }
    }

    @Test fun `free edge drags inside the valid range are exact`() {
        val random = Random(5)
        repeat(2000) {
            val width = random.nextInt(64, 3000)
            val height = random.nextInt(64, 3000)
            val start = CropFrame(width, height, EditCrop(0, 0, width, height))
            val right = random.nextInt(32, width + 1)
            val moved = start.moveEdge(CropEdge.RIGHT, right)
            assertEquals(EditCrop(0, 0, right, height), moved.rect)
            val left = random.nextInt(0, right - 31)
            assertEquals(EditCrop(left, 0, right, height), moved.moveEdge(CropEdge.LEFT, left).rect)
            val bottom = random.nextInt(32, height + 1)
            assertEquals(EditCrop(left, 0, right, bottom), moved.moveEdge(CropEdge.LEFT, left).moveEdge(CropEdge.BOTTOM, bottom).rect)
        }
    }

    @Test fun `moving keeps the size and stays inside`() {
        val random = Random(9)
        repeat(2000) {
            val width = random.nextInt(32, 2000)
            val height = random.nextInt(32, 2000)
            val left = random.nextInt(0, width - 31)
            val top = random.nextInt(0, height - 31)
            val start = CropFrame(width, height, EditCrop(left, top, random.nextInt(left + 32, width + 1), random.nextInt(top + 32, height + 1)))
            val moved = start.moveBy(random.nextInt(-3000, 3000), random.nextInt(-3000, 3000))
            assertEquals(start.rect.width to start.rect.height, moved.rect.width to moved.rect.height)
            assertValid(moved, "move")
        }
    }

    @Test fun `aspect sizes are the nearest pixel to the exact ratio`() {
        for (aspect in presets) for (width in listOf(97, 640, 1081, 4000)) {
            val frame = frame(width, min(width * 3, 5000), aspect)
            assertValid(frame, "$aspect $width")
        }
    }
}
