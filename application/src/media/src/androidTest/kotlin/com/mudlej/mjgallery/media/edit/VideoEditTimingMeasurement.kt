package com.mudlej.mjgallery.media.edit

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
class VideoEditTimingMeasurement {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val fixtures = VideoFixtures(instrumentation.targetContext)
    private val core = VideoEditCore(instrumentation.targetContext)

    @After fun cleanUp() {
        fixtures.cleanUp()
        fixtures.staging.deleteRecursively()
    }

    @Test fun exportTimings() = runBlocking {
        val file = fixtures.clip("timing.mp4")
        val uri = fixtures.uri(file)
        fun timed(recipe: EditRecipe) = (1..3).map {
            runBlocking {
                val start = SystemClock.elapsedRealtime()
                val staged = core.export(uri, uri, recipe).value()
                (SystemClock.elapsedRealtime() - start).also { core.discard(staged.file) }
            }
        }
        val transmux = timed(EditRecipe(EditCrop(0, 0, 640, 360), video = VideoEdit(0, 3000)))
        val transcode = timed(EditRecipe(EditCrop(80, 40, 560, 320), video = VideoEdit(0, 3000)))
        val report = "transmuxTrim3s median=${transmux.sorted()[1]}ms all=$transmux; cropTranscode3s median=${transcode.sorted()[1]}ms all=$transcode"
        Log.i("VideoEditTiming", report)
        instrumentation.sendStatus(0, Bundle().apply { putString("stream", "VideoEditTiming $report\n") })
    }
}
