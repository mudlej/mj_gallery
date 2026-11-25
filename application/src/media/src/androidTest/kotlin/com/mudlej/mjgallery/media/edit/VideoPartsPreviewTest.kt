package com.mudlej.mjgallery.media.edit

import android.util.Log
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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VideoPartsPreviewTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtures = VideoFixtures(context)
    private val core = VideoEditCore(context)
    private val parts = listOf(VideoRange(0, 1000), VideoRange(2000, 2500), VideoRange(3000, 3600))
    private val removed = listOf(1000L until 2000L, 2500L until 3000L)

    private val shown = ArrayList<ShownSession>()

    @After fun cleanUp() {
        shown.forEach(ShownSession::close)
        fixtures.cleanUp()
    }

    private suspend fun <T> main(block: () -> T): T = withContext(Dispatchers.Main) { block() }

    @Test fun playbackSkipsRemovedSpans() = runBlocking {
        val session = core.open(fixtures.uri(fixtures.clip("parts.mp4")), null).value() as VideoPreviewSession
        shown += ShownSession(session)
        try {
            withTimeout(10_000) { session.playback.first { it.ready } }
            main {
                session.setAudio(muted = true, volume = 100)
                session.setParts(parts)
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
            Log.i(TAG, "SKIP|${reported.size} samples|reported in removed spans ${reported.filter { at -> removed.any { at in it } }}|" +
                "player ran past each part by $overshoot ms|stopped at ${session.playback.value.positionMs}")
            assertTrue("reported ${reported.filter { at -> removed.any { at in it } }}", reported.none { at -> removed.any { at in it } })
            assertTrue("reached the second part ${reported.filter { it in 2000..2500 }}", reported.any { it in 2000 until 2500 })
            assertTrue("reached the last part", reported.any { it in 3000 until 3600 })
            assertTrue("overshoot $overshoot", overshoot.all { it <= 100 })
            assertEquals(3566L, session.playback.value.positionMs)
            main { session.seekTo(2700) }
            assertEquals(2700L, session.playback.value.positionMs)
            withTimeout(10_000) { session.playback.first { it.ready } }
            Thread.sleep(300)
            assertEquals(2700L, session.playback.value.positionMs)
            main { session.play() }
            assertEquals(3000L, session.playback.value.positionMs)
            main { session.pause() }
            main { session.seekTo(1500) }
            main { session.play() }
            assertEquals(2000L, session.playback.value.positionMs)
            main { session.pause() }
            main { session.seekTo(3590) }
            main { session.play() }
            assertEquals(0L, session.playback.value.positionMs)
            main { session.pause() }
        } finally {
            main { session.close() }
        }
    }

    private companion object {
        const val TAG = "VideoPartsPreview"
    }
}
