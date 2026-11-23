package com.mudlej.mjgallery.media.edit

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VideoFastTrimTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtures = VideoFixtures(context)
    private val fast = VideoEditCore(context)
    private val full = VideoEditCore(context, fastStart = false)

    @After fun cleanUp() {
        fixtures.cleanUp()
        fixtures.staging.deleteRecursively()
    }

    private fun starts(samples: List<CutSample>): List<Pair<String, Long>> {
        val times = samples.map { it.timeUs }.sorted()
        val keys = samples.filter { it.sync }.map { it.timeUs }.sorted()
        val (from, to) = if (keys.size >= 3) keys[1] to keys[2] else keys[0] to (keys.getOrNull(1) ?: times.last())
        return listOf(
            "on key" to (keys.getOrNull(1) ?: keys[0]),
            "after key" to times.first { it > from },
            "mid group" to times.first { it >= (from + to) / 2 },
            "before next key" to times.last { it < to },
        ).filter { it.second > 0 }
    }

    private fun trim(source: File, exported: Boolean = true) = runBlocking {
        val name = source.nameWithoutExtension
        val uri = fixtures.uri(source)
        val samples = VideoSampleTables.media3(source)
        val rank = samples.map { it.timeUs }.sorted().withIndex().associate { (index, time) -> time to index }
        val probed = fast.probe(uri, null).value()
        for ((label, timeUs) in starts(samples)) {
            val startMs = timeUs / 1000
            val recipe = EditRecipe(EditCrop(0, 0, probed.facts.width, probed.facts.height), video = VideoEdit(startMs, probed.facts.durationMs))
            val cut = VideoSourceProbe.cut(context, uri, startMs * 1000)
            val planned = VideoExportPlanner.plan(probed.facts, recipe, cut = cut).value()
            if (probed.facts.hdr) {
                assertTrue("$name $label HDR joins only with an HDR encoder",
                    planned.pictures != VideoPictures.JOINED || probed.facts.hdrEncoderAvailable)
                if (!exported) {
                    Log.i(TAG, "ROW|$name|$label|start ${startMs}ms|key ${cut?.firstKeptKey}|clean ${cut?.firstKeptClean}|" +
                        "next ${cut?.nextKeyUs} safe ${cut?.nextKeySafe}|planned ${planned.pictures}, HDR ${planned.hdr}, not exported here")
                    continue
                }
            }
            val began = SystemClock.elapsedRealtime()
            val staged = fast.export(uri, null, recipe).value()
            val fastMs = SystemClock.elapsedRealtime() - began
            val ran = checkNotNull(staged.pictures)
            assertTrue("$name $label planned ${planned.pictures} wrote $ran",
                ran == planned.pictures || (planned.pictures == VideoPictures.JOINED && ran == VideoPictures.REENCODED))
            val first = rank.getValue(planned.clipStartUs.takeIf { it in rank } ?: rank.keys.first { it >= startMs * 1000 })
            val checked = indexes(staged.file)
            assertEquals("$name $label pictures", samples.size - first, checked.size)
            assertEquals("$name $label frame indexes", (first until samples.size).map { it % 256 }, checked)
            VideoSampleTables.keep(context, staged.file, "$name-${label.replace(' ', '-')}-${ran.name.lowercase()}.${staged.extension}")
            fast.discard(staged.file)
            val again = SystemClock.elapsedRealtime()
            val reencoded = full.export(uri, null, recipe).value()
            val fullMs = SystemClock.elapsedRealtime() - again
            assertEquals(VideoPictures.REENCODED, reencoded.pictures)
            full.discard(reencoded.file)
            Log.i(TAG, "ROW|$name|$label|start ${startMs}ms|first ${planned.clipStartUs}|key ${cut?.firstKeptKey}|" +
                "clean ${cut?.firstKeptClean} lands ${cut?.firstKeptLands}|next ${cut?.nextKeyUs} safe ${cut?.nextKeySafe} snaps ${cut?.media3Snaps}|" +
                "planned ${planned.pictures}|wrote $ran|${fastMs}ms vs full ${fullMs}ms|${staged.bytes} bytes|pictures ${checked.size} from $first")
        }
    }

    private fun indexes(file: File): List<Int?> {
        val (format, coded) = VideoSampleTables.platform(file)
        val decoded = VideoSampleTables.decode(format, coded)
        return coded.map { it.timeUs }.sorted().map { decoded[it] }
    }

    private fun asset(name: String) = trim(VideoAssets.copy(fixtures, name))

    @Test fun closedGroupsWithBFramesAndEditList() = asset("mp4-h264-bframes.mp4")

    @Test fun closedGroupsWithBFramesWithoutEditList() = asset("mp4-h264-bframes-noedit.mp4")

    @Test fun openGroups() = asset("mp4-h264-opengop.mp4")

    @Test fun longGroup() = asset("mp4-h264-longgop.mp4")

    @Test fun everyPictureKey() = asset("mp4-h264-intra.mp4")

    @Test fun hevcOpenGroups() = asset("mp4-hevc-opengop.mp4")

    @Test fun hevcClosedGroups() = asset("mp4-hevc-closed.mp4")

    @Test fun hdrOpenGroups() = trim(VideoAssets.copy(fixtures, "mp4-hevc-hlg.mp4"), exported = false)

    @Test fun hdrClosedGroups() = trim(VideoAssets.copy(fixtures, "mp4-hevc-hlg-closed.mp4"), exported = false)

    @Test fun matroska() = asset("mkv-h264-aac.mkv")

    @Test fun webm() = asset("webm-vp9-opus.webm")

    @Test fun threeGpp() = asset("3gp-h264-aac.3gp")

    @Test fun deviceAvc() = trim(fixtures.clip("device-avc.mp4"))

    @Test fun deviceAvcHigh() = trim(fixtures.clip("device-avc-high.mp4", encoding = VideoKeyFrameProofTest.HIGH))

    @Test fun deviceAvcRotated() = trim(fixtures.clip("device-avc-rotated.mp4", rotation = 90, encoding = VideoKeyFrameProofTest.HIGH))

    @Test fun deviceAvcHighLong() = trim(fixtures.clip("device-avc-high-long.mp4", frames = 900, encoding = VideoKeyFrameProofTest.HIGH))

    @Test fun deviceHevc() = trim(fixtures.clip("device-hevc.mp4", width = 480, height = 270, encoding = VideoKeyFrameProofTest.HEVC))

    private companion object {
        const val TAG = "VideoFastTrim"
    }
}
