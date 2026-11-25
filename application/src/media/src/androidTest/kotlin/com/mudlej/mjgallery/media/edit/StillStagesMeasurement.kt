package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StillStagesMeasurement {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val fixtures = StillFixtures(context)
    private val core = StillEditCore(context)
    private val finish = EditFinish(vignette = 60, grain = 50, grainSeed = 77)
    private val tone = ToneColor(exposure = 10, contrast = 20, shadows = 15, saturation = 10, warmth = 5)

    @After fun cleanUp() {
        fixtures.cleanUp()
        fixtures.staging.deleteRecursively()
    }

    private fun log(line: String) {
        Log.i(TAG, line)
        instrumentation.sendStatus(0, Bundle().apply { putString("stream", "$TAG $line\n") })
    }

    private fun pulled(name: String): File? {
        val target = fixtures.file(name)
        if (target.length() > 0) return target
        val pipe = instrumentation.uiAutomation.executeShellCommand("cat /data/local/tmp/photo-s12/$name")
        ParcelFileDescriptor.AutoCloseInputStream(pipe).use { input -> target.outputStream().use { input.copyTo(it, 1 shl 20) } }
        return target.takeIf { it.length() > 0 } ?: null.also { log("missing $name") }
    }

    private fun stats(label: String, times: List<Double>) {
        val sorted = times.sorted()
        val p95 = sorted[((sorted.size - 1) * 0.95).toInt()]
        log("$label n=${sorted.size} median=${"%.1f".format(sorted[sorted.size / 2])}ms p95=${"%.1f".format(p95)}ms " +
            "max=${"%.1f".format(sorted.last())}ms")
    }

    private inline fun timed(block: () -> Unit): Double {
        val start = SystemClock.elapsedRealtimeNanos()
        block()
        return (SystemClock.elapsedRealtimeNanos() - start) / 1e6
    }

    @Test fun previewStepAndZoomedViewTimings() = runBlocking {
        val wide = pulled("j12.jpg") ?: fixtures.write("wide.jpg", 4000, 3000, fixtures.photo(4000, 3000, 41), Bitmap.CompressFormat.JPEG, 92)
        val square = fixtures.write("square.jpg", 4096, 4096, fixtures.photo(4096, 4096, 42), Bitmap.CompressFormat.JPEG, 92)
        for ((label, file) in listOf("4000x3000" to wide, "4096x4096" to square)) {
            val size = StillHeaders.read(ImageDecoder.createSource(file)).let { PixelSize(it.width, it.height) }
            val crop = EditCrop(size.width / 20, size.height / 20, size.width - size.width / 20, size.height - size.height / 20)
            core.open(fixtures.uri(file), null, 2048, 2048).value().use { session ->
                val preview = "${session.original.width}x${session.original.height}"
                repeat(5) { session.render(EditRecipe(crop, tone = tone.copy(exposure = it), finish = finish)) }
                val all = (1..60).map { step ->
                    timed { session.render(EditRecipe(crop, tone = tone.copy(exposure = step % 40), finish = finish)) }
                }
                stats("preview $label at $preview tone+vignette+grain step", all)
                val vignette = (1..60).map { step ->
                    timed { session.render(EditRecipe(crop, tone = tone, finish = finish.copy(vignette = step))) }
                }
                stats("preview $label at $preview vignette drag step", vignette)
                val toneOnly = (1..60).map { step -> timed { session.render(EditRecipe(crop, tone = tone.copy(exposure = step % 40))) } }
                stats("preview $label at $preview tone only step", toneOnly)
                val area = EditCrop(size.width / 3, size.height / 3, size.width / 3 + 1080, size.height / 3 + 1600)
                val first = timed { checkNotNull(session.renderArea(EditRecipe(crop, tone = tone, finish = finish), area, 1080, 1600)) }
                val steps = (1..20).map { step ->
                    timed { session.renderArea(EditRecipe(crop, tone = tone.copy(exposure = step), finish = finish), area, 1080, 1600) }
                }
                val pans = (1..10).map { step ->
                    val moved = EditCrop(area.left + 40 * step, area.top, area.right + 40 * step, area.bottom)
                    timed { session.renderArea(EditRecipe(crop, tone = tone, finish = finish), moved, 1080, 1600) }
                }
                log("zoom $label 1080x1600 at 1:1 first=${"%.1f".format(first)}ms")
                stats("zoom $label 1080x1600 slider step", steps)
                stats("zoom $label 1080x1600 pan (new region decode)", pans)
                val half = EditCrop(0, 0, minOf(size.width, 2160), minOf(size.height, 3200))
                stats("zoom $label 2160x3200 at 1:2", (1..10).map { step ->
                    timed { session.renderArea(EditRecipe(crop, tone = tone.copy(exposure = step), finish = finish), half, 1080, 1600) }
                })
                session.leaveArea()
            }
        }
    }

    @Test fun largeExportsWithVignetteAndGrainPassTheMemoryCheckWithProgressAndCancel() = runBlocking {
        var ran = 0
        for (name in listOf("j108.jpg", "j200.jpg")) {
            val file = pulled(name) ?: continue
            ran++
            val size = StillHeaders.read(ImageDecoder.createSource(file)).let { PixelSize(it.width, it.height) }
            val recipes = listOf(
                "vignette+grain" to EditRecipe(EditCrop(0, 0, size.width, size.height), tone = tone, finish = finish),
                "crop80+rotate90+vignette+grain" to EditRecipe(EditCrop(size.width / 10, size.height / 10, size.width * 9 / 10,
                    size.height * 9 / 10), EditOrientation(1), tone, finish = finish),
            )
            for ((label, recipe) in recipes) {
                val seen = mutableListOf<Int?>()
                val start = SystemClock.elapsedRealtime()
                val result = core.export(fixtures.uri(file), null, recipe, onProgress = { seen += it })
                val millis = SystemClock.elapsedRealtime() - start
                val staged = result.fold({ error("$name $label refused $it") }, { it })
                val out = EditGeometry.displaySize(recipe.crop.width, recipe.crop.height, recipe.orientation)
                assertEquals(out.width to out.height, staged.width to staged.height)
                assertTrue("$seen", seen.size > 2 && seen.filterNotNull().zipWithNext().all { (a, b) -> a < b })
                log("export $name $label ${millis}ms ${staged.bytes / 1_000_000}MB progress=${seen.size} events")
                core.discard(staged.file)
            }
            val job = Job()
            var after = 0
            try {
                withContext(job) {
                    core.export(fixtures.uri(file), null, recipes[0].second, onProgress = { percent ->
                        if (percent != null && percent >= 10) { if (job.isCancelled) after++ else job.cancel() }
                    })
                }
                error("$name not cancelled")
            } catch (_: CancellationException) {
            }
            assertEquals(0, after)
            assertTrue(fixtures.staging.listFiles().orEmpty().none { it.name.startsWith("edit-") })
            log("export $name cancelled at 10%")
            file.delete()
        }
        assumeTrue("no large fixture on this device", ran > 0)
    }

    private companion object {
        const val TAG = "StillStages"
    }
}
