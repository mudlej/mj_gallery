package com.mudlej.mjgallery.media.edit

import android.graphics.BitmapFactory
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class VideoSpeedPreviewTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtures = VideoFixtures(context)
    private val core = VideoEditCore(context)
    private val shown = ArrayList<ShownSession>()

    @After fun cleanUp() {
        shown.forEach(ShownSession::close)
        fixtures.cleanUp()
    }

    private suspend fun <T> main(block: () -> T): T = withContext(Dispatchers.Main) { block() }

    private suspend fun open(file: File): VideoPreviewSession {
        val session = core.open(fixtures.uri(file), null).value() as VideoPreviewSession
        shown += ShownSession(session)
        withTimeout(10_000) { session.playback.first { it.ready } }
        return session
    }

    @Test fun theSinkRunsTheSpeedBeforeTheLimiter(): Unit = runBlocking {
        val session = open(fixtures.clip("order.mp4", frames = 240))
        try {
            val rows = ArrayList<String>()
            for (speed in listOf(200, 50)) {
                main {
                    session.pause()
                    session.seekTo(0)
                    session.setAudio(muted = false, volume = 150)
                    session.setSpeed(VideoSpeed(speed))
                }
                withTimeout(10_000) { session.playback.first { it.ready } }
                val chain = checkNotNull(session.audioChain)
                val order = chain.audioProcessors.toList()
                assertTrue("order $order", order.size == 2 && order[0] is SonicAudioProcessor && order[1] === session.volumeProcessor)
                main { session.play() }
                withTimeout(10_000) { session.playback.first { it.playing } }
                delay(600)
                val limiter = checkNotNull(session.volumeProcessor)
                val (frames0, media0) = main { limiter.frames to checkNotNull(session.playerPositionMs) }
                delay(1_500)
                val (frames1, media1) = main { limiter.frames to checkNotNull(session.playerPositionMs) }
                main { session.pause() }
                val perMediaSecond = (frames1 - frames0) * 1000.0 / (media1 - media0)
                val expected = VideoFixtures.SAMPLE_RATE * 100.0 / speed
                rows += "$speed: ${frames1 - frames0} frames through the limiter over ${media1 - media0} ms of source, " +
                    "${perMediaSecond.toLong()} a source second, expected ${expected.toLong()}"
                assertEquals("frames a source second at $speed", expected, perMediaSecond, expected * 0.15)
            }
            Log.i(TAG, "ORDER|API ${Build.VERSION.SDK_INT}|preview|${rows.joinToString("|")}")
        } finally {
            main { session.close() }
        }
    }

    @Test fun atFourTimesPlaybackStopsAtTheTrimEnd(): Unit = runBlocking {
        val session = open(fixtures.clip("stop.mp4", frames = 300))
        try {
            val rows = ArrayList<String>()
            for (speed in listOf(100, 400)) {
                main {
                    session.setAudio(muted = false, volume = 100)
                    session.setSpeed(VideoSpeed(speed))
                    session.setRange(1000, 6000)
                    session.seekTo(1000)
                    session.play()
                }
                withTimeout(10_000) { session.playback.first { it.playing } }
                val raw = ArrayList<Long>()
                val reported = ArrayList<Pair<Long, Long>>()
                withTimeout(20_000) {
                    while (true) {
                        val (state, player) = main { session.playback.value to session.playerPositionMs }
                        if (state.playing) {
                            player?.let(raw::add)
                            if (reported.lastOrNull()?.second != state.positionMs) reported += SystemClock.elapsedRealtime() to state.positionMs
                        }
                        if (!state.playing && state.positionMs > 2000) break
                        delay(5)
                    }
                }
                val overshoot = main { checkNotNull(session.stoppedPastEndMs) }
                val gaps = reported.zipWithNext { a, b -> b.first - a.first }.sorted()
                val stopped = session.playback.value.positionMs
                rows += "$speed: player ran ${overshoot} ms past the end, stopped at $stopped, ${reported.size} positions, median gap " +
                    "${gaps.getOrNull(gaps.size / 2)} ms"
                assertEquals("stop at $speed", 5966L, stopped)
                assertTrue("overshoot at $speed: $overshoot", overshoot <= 40L * speed / 100 + 60)
                assertTrue("positions inside at $speed", reported.all { it.second in 1000..6000 })
            }
            Log.i(TAG, "STOP|API ${Build.VERSION.SDK_INT}|${rows.joinToString("|")}")
        } finally {
            main { session.close() }
        }
    }

    @Test fun removedSpansAreSkippedAtASpeed(): Unit = runBlocking {
        val session = open(fixtures.clip("parts.mp4"))
        val removed = listOf(1000L until 2000L, 2500L until 3000L)
        try {
            main {
                session.setAudio(muted = true, volume = 100)
                session.setSpeed(VideoSpeed(200))
                session.setParts(listOf(VideoRange(0, 1000), VideoRange(2000, 2500), VideoRange(3000, 3600)))
                session.seekTo(0)
                session.play()
            }
            withTimeout(10_000) { session.playback.first { it.playing } }
            val reported = ArrayList<Long>()
            val raw = ArrayList<Long>()
            withTimeout(15_000) {
                while (true) {
                    val (state, player) = main { session.playback.value to session.playerPositionMs }
                    if (state.playing) {
                        reported += state.positionMs
                        player?.let(raw::add)
                    }
                    if (!state.playing && state.positionMs >= 3500) break
                    delay(5)
                }
            }
            val overshoot = removed.map { gap -> raw.filter { it in gap }.maxOfOrNull { it - gap.first } ?: 0L }
            Log.i(TAG, "SKIP|API ${Build.VERSION.SDK_INT}|2x|${reported.size} samples|player past each part by $overshoot ms")
            assertTrue(reported.none { at -> removed.any { at in it } })
            assertTrue(reported.any { it in 2000 until 2500 } && reported.any { it in 3000 until 3600 })
            assertEquals(3566L, session.playback.value.positionMs)
        } finally {
            main { session.close() }
        }
    }

    @Test fun aSavedFrameIsTheShownSourcePictureAtASpeed(): Unit = runBlocking {
        val file = fixtures.clip("frame-speed.mp4", audio = false)
        val session = open(file)
        val frames = VideoFrameExport(context) { ZoneOffset.UTC }
        try {
            val times = VideoSampleTables.media3(file).map { it.timeUs }.distinct().sorted()
            val recipe = EditRecipe(EditCrop(0, 0, 640, 360), video = VideoEdit(listOf(VideoRange(0, session.durationMs)), speed = VideoSpeed(300)))
            main { session.setSpeed(VideoSpeed(300)) }
            for (target in listOf(1233L, 2500L)) {
                main { session.seekTo(target) }
                val frameUs = checkNotNull(session.shownFrameUs())
                val saved = frames.export(FrameSource(fixtures.uri(file), null, file.name, null, null), recipe, frameUs).value()
                val picture = checkNotNull(BitmapFactory.decodeFile(saved.staged.file.path))
                assertEquals("frame at $target", times.indexOf(frameUs) % 256, VideoFixtures.code(picture))
                picture.recycle()
                frames.discard(saved.staged.file)
            }
            main { session.play() }
            delay(500)
            main { session.pause() }
            val frameUs = checkNotNull(session.shownFrameUs())
            val saved = frames.export(FrameSource(fixtures.uri(file), null, file.name, null, null), recipe, frameUs).value()
            val picture = checkNotNull(BitmapFactory.decodeFile(saved.staged.file.path))
            assertEquals("after playing at 3x", times.indexOf(frameUs) % 256, VideoFixtures.code(picture))
            picture.recycle()
            frames.discard(saved.staged.file)
        } finally {
            main { session.close() }
        }
    }

    private companion object {
        const val TAG = "VideoSpeed"
    }
}
