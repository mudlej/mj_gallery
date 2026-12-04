package com.mudlej.mjgallery.media.edit

import kotlin.math.abs
import kotlin.math.max
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MarkStageTest {
    private val fixtures = MarkFixtures()
    private val red = -0x10000
    private val blue = -0xffff01
    private val yellow = -0x100

    private fun plain(width: Int, height: Int, color: Int = -0x1) = IntArray(width * height) { color }

    private fun scene(width: Int, height: Int): List<MarkItem> = listOf(
        fixtures.stroke(1, (0..40).map { ImagePoint(20f + it * 6f, 40f + 25f * kotlin.math.sin(it / 4f)) }, 0.02f, red),
        fixtures.stroke(2, listOf(ImagePoint(30f, 150f), ImagePoint(200f, 60f), ImagePoint(220f, 160f), ImagePoint(40f, 70f)), 0.08f, yellow,
            highlighter = true),
        LineMark(3, true, ImagePoint(250f, 180f), ImagePoint(120f, 110f), 0.015f, blue),
        ShapeMark(4, EditShape.RECTANGLE, ImageRect(60f, 30f, 180f, 120f), 0.012f, -0x1000000),
        ShapeMark(5, EditShape.ELLIPSE, ImageRect(150f, 20f, 290f, 140f), 0.01f, -0xff0100),
        fixtures.text(6, MarkTextBody("Hi 12\nok", false, "en"), ImagePoint(width / 2f, height / 2f), 0.12f, -0xff01),
    )

    @Test fun `stroke points and text bodies read back and refuse damage`() {
        val points = listOf(ImagePoint(10f, 20f), ImagePoint(110f, 70f), ImagePoint(60f, 20f))
        val bounds = StrokePoints.bounds(points)
        assertEquals(ImageRect(10f, 20f, 110f, 70f), bounds)
        val decoded = checkNotNull(StrokePoints.decode(StrokePoints.encode(points)))
        for (i in points.indices) {
            assertEquals(points[i].x, bounds.left + decoded[2 * i] * bounds.width, 0.002f)
            assertEquals(points[i].y, bounds.top + decoded[2 * i + 1] * bounds.height, 0.002f)
        }
        val bytes = StrokePoints.encode(points)
        assertNull(StrokePoints.decode(bytes.copyOf(bytes.size - 1)))
        assertNull(StrokePoints.decode(bytes.copyOf().also { it[4] = 9 }))
        val body = MarkTextBody("مرحبا ١٢٣\nline", true, "ar")
        assertEquals(body, MarkTextBody.decode(body.encode()))
        assertNull(MarkTextBody.decode(body.encode().copyOf(10)))
        assertNull(MarkTextBody.decode(body.encode().also { it[5] = 6 }))
    }

    @Test fun `edge coverage stays within the stated error of the exact share of each pixel`() {
        for ((thin, bounds) in listOf(false to (COVERAGE_LARGEST to COVERAGE_MEAN), true to (THIN_LARGEST to THIN_MEAN))) {
            val random = Random(4)
            var largest = 0.0
            var total = 0.0
            var count = 0
            repeat(60) {
                val radius = if (thin) 0.1 + random.nextDouble() * 0.4 else 0.5 + random.nextDouble() * 4
                val ax = random.nextDouble(4.0, 28.0)
                val ay = random.nextDouble(4.0, 28.0)
                val bx = random.nextDouble(4.0, 28.0)
                val by = random.nextDouble(4.0, 28.0)
                val shape = InkShape(listOf(InkLine(doubleArrayOf(ax, ay, bx, by), false)), radius, -0x1000000, MarkRaster.ONE)
                val pixels = IntArray(32 * 32)
                MarkRaster.paint(shape, pixels, 32, 0, 32, MarkRaster.Cover())
                for (y in 0 until 32) for (x in 0 until 32) {
                    val exact = exactShare(ax, ay, bx, by, radius, x, y)
                    val drawn = (pixels[y * 32 + x] ushr 24) / 255.0
                    if (exact == 0.0 && drawn == 0.0) continue
                    largest = max(largest, abs(exact - drawn))
                    total += abs(exact - drawn)
                    count++
                }
            }
            println("coverage error ${if (thin) "below" else "from"} 1 px wide: largest ${"%.3f".format(largest)} mean ${"%.4f".format(total / count)} over $count pixels")
            assertTrue(largest <= bounds.first, "thin $thin largest $largest")
            assertTrue(total / count <= bounds.second, "thin $thin mean ${total / count}")
        }
    }

    private fun exactShare(ax: Double, ay: Double, bx: Double, by: Double, r: Double, x: Int, y: Int): Double {
        var inside = 0
        val n = 64
        for (j in 0 until n) for (i in 0 until n) {
            val px = x - 0.5 + (i + 0.5) / n
            val py = y - 0.5 + (j + 0.5) / n
            val dx = bx - ax
            val dy = by - ay
            val t = (((px - ax) * dx + (py - ay) * dy) / (dx * dx + dy * dy)).coerceIn(0.0, 1.0)
            val ex = px - ax - t * dx
            val ey = py - ay - t * dy
            if (ex * ex + ey * ey <= r * r) inside++
        }
        return inside.toDouble() / (n * n)
    }

    @Test fun `opaque ink is exact inside a stroke and a self-crossing highlighter blends once`() {
        val w = 200
        val h = 200
        val pen = fixtures.stroke(1, listOf(ImagePoint(20f, 100f), ImagePoint(180f, 100f)), 0.1f, red)
        val cross = fixtures.stroke(2, listOf(ImagePoint(20f, 20f), ImagePoint(180f, 180f), ImagePoint(180f, 20f), ImagePoint(20f, 180f)),
            0.1f, yellow, highlighter = true)
        val grey = -0x7f7f80
        val recipe = EditRecipe(EditCrop(0, 0, w, h), marks = listOf(pen))
        val out = StillArrays.preview(plain(w, h, grey), w, h, recipe, pipeline = fixtures.pipeline(recipe, PixelSize(w, h))).values
        assertEquals(red, out[100 * w + 100])
        val marked = recipe.copy(marks = listOf(cross))
        val lit = StillArrays.preview(plain(w, h, grey), w, h, marked, pipeline = fixtures.pipeline(marked, PixelSize(w, h))).values
        assertEquals(lit[40 * w + 40], lit[100 * w + 100], "crossing")
        assertEquals(MarkRaster.blend(grey, yellow, MarkShapes.HIGHLIGHTER_OPACITY), lit[100 * w + 100])
        assertNotEquals(yellow, lit[100 * w + 100])
    }

    @Test fun `the preview equals the export at equal size, and bands and chunks equal the whole, for every orientation`() {
        val w = 300
        val h = 200
        val source = StillGoldenCases.photo(w, h, 8)
        val crop = EditCrop(13, 9, 287, 191)
        for (turns in 0..3) for (mirrored in listOf(false, true)) {
            val recipe = EditRecipe(crop, EditOrientation(turns, mirrored), ToneColor(contrast = 20), marks = scene(w, h))
            val pipeline = fixtures.pipeline(recipe, PixelSize(w, h))
            val whole = StillArrays.export(source, w, h, recipe, pipeline = pipeline)
            for ((rows, chunk) in listOf(1 to 1000, 7 to 333, 64 to 50_000)) {
                val banded = StillArrays.export(source, w, h, recipe, bandRows = rows, chunkPixels = chunk, pipeline = pipeline)
                assertArrayEquals(whole.values, banded.values, "$turns $mirrored $rows $chunk")
            }
            val preview = StillArrays.preview(source, w, h, recipe, pipeline = pipeline)
            assertArrayEquals(StillArrays.oriented(StillArrays.crop(preview, crop), recipe.orientation).values, whole.values, "$turns $mirrored")
        }
    }

    @Test fun `marks stay on the picture point they were drawn on through a warp`() {
        val w = 320
        val h = 240
        for (warp in listOf(EditWarp(150, 0, 0), EditWarp(-300, 60, -40), EditWarp(0, -100, 100))) {
            val dot = ImagePoint(90f, 70f)
            val recipe = EditRecipe(EditCrop(0, 0, w, h), warp = warp, marks = listOf(fixtures.stroke(1, listOf(dot), 0.03f, red)))
            val out = StillArrays.preview(plain(w, h), w, h, recipe, pipeline = fixtures.pipeline(recipe, PixelSize(w, h))).values
            val at = checkNotNull(PictureWarp.of(warp, w, h)).toPicture(dot.x.toDouble(), dot.y.toDouble())
            assertEquals(red, out[at.y.toInt() * w + at.x.toInt()], "$warp")
            val warped = StillArrays.preview(plain(w, h), w, h, recipe.copy(marks = emptyList())).values
            val inked = (0 until w * h).filter { out[it] != warped[it] }
            val cx = inked.map { it % w + 0.5 }.average()
            val cy = inked.map { it / w + 0.5 }.average()
            assertEquals(at.x, cx, 0.5, "$warp x")
            assertEquals(at.y, cy, 0.5, "$warp y")
        }
    }

    @Test fun `a smaller preview stays within the stated bound of the export scaled down`() {
        val w = 1200
        val h = 900
        val big = plain(w, h, -0x333334)
        val scale = 4f
        val marks = scene(300, 200).filter { it !is TextMark }.map { mark -> scaled(mark, scale) }
        val recipe = EditRecipe(EditCrop(0, 0, w, h), marks = marks)
        val pipeline = fixtures.pipeline(recipe, PixelSize(w, h))
        val export = StillArrays.export(big, w, h, recipe, pipeline = pipeline).values
        for (k in listOf(2, 3, 4)) {
            val preview = StillArrays.preview(box(big, w, h, k), w / k, h / k, recipe, PixelSize(w, h), pipeline = pipeline).values
            val (largest, average) = error(preview, box(export, w, h, k), w / k, h / k)
            println("marks 1/$k largest $largest mean ${"%.3f".format(average)}")
            assertTrue(largest <= SCALED_LARGEST && average <= SCALED_MEAN, "1/$k largest $largest mean $average")
        }
    }

    private fun scaled(mark: MarkItem, s: Float): MarkItem = when (mark) {
        is StrokeMark -> mark.copy(bounds = ImageRect(mark.bounds.left * s, mark.bounds.top * s, mark.bounds.right * s, mark.bounds.bottom * s))
        is LineMark -> mark.copy(start = ImagePoint(mark.start.x * s, mark.start.y * s), end = ImagePoint(mark.end.x * s, mark.end.y * s))
        is ShapeMark -> mark.copy(frame = ImageRect(mark.frame.left * s, mark.frame.top * s, mark.frame.right * s, mark.frame.bottom * s))
        is TextMark -> mark.copy(center = ImagePoint(mark.center.x * s, mark.center.y * s))
        is PictureMark -> mark.copy(frame = ImageRect(mark.frame.left * s, mark.frame.top * s, mark.frame.right * s, mark.frame.bottom * s))
    }

    @Test fun `text drawn in tiles of any height equals the text drawn in one piece`() {
        val w = 300
        val h = 200
        val text = fixtures.text(1, MarkTextBody("Tiles\nof text", false, "en"), ImagePoint(150f, 100f), 0.2f, blue, TextLook.PLATE)
        val recipe = EditRecipe(EditCrop(0, 0, w, h), warp = EditWarp(120, 0, 0), marks = listOf(text))
        val set = checkNotNull(fixtures.set(recipe))
        val (body, extent) = checkNotNull(set.texts[text.body to text.font])
        val frame = StageFrame.exact(EditCrop(0, 0, w, h), PixelSize(w, h), recipe.crop)
        val placement = TextPlacement.of(text, extent, PixelSize(w, h), MarkSpace.array(PictureWarp.of(recipe.warp, w, h), frame))
        fun drawn(rows: Int, cache: TileCache = TileCache()) = plain(w, h).also {
            TextTiles(MarkFixtures.BoxPainter, body, text, blue, placement, w, h, cache, rows).paint(it, w, 0, h)
        }
        val whole = drawn(h)
        assertTrue(whole.count { it != -0x1 } > 500)
        for (rows in listOf(1, 2, 7, 50)) assertArrayEquals(whole, drawn(rows), "$rows rows")
        assertArrayEquals(whole, drawn(3, TileCache(1)), "evicting")
    }

    @Test fun `a mark added over the kept preview equals the whole preview, and other changes are not drawn that way`() = kotlinx.coroutines.runBlocking {
        val w = 300
        val h = 200
        val source = StillGoldenCases.photo(w, h, 3)
        val first = EditRecipe(EditCrop(0, 0, w, h), tone = ToneColor(contrast = 25), finish = EditFinish(vignette = 30), marks = scene(w, h).take(3))
        val second = first.copy(marks = scene(w, h))
        val picture = PixelSize(w, h)
        val frame = StageFrame.of(EditCrop(0, 0, w, h), w, h, picture, first.crop)
        val marked = MarkedPreview()
        marked.keep(first, true, StillArrays.preview(source, w, h, first, pipeline = fixtures.pipeline(first, picture)).values)
        val drawn = checkNotNull(marked.appended(second, true, picture, StageInputs(fixtures.set(second)), frame))
        assertArrayEquals(StillArrays.preview(source, w, h, second, pipeline = fixtures.pipeline(second, picture)).values, drawn)
        assertNull(marked.appended(second.copy(tone = ToneColor()), true, picture, StageInputs(fixtures.set(second)), frame))
        assertNull(marked.appended(second.copy(marks = second.marks.drop(1)), true, picture, StageInputs(fixtures.set(second)), frame))
    }

    @Test fun `items that cannot be read are listed and left out, and the key follows the marks`() {
        val w = 50
        val h = 40
        val stroke = fixtures.stroke(1, listOf(ImagePoint(5f, 5f), ImagePoint(40f, 30f)), 0.05f, red)
        val gone = stroke.copy(id = 2, points = ContentHash("a".repeat(64)))
        val recipe = EditRecipe(EditCrop(0, 0, w, h), marks = listOf(stroke, gone))
        val set = checkNotNull(fixtures.set(recipe))
        assertEquals(setOf(gone.points), set.missing)
        assertNull(fixtures.set(recipe.copy(marks = emptyList())))
        assertNotEquals(StillPipeline.key(recipe, true), StillPipeline.key(recipe.copy(marks = listOf(stroke)), true))
        assertTrue(EditPart.MARKS in STILL_BUILT_PARTS)
        assertTrue(StillPipeline(recipe, PixelSize(w, h)).isEmpty)
    }

    @Test fun `the gain map follows each mark's drawn shape, never its box`() {
        val w = 400
        val h = 300
        val map = GainPlane(100, 75, 1, IntArray(100 * 75) { 200 })
        val line = LineMark(1, false, ImagePoint(40f, 40f), ImagePoint(360f, 260f), 0.01f, red)
        val text = fixtures.text(2, MarkTextBody("HDR", false, "en"), ImagePoint(300f, 80f), 0.1f, blue)
        val recipe = EditRecipe(EditCrop(0, 0, w, h), marks = listOf(line, text))
        val set = checkNotNull(fixtures.set(recipe))
        val exact = MarkGainMap.exact(map, PixelSize(w, h), PixelSize(w, h), recipe, set, null, 7)
        for (t in 0..100) {
            val x = (40 + 320.0 * t / 100).toInt()
            val y = (40 + 220.0 * t / 100).toInt()
            assertEquals(7, exact.pixels[y * w + x], "line at $t")
        }
        val box = TextPlacement.box(text, set.texts.getValue(text.body to text.font).second, PixelSize(w, h))
        var inBox = 0
        var changed = 0
        for (y in box.top.toInt() until box.bottom.toInt()) for (x in box.left.toInt() until box.right.toInt()) {
            inBox++
            if (exact.pixels[y * w + x] != 200) changed++
        }
        assertTrue(changed > 0 && changed * 10 < inBox * 9, "$changed of $inBox")
        for (y in 0 until h) for (x in 0 until w) {
            val far = distance(x + 0.5, y + 0.5, 40.0, 40.0, 360.0, 260.0) > 3.5 &&
                (x < box.left - 2 || x > box.right + 2 || y < box.top - 2 || y > box.bottom + 2)
            if (far) assertEquals(200, exact.pixels[y * w + x], "$x, $y")
        }
    }

    @Test fun `an exact gain map hugs the mark instead of leaving a wide ring`() {
        val w = 400
        val h = 300
        val map = GainPlane(100, 75, 1, IntArray(100 * 75) { 200 })
        val line = LineMark(1, false, ImagePoint(40f, 40f), ImagePoint(360f, 260f), 0.01f, red)
        val recipe = EditRecipe(EditCrop(0, 0, w, h), marks = listOf(line))
        val set = checkNotNull(fixtures.set(recipe))
        val exact = MarkGainMap.exact(map, PixelSize(w, h), PixelSize(w, h), recipe, set, null, 7)
        assertEquals(w, exact.width)
        assertEquals(h, exact.height)
        for (y in 0 until h) for (x in 0 until w) {
            val d = distance(x + 0.5, y + 0.5, 40.0, 40.0, 360.0, 260.0)
            if (d < 1.0) assertEquals(7, exact.pixels[y * w + x], "on the line at $x, $y")
            if (d > 2.6) assertEquals(200, exact.pixels[y * w + x], "beside the line at $x, $y")
        }
        assertEquals(200, map.pixels[0])
    }

    private fun distance(x: Double, y: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
        val dx = bx - ax
        val dy = by - ay
        val t = (((x - ax) * dx + (y - ay) * dy) / (dx * dx + dy * dy)).coerceIn(0.0, 1.0)
        return kotlin.math.hypot(x - ax - t * dx, y - ay - t * dy)
    }

    private fun error(a: IntArray, b: IntArray, w: Int, h: Int): Pair<Int, Double> {
        var largest = 0
        var total = 0L
        var count = 0
        for (y in 1 until h - 1) for (x in 1 until w - 1) for (shift in intArrayOf(0, 8, 16)) {
            val d = abs(((a[y * w + x] shr shift) and 0xff) - ((b[y * w + x] shr shift) and 0xff))
            largest = max(largest, d)
            total += d
            count++
        }
        return largest to total.toDouble() / count
    }

    private fun box(values: IntArray, w: Int, h: Int, k: Int): IntArray {
        val ow = w / k
        val oh = h / k
        return IntArray(ow * oh) { index ->
            val ox = index % ow
            val oy = index / ow
            var r = 0
            var g = 0
            var b = 0
            for (y in oy * k until oy * k + k) for (x in ox * k until ox * k + k) {
                val p = values[y * w + x]
                r += (p shr 16) and 0xff
                g += (p shr 8) and 0xff
                b += p and 0xff
            }
            val n = k * k
            -0x1000000 or (((r + n / 2) / n) shl 16) or (((g + n / 2) / n) shl 8) or ((b + n / 2) / n)
        }
    }

    private companion object {
        const val COVERAGE_LARGEST = 0.12
        const val COVERAGE_MEAN = 0.02
        const val THIN_LARGEST = 0.3
        const val THIN_MEAN = 0.05
        const val SCALED_LARGEST = 80
        const val SCALED_MEAN = 0.5
    }
}
