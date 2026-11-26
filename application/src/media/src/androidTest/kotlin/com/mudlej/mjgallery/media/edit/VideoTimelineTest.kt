package com.mudlej.mjgallery.media.edit

import android.media.MediaMetadataRetriever
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.media.privacy.WebmInspect
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VideoTimelineTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtures = VideoFixtures(context)
    private val core = VideoEditCore(context)

    @After fun cleanUp() {
        fixtures.cleanUp()
        fixtures.staging.deleteRecursively()
    }

    private fun check(source: File, start: Long, end: Long, format: String, volume: Int = 100) = runBlocking {
        val name = "${source.name} $start..$end"
        val probed = core.probe(fixtures.uri(source), null).value()
        val recipe = EditRecipe(EditCrop(0, 0, probed.facts.width, probed.facts.height), video = VideoEdit(start, end, volume = volume))
        val staged = core.export(fixtures.uri(source), null, recipe).value()
        assertEquals(name, format, staged.mimeType)
        val keptUs = (end - start) * 1000
        val formats = VideoFixtures.formats(staged.file)
        assertEquals("$name ${formats.map { it.mime() }}", 2, formats.size)
        val audio = checkNotNull(VideoFixtures.audio(staged.file))
        val video = VideoFixtures.video(staged.file)
        assertTrue("$name $video", video.int(android.media.MediaFormat.KEY_WIDTH)!! > 0 && video.int(android.media.MediaFormat.KEY_HEIGHT)!! > 0)
        assertTrue("$name $audio", audio.int(android.media.MediaFormat.KEY_SAMPLE_RATE)!! > 0 &&
            audio.int(android.media.MediaFormat.KEY_CHANNEL_COUNT)!! > 0 && audio.containsKey("csd-0"))
        val sound = VideoReadBack.sound(staged.file)
        val spans = VideoTimeline.read(staged.file)
        val picture = checkNotNull(spans["video"])
        val packets = checkNotNull(spans["audio"])
        val stated = VideoFixtures.metadata(staged.file, MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong()
        Log.i(TAG, "$name: picture ${picture.firstUs}..${picture.endUs}, sound packets ${packets.firstUs}..${packets.endUs}, " +
            "decoded ${sound.firstUs} + ${sound.lengthUs} rms ${sound.rms}, container $stated ms")
        assertTrue("$name first picture ${picture.firstUs}", picture.firstUs in 0..34_000)
        assertTrue("$name first sound ${packets.firstUs}", packets.firstUs in -2 * packets.stepUs..maxOf(34_000, packets.stepUs))
        assertTrue("$name picture lasts ${picture.lengthUs}", abs(picture.lengthUs - keptUs) <= 50_000)
        assertTrue("$name sound decodes to ${sound.lengthUs}", abs(sound.lengthUs - keptUs) <= 80_000)
        assertTrue("$name sound level ${sound.rms}", sound.rms > 0.03)
        assertTrue("$name container $stated", stated != null && abs(stated * 1000 - keptUs) <= 80_000)
        val times = VideoReadBack.presentationTimes(source)
        val head = if (format == "video/webm") VideoFixtures.code(VideoFixtures.frameAt(staged.file, picture.firstUs))
            else VideoFixtures.code(VideoFixtures.frame(staged.file, 0))
        assertEquals("$name first picture", times.count { it < start * 1000 }, head)
        if (format == "video/webm") RandomAccessFile(staged.file, "r").use {
            WebmInspect.checkTrackEntries(it.channel)
            WebmInspect.inspect(it.channel)
        }
        core.discard(staged.file)
    }

    private fun asset(name: String) = VideoAssets.copy(fixtures, name)

    @Test fun webmCopy() = check(asset("webm-vp9-opus-dated.webm"), 0, 3500, "video/webm")

    @Test fun webmStartTrim() = check(asset("webm-vp9-opus-dated.webm"), 200, 3500, "video/webm")

    @Test fun webmVorbisLouder() = check(asset("webm-vp8-vorbis.webm"), 0, 3500, "video/webm", volume = 150)

    @Test fun threeGppStartTrim() = check(asset("3gp-h264-aac.3gp"), 200, 3500, "video/3gpp")

    @Test fun threeGppCopy() = check(asset("3gp-h263-aac.3gp"), 0, 3500, "video/3gpp")

    @Test fun mp4StartTrim() = check(fixtures.clip("timeline.mp4"), 200, 3500, "video/mp4")

    @Test fun mp4Copy() = check(fixtures.clip("timeline-copy.mp4"), 0, 3500, "video/mp4")

    @Test fun matroskaStartTrim() = check(asset("mkv-h264-aac.mkv"), 200, 3500, "video/mp4")

    private companion object {
        const val TAG = "VideoTimeline"
    }
}
