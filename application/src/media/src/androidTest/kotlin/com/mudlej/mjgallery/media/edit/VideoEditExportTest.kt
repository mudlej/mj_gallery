package com.mudlej.mjgallery.media.edit

import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.media.privacy.Mp4Inspect
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.media.details.parseIso6709
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VideoEditExportTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtures = VideoFixtures(context)
    private val core = VideoEditCore(context)

    @After fun cleanUp() {
        fixtures.cleanUp()
        fixtures.staging.deleteRecursively()
    }

    private fun recipe(width: Int = 640, height: Int = 360, crop: EditCrop = EditCrop(0, 0, width, height),
        orientation: EditOrientation = EditOrientation(), start: Long = 0, end: Long = 3000, muted: Boolean = false, volume: Int = 100) =
        EditRecipe(crop, orientation, video = VideoEdit(start, end, muted, volume))

    private suspend fun export(file: File, recipe: EditRecipe) = core.export(fixtures.uri(file), fixtures.uri(file), recipe).value()

    private suspend fun full(file: File) = core.probe(fixtures.uri(file), null).value().facts.durationMs

    private fun durationMs(file: File) = VideoFixtures.video(file).getLong(MediaFormat.KEY_DURATION) / 1000

    private fun rotation(file: File) = VideoFixtures.video(file).let { if (it.containsKey(MediaFormat.KEY_ROTATION)) it.getInteger(MediaFormat.KEY_ROTATION) else 0 }

    @Test fun endOnlyTrimIsTransmuxedWithAudio() = runBlocking {
        val source = fixtures.clip("end.mp4")
        val staged = export(source, recipe(end = 2500))
        assertEquals("video/mp4", staged.mimeType)
        assertEquals(640 to 360, staged.width to staged.height)
        assertTrue(kotlin.math.abs(durationMs(staged.file) - 2500) <= 50)
        assertArrayEquals(VideoFixtures.firstVideoSample(source), VideoFixtures.firstVideoSample(staged.file))
        val audio = checkNotNull(VideoFixtures.audio(staged.file))
        assertEquals("audio/mp4a-latm", audio.getString(MediaFormat.KEY_MIME))
        assertEquals(0, VideoFixtures.code(VideoFixtures.frame(staged.file, 0)))
        assertEquals(staged.bytes, staged.file.length())
        assertEquals(java.security.MessageDigest.getInstance("SHA-256").digest(staged.file.readBytes())
            .joinToString("") { "%02x".format(it) }, staged.sha256)
        core.discard(staged.file)
        assertEquals(emptyList<File>(), fixtures.stagedFiles())
    }

    @Test fun pureRotationIsTransmuxedWithContainerRotation() = runBlocking {
        val source = fixtures.clip("rotate.mp4")
        val end = full(source)
        val expected = mapOf(
            1 to listOf(Swatch.BLUE, Swatch.RED, Swatch.YELLOW, Swatch.GREEN),
            2 to listOf(Swatch.YELLOW, Swatch.BLUE, Swatch.GREEN, Swatch.RED),
            3 to listOf(Swatch.GREEN, Swatch.YELLOW, Swatch.RED, Swatch.BLUE),
        )
        for ((turns, corners) in expected) {
            val staged = export(source, recipe(orientation = EditOrientation(turns), end = end))
            val size = if (turns % 2 == 1) 360 to 640 else 640 to 360
            assertEquals("$turns", size, staged.width to staged.height)
            assertEquals("$turns", turns * 90, rotation(staged.file))
            assertArrayEquals(VideoFixtures.firstVideoSample(source), VideoFixtures.firstVideoSample(staged.file))
            val frame = VideoFixtures.frameAt(staged.file, 500_000)
            assertEquals(size, frame.width to frame.height)
            val (w, h) = size
            assertEquals("$turns", corners, listOf(VideoFixtures.swatch(frame, w / 8, h / 8), VideoFixtures.swatch(frame, w * 7 / 8, h / 8),
                VideoFixtures.swatch(frame, w / 8, h * 7 / 8), VideoFixtures.swatch(frame, w * 7 / 8, h * 7 / 8)))
            assertNotNull(VideoFixtures.audio(staged.file))
            core.discard(staged.file)
        }
    }

    @Test fun muteOnlyRemovesTheAudioTrackWithoutReencoding() = runBlocking {
        val source = fixtures.clip("mute.mp4")
        val staged = export(source, recipe(muted = true, end = full(source)))
        assertNull(VideoFixtures.audio(staged.file))
        assertEquals(1, VideoFixtures.formats(staged.file).size)
        assertArrayEquals(VideoFixtures.firstVideoSample(source), VideoFixtures.firstVideoSample(staged.file))
    }

    @Test fun identityIsRefusedAndStagesNothing() = runBlocking {
        val source = fixtures.clip("identity.mp4")
        assertEquals(EditFailure.UNSUPPORTED, core.export(fixtures.uri(source), fixtures.uri(source), recipe(end = full(source))).failure())
        assertEquals(EditFailure.UNSUPPORTED, core.export(fixtures.uri(source), fixtures.uri(source), EditRecipe(EditCrop(0, 0, 640, 360))).failure())
        assertEquals(emptyList<File>(), fixtures.stagedFiles())
    }

    @Test fun startTrimAtANonKeyFrameIsFrameAccurate() = runBlocking {
        val source = fixtures.clip("start.mp4")
        val staged = export(source, recipe(start = 1050, end = 3000))
        assertEquals(32, VideoFixtures.code(VideoFixtures.frame(staged.file, 0)))
        assertTrue(kotlin.math.abs(durationMs(staged.file) - 1950) <= 50)
        val retriever = MediaMetadataRetriever()
        val frames = try {
            retriever.setDataSource(staged.file.path)
            checkNotNull(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)).toInt()
        } finally {
            retriever.release()
        }
        assertEquals(VideoFixtures.code(VideoFixtures.frame(staged.file, frames - 1)), 32 + frames - 1)
        assertTrue("last frame ${32 + frames - 1}", 32 + frames - 1 in 88..89)
        assertNotNull(VideoFixtures.audio(staged.file))
    }

    @Test fun cropGivesTheExactEvenSizeAndRegion() = runBlocking {
        val source = fixtures.clip("crop.mp4")
        val staged = export(source, recipe(crop = EditCrop(160, 0, 640, 180), end = 2000))
        assertEquals(480 to 180, staged.width to staged.height)
        val format = VideoFixtures.video(staged.file)
        assertEquals(480 to 180, format.getInteger(MediaFormat.KEY_WIDTH) to format.getInteger(MediaFormat.KEY_HEIGHT))
        val frame = VideoFixtures.frame(staged.file, 0)
        assertEquals(480 to 180, frame.width to frame.height)
        assertEquals(Swatch.RED, VideoFixtures.swatch(frame, 80, 60))
        assertEquals(Swatch.GREEN, VideoFixtures.swatch(frame, 400, 60))
        assertEquals(Swatch.RED, VideoFixtures.swatch(frame, 150, 20))
        assertEquals(Swatch.GREEN, VideoFixtures.swatch(frame, 170, 20))
    }

    @Test fun flipsMirrorTheFrame() = runBlocking {
        val source = fixtures.clip("flip.mp4")
        val horizontal = export(source, recipe(orientation = EditOrientation().flippedHorizontally(), end = 2000))
        VideoFixtures.frame(horizontal.file, 0).let {
            assertEquals(640 to 360, it.width to it.height)
            assertEquals(Swatch.GREEN, VideoFixtures.swatch(it, 80, 60))
            assertEquals(Swatch.RED, VideoFixtures.swatch(it, 560, 60))
            assertEquals(Swatch.YELLOW, VideoFixtures.swatch(it, 80, 300))
        }
        val vertical = export(source, recipe(orientation = EditOrientation().flippedVertically(), end = 2000))
        VideoFixtures.frame(vertical.file, 0).let {
            assertEquals(640 to 360, it.width to it.height)
            assertEquals(Swatch.BLUE, VideoFixtures.swatch(it, 80, 60))
            assertEquals(Swatch.YELLOW, VideoFixtures.swatch(it, 560, 60))
            assertEquals(Swatch.RED, VideoFixtures.swatch(it, 80, 300))
        }
    }

    @Test fun cropAndRotateTogether() = runBlocking {
        val source = fixtures.clip("croprotate.mp4")
        val staged = export(source, recipe(crop = EditCrop(160, 0, 640, 180), orientation = EditOrientation(1), end = 2000))
        assertEquals(180 to 480, staged.width to staged.height)
        val frame = VideoFixtures.frame(staged.file, 0)
        assertEquals(180 to 480, frame.width to frame.height)
        assertEquals(Swatch.RED, VideoFixtures.swatch(frame, 119, 80))
        assertEquals(Swatch.GREEN, VideoFixtures.swatch(frame, 119, 400))
    }

    @Test fun volumeScalesTheLevelAndABoostIsLimitedBelowFullScale() = runBlocking {
        val source = fixtures.clip("volume.mp4")
        val original = checkNotNull(VideoFixtures.audio(source))
        val before = VideoFixtures.level(source, 500_000, 3_500_000)
        val ceiling = PeakLimitedGain.CEILING
        val expected = mapOf(50 to 0.5, 150 to 1.5, 200 to ceiling / VideoFixtures.TONE_AMPLITUDE)
        for ((volume, ratio) in expected) {
            val staged = export(source, recipe(volume = volume, end = full(source)))
            val audio = checkNotNull(VideoFixtures.audio(staged.file))
            assertEquals("$volume", original.getString(MediaFormat.KEY_MIME), audio.getString(MediaFormat.KEY_MIME))
            assertEquals("$volume", original.getInteger(MediaFormat.KEY_SAMPLE_RATE), audio.getInteger(MediaFormat.KEY_SAMPLE_RATE))
            assertEquals("$volume", original.getInteger(MediaFormat.KEY_CHANNEL_COUNT), audio.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
            assertArrayEquals(VideoFixtures.firstVideoSample(source), VideoFixtures.firstVideoSample(staged.file))
            assertTrue("$volume duration", kotlin.math.abs(durationMs(staged.file) - durationMs(source)) <= 50)
            val audioMs = audio.getLong(MediaFormat.KEY_DURATION) / 1000 to original.getLong(MediaFormat.KEY_DURATION) / 1000
            assertTrue("$volume audio $audioMs", kotlin.math.abs(audioMs.first - audioMs.second) <= 50)
            val after = VideoFixtures.level(staged.file, 500_000, 3_500_000)
            assertTrue("$volume: $before -> $after", VideoFixtures.near(ratio, after.rms / before.rms, 0.05 * ratio))
            val whole = VideoFixtures.level(staged.file, 0, Long.MAX_VALUE)
            android.util.Log.i("VolumeLevels", "$volume%: $before -> $after, whole $whole")
            assertTrue("$volume peak $whole", whole.peak < 32767 / 32768.0)
            if (volume > 100) assertTrue("$volume peak $whole", whole.peak <= ceiling + 0.02)
            core.discard(staged.file)
        }
    }

    @Test fun portraitSourceTrimAndCrop() = runBlocking {
        val source = fixtures.clip("portrait.mp4", width = 360, height = 640)
        val staged = export(source, recipe(360, 640, crop = EditCrop(0, 0, 360, 320), start = 500, end = 2500))
        assertEquals(360 to 320, staged.width to staged.height)
        val frame = VideoFixtures.frame(staged.file, 0)
        assertEquals(360 to 320, frame.width to frame.height)
        assertEquals(Swatch.RED, VideoFixtures.swatch(frame, 90, 160))
        assertEquals(Swatch.GREEN, VideoFixtures.swatch(frame, 270, 160))
    }

    @Test fun cropIsInDisplaySpaceForARotatedContainer() = runBlocking {
        val source = fixtures.clip("hinted.mp4", rotation = 90)
        val probed = core.probe(fixtures.uri(source), null).value()
        assertEquals(360 to 640, probed.facts.width to probed.facts.height)
        val staged = export(source, recipe(360, 640, crop = EditCrop(0, 0, 360, 320), end = 2000))
        assertEquals(360 to 320, staged.width to staged.height)
        val frame = VideoFixtures.frame(staged.file, 0)
        assertEquals(360 to 320, frame.width to frame.height)
        assertEquals(Swatch.BLUE, VideoFixtures.swatch(frame, 90, 160))
        assertEquals(Swatch.RED, VideoFixtures.swatch(frame, 270, 160))
        val rotated = export(source, recipe(360, 640, orientation = EditOrientation(1), end = full(source)))
        assertEquals(640 to 360, rotated.width to rotated.height)
        assertEquals(180, rotation(rotated.file))
    }

    @Test fun creationTimeAndLocationSurviveTransmuxAndTranscode() = runBlocking {
        val created = 1_614_834_367L
        val source = fixtures.clip("dated.mp4", location = 37.4220f to -122.0841f, createdUtcSeconds = created)
        assertEquals("20210304T050607.000Z", VideoFixtures.metadata(source, MediaMetadataRetriever.METADATA_KEY_DATE))
        val end = full(source)
        val written = checkNotNull(parseIso6709(VideoFixtures.metadata(source, MediaMetadataRetriever.METADATA_KEY_LOCATION)))
        assertTrue("$written", VideoFixtures.near(37.4220, written.latitude, 2e-4) && VideoFixtures.near(-122.0841, written.longitude, 2e-4))
        for (recipe in listOf(recipe(end = 3000), recipe(start = 400, end = end), recipe(muted = true, orientation = EditOrientation(2), end = end))) {
            val staged = export(source, recipe)
            assertEquals("$recipe", created * 1000, VideoContainers.date(VideoFixtures.metadata(staged.file, MediaMetadataRetriever.METADATA_KEY_DATE)))
            val location = checkNotNull(parseIso6709(VideoFixtures.metadata(staged.file, MediaMetadataRetriever.METADATA_KEY_LOCATION)))
            assertTrue("$location", VideoFixtures.near(written.latitude, location.latitude, 1e-5) && VideoFixtures.near(written.longitude, location.longitude, 1e-5))
            core.discard(staged.file)
        }
        val unlocated = core.export(fixtures.uri(source), null, recipe(end = 3000)).value()
        assertNull(VideoFixtures.metadata(unlocated.file, MediaMetadataRetriever.METADATA_KEY_LOCATION))
    }

    @Test fun sourceWithoutAudioGetsNoAddedTrack() = runBlocking {
        val source = fixtures.clip("silent.mp4", audio = false)
        assertNull(VideoFixtures.audio(source))
        val end = full(source)
        for (recipe in listOf(recipe(start = 300, end = end), recipe(orientation = EditOrientation(1), end = end), recipe(volume = 40, end = 3000))) {
            val staged = export(source, recipe)
            assertEquals("$recipe", 1, VideoFixtures.formats(staged.file).size)
            assertNull(VideoFixtures.audio(staged.file))
        }
        val probed = core.probe(fixtures.uri(source), null).value()
        assertFalse(probed.source.hasAudio)
    }

    @Test fun cancellationMidExportLeavesNoStagedFile() = runBlocking {
        val source = fixtures.clip("cancel.mp4", frames = 300)
        val started = CompletableDeferred<Unit>()
        val export = async {
            core.export(fixtures.uri(source), null, recipe(crop = EditCrop(0, 0, 320, 180), end = 10_000), onProgress = { if (it != null) started.complete(Unit) })
        }
        withTimeout(30_000) { started.await() }
        export.cancel()
        export.join()
        assertTrue(export.isCancelled)
        assertEquals(emptyList<File>(), fixtures.stagedFiles())
    }

    @Test fun failedExportsLeaveNoStagedFile() = runBlocking {
        val source = fixtures.clip("fail.mp4")
        val broken = core.export(fixtures.uri(source), null, recipe(start = 500), { if (it == null && source.length() > 0) fixtures.truncate(source) })
        assertTrue("$broken", broken.isLeft())
        assertEquals(emptyList<File>(), fixtures.stagedFiles())
        val again = fixtures.clip("changed.mp4")
        var checks = 0
        val changed = core.export(fixtures.uri(again), null, recipe(end = 3000)) { if (++checks == 2) EditError(EditFailure.SOURCE_CHANGED) else null }
        assertEquals(EditFailure.SOURCE_CHANGED, changed.failure())
        assertEquals(2, checks)
        assertEquals(emptyList<File>(), fixtures.stagedFiles())
        assertEquals(EditFailure.SOURCE_CHANGED, core.export(fixtures.uri(again), null, recipe(end = full(again) + 1)).failure())
        assertEquals(EditFailure.UNREADABLE, core.export(fixtures.uri(fixtures.file("missing.mp4")), null, recipe(end = 3000)).failure())
    }

    @Test fun removeMetadataDropsLocationAndCreationTimeAndPassesTheMp4Allowlist() = runBlocking {
        val source = fixtures.clip("private.mp4", location = 37.4220f to -122.0841f, createdUtcSeconds = 1_614_834_367L)
        for (recipe in listOf(recipe(end = 2500), recipe(crop = EditCrop(0, 0, 320, 360)), recipe(muted = true))) {
            val staged = core.export(fixtures.uri(source), fixtures.uri(source), recipe, policy = EditMetadataPolicy.REMOVE).value()
            assertEquals(EditMetadataPolicy.REMOVE, staged.metadata)
            assertNull("$recipe", VideoFixtures.metadata(staged.file, MediaMetadataRetriever.METADATA_KEY_LOCATION))
            assertNull("$recipe", VideoContainers.date(VideoFixtures.metadata(staged.file, MediaMetadataRetriever.METADATA_KEY_DATE)))
            assertFalse(VideoFixtures.hasXyz(staged.file))
            java.io.RandomAccessFile(staged.file, "r").use {
                Mp4Inspect.inspect(it.channel)
                assertTrue(Mp4Inspect.creationTimes(it.channel).all { time -> time == 0L })
            }
            core.discard(staged.file)
        }
    }
}
