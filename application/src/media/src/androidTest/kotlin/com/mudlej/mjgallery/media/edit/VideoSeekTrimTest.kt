package com.mudlej.mjgallery.media.edit

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VideoSeekTrimTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtures = VideoFixtures(context)
    private val core = VideoEditCore(context)

    @After fun cleanUp() {
        fixtures.cleanUp()
        fixtures.staging.deleteRecursively()
    }

    private fun startTrim(source: File) = runBlocking {
        val name = source.name
        val probed = core.probe(fixtures.uri(source), null).value()
        assumeTrue("$name cannot be decoded here", probed.facts.videoDecodable)
        val times = VideoReadBack.presentationTimes(source)
        val duration = probed.facts.durationMs
        Log.i(TAG, "$name seekable ${probed.seekable} duration $duration first times ${times.take(4)}")
        val cases = listOf(34L to duration, 200L to duration, times.first() / 1000 + 1 to duration, 1050L to 3500L, 2500L to 3500L)
        for ((start, end) in cases) {
            val recipe = EditRecipe(EditCrop(0, 0, probed.facts.width, probed.facts.height), video = VideoEdit(start, end))
            val staged = core.export(fixtures.uri(source), null, recipe).value()
            val endUs = if (end < duration || probed.facts.durationEstimated) end * 1000 else Long.MAX_VALUE
            val first = times.count { it < start * 1000 }
            val kept = times.count { it >= start * 1000 && it < endUs }
            val span = checkNotNull(VideoTimeline.read(staged.file)["video"])
            val head = if (staged.mimeType == "video/webm") VideoFixtures.code(VideoFixtures.frameAt(staged.file, span.firstUs))
                else VideoFixtures.code(VideoFixtures.frame(staged.file, 0))
            Log.i(TAG, "$name $start..$end: first $head of $first, ${span.samples} of $kept frames, picture ${span.firstUs}..${span.endUs}")
            assertEquals("$name from $start", first, head)
            assertTrue("$name from $start: ${span.samples} of $kept frames", span.samples in kept - 1..kept)
            if (staged.mimeType != "video/webm") {
                assertEquals("$name last from $start", first + span.samples - 1, VideoFixtures.code(VideoFixtures.frame(staged.file, span.samples - 1)))
            }
            val expectedUs = (times.getOrNull(first + kept - 1) ?: times.last()) + times.zipWithNext { a, b -> b - a }.sorted()[times.size / 2] -
                maxOf(start * 1000, times[first])
            assertTrue("$name from $start: picture lasts ${span.lengthUs}, kept $expectedUs", kotlin.math.abs(span.lengthUs - expectedUs) <= 50_000)
            core.discard(staged.file)
        }
    }

    private fun asset(name: String) = startTrim(VideoAssets.copy(fixtures, name))

    @Test fun transportStream() = asset("ts-h264-aac.ts")

    @Test fun programStream() = asset("ps-mpeg2-mp2.mpg")

    @Test fun avi() = asset("avi-h264-mp3.avi")

    @Test fun flvWithKeyFrameIndex() = asset("flv-h264-aac.flv")

    @Test fun flvWithoutKeyFrameIndex() = asset("flv-h264-aac-noindex.flv")

    @Test fun matroska() = asset("mkv-h264-aac.mkv")

    @Test fun webm() = asset("webm-vp9-opus.webm")

    @Test fun m4v() = asset("m4v-h264-aac.m4v")

    @Test fun threeGpp() = asset("3gp-h264-aac.3gp")

    @Test fun mp4() = startTrim(fixtures.clip("trim.mp4"))

    private companion object {
        const val TAG = "VideoSeekTrim"
    }
}
