package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.os.Build
import android.util.Log
import androidx.exifinterface.media.ExifInterface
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VideoFrameSaveTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtures = VideoFixtures(context)
    private val core = VideoEditCore(context)
    private val frames = VideoFrameExport(context) { ZoneOffset.UTC }
    private val shown = ArrayList<ShownSession>()
    private val sessions = ArrayList<VideoPreviewSession>()

    @After fun cleanUp() = runBlocking {
        withContext(Dispatchers.Main) { sessions.forEach(VideoPreviewSession::close) }
        shown.forEach(ShownSession::close)
        fixtures.cleanUp()
    }

    private suspend fun <T> main(block: () -> T): T = withContext(Dispatchers.Main) { block() }

    private suspend fun open(file: File): Pair<VideoPreviewSession, ShownSession> {
        val session = core.open(fixtures.uri(file), null).value() as VideoPreviewSession
        sessions += session
        val screen = ShownSession(session).also(shown::add)
        withTimeout(10_000) { session.playback.first { it.ready } }
        main { session.setAudio(muted = true, volume = 100) }
        return session to screen
    }

    private suspend fun save(file: File, frameUs: Long, recipe: EditRecipe? = null): StagedFrame =
        frames.export(FrameSource(fixtures.uri(file), null, file.name, null, null), recipe ?: full(file), frameUs).value()

    private suspend fun full(file: File): EditRecipe {
        val facts = core.probe(fixtures.uri(file), null).value().facts
        return EditRecipe(EditCrop(0, 0, facts.width, facts.height))
    }

    private fun decoded(frame: StagedFrame): Bitmap = checkNotNull(BitmapFactory.decodeFile(frame.staged.file.path))

    private fun targets(samples: List<CutSample>): List<Pair<String, Long>> {
        val times = samples.map { it.timeUs }.distinct().sorted()
        val keys = samples.filter { it.sync }.map { it.timeUs }.sorted()
        val groups = keys.zipWithNext() + (keys.last() to times.last() + 1)
        val (from, to) = groups.maxBy { it.second - it.first }
        val second = keys.getOrNull(1) ?: keys[0]
        return listOf(
            "first" to times.first(),
            "on key" to second,
            "after key" to times.first { it > second },
            "mid long group" to times.first { it >= (from + to) / 2 },
            "before next key" to times.last { it < to },
            "last" to times.last(),
        ).distinct()
    }

    private fun equality(file: File): Unit = runBlocking {
        val samples = VideoSampleTables.media3(file)
        val rank = samples.map { it.timeUs }.distinct().sorted().withIndex().associate { (index, time) -> time to index }
        val facts = core.probe(fixtures.uri(file), null).value().facts
        val (session, _) = open(file)
        val recipe = full(file)
        val rows = ArrayList<String>()
        SurfacePlayer(context, file, facts.codedWidth, facts.codedHeight).use { surface ->
            for ((label, timeUs) in targets(samples)) {
                val (surfaceUs, displayed) = surface.seek(timeUs / 1000)
                main { session.seekTo(timeUs / 1000) }
                val frameUs = checkNotNull(session.shownFrameUs()) { "$label: no picture shown" }
                val saved = save(file, frameUs, recipe)
                val picture = decoded(saved)
                val written = VideoFixtures.code(picture)
                val expected = rank[frameUs]?.let { it % 256 }
                rows += "$label seek ${timeUs / 1000} ms preview $frameUs us surface $surfaceUs us index $expected shown $displayed " +
                    "saved $written ${picture.width}x${picture.height}"
                assertEquals("${file.name} $label the preview shows what the surface player shows", surfaceUs, frameUs)
                assertEquals("${file.name} $label released picture against its reported time", rank[surfaceUs]?.let { it % 256 }, displayed)
                assertEquals("${file.name} $label saved against shown", displayed, written)
                assertEquals("${file.name} $label saved against sample table", expected, written)
                assertEquals("${file.name} $label width", recipe.crop.width, picture.width)
                assertEquals("${file.name} $label height", recipe.crop.height, picture.height)
                picture.recycle()
                frames.discard(saved.staged.file)
            }
        }
        Log.i(TAG, "EQUAL|API ${Build.VERSION.SDK_INT}|${file.name}|" + rows.joinToString("|"))
        Unit
    }

    private fun asset(name: String) = equality(VideoAssets.copy(fixtures, name))

    @Test fun deviceClip() = equality(fixtures.clip("frame-avc.mp4", audio = false))

    @Test fun longGroup() = asset("mp4-h264-longgop.mp4")

    @Test fun bFramesWithEditList() = asset("mp4-h264-bframes.mp4")

    @Test fun bFramesWithoutEditList() = asset("mp4-h264-bframes-noedit.mp4")

    @Test fun openGroups() = asset("mp4-h264-opengop.mp4")

    @Test fun hevcOpenGroups() = asset("mp4-hevc-opengop.mp4")

    @Test fun hevcClosedGroups() = asset("mp4-hevc-closed.mp4")

    @Test fun matroska() = asset("mkv-h264-aac.mkv")

    @Test fun webmVp9() = asset("webm-vp9-opus.webm")

    @Test fun webmVp8() = asset("webm-vp8-vorbis.webm")

    @Test fun mpegTs() = asset("ts-h264-aac.ts")

    @Test fun avi() = asset("avi-h264-mp3.avi")

    @Test fun cropTurnAndFlipAreExact() = runBlocking {
        val file = fixtures.clip("frame-crop.mp4", audio = false)
        val right = EditRecipe(EditCrop(320, 0, 640, 360), EditOrientation(quarterTurns = 1))
        val turned = decoded(save(file, 1_000_000, right))
        assertEquals(360, turned.width)
        assertEquals(320, turned.height)
        assertEquals(Swatch.YELLOW, VideoFixtures.swatch(turned, 90, 160))
        assertEquals(Swatch.GREEN, VideoFixtures.swatch(turned, 270, 160))
        val flipped = decoded(save(file, 1_000_000, EditRecipe(EditCrop(0, 0, 640, 360), EditOrientation(1, mirrored = true))))
        assertEquals(360, flipped.width)
        assertEquals(640, flipped.height)
        assertEquals(Swatch.YELLOW, VideoFixtures.swatch(flipped, 90, 160))
        assertEquals(Swatch.GREEN, VideoFixtures.swatch(flipped, 270, 160))
        assertEquals(Swatch.BLUE, VideoFixtures.swatch(flipped, 90, 480))
        assertEquals(Swatch.RED, VideoFixtures.swatch(flipped, 270, 480))
        val square = decoded(save(file, 1_000_000, EditRecipe(EditCrop(10, 20, 330, 200))))
        assertEquals(320, square.width)
        assertEquals(180, square.height)
        assertEquals(Swatch.RED, VideoFixtures.swatch(square, 100, 50))
        assertEquals(Swatch.GREEN, VideoFixtures.swatch(square, 315, 50))
    }

    @Test fun rotatedSourceIsSavedUpright() = runBlocking {
        val file = fixtures.clip("frame-rotated.mp4", rotation = 90, audio = false)
        val saved = save(file, 500_000)
        val picture = decoded(saved)
        assertEquals(360, picture.width)
        assertEquals(640, picture.height)
        assertEquals(Swatch.BLUE, VideoFixtures.swatch(picture, 90, 160))
        assertEquals(Swatch.RED, VideoFixtures.swatch(picture, 270, 160))
        assertEquals(Swatch.YELLOW, VideoFixtures.swatch(picture, 90, 480))
        assertEquals(Swatch.GREEN, VideoFixtures.swatch(picture, 270, 480))
        assertEquals(ExifInterface.ORIENTATION_NORMAL,
            ExifInterface(saved.staged.file).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0))
    }

    @Test fun datesNameAndLocation() = runBlocking {
        val file = fixtures.clip("VID_frame.mp4", audio = false, location = 48.8584f to 2.2945f, createdUtcSeconds = 1_700_000_000L)
        val saved = save(file, 1_533_333)
        assertEquals("VID_frame_0m01s533.jpg", saved.name)
        val date = checkNotNull(saved.date)
        assertEquals(1_700_000_000_000L + 1_533, date.absoluteMillis)
        val exif = ExifInterface(saved.staged.file)
        assertEquals("2023:11:14 22:13:21", exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
        assertEquals("533", exif.getAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL))
        assertEquals("+00:00", exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL))
        val unlocated = frames.export(FrameSource(fixtures.uri(file), null, file.name, null, null), full(file), 0).value()
        assertEquals(null, ExifInterface(unlocated.staged.file).latLong)
        val located = frames.export(FrameSource(fixtures.uri(file), fixtures.uri(file), file.name, null, null), full(file), 0).value()
        val latLong = checkNotNull(ExifInterface(located.staged.file).latLong)
        assertEquals(48.8584, latLong[0], 0.001)
        assertEquals(2.2945, latLong[1], 0.001)
        assertTrue(located.located)
    }

    @Test fun hdrBecomesStandardPhoto() = runBlocking {
        val file = VideoAssets.copy(fixtures, "mp4-hevc-hlg.mp4")
        val result = frames.export(FrameSource(fixtures.uri(file), null, file.name, null, null), full(file), 1_000_000)
        val failure = result.leftOrNull()
        Log.i(TAG, "HDR|API ${Build.VERSION.SDK_INT}|${failure ?: "saved"}")
        assumeTrue("no 10-bit HEVC decoder for the retriever here: $failure", failure?.failure != EditFailure.UNDECODABLE)
        val saved = result.value()
        assertTrue(saved.hdr)
        val picture = decoded(saved)
        assertEquals(Bitmap.Config.ARGB_8888, picture.config)
        assertEquals(ColorSpace.get(ColorSpace.Named.SRGB), picture.colorSpace)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) assertTrue(!picture.hasGainmap())
        assertEquals(30, VideoFixtures.code(picture))
    }

    @Test fun previewKeepsPlayingAndStaysPaused() = runBlocking {
        val file = fixtures.clip("frame-play.mp4", frames = 300, audio = false)
        val (session, _) = open(file)
        main { session.seekTo(2_000) }
        val paused = checkNotNull(session.shownFrameUs())
        delay(400)
        save(file, paused)
        delay(400)
        assertEquals(2_000L, session.playback.value.positionMs)
        assertEquals(paused, session.shownFrameUs())
        assertTrue(session.playback.value.ready)
        assertTrue(!session.playback.value.playing)
        main { session.play() }
        withTimeout(10_000) { session.playback.first { it.playing } }
        delay(500)
        val playing = checkNotNull(session.shownFrameUs())
        val saved = save(file, playing)
        val atSave = session.playback.value.positionMs
        delay(700)
        val after = session.playback.value
        Log.i(TAG, "PLAY|API ${Build.VERSION.SDK_INT}|saved at $playing us|position $atSave then ${after.positionMs}|playing ${after.playing}")
        assertTrue("still playing", after.playing)
        assertTrue("moved on ${after.positionMs} > $atSave", after.positionMs > atSave)
        assertEquals((playing / 33_333.0).let { Math.round(it).toInt() % 256 }, VideoFixtures.code(decoded(saved)))
        assertNotNull(session.shownFrameUs())
        main { session.pause() }
    }

    private companion object {
        const val TAG = "VideoFrameSave"
    }
}
