package com.mudlej.mjgallery.media.webp

import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import arrow.core.getOrElse
import com.mudlej.mjgallery.media.edit.AnimatedClock
import com.mudlej.mjgallery.media.edit.webp.AndroidWebpEditEngine
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WebpTimingMeasurement {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val fixtures = WebpFixtures(context)

    @After fun cleanUp() = fixtures.cleanUp()

    private fun report(line: String) {
        Log.i("WebpTiming", line)
        instrumentation.sendStatus(0, Bundle().apply { putString("stream", "WebpTiming $line\n") })
    }

    private fun summary(name: String, values: List<Long>): String {
        val sorted = values.sorted()
        return "$name median=${sorted[sorted.size / 2]}ms p95=${sorted[(sorted.size * 95 / 100).coerceAtMost(sorted.lastIndex)]}ms max=${sorted.last()}ms n=${sorted.size}"
    }

    @Test fun seekAndStepStayResponsiveOnTwoMegapixels() = runBlocking {
        val bytes = WebpFixtures.large(1920, 1080, 90, 30)
        val file = fixtures.file("large.webp", bytes)
        val random = Random(3)
        fixtures.open(file).use { animation ->
            val facts = animation.facts
            val bitmap = Bitmap.createBitmap(facts.width, facts.height, Bitmap.Config.ARGB_8888)
            val compositor = WebpCompositor(animation, 32L shl 20)
            fun show(frame: Int): Long {
                val start = SystemClock.elapsedRealtime()
                val pixels = checkNotNull(compositor.picture(frame))
                bitmap.setPixels(pixels, 0, facts.width, 0, 0, facts.width, facts.height)
                return SystemClock.elapsedRealtime() - start
            }
            val steps = facts.frames.indices.map(::show)
            val seeks = List(40) { show(random.nextInt(facts.frames.size)) }
            report("viewer ${bytes.size} bytes, snapshots ${compositor.snapshotCount}; ${summary("step", steps)}; ${summary("seek", seeks)}")
            assertTrue((steps + seeks).max() < 2_000)
            bitmap.recycle()
        }
        val engine = AndroidWebpEditEngine(context)
        val session = engine.open(fixtures.insert(bytes)).getOrElse { throw AssertionError(it.toString()) }
        try {
            val clock = AnimatedClock(session.frames)
            fun seek(position: Long): Long {
                val frame = clock.frameAt(position)
                val start = SystemClock.elapsedRealtime()
                session.seekTo(position)
                while (session.frame.value?.index != frame || session.playback.value.positionMs != position) {
                    check(SystemClock.elapsedRealtime() - start < 10_000) { "No picture for $position" }
                    Thread.sleep(1)
                }
                return SystemClock.elapsedRealtime() - start
            }
            seek(0)
            val steps = (1 until 60).map { seek(session.frames.startOf(it.toLong())) }
            val seeks = List(40) { seek(random.nextLong(session.durationMs)) }
            report("editor preview ${summary("step", steps)}; ${summary("seek", seeks)}")
            assertTrue((steps + seeks).max() < 2_000)
        } finally {
            session.close()
        }
    }
}
