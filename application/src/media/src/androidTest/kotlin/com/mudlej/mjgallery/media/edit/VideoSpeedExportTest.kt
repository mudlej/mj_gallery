package com.mudlej.mjgallery.media.edit

import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class VideoSpeedExportTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtures = VideoFixtures(context)
    private val core = VideoEditCore(context)

    @After fun cleanUp() {
        fixtures.cleanUp()
        fixtures.staging.deleteRecursively()
    }

    private fun recipe(source: File, speed: Int, parts: List<VideoRange>? = null, volume: Int = 100,
        orientation: EditOrientation = EditOrientation()): EditRecipe = runBlocking {
        val facts = core.probe(fixtures.uri(source), null).value().facts
        EditRecipe(EditCrop(0, 0, facts.width, facts.height), orientation,
            video = VideoEdit(parts ?: listOf(VideoRange(0, facts.durationMs)), volume = volume, speed = VideoSpeed(speed)))
    }

    private fun export(source: File, recipe: EditRecipe, label: String): StagedEdit = runBlocking {
        val staged = core.export(fixtures.uri(source), null, recipe).value()
        VideoSampleTables.keep(context, staged.file, "${source.nameWithoutExtension}-$label.${staged.extension}", FOLDER)
        staged
    }

    private fun plan(source: File, recipe: EditRecipe): VideoExportPlan {
        val probed = VideoSourceProbe.probe(context, fixtures.uri(source), null)
        val times = VideoSourceProbe.sampleTimes(context, probed.read)
        var step = 1
        while (true) {
            val plan = VideoExportPlanner.plan(probed.facts, recipe, pictures = times?.pictures, sounds = times?.sounds, frameStep = step).value()
            val encoder = checkNotNull(VideoEncoders.choose(plan.videoMimeType, plan.width, plan.height, null, plan.portrait))
            val needed = VideoExportPlanner.frameStep(probed.facts, plan.speed, encoder.frameRate)
            if (needed == step) return VideoExportPlanner.forEncoder(plan, encoder.bitrates)
            step = needed
        }
    }

    @Test fun thePitchIsKeptAtEverySpeed() {
        val source = fixtures.clip("tone.mp4")
        val reference = VideoSpeedReadBack.pcm(source).let { it.frequency(it.lengthUs / 4, it.lengthUs * 3 / 4) }
        val rows = ArrayList<String>()
        for (speed in VideoSpeed.STEPS.filter { it != 100 }) {
            val staged = export(source, recipe(source, speed), "tone-$speed")
            val pcm = VideoSpeedReadBack.pcm(staged.file)
            val hz = pcm.frequency(pcm.lengthUs / 4, pcm.lengthUs * 3 / 4)
            val video = checkNotNull(VideoTimeline.read(staged.file)["video"])
            val expectedUs = 4_000_000L * 100 / speed
            rows += "$speed: $hz Hz, sound ${pcm.lengthUs} us, pictures ${video.lengthUs} us, expected $expectedUs us"
            assertEquals("pitch at $speed", reference, hz, reference * PITCH_TOLERANCE)
            assertTrue("pictures at $speed ${video.lengthUs}", abs(video.lengthUs - expectedUs) <= maxOf(50_000L, video.stepUs * 2))
            core.discard(staged.file)
        }
        Log.i(TAG, "PITCH|API ${Build.VERSION.SDK_INT}|source $reference Hz|${rows.joinToString("|")}")
    }

    @Test fun theProviderOnlySpeedMovesThePitch() {
        val source = fixtures.clip("tone-plain.mp4")
        val reference = VideoSpeedReadBack.pcm(source).let { it.frequency(it.lengthUs / 4, it.lengthUs * 3 / 4) }
        val output = fixtures.file("tone-plain-2x.mp4")
        val item = EditedMediaItem.Builder(MediaItem.fromUri(fixtures.uri(source))).setSpeed(ConstantSpeed(2f)).build()
        run(Composition.Builder(EditedMediaItemSequence.Builder(item).build()).build(), output)
        val pcm = VideoSpeedReadBack.pcm(output)
        val hz = pcm.frequency(pcm.lengthUs / 4, pcm.lengthUs * 3 / 4)
        Log.i(TAG, "PITCH_PROVIDER|API ${Build.VERSION.SDK_INT}|source $reference Hz|setSpeed(SpeedProvider) at 2x: $hz Hz")
        assertEquals(2 * reference, hz, 2 * reference * PITCH_TOLERANCE)
    }

    @Test fun soundStaysWithThePicturesAtEachSpeed() {
        val source = fixtures.clip("pulses.mp4", frames = 300, pulseEvery = 10)
        val inSource = median(offsets(source))
        val reference = offsets(export(source, recipe(source, 100, volume = 99), "pulses-100").file)
        val reencode = median(reference) - inSource
        val rows = ArrayList<String>()
        for (speed in listOf(25, 50, 200, 400)) {
            val staged = export(source, recipe(source, speed), "pulses-$speed")
            val found = offsets(staged.file)
            val expected = inSource * 100 / speed + reencode
            val drift = found.map { it.second - expected }
            val spans = VideoTimeline.read(staged.file)
            rows += "$speed: ${found.size} tones, drift ${drift.minOrNull()}..${drift.maxOrNull()} us $drift, pictures end " +
                "${spans["video"]?.endUs}, sound ends ${spans["audio"]?.endUs}"
            assertEquals("tones at $speed", 30, found.size)
            assertTrue("drift at $speed: $drift", drift.all { abs(it) <= DRIFT_US })
            core.discard(staged.file)
        }
        Log.i(TAG, "DRIFT|API ${Build.VERSION.SDK_INT}|tone after picture in the source $inSource us, re-encode adds $reencode us|" +
            rows.joinToString("|"))
    }

    private fun median(offsets: List<Pair<Int, Long>>) = offsets.map { it.second }.sorted().let { it[it.size / 2] }

    private fun offsets(file: File): List<Pair<Int, Long>> {
        val pictures = VideoSampleCheck.walk(file).map { it.timeUs }.sorted()
        var wraps = 0
        var previous = -1
        val frames = VideoSampleTables.indexes(file).map { shown ->
            val value = shown ?: ((previous + 1) % 256)
            if (value < previous) wraps++
            previous = value
            wraps * 256 + value
        }
        return VideoReadBack.onsets(file).mapNotNull { onset ->
            val nearest = frames.indices.filter { frames[it] % 10 == 0 }.minByOrNull { abs(pictures[it] - onset) } ?: return@mapNotNull null
            frames[nearest] to onset - pictures[nearest]
        }
    }

    @Test fun theFileBitrateFollowsThePlanAtHalfAndDoubleSpeed() {
        val source = fixtures.clip("grain.mp4", frames = 180, encoding = VideoFixtures.Encoding(noise = true))
        val rows = ArrayList<String>()
        val rates = HashMap<Int, Double>()
        for (speed in listOf(100, 50, 200, 25, 400)) {
            val recipe = recipe(source, speed, orientation = EditOrientation(mirrored = speed == 100))
            val planned = checkNotNull(plan(source, recipe).videoBitrate)
            val staged = export(source, recipe, "grain-$speed")
            val samples = VideoSampleCheck.walk(staged.file)
            val times = samples.map { it.timeUs }.sorted()
            val lengthUs = times.last() - times.first() + (times.last() - times.first()) / (times.size - 1)
            val measured = samples.sumOf { it.bytes } * 8 * 1e6 / lengthUs
            val keys = samples.filter { it.sync }
            val keyRate = keys.sumOf { it.bytes } * 8 * 1e6 / lengthUs
            rates[speed] = measured
            rows += "$speed: planned $planned bps, measured ${measured.toLong()} bps (${"%.2f".format(measured / planned)}), " +
                "${keys.size} key frames ${keyRate.toLong()} bps, ${samples.size} pictures over $lengthUs us, ${staged.bytes} bytes"
            assertTrue("bitrate at $speed: $measured against $planned", measured >= planned * 0.5 && measured <= planned * 1.5 + keyRate)
            core.discard(staged.file)
        }
        Log.i(TAG, "BITRATE|API ${Build.VERSION.SDK_INT}|${rows.joinToString("|")}")
        val ratio = checkNotNull(rates[200]) / checkNotNull(rates[50])
        assertTrue("four times the speed apart, $ratio times the rate", ratio in 2.5..5.0)
    }

    @Test fun theSpeedRunsBeforeTheLimiterInTheExport() {
        val source = fixtures.clip("order.mp4")
        val rows = ArrayList<String>()
        for (speed in listOf(50, 200)) {
            val recipe = recipe(source, speed, volume = 150)
            val plan = plan(source, recipe)
            val item = VideoEditedItems.edited(plan, MediaItem.fromUri(fixtures.uri(source)), null, 4_000_000)
            val limiter = item.effects.audioProcessors.filterIsInstance<VolumeProcessor>().single()
            run(Composition.Builder(EditedMediaItemSequence.Builder(item).build()).build(), fixtures.file("order-$speed.mp4"))
            val expected = 4.0 * VideoFixtures.SAMPLE_RATE * 100 / speed
            rows += "$speed: limiter saw ${limiter.frames} frames, ${expected.toLong()} at the new speed, ${4 * VideoFixtures.SAMPLE_RATE} before it"
            assertEquals("frames through the limiter at $speed", expected, limiter.frames.toDouble(), expected * 0.02)
        }
        Log.i(TAG, "ORDER|API ${Build.VERSION.SDK_INT}|export|${rows.joinToString("|")}")
    }

    @Test fun partsAtASpeedPassTheJoinChecks() {
        val source = fixtures.clip("parts-speed.mp4", frames = 300, pulseEvery = 10)
        val parts = listOf(VideoRange(0, 2000), VideoRange(4000, 6000), VideoRange(8000, 10000))
        val rows = ArrayList<String>()
        for (speed in listOf(50, 200)) {
            val staged = export(source, recipe(source, speed, parts), "parts-$speed")
            val written = VideoSampleCheck.walk(staged.file).map { it.timeUs }.sorted()
            val indexes = VideoSampleTables.indexes(staged.file)
            val expected = parts.flatMap { (it.startMs * 30 / 1000 until it.endMs * 30 / 1000).map { index -> (index % 256).toInt() } }
            val video = checkNotNull(VideoTimeline.read(staged.file)["video"])
            val tones = offsets(staged.file)
            rows += "$speed: ${written.size} pictures, length ${video.lengthUs} us, tone offsets ${tones.map { it.second }} us"
            assertEquals("frame indexes at $speed", expected, indexes)
            assertTrue("length at $speed ${video.lengthUs}", abs(video.lengthUs - 6_000_000L * 100 / speed) <= 60_000)
            core.discard(staged.file)
        }
        Log.i(TAG, "PARTS|API ${Build.VERSION.SDK_INT}|${rows.joinToString("|")}")
    }

    @Test fun aSpeedAboveTheEncoderRateDropsToANamedCap() {
        val sizes = listOf(640 to 360, 1280 to 720, 1920 to 1080)
        val listed = sizes.map { (width, height) ->
            (width to height) to (VideoEncoders.choose(VideoCodecs.AVC, width, height, null)?.frameRate ?: 0.0)
        }
        Log.i(TAG, "RATES|API ${Build.VERSION.SDK_INT}|AVC encoder lists ${listed.map { "${it.first.first}x${it.first.second} ${it.second}" }}")
        val (size, _) = listed.firstOrNull { it.second in 1.0..119.0 } ?: return
        val source = fixtures.clip("fast.mp4", width = size.first, height = size.second, frames = 90, audio = false)
        val recipe = recipe(source, 400)
        val saved = runBlocking { core.planSave(fixtures.uri(source), null, recipe).value() }
        val staged = export(source, recipe, "fast-400")
        val pictures = VideoSampleCheck.walk(staged.file).size
        Log.i(TAG, "CAP|${size.first}x${size.second}|named ${saved.frameRate} fps|warnings ${saved.warnings}|$pictures pictures")
        assertTrue(EditWarning.FRAMES_DROPPED in saved.warnings)
        val step = checkNotNull(saved.frameRate).let { Math.round(120.0 / it).toInt() }
        assertEquals((90 + step - 1) / step, pictures)
        core.discard(staged.file)
    }

    private fun run(composition: Composition, output: File) {
        val thread = HandlerThread("speed-proof").apply { start() }
        val done = CountDownLatch(1)
        var failure: ExportException? = null
        Handler(thread.looper).post {
            Transformer.Builder(context).setLooper(thread.looper).addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) = done.countDown()

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    failure = exportException
                    done.countDown()
                }
            }).build().start(composition, output.path)
        }
        try {
            assertTrue("export timed out", done.await(120, TimeUnit.SECONDS))
            failure?.let { throw AssertionError("export failed", it) }
        } finally {
            thread.quitSafely()
        }
    }

    private companion object {
        const val TAG = "VideoSpeed"
        const val FOLDER = "mj-s18"
        const val PITCH_TOLERANCE = 0.01
        const val DRIFT_US = 15_000L
    }
}
