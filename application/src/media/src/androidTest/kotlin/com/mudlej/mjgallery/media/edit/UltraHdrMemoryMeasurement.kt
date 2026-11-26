package com.mudlej.mjgallery.media.edit

import android.app.ActivityManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UltraHdrMemoryMeasurement {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = context.contentResolver
    private val fixtures = StillFixtures(context)
    private val maps = UltraHdrFixtures(fixtures)

    @After fun cleanUp() {
        fixtures.cleanUp()
    }

    private fun log(text: String) = Log.i("UHDR", "API${Build.VERSION.SDK_INT} $text")

    private fun available(): Long {
        val info = ActivityManager.MemoryInfo()
        checkNotNull(context.getSystemService(ActivityManager::class.java)).getMemoryInfo(info)
        return info.availMem - info.threshold
    }

    private fun used(): Long = Debug.getNativeHeapAllocatedSize() + Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }

    private fun <T> peak(block: () -> T): Triple<T, Long, Long> {
        System.gc()
        System.runFinalization()
        val base = used()
        val running = AtomicBoolean(true)
        var top = base
        val sampler = Thread {
            while (running.get()) {
                top = maxOf(top, used())
                SystemClock.sleep(2)
            }
        }.apply { start() }
        val start = SystemClock.elapsedRealtime()
        try {
            val value = block()
            return Triple(value, top - base, SystemClock.elapsedRealtime() - start)
        } finally {
            running.set(false)
            sampler.join()
        }
    }

    @Test fun p4LargeExportsStayWithinTheCheck() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= 34)
        for ((name, width, height) in listOf(Triple("48", 8000, 6000), Triple("108", 12000, 9000))) {
            val file = maps.write("p4-$name.jpg", width, height, maps.map(width / 4, height / 4, 1), quality = 90)
            val uri = fixtures.uri(file)
            val format = checkNotNull(StillFormat.probe(resolver, uri))
            val recipes = listOf(
                "tone" to EditRecipe(EditCrop(0, 0, width, height), tone = ToneColor(exposure = 10)),
                "crop80+rotate90+tone" to EditRecipe(EditCrop(width / 10, height / 10, width * 9 / 10, height * 9 / 10), EditOrientation(1),
                    ToneColor(exposure = 10)),
            )
            for ((label, recipe) in recipes) for (carry in listOf(false, true)) {
                var required = 0L
                val target = fixtures.file("p4-out.jpg")
                val (rendered, peak, millis) = peak {
                    runBlocking {
                        StillRender(resolver).render(uri, format, recipe, StillOutput.JPEG, available(), { need, _ -> required = need },
                            StillProgress(StillOutput.JPEG) {}, carry) { bitmap ->
                            FileOutputStream(target).buffered(1 shl 20).use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
                        }
                    }
                }
                log("P4 ${name}MP $label carry=$carry required=${required shr 20}MiB peak=${peak shr 20}MiB time=${millis}ms " +
                    "map=${rendered.map?.plane?.let { "${it.width}x${it.height}" }} available=${available() shr 20}MiB")
                assertTrue("$name $label peak ${peak shr 20} MiB above required ${required shr 20} MiB", peak <= required)
                target.delete()
            }
            file.delete()
        }
    }
}
