package com.mudlej.mjgallery.media.edit

import android.app.ActivityManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.os.Bundle
import android.os.Debug
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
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
class StillDetailMeasurement {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val fixtures = StillFixtures(context)
    private val core = StillEditCore(context)
    private val tone = ToneColor(exposure = 10, contrast = 20, saturation = 10)
    private val all = EditDetail(sharpness = 60, clarity = 50, noiseReduction = 40)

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
        val pipe = instrumentation.uiAutomation.executeShellCommand("cat /data/local/tmp/photo-s17/$name")
        ParcelFileDescriptor.AutoCloseInputStream(pipe).use { input -> target.outputStream().use { input.copyTo(it, 1 shl 20) } }
        return target.takeIf { it.length() > 0 } ?: null.also { log("missing $name") }
    }

    private fun size(file: File) = StillHeaders.read(ImageDecoder.createSource(file)).let { PixelSize(it.width, it.height) }

    private fun available(): Long {
        val info = ActivityManager.MemoryInfo()
        checkNotNull(context.getSystemService(ActivityManager::class.java)).getMemoryInfo(info)
        return info.availMem - info.threshold
    }

    private fun <T> peak(block: () -> T): Triple<T, Long, Long> {
        System.gc()
        System.runFinalization()
        val runtime = Runtime.getRuntime()
        val base = Debug.getNativeHeapAllocatedSize() + runtime.totalMemory() - runtime.freeMemory()
        val running = AtomicBoolean(true)
        var most = 0L
        val sampler = Thread {
            while (running.get()) {
                most = maxOf(most, Debug.getNativeHeapAllocatedSize() + runtime.totalMemory() - runtime.freeMemory())
                SystemClock.sleep(2)
            }
        }.apply { start() }
        val start = SystemClock.elapsedRealtime()
        try {
            val value = block()
            return Triple(value, SystemClock.elapsedRealtime() - start, most - base)
        } finally {
            running.set(false)
            sampler.join()
        }
    }

    private fun stats(label: String, times: List<Double>) {
        val sorted = times.sorted()
        log("$label n=${sorted.size} median=${"%.1f".format(sorted[sorted.size / 2])}ms " +
            "p95=${"%.1f".format(sorted[((sorted.size - 1) * 0.95).toInt()])}ms max=${"%.1f".format(sorted.last())}ms")
    }

    private inline fun timed(block: () -> Unit): Double {
        val start = SystemClock.elapsedRealtimeNanos()
        block()
        return (SystemClock.elapsedRealtimeNanos() - start) / 1e6
    }

    @Test fun detailExportsPassTheMemoryCheckWithProgressAndCancel() = runBlocking {
        var ran = 0
        for (name in listOf("j12.jpg", "j50.jpg", "j108.jpg")) {
            val file = pulled(name) ?: continue
            ran++
            val size = size(file)
            val full = EditCrop(0, 0, size.width, size.height)
            val recipes = listOf(
                "none" to EditRecipe(full, tone = tone),
                "noise" to EditRecipe(full, tone = tone, detail = EditDetail(noiseReduction = 40)),
                "sharpness" to EditRecipe(full, tone = tone, detail = EditDetail(sharpness = 60)),
                "clarity" to EditRecipe(full, tone = tone, detail = EditDetail(clarity = 50)),
                "all three" to EditRecipe(full, tone = tone, detail = all),
                "all three+turn+crop" to EditRecipe(EditCrop(size.width / 10, size.height / 10, size.width * 9 / 10, size.height * 9 / 10),
                    EditOrientation(1), tone, detail = all, finish = EditFinish(vignette = 40, grain = 30, grainSeed = 3)),
            )
            for ((label, recipe) in recipes) {
                val seen = mutableListOf<Int?>()
                val before = available()
                val memory = StillPipeline(recipe, size).memory
                val (result, millis, peak) = peak { runBlocking { core.export(fixtures.uri(file), null, recipe, onProgress = { seen += it }) } }
                val staged = result.fold({ error("$name $label refused $it") }, { it })
                val out = EditGeometry.displaySize(recipe.crop.width, recipe.crop.height, recipe.orientation)
                assertEquals(out.width to out.height, staged.width to staged.height)
                assertTrue("$seen", seen.size > 2 && seen.filterNotNull().zipWithNext().all { (a, b) -> a < b })
                log("export $name $label out=${out.width}x${out.height} ${millis}ms peakAboveBase=${peak shr 20}MiB " +
                    "available=${before shr 20}MiB progress=${seen.size} events stages: halo=${memory.halo} base=${memory.base shr 10}KiB " +
                    "tiles=${memory.tiles shr 20}MiB total=${memory.bytes(out.width) shr 20}MiB")
                core.discard(staged.file)
            }
            if (name == "j108.jpg") {
                val job = Job()
                var after = 0
                try {
                    withContext(job) {
                        core.export(fixtures.uri(file), null, recipes[4].second, onProgress = { percent ->
                            if (percent != null && percent >= 10) { if (job.isCancelled) after++ else job.cancel() }
                        })
                    }
                    error("$name not cancelled")
                } catch (_: CancellationException) {
                }
                assertEquals(0, after)
                assertTrue(fixtures.staging.listFiles().orEmpty().none { it.name.startsWith("edit-") })
                log("export $name all three cancelled at 10%")
            }
            file.delete()
        }
        assumeTrue("no large fixture on this device", ran > 0)
    }

    @Test fun previewStepAt2048WithDetail() = runBlocking {
        val wide = pulled("j12.jpg") ?: fixtures.write("wide.jpg", 4000, 3000, fixtures.photo(4000, 3000, 41), Bitmap.CompressFormat.JPEG, 92)
        val square = fixtures.write("square.jpg", 4096, 4096, fixtures.photo(4096, 4096, 42), Bitmap.CompressFormat.JPEG, 92)
        val finish = EditFinish(vignette = 40, grain = 30, grainSeed = 3)
        for ((label, file) in listOf("4000x3000" to wide, "4096x4096" to square)) {
            val size = size(file)
            val full = EditCrop(0, 0, size.width, size.height)
            core.open(fixtures.uri(file), null, 2048, 2048).value().use { session ->
                val preview = "${session.original.width}x${session.original.height}"
                val base = EditRecipe(full, tone = tone, finish = finish)
                repeat(5) { session.render(base.copy(detail = EditDetail(sharpness = it + 1))) }
                stats("preview $label at $preview sharpness step", (1..40).map { step ->
                    timed { session.render(base.copy(detail = EditDetail(sharpness = step))) }
                })
                stats("preview $label at $preview clarity step", (1..40).map { step ->
                    timed { session.render(base.copy(detail = EditDetail(clarity = step * 2 - 40))) }
                })
                stats("preview $label at $preview noise step", (1..40).map { step ->
                    timed { session.render(base.copy(detail = EditDetail(noiseReduction = step))) }
                })
                stats("preview $label at $preview noise step with sharpness and clarity", (1..40).map { step ->
                    timed { session.render(base.copy(detail = all.copy(noiseReduction = step))) }
                })
                stats("preview $label at $preview sharpness step with noise and clarity", (1..40).map { step ->
                    timed { session.render(base.copy(detail = all.copy(sharpness = step))) }
                })
                stats("preview $label at $preview clarity step with noise and sharpness", (1..40).map { step ->
                    timed { session.render(base.copy(detail = all.copy(clarity = step))) }
                })
                repeat(3) { session.renderDraft(base.copy(detail = all.copy(noiseReduction = it + 1))) }
                for ((field, change) in listOf<Pair<String, (Int) -> EditDetail>>("noise" to { all.copy(noiseReduction = it) },
                    "sharpness" to { all.copy(sharpness = it) }, "clarity" to { all.copy(clarity = it) })) {
                    stats("draft $label at $preview $field step with all three", (1..40).map { step ->
                        timed { session.renderDraft(base.copy(detail = change(step))) }
                    })
                }
                val kept = base.copy(detail = all)
                session.render(kept)
                stats("preview $label at $preview tone step after detail", (1..40).map { step ->
                    timed { session.render(kept.copy(tone = tone.copy(exposure = step % 40))) }
                })
                val warped = kept.copy(warp = EditWarp(123, 0, 0), crop = CropFrame(size.width, size.height, full,
                    bounds = PictureWarp.of(EditWarp(123, 0, 0), size.width, size.height)?.edges.orEmpty()).fitted().rect)
                session.render(warped)
                stats("preview $label at $preview noise step with a warp", (1..20).map { step ->
                    timed { session.render(warped.copy(detail = all.copy(noiseReduction = step))) }
                })
                val area = EditCrop(size.width / 3, size.height / 3, size.width / 3 + 1080, size.height / 3 + 1600)
                session.renderArea(kept, area, 1080, 1600)
                stats("zoom $label 1080x1600 sharpness step", (1..20).map { step ->
                    timed { session.renderArea(kept.copy(detail = all.copy(sharpness = step)), area, 1080, 1600) }
                })
                stats("zoom $label 1080x1600 tone step with detail", (1..20).map { step ->
                    timed { session.renderArea(kept.copy(tone = tone.copy(exposure = step)), area, 1080, 1600) }
                })
                session.leaveArea()
            }
        }
    }

    private companion object {
        const val TAG = "StillDetailMeasurement"
    }
}
