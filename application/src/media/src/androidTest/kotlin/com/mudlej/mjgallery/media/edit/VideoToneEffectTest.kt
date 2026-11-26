package com.mudlej.mjgallery.media.edit

import android.graphics.BitmapFactory
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.media3.exoplayer.ExoPlayer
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
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VideoToneEffectTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtures = VideoFixtures(context)
    private val core = VideoEditCore(context)
    private val frameExport = VideoFrameExport(context) { ZoneOffset.UTC }
    private val sessions = ArrayList<VideoPreviewSession>()
    private val readers = ArrayList<ScreenFrames>()
    private val warm = ToneColor(exposure = -15, brightness = 30, blackPoint = -30, warmth = 40)
    private val cool = ToneColor(exposure = -25, contrast = 35, blackPoint = -15, saturation = -40, tint = -25)

    @After fun cleanUp() = runBlocking {
        withContext(Dispatchers.Main) { sessions.forEach(VideoPreviewSession::close) }
        readers.forEach(ScreenFrames::close)
        fixtures.cleanUp()
        fixtures.staging.deleteRecursively()
        Unit
    }

    private suspend fun <T> main(block: () -> T): T = withContext(Dispatchers.Main) { block() }

    private inner class Preview(val file: File, private val atMs: Long) {
        lateinit var session: VideoPreviewSession
        lateinit var frames: ScreenFrames
        private var player: ExoPlayer? = null
        private var shown: IntArray? = null

        suspend fun start(tone: ToneColor): IntArray {
            session = core.open(fixtures.uri(file), null).value() as VideoPreviewSession
            sessions += session
            val facts = core.probe(fixtures.uri(file), null).value().facts
            frames = ScreenFrames(session, facts.width, facts.height).also(readers::add)
            withTimeout(10_000) { session.playback.first { it.ready } }
            main { session.setAudio(muted = true, volume = 100) }
            val before = main { session.previewPlayer }
            main { session.setTone(tone) }
            player = main { session.previewPlayer }
            assertNotSame("the first change builds a player with the effect graph", before, player)
            main { session.seekTo(atMs) }
            checkNotNull(session.shownFrameUs()) { "no picture after the seek" }
            log("start shown")
            return frames.settled(null).first.also { shown = it }
        }

        suspend fun change(tone: ToneColor, label: String): Pair<IntArray, Long> {
            val since = SystemClock.elapsedRealtime()
            main { session.setTone(tone) }
            val result = try {
                frames.settled(shown, since)
            } catch (failure: AssertionError) {
                throw AssertionError("${file.name} change to $label: ${failure.message}", failure)
            }
            shown = result.first
            assertTrue("a change keeps the player", main { session.previewPlayer } === player)
            return result
        }

        suspend fun seek(ms: Long): IntArray {
            main { session.seekTo(ms) }
            checkNotNull(session.shownFrameUs()) { "no picture after the seek" }
            return frames.settled(shown).first.also { shown = it }
        }

        suspend fun close() {
            frames.close()
            readers -= frames
            main { session.close() }
        }
    }

    private fun toned(pixels: IntArray, tone: ToneColor) = pixels.copyOf().also { ToneColorTables.of(tone).apply(it, 0, it.size) }

    private fun log(line: String) = Log.i(TAG, "API ${Build.VERSION.SDK_INT}|$line")

    private fun previewEqualsMaths(name: String) = runBlocking {
        val preview = Preview(VideoAssets.copy(fixtures, name), AT_MS)
        val first = preview.start(warm)
        val (plain, plainMs) = preview.change(ToneColor.IDENTITY, "none")
        val (warmAgain, warmMs) = preview.change(warm, "warm")
        val (coolPicture, coolMs) = preview.change(cool, "cool")
        preview.close()
        val warmDifference = ColourDifference(warmAgain, toned(plain, warm))
        val coolDifference = ColourDifference(coolPicture, toned(plain, cool))
        val untoned = ColourDifference(warmAgain, plain)
        val buildStarted = SystemClock.elapsedRealtimeNanos()
        repeat(10) { VideoToneTable.sample(ToneColor(brightness = it + 1)) }
        val buildMs = "%.2f".format((SystemClock.elapsedRealtimeNanos() - buildStarted) / 10 / 1e6)
        log("$name|warm against maths $warmDifference|cool against maths $coolDifference|warm against none $untoned|" +
            "redraw ms $plainMs $warmMs $coolMs|same as first ${ColourDifference(first, warmAgain)}|table build ms $buildMs")
        for ((label, difference) in listOf("warm" to warmDifference, "cool" to coolDifference)) {
            assertTrue("$name $label $difference", difference.mean <= MATHS_MEAN && difference.p999 <= MATHS_P999)
        }
        assertTrue("$name the change is visible: $untoned", untoned.mean > 10 * warmDifference.mean + 2)
        assertEquals("$name the first picture is the redrawn one", 0, ColourDifference(first, warmAgain).max)
    }

    @Test fun aPausedFirstPictureIsDrawnAgain() = runBlocking {
        val preview = Preview(VideoAssets.copy(fixtures, "mp4-h264-ramp.mp4"), 0)
        val first = preview.start(warm)
        val plain = preview.change(ToneColor.IDENTITY, "none").first
        val again = preview.change(warm, "warm").first
        preview.close()
        val difference = ColourDifference(again, toned(plain, warm))
        log("first picture|warm against maths $difference|same as before ${ColourDifference(first, again)}")
        assertTrue("$difference", difference.mean <= MATHS_MEAN && difference.p999 <= MATHS_P999)
        assertEquals(0, ColourDifference(first, again).max)
    }

    @Test fun previewEqualsTheMathsOnH264() = previewEqualsMaths("mp4-h264-ramp.mp4")

    @Test fun previewEqualsTheMathsOnHevc() = previewEqualsMaths("mp4-hevc-closed.mp4")

    @Test fun previewEqualsTheMathsOnVp9() = previewEqualsMaths("webm-vp9-opus.webm")

    @Test fun previewEqualsTheMathsOnVp8() = previewEqualsMaths("webm-vp8-vorbis.webm")

    private suspend fun plainPictures(file: File, vararg times: Long): List<IntArray> {
        val preview = Preview(file, times.first())
        preview.start(ToneColor(exposure = 40))
        val pictures = listOf(preview.change(ToneColor.IDENTITY, "none").first) + times.drop(1).map { preview.seek(it) }
        preview.close()
        return pictures
    }

    @Test fun exportEqualsPreview() = runBlocking {
        val file = VideoAssets.copy(fixtures, "mp4-h264-ramp.mp4")
        val faint = ToneColor(exposure = 1)
        val preview = Preview(file, AT_MS)
        val shown = preview.start(warm)
        val plain = preview.change(ToneColor.IDENTITY, "none").first
        val faintShown = preview.change(faint, "faint").first
        preview.close()
        val recipe = EditRecipe(EditCrop(0, 0, 640, 360), tone = warm, video = VideoEdit(0, 2000))
        val plan = core.planSave(fixtures.uri(file), null, recipe).value()
        assertTrue(EditWarning.VIDEO_REENCODED in plan.warnings)
        val started = SystemClock.elapsedRealtime()
        val staged = core.export(fixtures.uri(file), null, recipe).value()
        val exportMs = SystemClock.elapsedRealtime() - started
        val saved = plainPictures(staged.file, AT_MS).single()
        val againstPreview = ColourDifference(saved, shown)
        val againstSource = ColourDifference(saved, plain)
        val faintSaved = plainPictures(core.export(fixtures.uri(file), null, recipe.copy(tone = faint)).value().file, AT_MS).single()
        val reencode = ColourDifference(faintSaved, faintShown)
        log("export against preview $againstPreview|against the unedited source $againstSource|" +
            "the same for a faint change, the cost of re-encoding $reencode|export ms $exportMs")
        assertTrue("$againstPreview", againstPreview.mean <= reencode.mean + EXPORT_MARGIN &&
            againstPreview.p999 <= reencode.p999 + EXPORT_P999_MARGIN)
        assertTrue("$againstSource", againstSource.mean > 2 * againstPreview.mean)
    }

    @Test fun partsCarryTheChangeAcrossTheirJoins() = runBlocking {
        val file = VideoAssets.copy(fixtures, "mp4-h264-ramp.mp4")
        val preview = Preview(file, 1400 + MID_FRAME_MS)
        val right = preview.start(cool)
        val wrong = preview.seek(566 + MID_FRAME_MS)
        val first = preview.seek(MID_FRAME_MS)
        preview.close()
        val recipe = EditRecipe(EditCrop(0, 0, 640, 360), tone = cool,
            video = VideoEdit(listOf(VideoRange(0, 600), VideoRange(1000, 2000))))
        val staged = core.export(fixtures.uri(file), null, recipe).value()
        val (afterJoin, start) = plainPictures(staged.file, 1000 + MID_FRAME_MS, MID_FRAME_MS)
        val joined = ColourDifference(afterJoin, right)
        val acrossCut = ColourDifference(afterJoin, wrong)
        val atStart = ColourDifference(start, first)
        log("parts|after the join $joined|against the picture before the cut $acrossCut|at the start $atStart")
        assertTrue("$joined $acrossCut", joined.mean <= PARTS_MEAN && joined.mean * 3 < acrossCut.mean)
        assertTrue("$atStart", atStart.mean <= PARTS_MEAN)
    }

    @Test fun savedFrameCarriesTheChange() = runBlocking {
        val file = VideoAssets.copy(fixtures, "mp4-h264-ramp.mp4")
        val preview = Preview(file, AT_MS)
        val shown = preview.start(warm)
        val frameUs = checkNotNull(preview.session.shownFrameUs())
        val plainShown = preview.change(ToneColor.IDENTITY, "none").first
        val afterChangeUs = preview.session.shownFrameUs()
        log("saved frame|shown $frameUs us, after the change $afterChangeUs us")
        val source = FrameSource(fixtures.uri(file), null, file.name, null, null)
        val crop = EditCrop(0, 0, 640, 360)
        val toned = frameExport.export(source, EditRecipe(crop, tone = warm), frameUs)
            .fold({ throw AssertionError("toned at $frameUs: $it") }, { it })
        val plain = frameExport.export(source, EditRecipe(crop), frameUs)
            .fold({ throw AssertionError("plain at $frameUs: $it") }, { it })
        fun pixels(frame: StagedFrame) = BitmapFactory.decodeFile(frame.staged.file.path).let { bitmap ->
            IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }
        }
        val saved = pixels(toned)
        val maths = ColourDifference(saved, toned(pixels(plain), warm))
        val againstShown = ColourDifference(saved, shown)
        val plainAgainstShown = ColourDifference(pixels(plain), plainShown)
        preview.close()
        log("saved frame|against the maths on the plain frame $maths|against the shown frame $againstShown|" +
            "plain frame against the plain preview $plainAgainstShown|at $frameUs us")
        assertTrue("$maths", maths.mean <= FRAME_MATHS_MEAN)
        assertTrue("$againstShown", againstShown.mean <= plainAgainstShown.mean + FRAME_MARGIN)
    }

    private companion object {
        const val TAG = "VideoToneEffect"
        const val MID_FRAME_MS = 16L
        const val AT_MS = 1000 + MID_FRAME_MS
        const val MATHS_MEAN = 1.0
        const val MATHS_P999 = 8
        const val EXPORT_MARGIN = 0.75
        const val EXPORT_P999_MARGIN = 8
        const val PARTS_MEAN = 8.0
        const val FRAME_MATHS_MEAN = 1.5
        const val FRAME_MARGIN = 0.75
    }
}
