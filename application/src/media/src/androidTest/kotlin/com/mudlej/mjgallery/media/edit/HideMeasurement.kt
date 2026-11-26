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
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HideMeasurement {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val fixtures = StillFixtures(context)
    private val core = StillEditCore(context)
    private val tone = ToneColor(exposure = 10, contrast = 20)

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

    private fun hides(size: PixelSize, styles: List<HideStyle>): List<HideArea> = styles.mapIndexed { index, style ->
        val w = size.width / 4f
        val h = size.height / 4f
        val x = size.width * (0.1f + 0.22f * index)
        val y = size.height * (0.15f + 0.2f * index)
        HideArea(index + 1L, if (index % 2 == 0) EditShape.RECTANGLE else EditShape.ELLIPSE, ImageRect(x, y, x + w, y + h), style, 20)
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

    @Test fun previewStepAt2048WithHideAreas() = runBlocking {
        val file = pulled("j12.jpg") ?: fixtures.write("wide.jpg", 4000, 3000, fixtures.photo(4000, 3000, 41), Bitmap.CompressFormat.JPEG, 92)
        val size = size(file)
        val base = EditRecipe(EditCrop(0, 0, size.width, size.height), tone = tone, finish = EditFinish(vignette = 30, grain = 20, grainSeed = 3))
        core.open(fixtures.uri(file), null, 2048, 2048).value().use { session ->
            val preview = "${session.original.width}x${session.original.height}"
            for ((label, styles) in listOf("none" to emptyList(), "redact" to listOf(HideStyle.REDACT),
                "pixelate" to listOf(HideStyle.PIXELATE), "blur" to listOf(HideStyle.BLUR),
                "redact+pixelate+blur" to listOf(HideStyle.REDACT, HideStyle.PIXELATE, HideStyle.BLUR))) {
                val areas = hides(size, styles)
                repeat(3) { session.render(base.copy(hides = areas, tone = tone.copy(exposure = it))) }
                stats("preview $preview $label tone step", (1..30).map { step ->
                    timed { session.render(base.copy(hides = areas, tone = tone.copy(exposure = step))) }
                })
                if (areas.isNotEmpty()) stats("preview $preview $label area move", (1..30).map { step ->
                    timed { session.render(base.copy(hides = areas.map { it.copy(frame = it.frame.copy(left = it.frame.left + step,
                        right = it.frame.right + step)) })) }
                })
            }
        }
    }

    @Test fun exportsWithHideAreas() = runBlocking {
        for (name in listOf("j12.jpg", "j50.jpg", "j108.jpg")) {
            val file = pulled(name) ?: continue
            val size = size(file)
            val full = EditCrop(0, 0, size.width, size.height)
            for ((label, styles) in listOf("none" to emptyList(), "redact" to listOf(HideStyle.REDACT),
                "redact+pixelate+blur" to listOf(HideStyle.REDACT, HideStyle.PIXELATE, HideStyle.BLUR))) {
                val recipe = EditRecipe(full, tone = tone, hides = hides(size, styles))
                val start = SystemClock.elapsedRealtime()
                val staged = core.export(fixtures.uri(file), null, recipe).fold({ error("$name $label refused $it") }, { it })
                log("export $name ${size.width}x${size.height} $label ${SystemClock.elapsedRealtime() - start}ms")
                core.discard(staged.file)
            }
            val whole = EditRecipe(full, tone = tone, hides = listOf(HideArea(1, EditShape.RECTANGLE,
                ImageRect(0f, 0f, size.width.toFloat(), size.height.toFloat()), HideStyle.REDACT)))
            val start = SystemClock.elapsedRealtime()
            core.export(fixtures.uri(file), null, whole).fold({ error("$name whole redact refused $it") }, { core.discard(it.file) })
            log("export $name whole-picture redact ${SystemClock.elapsedRealtime() - start}ms")
            file.delete()
        }
    }

    private companion object {
        const val TAG = "HideMeasurement"
    }
}
