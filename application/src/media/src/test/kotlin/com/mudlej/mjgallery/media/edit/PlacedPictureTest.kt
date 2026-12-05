package com.mudlej.mjgallery.media.edit

import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PlacedPictureTest {
    private val fixtures = MarkFixtures()
    private val grey = -0x7f7f80

    private fun plain(width: Int, height: Int, color: Int = grey) = IntArray(width * height) { color }

    private fun quarters(width: Int, height: Int, alpha: Int = 0xff) = IntArray(width * height) { index ->
        val right = index % width >= width / 2
        val low = index / width >= height / 2
        (alpha shl 24) or (if (!right && !low) 0xff0000 else if (right && !low) 0x00ff00 else if (right) 0x0000ff else 0xffffff)
    }

    private fun photoLike(width: Int, height: Int) = IntArray(width * height) { index ->
        val x = index % width
        val y = index / width
        OPAQUE_BLACK or ((x * 255 / width) shl 16) or ((y * 255 / height) shl 8) or ((x * 7 + y * 13) and 0xff)
    }

    private fun drawn(recipe: EditRecipe, w: Int, h: Int, under: IntArray = plain(w, h)) =
        StillArrays.preview(under, w, h, recipe, pipeline = fixtures.pipeline(recipe, PixelSize(w, h))).values

    @Test fun `the stored size keeps the proportions with the longer side capped, and an oversized encoding steps down`() {
        assertEquals(PixelSize(2048, 1536), PicturePolicy.size(4000, 3000))
        assertEquals(PixelSize(1536, 2048), PicturePolicy.size(3000, 4000))
        assertEquals(PixelSize(640, 480), PicturePolicy.size(640, 480))
        assertEquals(PixelSize(2048, 1), PicturePolicy.size(20_000, 3))
        assertEquals(PixelSize(1536, 1152), PicturePolicy.smaller(PixelSize(2048, 1536)))
        var size: PixelSize? = PixelSize(2048, 2048)
        var steps = 0
        while (size != null) {
            assertTrue(maxOf(size.width, size.height) >= PicturePolicy.MIN_SIDE * 3 / 4 && minOf(size.width, size.height) >= 1)
            size = PicturePolicy.smaller(size)
            steps++
        }
        assertTrue(steps in 2..20)
        assertTrue(PicturePolicy.lossless(translucent = true))
        assertFalse(PicturePolicy.lossless(translucent = false))
    }

    @Test fun `the memory a recipe's pictures need counts each stored picture once`() {
        val frame = ImageRect(0f, 0f, 10f, 10f)
        val a = fixtures.picture(1, quarters(64, 32), 64, 32, frame)
        val b = fixtures.picture(2, quarters(16, 16), 16, 16, frame)
        val recipe = EditRecipe(EditCrop(0, 0, 100, 100), marks = listOf(a, a.copy(id = 3), b))
        assertEquals(64L * 32 + 16 * 16, PicturePolicy.used(recipe))
        val held = PictureTexture.bytes(64, 32) + PictureTexture.bytes(16, 16)
        assertEquals(held, PicturePolicy.heldBytes(recipe))
        assertTrue(PictureTexture.bytes(64, 32) in 4L * 64 * 32 * 4 / 3..4L * 64 * 32 * 3 / 2)
        assertEquals(held + 4L * 64 * 32 + PicturePolicy.MAX_BYTES, PicturePolicy.renderBytes(recipe))
        assertEquals(PicturePolicy.renderBytes(recipe) + MarksStage.tiles(recipe.copy(marks = listOf(LineMark(9, false, ImagePoint(0f, 0f),
            ImagePoint(1f, 1f), 0.1f, 0))), PixelSize(100, 100), 100), MarksStage.tiles(recipe, PixelSize(100, 100), 100))
        assertEquals(0L, PicturePolicy.renderBytes(EditRecipe(EditCrop(0, 0, 100, 100))))
        assertTrue(PicturePolicy.importBytes(PixelSize(2048, 1536)) < 80L shl 20)
    }

    @Test fun `an opaque picture at its own size replaces exactly the pixels of its frame`() {
        val w = 120
        val h = 90
        val pixels = photoLike(40, 30)
        val mark = fixtures.picture(1, pixels, 40, 30, ImageRect(20f, 10f, 60f, 40f))
        val out = drawn(EditRecipe(EditCrop(0, 0, w, h), marks = listOf(mark)), w, h)
        for (y in 0 until h) for (x in 0 until w) {
            val inside = x in 20 until 60 && y in 10 until 40
            assertEquals(if (inside) pixels[(y - 10) * 40 + x - 20] else grey, out[y * w + x], "$x $y")
        }
    }

    @Test fun `a translucent picture blends over what is under it and a clear pixel leaves it alone`() {
        val w = 60
        val h = 40
        val pixels = IntArray(20 * 20) { index -> if (index % 20 < 10) 0x80ff0000.toInt() else 0 }
        val mark = fixtures.picture(1, pixels, 20, 20, ImageRect(10f, 10f, 30f, 30f))
        val out = drawn(EditRecipe(EditCrop(0, 0, w, h), marks = listOf(mark)), w, h)
        assertEquals(MarkRaster.blend(grey, -0x10000, (0x80 * MarkRaster.ONE + 127) / 255), out[15 * w + 14])
        assertEquals(grey, out[15 * w + 25])
        assertEquals(grey, out[15 * w + 35])
    }

    @Test fun `a moved and resized frame carries the picture, enlarged without gaps`() {
        val w = 200
        val h = 160
        val mark = fixtures.picture(1, quarters(20, 10), 20, 10, ImageRect(40f, 30f, 160f, 90f))
        val out = drawn(EditRecipe(EditCrop(0, 0, w, h), marks = listOf(mark)), w, h)
        assertEquals(-0x10000, out[45 * w + 70])
        assertEquals(-0xff0100, out[45 * w + 130])
        assertEquals(-0xffff01, out[75 * w + 130])
        assertEquals(-0x1, out[75 * w + 70])
        assertEquals(grey, out[25 * w + 100])
        assertEquals(grey, out[95 * w + 100])
        assertEquals(grey, out[60 * w + 35])
        assertEquals(grey, out[60 * w + 165])
        val moved = drawn(EditRecipe(EditCrop(0, 0, w, h), marks = listOf(mark.copy(frame = ImageRect(60f, 80f, 180f, 140f)))), w, h)
        for (y in 30 until 90) for (x in 40 until 160) assertEquals(out[y * w + x], moved[(y + 50) * w + x + 20], "$x $y")
        assertEquals(grey, moved[45 * w + 50])
    }

    @Test fun `marks are drawn in list order, a picture under or over the others`() {
        val w = 100
        val h = 100
        val picture = fixtures.picture(1, plain(8, 8, -0xff0100), 8, 8, ImageRect(20f, 20f, 80f, 80f))
        val line = LineMark(2, false, ImagePoint(10f, 50f), ImagePoint(90f, 50f), 0.1f, -0x10000)
        val over = drawn(EditRecipe(EditCrop(0, 0, w, h), marks = listOf(picture, line)), w, h)
        val under = drawn(EditRecipe(EditCrop(0, 0, w, h), marks = listOf(line, picture)), w, h)
        assertEquals(-0x10000, over[50 * w + 50])
        assertEquals(-0xff0100, under[50 * w + 50])
        assertEquals(-0x10000, under[50 * w + 12])
    }

    @Test fun `a picture shrunk a lot is averaged, not sampled`() {
        val w = 100
        val h = 100
        val checks = IntArray(256 * 256) { index -> if ((index % 256 + index / 256) % 2 == 0) -0x1 else OPAQUE_BLACK }
        val mark = fixtures.picture(1, checks, 256, 256, ImageRect(20f, 20f, 60f, 60f))
        val out = drawn(EditRecipe(EditCrop(0, 0, w, h), marks = listOf(mark)), w, h)
        for (y in 22 until 58) for (x in 22 until 58) {
            val value = out[y * w + x] and 0xff
            assertTrue(abs(value - 128) <= 2, "$x $y is $value")
        }
        val texture = PictureTexture.of(checks.copyOf(), 256, 256) { it }
        assertEquals(0, texture.level(1.0))
        assertEquals(0, texture.level(1.5))
        assertEquals(1, texture.level(2.0))
        assertEquals(2, texture.level(4.0))
        assertEquals(8, texture.level(1e9))
        val odd = PictureTexture.of(IntArray(5 * 3) { index -> if (index % 5 == 4) -0x1 else OPAQUE_BLACK }, 5, 3) { it }
        assertEquals(0xff / 5.0, (odd.sample(odd.level(1e9), 0.5, 0.5) and 0xff).toDouble(), 0.5)
    }

    @Test fun `the preview equals the export, and bands and chunks equal the whole, for every orientation and under a warp`() {
        val w = 300
        val h = 200
        val source = StillGoldenCases.photo(w, h, 8)
        val crop = EditCrop(13, 9, 287, 191)
        val marks = listOf(
            fixtures.picture(1, photoLike(64, 48), 64, 48, ImageRect(30.4f, 20.7f, 190.2f, 140.5f)),
            fixtures.picture(2, quarters(33, 17, alpha = 0x90), 33, 17, ImageRect(150f, 90f, 320f, 180f), EditOrientation(1, true)),
            ShapeMark(3, EditShape.ELLIPSE, ImageRect(100f, 40f, 250f, 160f), 0.02f, -0x10000),
            fixtures.picture(4, photoLike(300, 200), 300, 200, ImageRect(200f, 10f, 240f, 37f), EditOrientation(2)),
        )
        for (warp in listOf(EditWarp.NONE, EditWarp(70, 30, -20))) for (turns in 0..3) for (mirrored in listOf(false, true)) {
            val frame = if (warp.isIdentity) crop else EditCrop(60, 50, 240, 150)
            val recipe = EditRecipe(frame, EditOrientation(turns, mirrored), warp = warp, marks = marks)
            val pipeline = fixtures.pipeline(recipe, PixelSize(w, h))
            val whole = StillArrays.export(source, w, h, recipe, pipeline = pipeline)
            for ((rows, chunk) in listOf(1 to 1000, 7 to 333, 64 to 50_000)) {
                val banded = StillArrays.export(source, w, h, recipe, bandRows = rows, chunkPixels = chunk, pipeline = pipeline)
                assertArrayEquals(whole.values, banded.values, "$warp $turns $mirrored $rows $chunk")
            }
            val preview = StillArrays.preview(source, w, h, recipe, pipeline = pipeline)
            assertArrayEquals(StillArrays.oriented(StillArrays.crop(preview, frame), recipe.orientation).values, whole.values, "$warp $turns $mirrored")
        }
    }

    @Test fun `a picture placed on a turned photo shows upright there and turns with the photo afterwards`() {
        val w = 120
        val h = 80
        val pixels = photoLike(30, 20)
        for (turns in 0..3) for (mirrored in listOf(false, true)) {
            val orientation = EditOrientation(turns, mirrored)
            val shown = EditGeometry.displaySize(w, h, orientation)
            val place = EditCrop(shown.width / 2 - 15, shown.height / 2 - 10, shown.width / 2 + 15, shown.height / 2 + 10)
            val frame = EditGeometry.toSource(place, w, h, orientation)
            val mark = fixtures.picture(1, pixels, 30, 20, ImageRect(frame.left.toFloat(), frame.top.toFloat(), frame.right.toFloat(),
                frame.bottom.toFloat()), orientation)
            val recipe = EditRecipe(EditCrop(0, 0, w, h), orientation, marks = listOf(mark))
            val out = StillArrays.export(plain(w, h), w, h, recipe, pipeline = fixtures.pipeline(recipe, PixelSize(w, h)))
            assertArrayEquals(pixels, StillArrays.crop(out, place).values, "$orientation")
        }
    }

    @Test fun `a picture follows straighten and perspective, staying on the points of the photo it was placed on`() {
        val w = 320
        val h = 240
        for (warp in listOf(EditWarp(150, 0, 0), EditWarp(-300, 60, -40), EditWarp(0, -100, 100))) {
            val mark = fixtures.picture(1, quarters(40, 40), 40, 40, ImageRect(120f, 80f, 200f, 160f))
            val recipe = EditRecipe(EditCrop(0, 0, w, h), warp = warp, marks = listOf(mark))
            val out = drawn(recipe, w, h, plain(w, h, -0x1000000))
            val to = checkNotNull(PictureWarp.of(warp, w, h))
            for ((sx, sy, color) in listOf(Triple(140.0, 100.0, -0x10000), Triple(180.0, 100.0, -0xff0100), Triple(180.0, 140.0, -0xffff01),
                Triple(140.0, 140.0, -0x1))) {
                val at = to.toPicture(sx, sy)
                assertEquals(color, out[at.y.toInt() * w + at.x.toInt()], "$warp $sx $sy")
            }
            val outside = to.toPicture(100.0, 120.0)
            assertEquals(-0x1000000, out[outside.y.toInt() * w + outside.x.toInt()], "$warp outside")
        }
    }

    @Test fun `a picture that cannot be read, or is not the size its mark names, is listed as missing and not drawn`() {
        val w = 50
        val h = 40
        val good = fixtures.picture(1, plain(8, 8, -0x10000), 8, 8, ImageRect(5f, 5f, 25f, 25f))
        val gone = good.copy(id = 2, content = ContentHash("a".repeat(64)))
        val damaged = PictureMark(3, fixtures.keep(byteArrayOf(1, 2, 3)), good.frame, PixelSize(8, 8))
        val resized = good.copy(id = 4, content = fixtures.keep(MarkFixtures.RawPictures.encode(plain(4, 4), 4, 4)))
        val recipe = EditRecipe(EditCrop(0, 0, w, h), marks = listOf(good, gone, damaged, resized))
        val set = checkNotNull(fixtures.set(recipe))
        assertEquals(setOf(gone.content, damaged.content, resized.content), set.missing)
        assertEquals(setOf(good.content), set.pictures.keys)
        val alone = EditRecipe(EditCrop(0, 0, w, h), marks = listOf(gone))
        assertArrayEquals(plain(w, h), drawn(alone, w, h))
        val undecoded = runBlocking { MarkLibrary(fixtures.contents, null, PictureTextures(null) { it }) { it }.of(recipe) }
        assertEquals(4, checkNotNull(undecoded).missing.size)
        val placesOnly = runBlocking { MarkLibrary(fixtures.contents, null, fixtures.textures) { it }.of(recipe, pictures = false) }
        assertTrue(checkNotNull(placesOnly).missing.isEmpty() && placesOnly.pictures.isEmpty())
        assertNull(stillRecipeRefusal(recipe))
        assertNotNull(videoRecipeRefusal(recipe))
    }

    @Test fun `stored bytes are decoded once while their picture stays in the recipe and dropped when it leaves`() {
        val mark = fixtures.picture(1, plain(8, 8, -0x10000), 8, 8, ImageRect(5f, 5f, 25f, 25f))
        val recipe = EditRecipe(EditCrop(0, 0, 50, 40), marks = listOf(mark, mark.copy(id = 2, frame = ImageRect(0f, 0f, 4f, 4f))))
        val before = MarkFixtures.RawPictures.decoded
        val first = checkNotNull(fixtures.set(recipe)).pictures.getValue(mark.content)
        assertEquals(before + 1, MarkFixtures.RawPictures.decoded)
        assertTrue(first === checkNotNull(fixtures.set(recipe)).pictures.getValue(mark.content))
        assertEquals(before + 1, MarkFixtures.RawPictures.decoded)
        val other = fixtures.picture(3, plain(4, 4), 4, 4, ImageRect(0f, 0f, 4f, 4f))
        fixtures.set(recipe.copy(marks = listOf(other)))
        fixtures.set(recipe)
        assertEquals(before + 3, MarkFixtures.RawPictures.decoded)
    }

    @Test fun `a picture's colours are taken into the photo's own, keeping its transparency`() {
        val texture = PictureTexture.of(intArrayOf(-0x10000, 0x80ff0000.toInt(), 0, -0x10000), 2, 2) { (it and -0x1000000) or 0x00ff00 }
        assertEquals(-0xff0100, texture.sample(0, 0.25, 0.25))
        assertEquals(0x80008000.toInt(), texture.sample(0, 0.75, 0.25))
        assertEquals(0, texture.sample(0, 0.25, 0.75))
    }

    @Test fun `the redact check leaves out a picture's whole frame, transparent or not, and nothing beyond it`() {
        val source = PixelSize(1000, 800)
        val mark = fixtures.picture(1, IntArray(16), 4, 4, ImageRect(200f, 200f, 800f, 600f))
        val recipe = EditRecipe(EditCrop(0, 0, source.width, source.height), marks = listOf(mark))
        for (set in listOf(null, fixtures.set(recipe))) {
            fun spans(row: Int) = ArrayList<IntRange>().also { list -> MarkCovers.of(recipe, source, set).forEach { it.spans(row, list) } }
            for (x in listOf(200, 500, 799)) assertTrue(spans(400).any { x in it }, "column $x")
            assertTrue(spans(201).any { 500 in it } && spans(598).any { 500 in it })
            assertFalse(spans(400).any { 180 in it || 820 in it })
            assertTrue(spans(180).isEmpty() && spans(620).isEmpty())
        }
    }

    @Test fun `the gain map is neutral under a picture's opaque pixels and untouched under its clear ones`() {
        val w = 400
        val h = 300
        val map = GainPlane(100, 75, 1, IntArray(100 * 75) { 200 })
        val half = IntArray(16) { if (it % 4 < 2) -0x10000 else 0 }
        val mark = fixtures.picture(1, half, 4, 4, ImageRect(100f, 60f, 300f, 200f))
        val recipe = EditRecipe(EditCrop(0, 0, w, h), marks = listOf(mark))
        val exact = MarkGainMap.exact(map, PixelSize(w, h), PixelSize(w, h), recipe, checkNotNull(fixtures.set(recipe)), null, 7)
        for (y in 70..190 step 10) {
            for (x in 105..170 step 13) assertEquals(7, exact.pixels[y * w + x], "opaque $x $y")
            for (x in 230..295 step 13) assertEquals(200, exact.pixels[y * w + x], "clear $x $y")
        }
        assertEquals(200, exact.pixels[40 * w + 200])
        assertEquals(200, exact.pixels[150 * w + 50])
        assertEquals(200, exact.pixels[150 * w + 350])
        assertEquals(200, exact.pixels[250 * w + 200])
    }

    @Test fun `the items list draws a picture mark as itself`() {
        val pictures = MarkPictures(MarkLibrary(fixtures.contents, null, fixtures.textures) { it })
        val source = PixelSize(4000, 3000)
        val mark = fixtures.picture(1, quarters(64, 32), 64, 32, ImageRect(1000f, 1000f, 3000f, 2000f))
        val recipe = EditRecipe(EditCrop(0, 0, source.width, source.height))
        val drawn = checkNotNull(runBlocking { pictures.of(mark, recipe, source, 160) })
        assertEquals(160, drawn.width)
        assertTrue(drawn.height in 78..96)
        assertEquals(-0x10000, drawn.pixels[(drawn.height / 4 + drawn.height / 8) * drawn.width + 50])
        assertEquals(-0xffff01, drawn.pixels[(drawn.height * 3 / 4 - drawn.height / 8) * drawn.width + 110])
        assertEquals(0, drawn.pixels[0])
        val gone = mark.copy(content = ContentHash("b".repeat(64)))
        assertNull(runBlocking { pictures.of(gone, recipe, source, 160) })
    }
}
