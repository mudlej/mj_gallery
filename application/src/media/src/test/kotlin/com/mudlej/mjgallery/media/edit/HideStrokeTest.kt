package com.mudlej.mjgallery.media.edit

import kotlin.math.hypot
import kotlin.math.min
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HideStrokeTest {
    private val width = 301
    private val height = 213
    private val picture = PixelSize(width, height)
    private val photo = StillGoldenCases.photo(width, height, 23)
    private val fixtures = MarkFixtures()
    private val brush = 0.1f
    private val radius = brush * min(width, height) / 2.0
    private val path = listOf(ImagePoint(40f, 50f), ImagePoint(90f, 40f), ImagePoint(150f, 120f), ImagePoint(100f, 160f), ImagePoint(230f, 170f),
        ImagePoint(250f, 60f))

    private fun stroke(id: Long, style: HideStyle, points: List<ImagePoint> = path, strength: Int = 0, color: Int = OPAQUE_BLACK,
        frame: ImageRect = StrokePoints.bounds(points)): HideArea =
        HideArea(id, EditShape.STROKE, frame, style, strength, color,
            fixtures.keep(StrokePoints.encode(points, if (points.size == 1) frame else StrokePoints.bounds(points))), brush)

    private fun strokes(recipe: EditRecipe): HideStrokes? = runBlocking { HideStrokeLibrary(fixtures.contents).of(recipe) }

    private fun pipeline(recipe: EditRecipe) = StillPipeline(recipe, picture, inputs = StageInputs(strokes = strokes(recipe)))

    private fun export(recipe: EditRecipe, rows: Int = Int.MAX_VALUE, chunk: Int = StillTilePlanner.CHUNK_PIXELS) =
        StillArrays.export(photo, width, height, recipe, rows, chunk, pipeline(recipe))

    private fun distance(x: Int, y: Int, points: List<ImagePoint> = path, frame: ImageRect = StrokePoints.bounds(points)): Double {
        val bounds = StrokePoints.bounds(points)
        val placed = points.map {
            (frame.left + (it.x - bounds.left) / bounds.width * frame.width).toDouble() to
                (frame.top + (it.y - bounds.top) / bounds.height * frame.height).toDouble()
        }
        return placed.zipWithNext().minOf { (a, b) ->
            val dx = b.first - a.first
            val dy = b.second - a.second
            val t = (((x + 0.5 - a.first) * dx + (y + 0.5 - a.second) * dy) / (dx * dx + dy * dy)).coerceIn(0.0, 1.0)
            hypot(x + 0.5 - a.first - t * dx, y + 0.5 - a.second - t * dy)
        }
    }

    private fun whole(vararg hides: HideArea) = EditRecipe(EditCrop(0, 0, width, height), hides = hides.toList())

    @Test fun `nothing under a redaction reaches the saved picture, whatever is drawn over or under it`() {
        val box = ImageRect(60f, 40f, 200f, 150f)
        val stacks = listOf(
            listOf(HideArea(1, EditShape.RECTANGLE, box, HideStyle.REDACT, 0), stroke(2, HideStyle.BLUR)),
            listOf(stroke(1, HideStyle.BLUR), HideArea(2, EditShape.RECTANGLE, box, HideStyle.REDACT, 0)),
            listOf(stroke(1, HideStyle.PIXELATE), HideArea(2, EditShape.ELLIPSE, box, HideStyle.REDACT, 0)),
            listOf(HideArea(1, EditShape.ELLIPSE, box, HideStyle.BLUR, 40), stroke(2, HideStyle.REDACT),
                HideArea(3, EditShape.RECTANGLE, ImageRect(20f, 100f, 280f, 190f), HideStyle.PIXELATE, 20)),
            listOf(HideArea(1, EditShape.RECTANGLE, box, HideStyle.BLUR, 10), HideArea(2, EditShape.ELLIPSE, box, HideStyle.REDACT, 0, 0xff336699.toInt()),
                stroke(3, HideStyle.BLUR), stroke(4, HideStyle.REDACT, listOf(ImagePoint(30f, 30f), ImagePoint(270f, 180f)))),
        )
        val other = StillGoldenCases.photo(width, height, 77)
        for (hides in stacks) for (rows in listOf(Int.MAX_VALUE, 17)) {
            val recipe = whole(*hides.toTypedArray())
            val secret = HideLayout(recipe.hides, picture, null, strokes(recipe)).places.filter { it.area.style == HideStyle.REDACT }
            val changed = IntArray(width * height) { at ->
                if (secret.any { it.inSource(at % width + 0.5, at / width + 0.5) }) other[at] else photo[at]
            }
            assertTrue(changed.indices.count { changed[it] != photo[it] } > 2_000)
            assertArrayEquals(export(recipe, rows).values, StillArrays.export(changed, width, height, recipe, rows, pipeline = pipeline(recipe)).values,
                "${hides.map { it.style }} in bands of $rows")
        }
    }

    @Test fun `a pixel belongs to a stroke when its centre is within half the brush width of the path`() {
        val area = stroke(1, HideStyle.REDACT)
        val place = HidePlace(area, picture, null, strokes(whole(area)))
        var inside = 0
        for (y in 0 until height) for (x in 0 until width) {
            val d = distance(x, y)
            if (d < radius - 0.01) { inside++; assertTrue(place.contains(x + 0.5, y + 0.5), "$x, $y") }
            if (d > radius + 0.01) assertFalse(place.contains(x + 0.5, y + 0.5), "$x, $y")
        }
        assertTrue(inside > 5_000)
        val random = Random(4)
        val many = List(4_000) { ImagePoint(random.nextFloat() * 300f, random.nextFloat() * 200f) }
        val reach = StrokeReach(checkNotNull(StrokePoints.decode(StrokePoints.encode(many))), StrokePoints.bounds(many), 0.7)
        repeat(20_000) {
            val x = random.nextInt(width)
            val y = random.nextInt(height)
            val d = distance(x, y, many)
            if (kotlin.math.abs(d - 0.7) > 0.02) assertEquals(d < 0.7, reach.near(x + 0.5, y + 0.5), "$x, $y at $d")
        }
    }

    @Test fun `a single point is a disc`() {
        val dot = stroke(1, HideStyle.REDACT, listOf(ImagePoint(100f, 80f)), frame = ImageRect(99.5f, 79.5f, 100.5f, 80.5f))
        val out = export(whole(dot)).values
        for (y in 0 until height) for (x in 0 until width) {
            val d = hypot(x + 0.5 - 100.0, y + 0.5 - 80.0)
            if (d < radius - 0.1) assertEquals(OPAQUE_BLACK, out[y * width + x])
            if (d > radius + 0.1) assertEquals(photo[y * width + x], out[y * width + x])
        }
    }

    @Test fun `each style changes the stroke's pixels alone`() {
        for (style in HideStyle.entries) {
            val area = stroke(1, style, color = -1)
            val recipe = whole(area)
            val out = export(recipe, rows = 17).values
            val place = HidePlace(area, picture, null, strokes(recipe))
            var changed = 0
            var inside = 0
            val shown = HashSet<Int>()
            for (y in 0 until height) for (x in 0 until width) {
                val at = y * width + x
                if (!place.contains(x + 0.5, y + 0.5)) { assertEquals(photo[at], out[at], "$style outside at $x, $y"); continue }
                inside++
                shown += out[at]
                if (out[at] != photo[at]) changed++
                if (style == HideStyle.REDACT) assertEquals(-1, out[at], "inside at $x, $y")
            }
            assertTrue(changed > inside * 9 / 10, "$style changed $changed of $inside")
            val grid = HideGrid(place)
            if (style == HideStyle.PIXELATE) assertTrue(shown.size <= grid.size && shown.size > 4, "${shown.size} of ${grid.size}")
        }
    }

    @Test fun `a brushed area covers whole cells of the photo around its band`() {
        val area = stroke(1, HideStyle.BLUR, strength = 40)
        val place = HidePlace(area, picture, null, strokes(whole(area)))
        val cell = HideRules.brushCell(picture, 40)
        val f = area.frame
        for (edge in listOf(place.left, place.top)) assertEquals(kotlin.math.round(edge / cell), edge / cell, 1e-9)
        assertTrue(place.left <= f.left - radius && place.top <= f.top - radius)
        assertTrue(place.right >= minOf(width.toDouble(), f.right + radius) && place.bottom >= minOf(height.toDouble(), f.bottom + radius))
    }

    @Test fun `a brushed blur is sized by the photo and its cells line up between strokes`() {
        val long = stroke(1, HideStyle.BLUR, listOf(ImagePoint(10f, 10f), ImagePoint(290f, 200f)))
        val short = stroke(2, HideStyle.BLUR, listOf(ImagePoint(120f, 90f), ImagePoint(170f, 100f)))
        val recipe = whole(long, short)
        val cell = HideRules.brushCell(picture, 0)
        assertEquals(min(width, height) / HideRules.BRUSH_CELLS.toDouble(), cell, 1e-9)
        val a = HideGrid(HidePlace(long, picture, null, strokes(recipe)))
        val b = HideGrid(HidePlace(short, picture, null, strokes(recipe)))
        for (x in listOf(121.0, 140.5, 169.9)) assertEquals(kotlin.math.floor(a.u(x)), kotlin.math.floor(b.u(x)) + (b.place.left - a.place.left) / cell, 1e-6)
        val box = HideGrid(HidePlace(long.copy(shape = EditShape.RECTANGLE, points = null, width = 0f), picture, null))
        assertTrue(a.columns > 4 * box.columns)
    }

    @Test fun `a brushed blur is smooth inside the band, with no steps between cells`() {
        val area = stroke(1, HideStyle.BLUR)
        val recipe = whole(area)
        val out = export(recipe).values
        val place = HidePlace(area, picture, null, strokes(recipe))
        var largest = 0
        for (y in 0 until height) for (x in 0 until width - 1) {
            if (!place.contains(x + 0.5, y + 0.5) || !place.contains(x + 1.5, y + 0.5)) continue
            val p = out[y * width + x]
            val q = out[y * width + x + 1]
            for (shift in intArrayOf(0, 8, 16)) largest = maxOf(largest, kotlin.math.abs((p shr shift and 0xff) - (q shr shift and 0xff)))
        }
        assertTrue(largest <= 12, "largest step $largest")
    }

    @Test fun `a stroke whose box covers an earlier stroke leaves the earlier one blurred, never empty`() {
        val first = stroke(1, HideStyle.BLUR, listOf(ImagePoint(30f, 30f), ImagePoint(270f, 190f)))
        val second = stroke(2, HideStyle.PIXELATE, listOf(ImagePoint(260f, 20f), ImagePoint(60f, 190f)))
        val recipe = whole(first, second)
        val out = export(recipe).values
        val a = HidePlace(first, picture, null, strokes(recipe))
        val b = HidePlace(second, picture, null, strokes(recipe))
        var checked = 0
        for (y in 0 until height) for (x in 0 until width) {
            if (!a.contains(x + 0.5, y + 0.5) || b.contains(x + 0.5, y + 0.5)) continue
            checked++
            val p = out[y * width + x]
            assertEquals(0xff, p ushr 24, "alpha at $x, $y")
            assertTrue((p and 0xffffff) != 0, "black at $x, $y")
        }
        assertTrue(checked > 1_000)
    }

    @Test fun `a moved or resized stroke follows its frame`() {
        val first = stroke(1, HideStyle.REDACT)
        val f = first.frame
        for (frame in listOf(ImageRect(f.left + 30, f.top + 20, f.right + 30, f.bottom + 20), ImageRect(60f, 60f, 160f, 110f))) {
            val moved = first.copy(frame = frame)
            val out = export(whole(moved)).values
            var inside = 0
            for (y in 0 until height) for (x in 0 until width) {
                val d = distance(x, y, frame = frame)
                if (d < radius - 0.05) { inside++; assertEquals(OPAQUE_BLACK, out[y * width + x], "$frame at $x, $y") }
                if (d > radius + 0.05) assertEquals(photo[y * width + x], out[y * width + x], "$frame at $x, $y")
            }
            assertTrue(inside > 2_000)
        }
    }

    @Test fun `the preview equals the export, in bands and chunks of any size, through crops, turns and a warp`() {
        val hides = listOf(stroke(1, HideStyle.REDACT, color = 0xff808080.toInt()), stroke(2, HideStyle.PIXELATE, path.map { ImagePoint(it.x + 20, 210 - it.y) }, 30),
            HideArea(3, EditShape.ELLIPSE, ImageRect(120f, 20f, 220f, 150f), HideStyle.BLUR, 10),
            stroke(4, HideStyle.BLUR, listOf(ImagePoint(10f, 100f), ImagePoint(290f, 110f)), 60))
        for (warp in listOf(EditWarp.NONE, EditWarp(-200, 60, -40))) {
            val crop = if (warp.isIdentity) EditCrop(5, 3, 297, 210)
                else CropFrame(width, height, EditCrop(0, 0, width, height), bounds = PictureWarp.of(warp, width, height)?.edges.orEmpty()).fitted().rect
            val recipe = EditRecipe(crop, EditOrientation(1, true), warp = warp, hides = hides, detail = EditDetail(clarity = 30))
            val all = export(recipe).values
            for (rows in listOf(1, 40)) for (chunk in listOf(1, 290)) assertArrayEquals(all, export(recipe, rows, chunk).values, "$warp $rows, $chunk")
            val preview = StillArrays.preview(photo, width, height, recipe, pipeline = pipeline(recipe))
            assertArrayEquals(all, StillArrays.oriented(StillArrays.crop(preview, crop), recipe.orientation).values, "preview $warp")
        }
    }

    @Test fun `a stroke whose points cannot be read hides its whole box and is reported missing`() {
        val area = stroke(1, HideStyle.REDACT)
        val recipe = whole(area)
        assertFalse(checkNotNull(strokes(recipe)).missing)
        assertNull(strokes(whole(HideArea(1, EditShape.RECTANGLE, area.frame, HideStyle.REDACT))))
        val lost = area.copy(points = ContentHash("ab".repeat(32)))
        val damaged = area.copy(points = fixtures.keep(byteArrayOf(1, 2, 3)))
        for (unread in listOf(lost, damaged, area.copy(points = null))) {
            val read = checkNotNull(strokes(whole(unread)))
            assertTrue(read.missing)
            val place = HidePlace(unread, picture, null, read)
            val out = StillArrays.export(photo, width, height, whole(unread), pipeline = StillPipeline(whole(unread), picture, inputs = StageInputs(strokes = read))).values
            var inside = 0
            for (y in 0 until height) for (x in 0 until width) {
                val boxed = x + 0.5 >= area.frame.left - radius && x + 0.5 < area.frame.right + radius && y + 0.5 >= area.frame.top - radius &&
                    y + 0.5 < area.frame.bottom + radius
                assertEquals(boxed, place.contains(x + 0.5, y + 0.5))
                if (boxed) { inside++; assertEquals(OPAQUE_BLACK, out[y * width + x]) }
            }
            assertTrue(inside > 20_000)
        }
        val unknown = StillArrays.export(photo, width, height, recipe).values
        assertTrue((0 until width * height).count { unknown[it] == OPAQUE_BLACK } > 20_000)
    }

    private val checked = listOf(
        whole(stroke(1, HideStyle.REDACT)),
        EditRecipe(EditCrop(20, 10, 280, 200), EditOrientation(1, true), hides = listOf(stroke(1, HideStyle.REDACT, color = -1),
            HideArea(2, EditShape.RECTANGLE, ImageRect(0f, 0f, 60f, 213f), HideStyle.BLUR, 10))),
        EditWarp(-170, 50, 30).let { warp ->
            EditRecipe(CropFrame(width, height, EditCrop(0, 0, width, height), bounds = PictureWarp.of(warp, width, height)?.edges.orEmpty()).fitted().rect,
                EditOrientation(3), warp = warp, hides = listOf(stroke(1, HideStyle.REDACT)))
        },
    )

    private fun redacted(recipe: EditRecipe): Pair<PixelSize, BooleanArray> {
        val layout = HideLayout.of(recipe, picture, strokes(recipe))
        val crop = recipe.crop
        val output = EditGeometry.displaySize(crop.width, crop.height, recipe.orientation)
        return output to BooleanArray(output.width * output.height) { index ->
            val p = EditGeometry.toSource(index % output.width + 0.5, index / output.width + 0.5, crop.width, crop.height, recipe.orientation)
            val top = layout.top(p.x + crop.left, p.y + crop.top)
            top >= 0 && layout.places[top].area.style == HideStyle.REDACT
        }
    }

    @Test fun `the check judges every redacted pixel of a stroke and fails one that is not its colour`() {
        for (recipe in checked) {
            val out = export(recipe, rows = 31)
            val (size, mask) = redacted(recipe)
            val band = EditCrop(0, 0, out.width, out.height)
            val exact = HideTargets(recipe, picture, HideTolerance(0, 0), strokes = strokes(recipe))
            exact.judge(band, out.values)
            assertTrue(exact.result().passed)
            assertEquals(mask.count { it }.toLong(), exact.result().checked.single(), "$recipe")
            for (index in mask.indices.filter { mask[it] }.let { all -> listOf(all.first(), all[all.size / 2], all.last()) }) {
                val changed = out.values.copyOf().also { it[index] = it[index] xor 0x010000 }
                val targets = HideTargets(recipe, picture, HideTolerance(0, 0), strokes = strokes(recipe))
                targets.judge(band, changed)
                assertFalse(targets.result().passed, "$recipe at ${index % size.width}, ${index / size.width}")
            }
            for (output in listOf(StillOutput.JPEG, StillOutput.WEBP_LOSSY)) {
                val tolerance = HideCheck.tolerance(output)
                val lossy = HideTargets(recipe, picture, tolerance, strokes = strokes(recipe))
                lossy.judge(band, out.values)
                assertTrue(lossy.result().passed && lossy.result().checked.single() > 0, "$recipe $output")
                if (recipe.warp.isIdentity) assertEquals(2, lossy.areas.single().margin, "a brush of radius $radius is checked 2 px inside")
                assertTrue(lossy.result().checked.single() < mask.count { it })
                val place = HideLayout.of(recipe, picture, strokes(recipe)).places.first()
                val margin = lossy.areas.single().margin.toDouble()
                val deep = mask.indices.filter { mask[it] }.sortedByDescending { depth(mask, size, it) }.first { index ->
                    val p = EditGeometry.toSource(index % size.width + 0.5, index / size.width + 0.5, recipe.crop.width, recipe.crop.height, recipe.orientation)
                    place.containsAround(p.x + recipe.crop.left, p.y + recipe.crop.top, margin)
                }
                val spoiled = out.values.copyOf().also { it[deep] = it[deep] xor 0x800000 }
                val targets = HideTargets(recipe, picture, tolerance, strokes = strokes(recipe))
                targets.judge(band, spoiled)
                assertFalse(targets.result().passed, "$recipe $output")
            }
        }
    }

    @Test fun `a redact under a later stroke is still checked inside a margin away from that stroke's path`() {
        val below = HideArea(1, EditShape.RECTANGLE, ImageRect(30f, 30f, 260f, 180f), HideStyle.REDACT)
        val above = stroke(2, HideStyle.BLUR)
        val recipe = whole(below, above)
        val out = export(recipe)
        val place = HideLayout.of(recipe, picture, strokes(recipe)).places[1]
        val targets = HideTargets(recipe, picture, HideCheck.tolerance(StillOutput.JPEG), strokes = strokes(recipe))
        targets.judge(EditCrop(0, 0, width, height), out.values)
        assertEquals(8, targets.areas.single().margin)
        assertTrue(targets.result().passed && targets.result().checked.single() > 3_000, "${targets.result().checked}")
        for (y in 0 until height) for (x in 0 until width) {
            if (place.reaches(x + 0.5, y + 0.5, 8.0)) continue
            for (dy in -8..8 step 4) for (dx in -8..8 step 4) assertFalse(place.contains(x + 0.5 + dx, y + 0.5 + dy), "$x, $y")
        }
    }

    @Test fun `a pixel is judged inside a margin only when everything within the margin is the stroke`() {
        val recipe = checked[0]
        val (size, mask) = redacted(recipe)
        val place = HideLayout.of(recipe, picture, strokes(recipe)).places.single()
        var held = 0
        for (y in 0 until height) for (x in 0 until width) {
            if (!place.containsAround(x + 0.5, y + 0.5, 2.0)) continue
            held++
            for (dy in -2..2) for (dx in -2..2) assertTrue(mask[(y + dy) * size.width + x + dx], "$x, $y")
        }
        assertTrue(held > 2_000)
    }

    @Test fun `the gain map covers reach every pixel of a stroke and leave the rest of its box`() {
        for (recipe in checked) {
            val (size, mask) = redacted(recipe.copy(hides = recipe.hides.filter { it.shape == EditShape.STROKE }))
            val covers = HideCovers.of(recipe.copy(hides = recipe.hides.filter { it.shape == EditShape.STROKE }), picture, strokes(recipe))
            var covered = 0L
            for (y in 0 until size.height) {
                val spans = ArrayList<IntRange>()
                covers.forEach { it.spans(y, spans) }
                for (x in 0 until size.width) {
                    val reached = spans.any { x in it }
                    if (mask[y * size.width + x]) assertTrue(reached, "$recipe at $x, $y")
                    if (reached) covered++
                }
            }
            assertTrue(covered < size.width.toLong() * size.height * 6 / 10, "$covered")
            val unread = HideCovers.of(recipe, picture, null)
            assertNotNull(unread)
        }
    }

    private fun depth(mask: BooleanArray, size: PixelSize, index: Int): Int {
        val x = index % size.width
        val y = index / size.width
        var reach = 0
        while (reach < 40) {
            val next = reach + 1
            if (x - next < 0 || y - next < 0 || x + next >= size.width || y + next >= size.height) return reach
            for (d in -next..next) {
                if (!mask[(y - next) * size.width + x + d] || !mask[(y + next) * size.width + x + d] || !mask[(y + d) * size.width + x - next] ||
                    !mask[(y + d) * size.width + x + next]) return reach
            }
            reach = next
        }
        return reach
    }
}
