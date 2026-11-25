package com.mudlej.mjgallery.media.edit

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileInputStream
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VideoPartsExportTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtures = VideoFixtures(context)
    private val core = VideoEditCore(context)

    @After fun cleanUp() {
        fixtures.cleanUp()
        fixtures.staging.deleteRecursively()
    }

    private class Saved(val file: File, val pictures: List<Long>, val expected: List<Int?>, val got: List<Int?>, val sound: VideoReadBack.Sound?,
        val video: TrackSpan, val mimeType: String, val warnings: Set<EditWarning>)

    private fun save(source: File, label: String, parts: List<VideoRange>, muted: Boolean = false, volume: Int = 100,
        crop: EditCrop? = null, orientation: EditOrientation = EditOrientation(), indexes: Boolean = true,
        inspect: (File, List<Long>) -> Unit = { _, _ -> }): Saved = runBlocking {
        val uri = fixtures.uri(source)
        val probed = core.probe(uri, null).value()
        val facts = probed.facts
        val recipe = EditRecipe(crop ?: EditCrop(0, 0, facts.width, facts.height), orientation, video = VideoEdit(parts, muted, volume))
        val warnings = core.planSave(uri, null, recipe).value().warnings
        val shown = VideoSampleTables.media3(source).map { it.timeUs }.sorted()
        val (format, coded) = VideoSampleTables.platform(source)
        val decoded = VideoSampleTables.decode(format, coded)
        val bands = coded.map { it.timeUs }.sorted().map { decoded[it] }
        val endUs = { part: VideoRange -> if (part.endMs >= facts.durationMs && !facts.durationEstimated) Long.MAX_VALUE else part.endMs * 1000 }
        val kept = shown.indices.filter { index -> parts.any { shown[index] >= it.startMs * 1000 && shown[index] < endUs(it) && shown[index] >= 0 } }
        val began = System.nanoTime()
        val staged = core.export(uri, null, recipe).value()
        val tookMs = (System.nanoTime() - began) / 1_000_000
        val written = VideoSampleCheck.walk(staged.file).map { it.timeUs }.sorted()
        val got = if (indexes) VideoSampleTables.indexes(staged.file) else emptyList()
        val expected = kept.map { bands.getOrNull(it) }
        val sound = if (muted || facts.audioMimeType == null) null else VideoReadBack.sound(staged.file)
        val spans = VideoTimeline.read(staged.file)
        val video = checkNotNull(spans["video"])
        val head = FileInputStream(staged.file).use { input -> ByteArray(64).also { input.read(it) } }
        inspect(staged.file, written)
        Log.i(TAG, "ROW|${source.name}|$label|${parts.size} parts|${staged.mimeType} ${VideoContainers.sniff(head)}|pictures ${written.size} " +
            "expected ${kept.size}|picture length ${video.lengthUs} us|sound ${sound?.lengthUs} us from ${sound?.firstUs}|" +
            "sound samples end ${spans["audio"]?.endUs} us|export $tookMs ms|${staged.bytes} bytes|warnings $warnings")
        assertEquals("$label pictures", kept.size, written.size)
        if (indexes) assertEquals("$label frame indexes", expected, got)
        if (parts.size > 1) assertTrue("$label names the re-encode", EditWarning.VIDEO_REENCODED in warnings)
        assertEquals(VideoPictures.REENCODED, staged.pictures)
        if (sound != null) {
            val samples = checkNotNull(spans["audio"])
            val packetUs = 50_000 + 3 * maxOf(samples.stepUs, 1_000)
            assertTrue("$label sound ends at ${samples.endUs}, pictures at ${video.endUs}", abs(samples.endUs - video.endUs) <= packetUs)
        }
        VideoSampleTables.keep(context, staged.file, "${source.nameWithoutExtension}-$label.${staged.extension}", FOLDER)
        core.discard(staged.file)
        Saved(staged.file, written, expected, got, sound, video, staged.mimeType, warnings)
    }

    private fun two(end: Long = 4000) = listOf(VideoRange(0, 1000), VideoRange(2000, end))

    private fun three(end: Long = 4000) = listOf(VideoRange(0, 1000), VideoRange(1500, 2500), VideoRange(3000, end))

    private fun asset(name: String) = VideoAssets.copy(fixtures, name)

    private fun families(source: File, mimeType: String, end: Long = 4000) {
        assertEquals(mimeType, save(source, "two", two(end)).mimeType)
        assertEquals(mimeType, save(source, "three", three(end)).mimeType)
    }

    @Test fun twentyJoinsKeepPicturesAndSoundInStep() {
        val source = fixtures.clip("pulses.mp4", frames = 600, pulseEvery = 10)
        val parts = List(VIDEO_MAX_PARTS) { VideoRange(it * 1000L + 100, it * 1000L + 600) }
        val frames = parts.flatMap { part -> (part.startMs * 30 / 1000 until part.endMs * 30 / 1000).map { it.toInt() } }
        val inSource = offsets(source, VideoReadBack.presentationTimes(source), (0 until 600).toList()).map { it.second }.sorted()
        var single = emptyList<Long>()
        save(source, "one", listOf(VideoRange(0, 19_600)), crop = EditCrop(0, 0, 640, 352), volume = 99, indexes = false) { file, pictures ->
            single = offsets(file, pictures, (0 until 588).toList()).map { it.second }.sorted()
        }
        var offsets = emptyList<Pair<Int, Long>>()
        val saved = save(source, "twenty", parts) { file, pictures -> offsets = offsets(file, pictures, frames) }
        assertEquals(frames.map { it % 256 }, saved.expected)
        val first = offsets.firstOrNull()?.second ?: 0L
        val drift = offsets.map { it.first to it.second - first }
        val soundEnd = saved.sound?.let { it.firstUs + it.lengthUs }
        Log.i(TAG, "SYNC|tone after picture: source ${inSource.first()}..${inSource.last()} us, single-range re-encode " +
            "${single.firstOrNull()}..${single.lastOrNull()} us, twenty parts ${offsets.map { it.second }}|drift from the first part " +
            "${drift.map { it.second }} us|pictures end ${saved.video.endUs} us, sound ends $soundEnd us")
        assertEquals("one tone per part", parts.size, offsets.size)
        assertEquals(frames.filter { it % 10 == 0 }, offsets.map { it.first })
        assertTrue("drift $drift", drift.all { abs(it.second) <= 5_000 })
        assertTrue("against one range $first, ${single.firstOrNull()}", single.isNotEmpty() && abs(first - single[single.size / 2]) <= 5_000)
        assertTrue("length ${saved.video.lengthUs}", abs(saved.video.lengthUs - 10_000_000) <= 34_000)
    }

    private fun offsets(file: File, pictures: List<Long>, frames: List<Int>): List<Pair<Int, Long>> =
        VideoReadBack.onsets(file).mapNotNull { onset ->
            val nearest = frames.indices.filter { frames[it] % 10 == 0 && it < pictures.size }.minByOrNull { abs(pictures[it] - onset) }
                ?: return@mapNotNull null
            frames[nearest] to onset - pictures[nearest]
        }

    @Test fun mp4() = families(fixtures.clip("device.mp4"), "video/mp4")

    @Test fun mp4WithBFramesAndEditList() = families(asset("mp4-h264-bframes.mp4"), "video/mp4")

    @Test fun mp4WhosePicturesStartAfterTheSound() = families(asset("mp4-h264-bframes-noedit.mp4"), "video/mp4")

    @Test fun movWithAnInitialEmptyEdit() = families(asset("mov-h264-late.mov"), "video/mp4")

    @Test fun webmVp9Opus() = families(asset("webm-vp9-opus.webm"), "video/webm")

    @Test fun webmVp8Vorbis() = families(asset("webm-vp8-vorbis.webm"), "video/webm")

    @Test fun threeGpp() = families(asset("3gp-h264-aac.3gp"), "video/3gpp")

    @Test fun mpegTsIsConverted() {
        val source = asset("ts-h264-aac.ts")
        val durationMs = runBlocking { core.probe(fixtures.uri(source), null).value().facts.durationMs }
        families(source, "video/mp4", durationMs)
    }

    @Test fun matroskaIsConverted() = families(asset("mkv-h264-aac.mkv"), "video/mp4")

    @Test fun hiddenSourceWithAMiddlePartRemoved() {
        val source = asset("mp4-h264-hidden.mp4")
        val durationMs = runBlocking { core.probe(fixtures.uri(source), null).value().facts.durationMs }
        save(source, "hidden-two", listOf(VideoRange(0, 800), VideoRange(1500, durationMs)))
        save(source, "hidden-three", listOf(VideoRange(200, 800), VideoRange(1200, 1600), VideoRange(2000, durationMs)))
    }

    @Test fun muteVolumeCropAndTurnApplyToEveryPart() {
        val source = fixtures.clip("device-parts.mp4")
        save(source, "muted", three(), muted = true)
        save(source, "louder", three(), volume = 150)
        save(source, "turned", three(), crop = EditCrop(64, 36, 576, 324), orientation = EditOrientation(1, true), indexes = false)
    }

    private companion object {
        const val TAG = "VideoParts"
        const val FOLDER = "mj-s5"
    }
}
