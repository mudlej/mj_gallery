package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StillEditTimingMeasurement {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val fixtures = StillFixtures(instrumentation.targetContext)
    private val core = StillEditCore(instrumentation.targetContext)

    @After fun cleanUp() {
        fixtures.cleanUp()
        fixtures.staging.deleteRecursively()
    }

    @Test fun exportAndRenderTimings() = runBlocking {
        val file = fixtures.write("twelve.jpg", 4000, 3000, fixtures.photo(4000, 3000, 20), Bitmap.CompressFormat.JPEG, 92)
        val recipe = EditRecipe(EditCrop(100, 80, 3900, 2900), EditOrientation(1, false),
            ToneColor(exposure = 20, contrast = 30, shadows = 25, saturation = 15, warmth = 10))
        val exports = (1..5).map {
            val start = SystemClock.elapsedRealtime()
            val staged = core.export(fixtures.uri(file), fixtures.uri(file), recipe).value()
            (SystemClock.elapsedRealtime() - start).also { core.discard(staged.file) }
        }
        val renders = core.open(fixtures.uri(file), null, 1440, 1080).value().use { session ->
            check(session.original.width == 1440 && session.original.height == 1080) { "${session.original.width}x${session.original.height}" }
            session.render(ToneColor(exposure = 1))
            (1..5).map {
                val start = SystemClock.elapsedRealtime()
                session.render(ToneColor(exposure = 10 * it, contrast = 20, saturation = 30, vibrance = 10))
                SystemClock.elapsedRealtime() - start
            }
        }
        val report = "export12mp median=${exports.sorted()[2]}ms all=$exports; render1440x1080 median=${renders.sorted()[2]}ms all=$renders"
        Log.i("StillEditTiming", report)
        instrumentation.sendStatus(0, Bundle().apply { putString("stream", "StillEditTiming $report\n") })
    }
}
