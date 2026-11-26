package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StillDetailExportTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtures = StillFixtures(context)
    private val core = StillEditCore(context)
    private val details = listOf(EditDetail(noiseReduction = 80), EditDetail(sharpness = 90), EditDetail(clarity = -70),
        EditDetail(60, 50, 40))

    @After fun cleanUp() {
        fixtures.cleanUp()
        fixtures.staging.deleteRecursively()
    }

    private fun inside(width: Int, height: Int, warp: EditWarp, rect: EditCrop) =
        CropFrame(width, height, rect, bounds = PictureWarp.of(warp, width, height)?.edges.orEmpty()).fitted().rect

    @Test fun pngExportEqualsTheFullSizePreviewWithWarpsAndTurns() = runBlocking {
        val width = 2000
        val height = 1500
        val file = fixtures.write("detail.png", width, height, fixtures.photo(width, height, 5), Bitmap.CompressFormat.PNG)
        val uri = fixtures.uri(file)
        core.open(uri, null, 4096, 4096).value().use { session ->
            assertEquals(width to height, session.original.width to session.original.height)
            details.forEachIndexed { index, detail ->
                val warp = if (index % 2 == 0) EditWarp.NONE else EditWarp(-123, 40, 0)
                val orientation = EditOrientation(index % 4, index == 1)
                val recipe = EditRecipe(inside(width, height, warp, EditCrop(130, 70, 1890, 1440)), orientation, ToneColor(contrast = 25),
                    warp = warp, detail = detail, finish = EditFinish(vignette = 30))
                val staged = core.export(uri, null, recipe).value()
                val exported = fixtures.read(staged.file)
                core.discard(staged.file)
                val shown = fixtures.pixels(session.render(recipe)).crop(recipe.crop).oriented(orientation)
                assertEquals("$detail", shown.width to shown.height, exported.width to exported.height)
                assertArrayEquals("$detail $warp", shown.values, exported.values)
            }
        }
    }

    @Test fun aTransparentPngKeepsItsAlphaAndEqualsThePreview() = runBlocking {
        val width = 400
        val height = 300
        val values = fixtures.photo(width, height, 8).mapIndexed { i, p ->
            val x = i % width
            val y = i / width
            when {
                x in 100..220 && y in 60..160 -> 0
                (x + y) % 11 == 0 -> (p and 0x00ffffff) or (0x90 shl 24)
                else -> p
            }
        }.toIntArray()
        val file = fixtures.write("alpha.png", width, height, values, Bitmap.CompressFormat.PNG, alpha = true)
        val uri = fixtures.uri(file)
        core.open(uri, null, 4096, 4096).value().use { session ->
            for (detail in details) {
                val recipe = EditRecipe(EditCrop(20, 10, 390, 290), detail = detail)
                val staged = core.export(uri, null, recipe).value()
                val exported = fixtures.read(staged.file)
                core.discard(staged.file)
                val shown = fixtures.pixels(session.render(recipe)).crop(recipe.crop)
                val source = Pixels(width, height, values, null).crop(recipe.crop)
                for (i in exported.values.indices) assertEquals("$detail alpha at $i", source.values[i] ushr 24, exported.values[i] ushr 24)
                val opaque = { v: IntArray -> v.map { if (it ushr 24 == 0xff) it else 0 }.toIntArray() }
                assertArrayEquals("$detail", opaque(shown.values), opaque(exported.values))
            }
        }
    }

    @Test fun theZoomedViewWithDetailEqualsTheWholePreviewThere() = runBlocking {
        val file = fixtures.write("zoom.png", 1600, 1200, fixtures.photo(1600, 1200, 6), Bitmap.CompressFormat.PNG)
        core.open(fixtures.uri(file), null, 4096, 4096).value().use { session ->
            for ((index, detail) in details.withIndex()) {
                val warp = if (index % 2 == 0) EditWarp.NONE else EditWarp(200, 0, -30)
                val recipe = EditRecipe(inside(1600, 1200, warp, EditCrop(0, 0, 1600, 1200)), warp = warp, detail = detail)
                val whole = fixtures.pixels(session.render(recipe))
                val view = checkNotNull(session.renderArea(recipe, EditCrop(500, 400, 980, 760), 480, 360))
                val area = fixtures.pixels(view.bitmap)
                assertEquals(view.area.width to view.area.height, area.width to area.height)
                assertArrayEquals("$detail $warp", whole.crop(view.area).values, area.values)
            }
            session.leaveArea()
        }
    }

    @Test fun cancelDuringTheClarityBasePassLeavesNothingStaged() = runBlocking {
        val file = fixtures.write("large.png", 4000, 3000, fixtures.photo(4000, 3000, 9), Bitmap.CompressFormat.PNG)
        val recipe = EditRecipe(EditCrop(0, 0, 4000, 3000), detail = EditDetail(clarity = 60, noiseReduction = 30))
        val job = Job()
        var progressed = 0
        val canceller = launch {
            delay(150)
            job.cancel()
        }
        val outcome = try {
            withContext(job) { core.export(fixtures.uri(file), null, recipe, onProgress = { progressed++ }) }
            "finished"
        } catch (_: CancellationException) {
            "cancelled"
        }
        canceller.join()
        assertEquals("cancelled after $progressed progress events", "cancelled", outcome)
        assertTrue(fixtures.staging.listFiles().orEmpty().none { it.name.startsWith("edit-") })
    }
}
