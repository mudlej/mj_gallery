package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import android.graphics.ColorSpace
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StillEditSessionTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtures = StillFixtures(context)
    private val core = StillEditCore(context)

    @After fun cleanUp() {
        fixtures.cleanUp()
        fixtures.staging.deleteRecursively()
    }

    @Test fun previewRenderEqualsExportedPixels() = runBlocking {
        val values = fixtures.photo(800, 600, 10)
        val file = fixtures.write("photo.png", 800, 600, values, Bitmap.CompressFormat.PNG)
        val tone = ToneColor(exposure = -25, contrast = 60, shadows = 30, highlights = -40, saturation = 35, vibrance = 20, warmth = -30, tint = 10)
        val session = core.open(fixtures.uri(file), fixtures.uri(file), 4096, 4096).value()
        try {
            assertEquals(800 to 600, session.source.width to session.source.height)
            assertArrayEquals(values, fixtures.pixels(session.original).values)
            val rendered = fixtures.pixels(session.render(tone))
            val exported = fixtures.read(core.export(fixtures.uri(file), null, EditRecipe(EditCrop(0, 0, 800, 600), tone = tone)).value().file)
            assertArrayEquals(exported.values, rendered.values)
            assertArrayEquals(Pixels(800, 600, values, null).toned(tone).values, rendered.values)
        } finally {
            session.close()
        }
    }

    @Test fun previewAndZoomedAreasEqualTheExportWithEveryStage() = runBlocking {
        val values = fixtures.photo(800, 600, 30)
        val file = fixtures.write("finish.png", 800, 600, values, Bitmap.CompressFormat.PNG)
        val uri = fixtures.uri(file)
        val tone = ToneColor(exposure = 10, contrast = 25, saturation = -20)
        val crop = EditCrop(60, 40, 760, 590)
        val recipe = EditRecipe(crop, EditOrientation(1, true), tone, finish = EditFinish(vignette = 65, grain = 45, grainSeed = 31))
        val exported = fixtures.read(core.export(uri, null, recipe).value().file)
        val whole = core.open(uri, null, 4096, 4096).value().use { session ->
            fixtures.pixels(session.render(recipe)).also { rendered ->
                assertArrayEquals(exported.values, rendered.crop(crop).oriented(recipe.orientation).values)
                assertArrayEquals(Pixels(800, 600, values, null).staged(recipe).values, exported.values)
                val unfinished = fixtures.pixels(session.render(recipe, finish = false))
                assertArrayEquals(Pixels(800, 600, values, null).toned(tone).values, unfinished.values)
            }
        }
        core.open(uri, null, 200, 200).value().use { session ->
            assertEquals(200 to 150, session.original.width to session.original.height)
            val area = EditCrop(100, 50, 500, 350)
            val view = checkNotNull(session.renderArea(recipe, area, 400, 300))
            assertEquals(area, view.area)
            assertArrayEquals(whole.crop(area).values, fixtures.pixels(view.bitmap).values)
            assertArrayEquals(Pixels(800, 600, values, null).crop(area).values, fixtures.pixels(view.original).values)
            val reduced = checkNotNull(session.renderArea(recipe, area, 150, 120))
            assertEquals(200 to 150, reduced.bitmap.width to reduced.bitmap.height)
            session.leaveArea()
            assertArrayEquals(whole.crop(area).values, fixtures.pixels(checkNotNull(session.renderArea(recipe, area, 400, 300)).bitmap).values)
        }
    }

    @Test fun previewFitsTheBoxWithoutUpscaling() = runBlocking {
        val file = fixtures.write("large.jpg", 1600, 900, fixtures.photo(1600, 900, 11), Bitmap.CompressFormat.JPEG, 90)
        core.open(fixtures.uri(file), null, 800, 800).value().use {
            assertEquals(1600 to 900, it.source.width to it.source.height)
            assertEquals(800 to 450, it.original.width to it.original.height)
            assertEquals(Bitmap.Config.ARGB_8888, it.original.config)
        }
        core.open(fixtures.uri(file), null, 4000, 4000).value().use {
            assertEquals(1600 to 900, it.original.width to it.original.height)
        }
        val translucent = fixtures.write("translucent.png", 400, 200, fixtures.noise(400, 200, 12, alpha = true), Bitmap.CompressFormat.PNG,
            alpha = true)
        core.open(fixtures.uri(translucent), null, 100, 100).value().use {
            assertEquals(100 to 50, it.original.width to it.original.height)
            assertTrue(it.original.hasAlpha())
            assertEquals(100 to 50, it.render(ToneColor(contrast = 20)).let { bitmap -> bitmap.width to bitmap.height })
        }
    }

    @Test fun rendersRotateThroughThreeBitmapsAndCloseIsSafe() = runBlocking {
        val values = fixtures.photo(320, 240, 13)
        val file = fixtures.write("rotate.png", 320, 240, values, Bitmap.CompressFormat.PNG)
        val session = core.open(fixtures.uri(file), null, 1000, 1000).value()
        val first = session.render(ToneColor(exposure = 10))
        val second = session.render(ToneColor(exposure = 20))
        val third = session.render(ToneColor(exposure = 30))
        assertNotSame(first, second)
        assertNotSame(second, third)
        assertNotSame(first, third)
        assertNotSame(session.original, first)
        assertArrayEquals(Pixels(320, 240, values, null).toned(ToneColor(exposure = 10)).values, fixtures.pixels(first).values)
        assertSame(first, session.render(ToneColor(exposure = 40)))
        assertSame(session.original, session.render(ToneColor()))
        assertArrayEquals(values, fixtures.pixels(session.original).values)
        session.close()
        assertTrue(session.original.isRecycled)
        try {
            session.render(ToneColor(exposure = 50))
            fail("render after close")
        } catch (_: CancellationException) {
        }
        session.close()
    }

    @Test fun inspectionReportsFormatAndWarnings() = runBlocking {
        val png = fixtures.write("plain.png", 64, 48, fixtures.noise(64, 48, 14), Bitmap.CompressFormat.PNG)
        core.open(fixtures.uri(png), fixtures.uri(png), 100, 100).value().use {
            assertEquals(StillSource(64, 48, "image/png", "image/png", "png", emptySet()), it.source)
            assertTrue(it.source.sameFormat)
        }
        core.open(fixtures.uri(png), null, 100, 100).value().use {
            assertEquals(setOf(EditWarning.LOCATION_NOT_READABLE), it.source.warnings)
        }
        val webp = fixtures.write("named.jpg", 64, 48, fixtures.noise(64, 48, 15), Bitmap.CompressFormat.WEBP_LOSSY, 80)
        core.open(fixtures.uri(webp), fixtures.uri(webp), 100, 100).value().use {
            assertEquals("image/webp" to "webp", it.source.sourceMimeType to it.source.outputExtension)
        }

        val jpeg = fixtures.write("motion.jpg", 64, 48, fixtures.photo(64, 48, 16), Bitmap.CompressFormat.JPEG, 90)
        ExifInterface(jpeg).apply {
            setAttribute(ExifInterface.TAG_XMP, "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\"><rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">" +
                "<rdf:Description GCamera:MotionPhoto=\"1\" hdrgm:Version=\"1.0\" xmlns:GCamera=\"http://ns.google.com/photos/1.0/camera/\" " +
                "xmlns:hdrgm=\"http://ns.adobe.com/hdr-gain-map/1.0/\"/></rdf:RDF></x:xmpmeta>")
            saveAttributes()
        }
        core.open(fixtures.uri(jpeg), fixtures.uri(jpeg), 100, 100).value().use {
            assertEquals(setOf(EditWarning.EXTRA_METADATA_NOT_KEPT, EditWarning.MOTION_NOT_KEPT, EditWarning.HDR_NOT_KEPT), it.source.warnings)
            assertEquals("image/jpeg", it.source.outputMimeType)
        }
        val staged = core.export(fixtures.uri(jpeg), fixtures.uri(jpeg), EditRecipe(EditCrop(0, 0, 64, 48), tone = ToneColor(tint = 5))).value()
        assertNull(ExifInterface(staged.file).getAttribute(ExifInterface.TAG_XMP))
    }

    @Test fun sixteenBitPngIsReducedToEightBitsWithWarning() = runBlocking {
        val bitmap = Bitmap.createBitmap(96, 64, Bitmap.Config.RGBA_F16, true, ColorSpace.get(ColorSpace.Named.EXTENDED_SRGB))
        bitmap.eraseColor(0xff336699.toInt())
        val file = fixtures.file("deep.png")
        file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
        core.open(fixtures.uri(file), fixtures.uri(file), 200, 200).value().use {
            assertTrue(it.source.warnings.toString(), EditWarning.DEPTH_REDUCED in it.source.warnings)
            assertEquals(Bitmap.Config.ARGB_8888, it.original.config)
        }
        val staged = core.export(fixtures.uri(file), null, EditRecipe(EditCrop(10, 10, 90, 60))).value()
        val out = fixtures.read(staged.file)
        assertEquals(80 to 50, out.width to out.height)
        val pixel = out.values[0]
        assertTrue(Integer.toHexString(pixel), kotlin.math.abs((pixel shr 16 and 0xff) - 0x33) <= 1 &&
            kotlin.math.abs((pixel shr 8 and 0xff) - 0x66) <= 1 && kotlin.math.abs((pixel and 0xff) - 0x99) <= 1)
        assertFalse(EditWarning.DEPTH_REDUCED in core.open(fixtures.uri(staged.file), null, 200, 200).value().use { it.source.warnings })
    }
}
