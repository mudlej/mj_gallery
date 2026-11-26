package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StillRenderBandsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtures = StillFixtures(context)
    private val orientations = (0..3).flatMap { listOf(EditOrientation(it, false), EditOrientation(it, true)) }
    private val tone = ToneColor(exposure = 20, contrast = 25, shadows = 30, saturation = -15, warmth = 20)
    private val finish = EditFinish(vignette = 45, grain = 30, grainSeed = 11)

    @After fun cleanUp() = fixtures.cleanUp()

    private fun reference(file: File): Pixels {
        val decoded = StillDecoder.decode(context.contentResolver, fixtures.uri(file))
        return fixtures.pixels(decoded.bitmap).also { decoded.bitmap.recycle() }
    }

    private fun render(file: File, recipe: EditRecipe, band: Long, progress: (Int?) -> Unit = {}): Pixels =
        runBlocking { rendered(file, recipe, band, progress) }

    private suspend fun rendered(file: File, recipe: EditRecipe, band: Long, progress: (Int?) -> Unit): Pixels {
        val format = FileInputStream(file).channel.use { checkNotNull(StillFormat.probe(it)) }
        var result: Pixels? = null
        StillRender(context.contentResolver) { _, _, _, _, _ -> band }.render(fixtures.uri(file), format, recipe, StillOutput.JPEG,
            Long.MAX_VALUE, { _, _ -> }, StillProgress(StillOutput.JPEG, progress)) { bitmap -> result = fixtures.pixels(bitmap) }
        return checkNotNull(result)
    }

    private fun check(name: String, file: File, band: Long) {
        val source = reference(file)
        val crop = EditCrop(source.width / 7, source.height / 5, source.width - source.width / 9, source.height - 3)
        for (orientation in orientations) {
            val recipe = EditRecipe(crop, orientation, tone, finish = finish)
            val expected = source.staged(recipe)
            val actual = render(file, recipe, band)
            assertEquals("$name $orientation size", expected.width to expected.height, actual.width to actual.height)
            assertArrayEquals("$name $orientation", expected.values, actual.values)
        }
        val whole = render(file, EditRecipe(EditCrop(0, 0, source.width, source.height)), band)
        assertArrayEquals("$name identity", source.values, whole.values)
    }

    @Test fun smallBandsEqualTheFullDecodeForEveryRegionFormat() {
        val photo = fixtures.photo(1001, 667, 1)
        val jpeg = fixtures.write("band.jpg", 1001, 667, photo, Bitmap.CompressFormat.JPEG, 90)
        check("jpeg", jpeg, 30_000)
        for (tag in listOf(3, 6, 7)) {
            val turned = fixtures.file("o$tag.jpg").also { jpeg.copyTo(it, overwrite = true) }
            ExifInterface(turned).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, tag.toString())
                saveAttributes()
            }
            check("jpeg o$tag", turned, 30_000)
        }
        check("png alpha", fixtures.write("band.png", 1500, 1000, fixtures.noise(1500, 1000, 2, alpha = true), Bitmap.CompressFormat.PNG,
            alpha = true), 100_000)
        val webp = fixtures.write("band.webp", 1001, 667, photo, Bitmap.CompressFormat.WEBP_LOSSY, 90)
        check("webp lossy", webp, 30_000)
        val turned = fixtures.file("o6.webp").also { webp.copyTo(it, overwrite = true) }
        ExifInterface(turned).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, "6")
            saveAttributes()
        }
        check("webp lossy o6", turned, 30_000)
        check("webp lossless", fixtures.write("band-l.webp", 1001, 667, fixtures.noise(1001, 667, 3), Bitmap.CompressFormat.WEBP_LOSSLESS),
            30_000)
        HeicFixture.write(fixtures.file("band.heic"), 1000, 666) { x, y -> photo[y * 1001 + x] }?.let { check("heic", it, 30_000) }
    }

    @Test fun progressRisesThroughTheTilesAndCancellationStopsBetweenThem() = runBlocking {
        val file = fixtures.write("progress.jpg", 1001, 667, fixtures.photo(1001, 667, 4), Bitmap.CompressFormat.JPEG, 90)
        val seen = mutableListOf<Int?>()
        render(file, EditRecipe(EditCrop(0, 0, 1001, 667), tone = tone), 30_000) { seen += it }
        assertTrue("$seen", seen.size > 10 && seen.zipWithNext().all { (a, b) -> a!! < b!! })
        val job = Job()
        var after = 0
        try {
            withContext(job) {
                rendered(file, EditRecipe(EditCrop(0, 0, 1001, 667), tone = tone), 30_000) { percent ->
                    if (percent != null && percent >= 20) {
                        if (job.isCancelled) after++ else job.cancel()
                    }
                }
            }
            fail("not cancelled")
        } catch (_: CancellationException) {
        }
        assertEquals(0, after)
    }
}
