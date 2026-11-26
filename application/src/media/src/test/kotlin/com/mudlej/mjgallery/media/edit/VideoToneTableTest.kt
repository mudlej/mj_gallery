package com.mudlej.mjgallery.media.edit

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VideoToneTableTest {
    private class Error(val max: Int, val mean: Double, val aboveBlackMax: Int, val greyMax: Int, val greyMean: Double) {
        override fun toString() = "max %d, mean %.3f, above 16 max %d, near grey max %d mean %.3f".format(max, mean, aboveBlackMax, greyMax,
            greyMean)
    }

    private fun error(tone: ToneColor): Error {
        val n = VideoToneTable.SIZE
        val cube = VideoToneTable.sample(tone)
        val tables = ToneColorTables.of(tone)
        val exact = IntArray(256)
        var sum = 0L
        var count = 0L
        var worst = 0
        var aboveBlack = 0
        var greySum = 0L
        var greyCount = 0L
        var greyWorst = 0
        val scale = (n - 1) / 255.0
        val row = IntArray(256)
        for (r in 0 until 256) for (g in 0 until 256) {
            for (b in 0 until 256) row[b] = -0x1000000 or (r shl 16) or (g shl 8) or b
            row.copyInto(exact)
            tables.apply(exact, 0, 256)
            val fr = r * scale
            val r0 = minOf(fr.toInt(), n - 2)
            val wr = fr - r0
            val fg = g * scale
            val g0 = minOf(fg.toInt(), n - 2)
            val wg = fg - g0
            for (b in 0 until 256) {
                val fb = b * scale
                val b0 = minOf(fb.toInt(), n - 2)
                val wb = fb - b0
                val chroma = max(r, max(g, b)) - minOf(r, g, b)
                for (shift in intArrayOf(16, 8, 0)) {
                    var value = 0.0
                    for (dr in 0..1) for (dg in 0..1) for (db in 0..1) {
                        val w = (if (dr == 1) wr else 1 - wr) * (if (dg == 1) wg else 1 - wg) * (if (db == 1) wb else 1 - wb)
                        if (w == 0.0) continue
                        value += w * (cube[(b0 + db) + n * ((g0 + dg) + n * (r0 + dr))] shr shift and 0xff)
                    }
                    val e = abs(value.roundToInt() - (exact[b] shr shift and 0xff))
                    sum += e
                    count++
                    worst = max(worst, e)
                    if (minOf(r, g, b) >= 16) aboveBlack = max(aboveBlack, e)
                    if (chroma <= 8) {
                        greySum += e
                        greyCount++
                        greyWorst = max(greyWorst, e)
                    }
                }
            }
        }
        return Error(worst, sum.toDouble() / count, aboveBlack, greyWorst, greySum.toDouble() / greyCount)
    }

    private val single = listOf<(Int) -> ToneColor>(
        { ToneColor(exposure = it) }, { ToneColor(brightness = it) }, { ToneColor(contrast = it) }, { ToneColor(highlights = it) },
        { ToneColor(shadows = it) }, { ToneColor(blackPoint = it) }, { ToneColor(saturation = it) }, { ToneColor(vibrance = it) },
        { ToneColor(warmth = it) }, { ToneColor(tint = it) },
    ).flatMap { field -> listOf(field(-100), field(100)) }

    @Test fun `an identity edit samples an identity table, which reproduces every colour`() {
        val cube = VideoToneTable.sample(ToneColor.IDENTITY)
        val n = VideoToneTable.SIZE
        for (r in 0 until n) for (g in 0 until n) for (b in 0 until n) {
            val step = VideoToneTable.STEP
            assertEquals(-0x1000000 or (r * step shl 16) or (g * step shl 8) or (b * step), cube[b + n * (g + n * r)])
        }
        val error = error(ToneColor.IDENTITY)
        assertEquals(0, error.max)
        assertNull(VideoToneTable.lumaCurve(ToneColor.IDENTITY, fullRange = false))
    }

    @Test fun `the grid is aligned to 8-bit levels, so the table equals the photo maths at every grid point`() {
        assertEquals(52, VideoToneTable.SIZE)
        assertEquals(255, VideoToneTable.STEP * (VideoToneTable.SIZE - 1))
        assertTrue(VideoToneTable.SIZE * VideoToneTable.SIZE <= 4096)
        val tone = ToneColor(20, -15, 35, -40, 45, 10, 25, -30, 15, -10)
        val cube = VideoToneTable.sample(tone)
        val tables = ToneColorTables.of(tone)
        val n = VideoToneTable.SIZE
        val step = VideoToneTable.STEP
        val grid = IntArray(n * n * n) { val r = it / (n * n); val g = it / n % n; val b = it % n
            -0x1000000 or (r * step shl 16) or (g * step shl 8) or (b * step) }
        tables.apply(grid, 0, grid.size)
        assertArrayEquals(grid, cube)
    }

    @Test fun `every slider alone at its ends stays within three levels above black and nine near black`() {
        val errors = single.map { it to error(it) }
        errors.forEach { (tone, error) -> println("$tone: $error") }
        errors.forEach { (tone, error) ->
            assertTrue(error.mean <= 0.26, "$tone $error")
            assertTrue(error.aboveBlackMax <= 3, "$tone $error")
            assertTrue(error.max <= 9, "$tone $error")
            assertTrue(error.greyMax <= 9 && error.greyMean <= 0.24, "$tone $error")
        }
    }

    @Test fun `ordinary combinations stay within three levels, also near grey`() {
        for (tone in listOf(ToneColor(brightness = 30, warmth = 40), ToneColor(20, -15, 35, -40, 45, 10, 25, -30, 15, -10),
            ToneColor(exposure = -30, contrast = 25, saturation = 40, tint = 20),
            ToneColor(exposure = -15, brightness = 30, blackPoint = -30, warmth = 40),
            ToneColor(exposure = -25, contrast = 35, blackPoint = -15, saturation = -40, tint = -25))) {
            val error = error(tone)
            println("$tone: $error")
            assertTrue(error.max <= 3 && error.mean <= 0.3 && error.greyMax <= 3, "$tone $error")
        }
    }

    @Test fun `extreme combinations are bounded where the curves bend hardest`() {
        val strong = error(ToneColor(contrast = 100, saturation = 100, vibrance = 100))
        val every = error(ToneColor(100, 100, 100, 100, 100, 100, 100, 100, 100, 100))
        val none = error(ToneColor(-100, -100, -100, -100, -100, -100, -100, -100, -100, -100))
        println("contrast, saturation, vibrance 100: $strong\nall 100: $every\nall −100: $none")
        assertTrue(strong.max <= 10 && strong.mean <= 0.29 && strong.greyMean <= 1.03, "$strong")
        assertTrue(every.max <= 32 && every.mean <= 0.31 && every.greyMean <= 0.73, "$every")
        assertTrue(none.max <= 1 && none.mean <= 0.16, "$none")
    }

    @Test fun `the luma curve follows a grey through the photo maths in either range`() {
        val tone = ToneColor(brightness = 40)
        val full = checkNotNull(VideoToneTable.lumaCurve(tone, fullRange = true))
        val table = ToneColorTables.table(tone, 1)
        assertEquals(table[128], full[128])
        assertEquals(0, full[0])
        val limited = checkNotNull(VideoToneTable.lumaCurve(tone, fullRange = false))
        assertEquals(16, limited[16])
        assertEquals(235, limited[235])
        assertTrue(limited[126] > 126)
    }
}
