package com.mudlej.mjgallery.media.edit

import androidx.media3.common.C
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VideoEditSessionTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtures = VideoFixtures(context)
    private val core = VideoEditCore(context)
    private val shown = ArrayList<ShownSession>()

    @After fun cleanUp() {
        shown.forEach(ShownSession::close)
        fixtures.cleanUp()
    }

    private suspend fun session(): VideoEditSession {
        val source = fixtures.clip("session.mp4")
        return core.open(fixtures.uri(source), null).value().also { shown += ShownSession(it) }
    }

    private suspend fun <T> main(block: () -> T): T = withContext(Dispatchers.Main) { block() }

    private suspend fun VideoEditSession.awaitReady() = withTimeout(10_000) { playback.first { it.ready } }

    @Test fun sourceDescribesTheClip() = runBlocking {
        val session = session()
        try {
            assertEquals(640 to 360, session.source.width to session.source.height)
            assertTrue(session.source.durationMs in 3990..4100)
            assertEquals(1000.0 / 30, session.source.frameDurationMs, 0.01)
            assertTrue(session.source.hasAudio)
            assertEquals("video/mp4", session.source.sourceMimeType)
            assertEquals(setOf(EditWarning.LOCATION_NOT_READABLE), session.source.warnings)
        } finally {
            main { session.close() }
        }
    }

    @Test fun seeksAreExact() = runBlocking {
        val session = session()
        try {
            session.awaitReady()
            for (target in listOf(1234L, 33L, 2999L, 0L, 3967L)) {
                main { session.seekTo(target) }
                assertEquals(target, session.playback.value.positionMs)
                withTimeout(10_000) { session.playback.first { it.ready && it.positionMs == target } }
            }
            main { session.seekTo(99_999) }
            assertEquals(session.source.durationMs, session.playback.value.positionMs)
            withTimeout(10_000) { session.playback.first { it.ready } }
            Thread.sleep(300)
            assertEquals(session.source.durationMs, session.playback.value.positionMs)
            main { session.seekTo(1234) }
            withTimeout(10_000) { session.playback.first { it.ready } }
            Thread.sleep(300)
            assertEquals(1234L, session.playback.value.positionMs)
        } finally {
            main { session.close() }
        }
    }

    @Test fun playbackStaysInsideTheRange() = runBlocking {
        val session = session()
        try {
            session.awaitReady()
            main {
                session.setAudio(muted = true, volume = 100)
                session.setRange(500, 1500)
                session.seekTo(0)
                session.play()
            }
            assertEquals(500L, session.playback.value.positionMs)
            withTimeout(10_000) { session.playback.first { it.playing } }
            val ticks = mutableListOf<Long>()
            val stopped = withTimeout(10_000) { session.playback.first { ticks += it.positionMs; !it.playing && it.positionMs > 1000 } }
            assertEquals(1466L, stopped.positionMs)
            Thread.sleep(300)
            assertEquals(1466L, session.playback.value.positionMs)
            assertTrue("ticks $ticks", ticks.all { it in 500..1500 })
            main { session.play() }
            assertEquals(500L, session.playback.value.positionMs)
            main { session.pause() }
            main { session.setRange(3000, session.source.durationMs) }
            main { session.seekTo(3500) }
            main { session.play() }
            assertEquals(3500L, session.playback.value.positionMs)
            withTimeout(10_000) { session.playback.first { !it.playing && it.positionMs >= session.source.durationMs - 40 } }
            main { session.play() }
            assertEquals(3000L, session.playback.value.positionMs)
            main { session.pause() }
        } finally {
            main { session.close() }
        }
    }

    @Test fun thumbnailsAndExportSuspension() = runBlocking {
        val session = session()
        try {
            val strip = session.thumbnails(stripTimesUs(session.durationMs, 6), 48)
            assertEquals(6, strip.size)
            strip.forEach {
                assertTrue("${it.width}x${it.height}", it.height in 47..48 && it.width in 84..86)
                it.recycle()
            }
            session.awaitReady()
            main { session.seekTo(2000) }
            session.suspendForExport()
            assertFalse(session.playback.value.ready)
            assertEquals(2000L, session.playback.value.positionMs)
            main { session.play() }
            assertFalse(session.playback.value.playing)
            main { session.resumeAfterExport() }
            session.awaitReady()
            assertEquals(2000L, session.playback.value.positionMs)
        } finally {
            main { session.close() }
        }
    }

    @Test fun aBoostedPreviewRunsTheExportVolumeProcessorInTheSink() = runBlocking {
        val session = session() as VideoPreviewSession
        try {
            session.awaitReady()
            main {
                session.setAudio(muted = false, volume = 200)
                session.play()
            }
            val processor = checkNotNull(session.volumeProcessor)
            assertEquals(2f, processor.gain)
            withTimeout(10_000) { while (processor.frames == 0L) delay(20) }
            assertEquals(C.ENCODING_PCM_16BIT, processor.encoding)
            main { session.setAudio(muted = false, volume = 250) }
            assertEquals(2f, processor.gain)
            main { session.setAudio(muted = false, volume = 50) }
            assertEquals(1f, processor.gain)
            main { session.setAudio(muted = true, volume = 150) }
            assertEquals(1.5f, processor.gain)
            main { session.pause() }
            session.suspendForExport()
            assertNull(session.volumeProcessor)
            main { session.resumeAfterExport() }
            session.awaitReady()
            assertEquals(1.5f, checkNotNull(session.volumeProcessor).gain)
            assertTrue(processor !== session.volumeProcessor)
        } finally {
            main { session.close() }
        }
    }

    @Test fun callsAfterCloseAreHarmless() = runBlocking {
        val session = session()
        session.awaitReady()
        main { session.close() }
        main {
            session.close()
            session.seekTo(100)
            session.play()
            session.pause()
            session.setRange(0, 1000)
            session.setAudio(true, 0)
            session.resumeAfterExport()
        }
        Thread.sleep(1_000)
        assertFalse(session.playback.value.ready)
        session.suspendForExport()
        assertEquals(emptyList<Any>(), session.thumbnails(stripTimesUs(session.durationMs, 4), 32))
        assertFalse(session.playback.value.playing)
    }
}
