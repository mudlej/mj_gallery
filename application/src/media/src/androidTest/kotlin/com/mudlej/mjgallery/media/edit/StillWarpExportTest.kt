package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StillWarpExportTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtures = StillFixtures(context)
    private val core = StillEditCore(context)
    private val warps = listOf(EditWarp(123, 0, 0), EditWarp(-450, 0, 0), EditWarp(0, 100, -60), EditWarp(450, -100, 100))

    @After fun cleanUp() {
        fixtures.cleanUp()
        fixtures.staging.deleteRecursively()
    }

    private fun inside(width: Int, height: Int, warp: EditWarp, rect: EditCrop = EditCrop(0, 0, width, height)) =
        CropFrame(width, height, rect, bounds = PictureWarp.of(warp, width, height)?.edges.orEmpty()).fitted().rect

    @Test fun pngExportEqualsTheFullSizePreviewForEveryWarpAndOrientation() = runBlocking {
        val file = fixtures.write("warp.png", 300, 200, fixtures.photo(300, 200, 5), Bitmap.CompressFormat.PNG)
        val uri = fixtures.uri(file)
        core.open(uri, null, 4096, 4096).value().use { session ->
            warps.forEachIndexed { index, warp ->
                val orientation = EditOrientation(index % 4, index % 2 == 0)
                val recipe = EditRecipe(inside(300, 200, warp, EditCrop(20, 10, 290, 195)), orientation, ToneColor(contrast = 25), warp = warp)
                val staged = core.export(uri, null, recipe).value()
                val exported = fixtures.read(staged.file)
                core.discard(staged.file)
                val size = EditGeometry.displaySize(recipe.crop.width, recipe.crop.height, orientation)
                assertEquals("$warp", size.width to size.height, exported.width to exported.height)
                val shown = fixtures.pixels(session.render(recipe)).crop(recipe.crop).oriented(orientation)
                assertArrayEquals("$warp", shown.values, exported.values)
            }
        }
    }

    @Test fun theZoomedViewOfAWarpEqualsTheWholePreviewThere() = runBlocking {
        val file = fixtures.write("zoom.png", 640, 480, fixtures.photo(640, 480, 6), Bitmap.CompressFormat.PNG)
        core.open(fixtures.uri(file), null, 4096, 4096).value().use { session ->
            for (warp in warps) {
                val recipe = EditRecipe(inside(640, 480, warp), warp = warp)
                val whole = fixtures.pixels(session.render(recipe))
                val view = checkNotNull(session.renderArea(recipe, EditCrop(200, 150, 440, 330), 240, 180))
                val area = fixtures.pixels(view.bitmap)
                assertEquals(view.area.width to view.area.height, area.width to area.height)
                assertArrayEquals("$warp", whole.crop(view.area).values, area.values)
            }
            session.leaveArea()
        }
    }

    @Test fun aJpegWithAStoredOrientationExportsTheFrameAndPassesItsChecks() = runBlocking {
        val file = fixtures.write("turned.jpg", 360, 240, fixtures.photo(360, 240, 7), Bitmap.CompressFormat.JPEG, 92)
        ExifInterface(file).apply { setAttribute(ExifInterface.TAG_ORIENTATION, "6"); saveAttributes() }
        for (warp in warps) {
            val recipe = EditRecipe(inside(240, 360, warp), EditOrientation(1), warp = warp)
            val staged = core.export(fixtures.uri(file), fixtures.uri(file), recipe).value()
            assertEquals(recipe.crop.height to recipe.crop.width, staged.width to staged.height)
            core.discard(staged.file)
        }
    }

    @Test fun aFrameOutsideTheWarpedPictureIsRefusedAndNothingIsStaged() = runBlocking {
        val file = fixtures.write("outside.png", 120, 80, fixtures.noise(120, 80, 3), Bitmap.CompressFormat.PNG)
        val result = core.export(fixtures.uri(file), null, EditRecipe(EditCrop(0, 0, 120, 80), warp = EditWarp(300, 0, 0)))
        assertEquals(EditFailure.UNSUPPORTED, result.failure())
        assertTrue(fixtures.staging.listFiles().orEmpty().none { it.name.startsWith("edit-") })
    }

    @Test fun ultraHdrCarriesTheWarpedMapAndPassesTheCheck() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= 34)
        val maps = UltraHdrFixtures(fixtures)
        val resolver = context.contentResolver
        for (channels in listOf(1, 3)) {
            val file = maps.write("hdr-$channels.jpg", 640, 480, maps.map(160, 120, channels))
            val sourceMap = checkNotNull(UltraHdrMaps.prepare(resolver, Uri.fromFile(file), 640, 480))
            val plane = checkNotNull(UltraHdrMaps.read(resolver, Uri.fromFile(file), sourceMap))
            for ((index, warp) in warps.withIndex()) {
                val orientation = EditOrientation(index % 4)
                val recipe = EditRecipe(inside(640, 480, warp), orientation, warp = warp)
                val staged = core.export(fixtures.uri(file), fixtures.uri(file), recipe).value()
                val saved = checkNotNull(UltraHdrMaps.prepare(resolver, Uri.fromFile(staged.file), staged.width, staged.height))
                val actual = checkNotNull(UltraHdrMaps.read(resolver, Uri.fromFile(staged.file), saved))
                val expected = GainMapResampler.carry(plane, 640, 480, recipe.crop, orientation, PictureWarp.of(warp, 640, 480))
                assertTrue("$channels $warp", UltraHdrMaps.matches(expected, actual))
                core.discard(staged.file)
            }
        }
    }
}
