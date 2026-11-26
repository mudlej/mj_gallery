package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StillLooksTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val fixtures = StillFixtures(context)
    private val core = StillEditCore(context)

    @After fun cleanUp() {
        fixtures.cleanUp()
        fixtures.staging.deleteRecursively()
    }

    private fun log(line: String) {
        Log.i(TAG, line)
        instrumentation.sendStatus(0, Bundle().apply { putString("stream", "$TAG $line\n") })
    }

    private fun looks(recipe: EditRecipe) = Looks.all.map { Looks.apply(recipe, it, Looks.FULL) { 5 } }

    @Test fun thumbnailsAtThePreviewsSizeAreTheCentreOfEachLooksPreview() = runBlocking {
        val values = fixtures.photo(640, 480, 12)
        val file = fixtures.write("looks.png", 640, 480, values, Bitmap.CompressFormat.PNG)
        core.open(fixtures.uri(file), null, 4096, 4096).value().use { session ->
            for (recipe in listOf(EditRecipe(EditCrop(40, 20, 600, 460), EditOrientation(1, true), detail = EditDetail(sharpness = 40)),
                EditRecipe(EditCrop(0, 0, 640, 480)))) {
                val square = minOf(recipe.crop.width, recipe.crop.height)
                val left = recipe.crop.left + (recipe.crop.width - square) / 2
                val top = recipe.crop.top + (recipe.crop.height - square) / 2
                val variants = looks(recipe)
                val thumbnails = session.renderLooks(recipe, variants, 1000)
                assertEquals(Looks.all.size, thumbnails.size)
                for ((index, variant) in variants.withIndex()) {
                    val expected = fixtures.pixels(session.render(variant)).crop(EditCrop(left, top, left + square, top + square))
                        .oriented(variant.orientation)
                    val actual = fixtures.pixels(thumbnails[index])
                    assertEquals(square to square, actual.width to actual.height)
                    assertArrayEquals("${Looks.all[index]}", expected.values, actual.values)
                }
                val small = session.renderLooks(recipe, variants, 96)
                assertTrue(small.all { it.width == 96 && it.height == 96 })
            }
        }
    }

    @Test fun stripTimingAt2048() = runBlocking {
        val wide = fixtures.write("wide.jpg", 4000, 3000, fixtures.photo(4000, 3000, 41), Bitmap.CompressFormat.JPEG, 92)
        val square = fixtures.write("square.jpg", 4096, 4096, fixtures.photo(4096, 4096, 42), Bitmap.CompressFormat.JPEG, 92)
        for ((label, file) in listOf("4000x3000" to wide, "4096x4096" to square)) {
            core.open(fixtures.uri(file), null, 2048, 2048).value().use { session ->
                val size = PixelSize(session.source.width, session.source.height)
                val preview = "${session.original.width}x${session.original.height}"
                val cases = listOf(
                    "plain" to EditRecipe(EditCrop(0, 0, size.width, size.height)),
                    "detail" to EditRecipe(EditCrop(0, 0, size.width, size.height), detail = EditDetail(sharpness = 40, clarity = 30, noiseReduction = 20)),
                    "warp" to EditRecipe(EditCrop(size.width / 5, size.height / 5, size.width * 4 / 5, size.height * 4 / 5), warp = EditWarp(80, 0, 0)),
                )
                for ((name, recipe) in cases) {
                    session.render(recipe)
                    val rebuilt = (1..8).map { step ->
                        val moved = recipe.copy(crop = recipe.crop.copy(left = recipe.crop.left + step))
                        timed { assertEquals(Looks.all.size, session.renderLooks(moved, looks(moved), 168).size) }
                    }
                    val kept = (1..8).map { timed { session.renderLooks(recipe, looks(recipe), 168) } }
                    stats("$label at $preview $name: strip of ${Looks.all.size} at 168 px, base rebuilt", rebuilt)
                    stats("$label at $preview $name: strip of ${Looks.all.size} at 168 px, base kept", kept)
                }
                val cold = EditRecipe(EditCrop(0, 0, size.width, size.height), detail = EditDetail(sharpness = 55))
                stats("$label at $preview: strip with detail not yet rendered", listOf(timed { session.renderLooks(cold, looks(cold), 168) }))
                val plain = EditRecipe(EditCrop(0, 0, size.width, size.height), finish = EditFinish(vignette = 30, grain = 20, grainSeed = 3))
                session.render(plain)
                stats("$label at $preview: one preview render without a strip", (1..8).map {
                    timed { session.render(plain.copy(tone = ToneColor(exposure = 20 + it))) }
                })
                stats("$label at $preview: one preview render after a strip", (1..8).map {
                    session.renderLooks(plain, looks(plain), 168)
                    timed { session.render(plain.copy(tone = ToneColor(exposure = it))) }
                })
            }
        }
    }

    private inline fun timed(block: () -> Unit): Double {
        val start = SystemClock.elapsedRealtimeNanos()
        block()
        return (SystemClock.elapsedRealtimeNanos() - start) / 1e6
    }

    private fun stats(label: String, times: List<Double>) {
        val sorted = times.sorted()
        log("$label n=${sorted.size} median=${"%.1f".format(sorted[sorted.size / 2])}ms max=${"%.1f".format(sorted.last())}ms")
    }

    private companion object {
        const val TAG = "StillLooks"
    }
}
