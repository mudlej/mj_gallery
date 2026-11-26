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
import com.mudlej.mjgallery.media.privacy.ImageContainer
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
class StillWarpMeasurement {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val fixtures = StillFixtures(context)
    private val core = StillEditCore(context)
    private val tone = ToneColor(exposure = 10, contrast = 20, saturation = 10)
    private val finish = EditFinish(vignette = 60, grain = 50, grainSeed = 77)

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
        val pipe = instrumentation.uiAutomation.executeShellCommand("cat /data/local/tmp/photo-s16/$name")
        ParcelFileDescriptor.AutoCloseInputStream(pipe).use { input -> target.outputStream().use { input.copyTo(it, 1 shl 20) } }
        return target.takeIf { it.length() > 0 } ?: null.also { log("missing $name") }
    }

    private fun size(file: File) = StillHeaders.read(ImageDecoder.createSource(file)).let { PixelSize(it.width, it.height) }

    private fun inside(size: PixelSize, warp: EditWarp) = CropFrame(size.width, size.height, EditCrop(0, 0, size.width, size.height),
        bounds = PictureWarp.of(warp, size.width, size.height)?.edges.orEmpty()).fitted().rect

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

    @Test fun warpedExportsPassTheMemoryCheckWithProgressAndCancel() = runBlocking {
        var ran = 0
        for (name in listOf("j12.jpg", "j50.jpg", "j108.jpg")) {
            val file = pulled(name) ?: continue
            ran++
            val size = size(file)
            val recipes = listOf(
                "straighten45" to EditWarp(450, 0, 0),
                "perspective100" to EditWarp(0, 100, 100),
                "straighten45+perspective+turn" to EditWarp(-450, -100, 60),
            ).map { (label, warp) ->
                label to EditRecipe(inside(size, warp), if (label.endsWith("turn")) EditOrientation(1) else EditOrientation(), tone,
                    warp = warp, finish = finish)
            }
            for ((label, recipe) in recipes) {
                val seen = mutableListOf<Int?>()
                val before = available()
                val (result, millis, memory) = peak { runBlocking { core.export(fixtures.uri(file), null, recipe, onProgress = { seen += it }) } }
                val staged = result.fold({ error("$name $label refused $it") }, { it })
                val out = EditGeometry.displaySize(recipe.crop.width, recipe.crop.height, recipe.orientation)
                assertEquals(out.width to out.height, staged.width to staged.height)
                assertTrue("$seen", seen.size > 2 && seen.filterNotNull().zipWithNext().all { (a, b) -> a < b })
                log("export $name $label out=${out.width}x${out.height} ${millis}ms peakAboveBase=${memory shr 20}MiB " +
                    "available=${before shr 20}MiB progress=${seen.size} events")
                core.discard(staged.file)
            }
            if (name == "j108.jpg") {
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
                log("export $name straighten45 cancelled at 10%")
            }
            file.delete()
        }
        assumeTrue("no large fixture on this device", ran > 0)
    }

    @Test fun tiledSourceReadsAtLargeAngles() {
        var ran = 0
        for (name in listOf("j12.jpg", "j50.jpg", "j108.jpg")) {
            val file = pulled(name) ?: continue
            ran++
            val size = size(file)
            val header = StillHeaders.read(ImageDecoder.createSource(file))
            for (budget in listOf(16L shl 20, 64L shl 20)) {
                for ((label, warp) in listOf("none" to EditWarp.NONE, "straighten12.3" to EditWarp(123, 0, 0), "straighten45" to EditWarp(450, 0, 0),
                    "perspective100" to EditWarp(0, 100, 100))) {
                    val crop = inside(size, warp)
                    val geometry = PictureGeometry.of(EditRecipe(crop, warp = warp), size.width, size.height)
                    val policy = checkNotNull(RegionTiles.policy(ImageContainer.JPEG))
                    val tiles = checkNotNull(RegionTiles.open(context.contentResolver, fixtures.uri(file), ImageContainer.JPEG, header, policy))
                    tiles.use {
                        val bands = if (warp.isIdentity) StillTilePlanner.bands(crop, size.width, size.height, tiles.layout, budget, policy.margin)
                            else StillTilePlanner.warpBands(crop, geometry, size.width, size.height, tiles.layout, budget, 0, policy.margin, true)
                        var decoded = 0L
                        val millis = timed {
                            for (band in bands) tiles.region(geometry.sourceArea(band)).use { region -> decoded += region.rect.width.toLong() * region.rect.height }
                        }
                        log("regions $name band=${budget shr 20}MP $label out=${crop.width}x${crop.height} regions=${bands.size} " +
                            "decoded=${decoded / 1_000_000}MP (${"%.2f".format(decoded.toDouble() / (crop.width.toLong() * crop.height))}x the frame) " +
                            "${"%.0f".format(millis)}ms")
                    }
                }
            }
        }
        assumeTrue("no large fixture on this device", ran > 0)
    }

    @Test fun previewStepAt2048WhileStraighteningAndTilting() = runBlocking {
        val wide = pulled("j12.jpg") ?: fixtures.write("wide.jpg", 4000, 3000, fixtures.photo(4000, 3000, 41), Bitmap.CompressFormat.JPEG, 92)
        val square = fixtures.write("square.jpg", 4096, 4096, fixtures.photo(4096, 4096, 42), Bitmap.CompressFormat.JPEG, 92)
        for ((label, file) in listOf("4000x3000" to wide, "4096x4096" to square)) {
            val size = size(file)
            core.open(fixtures.uri(file), null, 2048, 2048).value().use { session ->
                val preview = "${session.original.width}x${session.original.height}"
                val recipe = { warp: EditWarp -> EditRecipe(inside(size, warp), warp = warp) }
                repeat(5) { session.render(recipe(EditWarp(it + 1, 0, 0))) }
                stats("preview $label at $preview straighten step", (1..60).map { step -> timed { session.render(recipe(EditWarp(step * 7, 0, 0))) } })
                stats("preview $label at $preview vertical step", (1..60).map { step -> timed { session.render(recipe(EditWarp(0, step, 0))) } })
                stats("preview $label at $preview straighten step with tone+vignette+grain", (1..60).map { step ->
                    timed { session.render(recipe(EditWarp(step * 7, 0, 0)).copy(tone = tone, finish = finish)) }
                })
                val kept = recipe(EditWarp(123, 30, 0))
                session.render(kept)
                stats("preview $label at $preview tone step after a warp", (1..60).map { step ->
                    timed { session.render(kept.copy(tone = tone.copy(exposure = step % 40))) }
                })
                val area = EditCrop(size.width / 3, size.height / 3, size.width / 3 + 1080, size.height / 3 + 1600)
                stats("zoom $label 1080x1600 with straighten 12.3 slider step", (1..20).map { step ->
                    timed { session.renderArea(kept.copy(tone = tone.copy(exposure = step)), area, 1080, 1600) }
                })
                session.leaveArea()
            }
        }
    }

    private companion object {
        const val TAG = "StillWarpMeasurement"
    }
}
