package com.mudlej.mjgallery.media.edit

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VideoHiddenSourceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtures = VideoFixtures(context)
    private val core = VideoEditCore(context)

    @After fun cleanUp() {
        fixtures.cleanUp()
        fixtures.staging.deleteRecursively()
    }

    private enum class Edit { END, START_ON_KEY, START_OFF_KEY, TURN, MUTE }

    private fun save(name: String, vararg edits: Edit) = runBlocking {
        val source = VideoAssets.copy(fixtures, name)
        val uri = fixtures.uri(source)
        val probed = core.probe(uri, null).value()
        val facts = probed.facts
        val media3 = VideoSampleTables.media3(source)
        val shown = media3.map { it.timeUs }.sorted()
        val (format, coded) = VideoSampleTables.platform(source)
        val decoded = VideoSampleTables.decode(format, coded)
        val bands = coded.map { it.timeUs }.sorted().map { decoded[it] }
        val keys = media3.filter { it.sync && it.timeUs > 0 }.map { it.timeUs }.sorted()
        Log.i(TAG, "$name: hidden ${facts.videoHidden}/${facts.audioHidden}, ${shown.count { it < 0 }} of ${shown.size} pictures " +
            "before zero, first shown ${shown.first { it >= 0 }}, duration ${facts.durationMs} ms, keys after zero $keys")
        for (edit in edits) {
            val crop = EditCrop(0, 0, facts.width, facts.height)
            val endMs = if (edit == Edit.END) facts.durationMs - 200 else facts.durationMs
            val startMs = when (edit) {
                Edit.START_ON_KEY -> keys.first() / 1000
                Edit.START_OFF_KEY -> shown.first { it > keys.first() } / 1000 + 1
                else -> 0L
            }
            val recipe = EditRecipe(crop, EditOrientation(if (edit == Edit.TURN) 1 else 0, false),
                video = VideoEdit(startMs, endMs, muted = edit == Edit.MUTE))
            val warnings = core.planSave(uri, null, recipe).value().warnings
            val staged = core.export(uri, null, recipe).value()
            val container = if (name.endsWith(".webm")) VideoOutputFormat.WEBM else VideoOutputFormat.MP4
            val written = VideoSampleCheck.structure(staged.file, container)
            val endUs = if (endMs < facts.durationMs) endMs * 1000 else Long.MAX_VALUE
            val kept = shown.indices.filter { shown[it] >= maxOf(0, startMs * 1000) && shown[it] < endUs }
            val readable = width(staged.file) == width(source)
            val got = if (readable) VideoSampleTables.indexes(staged.file) else emptyList()
            Log.i(TAG, "ROW|$name|$edit|start $startMs end $endMs|wrote ${staged.pictures}|warnings $warnings|${written.size} pictures " +
                "from ${written.minOf { it.timeUs }}, expected ${kept.size}|indexes ${got.firstOrNull()}..${got.lastOrNull()}" +
                if (readable) "" else " (turned pixels, indexes not read)")
            assertTrue("$name $edit pictures ${written.size} of ${kept.size}", written.size in kept.size - 1..kept.size)
            if (readable) assertEquals("$name $edit frame indexes", kept.map { bands[it] }.take(got.size), got)
            if (facts.videoHidden && staged.pictures == VideoPictures.REENCODED && startMs == 0L) {
                assertTrue("$name $edit names the re-encode", EditWarning.VIDEO_REENCODED in warnings)
            }
            if (facts.videoHidden) assertFalse("$name $edit joined", staged.pictures == VideoPictures.JOINED)
            VideoSampleTables.keep(context, staged.file, "${source.nameWithoutExtension}-${edit.name.lowercase()}-" +
                "${staged.pictures?.name?.lowercase()}.${staged.extension}")
            core.discard(staged.file)
        }
        val untouched = EditRecipe(EditCrop(0, 0, facts.width, facts.height), video = VideoEdit(0, facts.durationMs))
        assertEquals("$name untouched", EditFailure.UNSUPPORTED, core.export(uri, null, untouched).failure())
    }

    private fun width(file: File): Int? = VideoFixtures.video(file).int(android.media.MediaFormat.KEY_WIDTH)

    @Test fun hiddenInsideAGroup() = save("mp4-h264-hidden.mp4", *Edit.entries.toTypedArray())

    @Test fun hiddenBeforeAKeyFrame() = save("mp4-h264-hidden-key.mp4", *Edit.entries.toTypedArray())

    @Test fun hiddenThreeGpp() = save("3gp-h264-hidden.3gp", Edit.END, Edit.START_OFF_KEY, Edit.MUTE)

    @Test fun matroskaCut() = save("mkv-h264-cut.mkv", Edit.END, Edit.START_ON_KEY, Edit.START_OFF_KEY)

    @Test fun webmCut() = save("webm-vp9-cut.webm", Edit.END, Edit.START_OFF_KEY)

    @Test fun lateMov() = save("mov-h264-late.mov", Edit.END, Edit.START_ON_KEY, Edit.START_OFF_KEY)

    private companion object {
        const val TAG = "VideoHiddenSource"
    }
}
