package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MarkExportTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtures = StillFixtures(context)
    private val maps = UltraHdrFixtures(fixtures)
    private val core = StillEditCore(context)
    private val items = HashMap<ContentHash, ByteArray>()
    private val contents = EditContents { items[it] }

    @After fun cleanUp() {
        fixtures.cleanUp()
        fixtures.staging.deleteRecursively()
    }

    private fun log(text: String) = Log.i("MARKS", "API${Build.VERSION.SDK_INT} $text")

    private fun keep(bytes: ByteArray) = ContentHash(MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })
        .also { items[it] = bytes }

    private fun marks(width: Int, height: Int): List<MarkItem> {
        val points = (0..40).map { ImagePoint(width * (0.1f + it * 0.02f), height * (0.3f + 0.1f * (it % 5))) }
        return listOf(
            StrokeMark(1, false, keep(StrokePoints.encode(points)), StrokePoints.bounds(points), 0.01f, -0x1ac6cb),
            StrokeMark(2, true, keep(StrokePoints.encode(points.reversed())), StrokePoints.bounds(points), 0.04f, -0x227cb),
            LineMark(3, true, ImagePoint(width * 0.8f, height * 0.9f), ImagePoint(width * 0.5f, height * 0.6f), 0.012f, -0xe1771b),
            ShapeMark(4, EditShape.RECTANGLE, ImageRect(width * 0.2f, height * 0.2f, width * 0.6f, height * 0.5f), 0.02f, -0x1000000),
            ShapeMark(5, EditShape.ELLIPSE, ImageRect(width * 0.4f, height * 0.1f, width * 0.9f, height * 0.7f), 0.008f, -0xbc5fb9),
            TextMark(6, keep(MarkTextBody("Hello 42", false, "en").encode()), ImagePoint(width * 0.3f, height * 0.75f), 0.08f, -0x1,
                MarkFonts.SERIF, TextLook.OUTLINE, MarkTextAlign.START),
            TextMark(7, keep(MarkTextBody("مرحبا بالعالم\n١٢٣", true, "ar").encode()), ImagePoint(width * 0.65f, height * 0.4f), 0.07f,
                -0x71db56, MarkFonts.SANS, TextLook.PLATE, MarkTextAlign.CENTER),
        )
    }

    @Test fun theSavedPhotoEqualsThePreviewAtEqualSize() = runBlocking {
        val width = 640
        val height = 480
        val file = fixtures.write("marks.png", width, height, fixtures.photo(width, height, 21), Bitmap.CompressFormat.PNG)
        val uri = fixtures.uri(file)
        for (recipe in listOf(EditRecipe(EditCrop(0, 0, width, height), marks = marks(width, height)),
            EditRecipe(EditCrop(31, 17, 600, 470), EditOrientation(3, true), ToneColor(contrast = 30, warmth = 20), marks = marks(width, height)),
            EditRecipe(CropFrame(width, height, EditCrop(0, 0, width, height), bounds = PictureWarp.of(EditWarp(-150, 30, 0), width, height)!!.edges)
                .fitted().rect, EditOrientation(1), warp = EditWarp(-150, 30, 0), marks = marks(width, height)))) {
            val staged = core.export(uri, null, recipe, contents = contents).value()
            val saved = fixtures.read(staged.file)
            core.discard(staged.file)
            val shown = core.open(uri, null, 4096, 4096).value().use { session ->
                session.useContents(contents)
                fixtures.pixels(session.render(recipe))
            }
            assertArrayEquals("${recipe.orientation} ${recipe.warp}", shown.crop(recipe.crop).oriented(recipe.orientation).values, saved.values)
        }
    }

    @Test fun inkIsConvertedIntoThePhotosColourSpace() = runBlocking {
        val p3 = ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
        for (space in listOf(fixtures.srgb, p3)) {
            val file = fixtures.write("grey-${space.name.length}.png", 200, 100, IntArray(200 * 100) { -0x7f7f80 }, Bitmap.CompressFormat.PNG,
                space = space)
            val red = -0x1ac6cb
            val recipe = EditRecipe(EditCrop(0, 0, 200, 100), marks = listOf(LineMark(1, false, ImagePoint(20f, 50f), ImagePoint(180f, 50f), 0.2f, red)))
            val staged = core.export(fixtures.uri(file), null, recipe).value()
            val saved = fixtures.read(staged.file)
            core.discard(staged.file)
            val expected = MarkInk.of(space)(red)
            log("${space.name}: red ${Integer.toHexString(red)} saved as ${Integer.toHexString(saved.values[50 * 200 + 100])}")
            assertEquals(space.name, expected, saved.values[50 * 200 + 100])
            if (space == p3) assertTrue(expected != red)
        }
    }

    @Test fun theGainMapIsNeutralUnderMarks() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= 34 && UltraHdrMaps.encoderWritesMap)
        val file = maps.write("marks-hdr.jpg", 640, 480, maps.map(160, 120, 1))
        val uri = fixtures.uri(file)
        val source = checkNotNull(UltraHdrMaps.prepare(context.contentResolver, uri, 640, 480))
        val plane = checkNotNull(UltraHdrMaps.read(context.contentResolver, uri, source))
        val neutral = gainNeutral(source.metadata, 1)
        val line = LineMark(1, false, ImagePoint(40f, 240f), ImagePoint(600f, 240f), 0.03f, -0x1000000)
        val recipe = EditRecipe(EditCrop(20, 10, 620, 470), EditOrientation(1), marks = listOf(line))
        val staged = core.export(uri, uri, recipe, contents = contents).value()
        val savedUri = Uri.fromFile(staged.file)
        val saved = checkNotNull(UltraHdrMaps.prepare(context.contentResolver, savedUri, staged.width, staged.height))
        val actual = checkNotNull(UltraHdrMaps.read(context.contentResolver, savedUri, saved))
        val set = checkNotNull(MarkLibrary(contents, null) { it }.of(recipe))
        val expected = GainMapResampler.carry(GainPlane(plane.width, plane.height, 1, plane.pixels.copyOf()).also {
            MarkGainMap.neutralise(it, PixelSize(640, 480), recipe, set, neutral)
        }, 640, 480, recipe.crop, recipe.orientation)
        val (largest, mean) = UltraHdrMaps.difference(expected, actual)
        log("gain map under marks: neutral $neutral, largest $largest, mean $mean")
        assertTrue(UltraHdrMaps.matches(expected, actual))
        val column = (240 - recipe.crop.top) * actual.width / (recipe.crop.height)
        val under = (0 until actual.height).map { actual.pixels[it * actual.width + actual.width - 1 - column] and 0xff }
        assertTrue("under the line ${under.take(20)}", under.drop(actual.height / 10).dropLast(actual.height / 10).all { abs(it - neutral) <= 2 })
        core.discard(staged.file)
    }

    private fun abs(value: Int) = kotlin.math.abs(value)
}
